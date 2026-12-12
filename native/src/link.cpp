#include "link.h"

#include <cerrno>
#include <cstring>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <unistd.h>

#include "audio.h"
#include "common.h"
#include "video.h"

namespace nk {

namespace {
constexpr int kUsbChunk = 16384;  // safe for old usbfs limits (MAX_USBFS_BUFFER_SIZE)
constexpr size_t kRxCap = kMaxPayload + 64 * 1024;
}  // namespace

bool Link::start(int fd, int epIn, int epOut, Kind kind, int heartbeatMs) {
    stop();
    fd_ = fd;
    epIn_ = epIn;
    epOut_ = epOut;
    kind_ = kind;
    heartbeatMs_ = heartbeatMs;
    firstMsg_ = false;
    videoPending_ = false;
    txBuf_.resize(64 * 1024);
    running_ = true;
    reader_ = std::thread([this] { readerLoop(); });
    if (heartbeatMs_ > 0) heartbeat_ = std::thread([this] { heartbeatLoop(); });
    LOGI("link started fd=%d in=0x%x out=0x%x kind=%d", fd, epIn, epOut, kind);
    return true;
}

void Link::stop() {
    if (!running_ && !reader_.joinable()) return;
    running_ = false;
    {
        std::lock_guard<std::mutex> l(hbMu_);
        hbCv_.notify_all();
    }
    if (kind_ == STREAM && fd_ >= 0) shutdown(fd_, SHUT_RDWR);
    if (reader_.joinable() && reader_.get_id() != std::this_thread::get_id()) reader_.join();
    else if (reader_.joinable()) reader_.detach();
    if (heartbeat_.joinable()) heartbeat_.join();
    fd_ = -1;
}

int Link::readSome(uint8_t* buf, int cap, int timeoutMs) {
    if (kind_ == USB) {
        usbdevfs_bulktransfer bt{};
        bt.ep = unsigned(epIn_);
        bt.len = unsigned(cap < kUsbChunk ? cap : kUsbChunk);
        bt.timeout = unsigned(timeoutMs);
        bt.data = buf;
        int n = ioctl(fd_, USBDEVFS_BULK, &bt);
        if (n < 0 && errno == ETIMEDOUT) return 0;
        return n;
    }
    pollfd p{fd_, POLLIN, 0};
    int r = poll(&p, 1, timeoutMs);
    if (r == 0) return 0;
    if (r < 0) return errno == EINTR ? 0 : -1;
    ssize_t n = read(fd_, buf, size_t(cap));
    if (n == 0) { errno = ECONNRESET; return -1; }
    return int(n);
}

bool Link::writeRaw(const uint8_t* d, size_t len) {
    // caller holds writeMu_
    size_t off = 0;
    while (off < len) {
        if (fd_ < 0) return false;
        if (kind_ == USB) {
            size_t chunk = len - off;
            if (chunk > size_t(kUsbChunk)) chunk = kUsbChunk;
            usbdevfs_bulktransfer bt{};
            bt.ep = unsigned(epOut_);
            bt.len = unsigned(chunk);
            bt.timeout = 1000;
            bt.data = const_cast<uint8_t*>(d + off);
            int n = ioctl(fd_, USBDEVFS_BULK, &bt);
            if (n < 0) {
                stats().add(S_USB_ERRORS, 1);
                LOGW("usb write failed: %s", strerror(errno));
                return false;
            }
            off += size_t(n);
        } else {
            ssize_t n = write(fd_, d + off, len - off);
            if (n < 0) {
                if (errno == EINTR) continue;
                return false;
            }
            off += size_t(n);
        }
    }
    stats().add(S_TX_BYTES, int64_t(len));
    stats().add(S_TX_MSGS, 1);
    return true;
}

bool Link::send(const uint8_t* msg, size_t len) {
    if (!running_) return false;
    std::lock_guard<std::mutex> l(writeMu_);
    return writeRaw(msg, len);
}

bool Link::sendMessage(uint32_t type, const uint8_t* payload, size_t len) {
    if (!running_) return false;
    std::lock_guard<std::mutex> l(writeMu_);
    if (txBuf_.size() < kHeader + len) txBuf_.resize(kHeader + len);
    uint8_t* b = txBuf_.data();
    wr32(b, kMagic);
    wr32(b + 4, uint32_t(len));
    wr32(b + 8, type);
    wr32(b + 12, ~type);
    if (len) memcpy(b + kHeader, payload, len);
    return writeRaw(b, kHeader + len);
}

bool Link::sendMic(const uint8_t* pcm, size_t len, int decodeType) {
    if (!running_) return false;
    std::lock_guard<std::mutex> l(writeMu_);
    size_t total = kHeader + 12 + len;
    if (txBuf_.size() < total) txBuf_.resize(total);
    uint8_t* b = txBuf_.data();
    wr32(b, kMagic);
    wr32(b + 4, uint32_t(12 + len));
    wr32(b + 8, kAudio);
    wr32(b + 12, ~uint32_t(kAudio));
    wr32(b + 16, uint32_t(decodeType));
    wr32(b + 20, 0);  // volume 0.0f
    wr32(b + 24, 3);  // audioType 3 = microphone
    memcpy(b + 28, pcm, len);
    stats().add(S_MIC_BYTES, int64_t(len));
    return writeRaw(b, total);
}

void Link::heartbeatLoop() {
    uint8_t hb[kHeader];
    wr32(hb, kMagic);
    wr32(hb + 4, 0);
    wr32(hb + 8, kHeartbeat);
    wr32(hb + 12, ~uint32_t(kHeartbeat));
    std::unique_lock<std::mutex> l(hbMu_);
    while (running_) {
        hbCv_.wait_for(l, std::chrono::milliseconds(heartbeatMs_));
        if (!running_) break;
        l.unlock();
        send(hb, sizeof hb);
        l.lock();
    }
}

void Link::dispatch(uint32_t type, const uint8_t* p, uint32_t len) {
    if (type == kVideo) {
        if (len < 20) return;
        if (videoPending_) {
            videoPending_ = false;
            if (cb_.onEvent) cb_.onEvent(EV_VIDEO_RESUMED, nowUs(), 0, nullptr);
        }
        uint32_t w = rd32(p), h = rd32(p + 4), ptsMs = rd32(p + 12);
        video().submit(p + 20, len - 20, int(w), int(h), ptsMs);
        return;
    }
    if (type == kUnplugged) videoPending_ = true;
    if (type == kAudio) {
        if (len < 12) return;
        audio().onPacket(p, len);
        if (len > 16) return;  // PCM stays native; commands/volume go up for logging and mic control
    }
    if (cb_.onControl) cb_.onControl(type, p, len);
}

void Link::readerLoop() {
    std::vector<uint8_t> rx(kRxCap);
    uint8_t* buf = rx.data();
    size_t start = 0, end = 0;
    int64_t lastRx = nowUs();
    while (running_) {
        if (end == kRxCap) {  // compact
            memmove(buf, buf + start, end - start);
            end -= start;
            start = 0;
        }
        int n = readSome(buf + end, int(kRxCap - end), 500);
        if (n < 0) {
            int e = errno;
            if (!running_) break;
            stats().add(S_USB_ERRORS, 1);
            LOGE("read failed: %s", strerror(e));
            if (cb_.onEvent) cb_.onEvent(EV_LINK_ERROR, e, 0, strerror(e));
            break;
        }
        int64_t t = nowUs();
        if (n == 0) {
            stats().set(S_LAST_RX_MS_AGO, (t - lastRx) / 1000);
            continue;
        }
        lastRx = t;
        stats().set(S_LAST_RX_MS_AGO, 0);
        stats().add(S_RX_BYTES, n);
        end += size_t(n);
        // parse all complete messages
        while (end - start >= size_t(kHeader)) {
            const uint8_t* h = buf + start;
            uint32_t magic = rd32(h), len = rd32(h + 4), type = rd32(h + 8), chk = rd32(h + 12);
            if (magic != kMagic || chk != ~type || len > kMaxPayload) {
                stats().add(S_RESYNCS, 1);
                size_t i = start + 1;
                while (i + 4 <= end && rd32(buf + i) != kMagic) i++;
                start = (i + 4 <= end) ? i : end - 3;
                continue;
            }
            if (end - start < kHeader + len) {
                // need more data; make room if the message would not fit
                if (start + kHeader + len > kRxCap) {
                    memmove(buf, buf + start, end - start);
                    end -= start;
                    start = 0;
                }
                break;
            }
            if (!firstMsg_) {
                firstMsg_ = true;
                if (cb_.onEvent) cb_.onEvent(EV_FIRST_MESSAGE, t, 0, nullptr);
            }
            stats().add(S_RX_MSGS, 1);
            dispatch(type, h + kHeader, len);
            start += kHeader + len;
        }
        if (start == end) start = end = 0;
    }
    running_ = false;
    LOGI("reader stopped");
}

}  // namespace nk
