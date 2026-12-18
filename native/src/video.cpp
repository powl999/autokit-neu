#include "video.h"

#include <media/NdkMediaFormat.h>

#include <cstring>
#include <dlfcn.h>

#include "common.h"

namespace nk {

VideoDecoder& video() {
    static VideoDecoder v;
    return v;
}

namespace {

// Scan Annex-B NAL types present in one access unit.
void nalTypes(const uint8_t* d, size_t n, bool* hasIdr, bool* hasSps) {
    *hasIdr = *hasSps = false;
    for (size_t i = 0; i + 3 < n; i++) {
        if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1) {
            int t = d[i + 3] & 0x1F;
            if (t == 5) *hasIdr = true;
            if (t == 7) *hasSps = true;
            i += 2;
        }
    }
}

// Low-latency switches. Unknown keys are ignored by the codec; if configure() still fails we retry without.
const char* kLowLatencyKeys[] = {
    "low-latency",                                   // MediaFormat.KEY_LOW_LATENCY (API 30)
    "vendor.qti-ext-dec-low-latency.enable",         // Qualcomm
    "vendor.qti-ext-dec-picture-order.enable",       // Qualcomm: output in decode order
    "vendor.rtc-ext-dec-low-latency.enable",         // Rockchip / Allwinner (rtc)
    "vendor.low-latency.enable",                     // MediaTek / Unisoc variants
    "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req",  // HiSilicon
};

}  // namespace

void VideoDecoder::configure(const char* decoderName, bool lowLatency) {
    std::lock_guard<std::mutex> l(mu_);
    wantName_ = decoderName ? decoderName : "";
    lowLatency_ = lowLatency;
    lowLatencyFailed_ = false;
    nameFailed_ = false;
    if (codec_) {
        destroyCodec();
        waitKey_ = true;
    }
}

void VideoDecoder::setSurface(ANativeWindow* window) {
    std::lock_guard<std::mutex> l(mu_);
    if (window_ == window) {
        if (window) ANativeWindow_release(window);  // caller passed an extra reference
        return;
    }
    ANativeWindow* old = window_;
    window_ = window;
    if (codec_) {
        if (window && AMediaCodec_setOutputSurface(codec_, window) == AMEDIA_OK) {
            LOGI("video: output surface switched");
            // AA sends no frames while its screen is static: fetch a key frame so the new
            // surface is not left empty (measured: Spotify paused -> black after rotation/recreate)
            requestKey();
        } else {
            destroyCodec();
            waitKey_ = true;
            if (window && !keyCache_.empty() && createCodec(w_, h_)) {
                queue(keyCache_.data(), keyCache_.size());
                waitKey_ = false;
            }
            requestKey();
        }
    }
    if (old) ANativeWindow_release(old);
}

void VideoDecoder::reset() {
    { std::lock_guard<std::mutex> q(qmu_); q_.clear(); dropUntilKey_ = false; }
    std::lock_guard<std::mutex> l(mu_);
    destroyCodec();
    keyCache_.clear();
    waitKey_ = true;
    firstVideo_ = false;
    firstRendered_ = false;
    w_ = h_ = 0;
}

void VideoDecoder::requestKey() {
    int64_t t = nowUs();
    if (t - lastKeyReqUs_ < 500000) return;
    lastKeyReqUs_ = t;
    stats().add(S_KEYFRAME_REQ, 1);
    if (keyReq_) keyReq_();
}

bool VideoDecoder::createCodec(int w, int h) {
    for (int attempt = 0; attempt < 3; attempt++) {
        bool useName = !wantName_.empty() && !nameFailed_;
        bool useLowLat = lowLatency_ && !lowLatencyFailed_;
        AMediaCodec* c = useName ? AMediaCodec_createCodecByName(wantName_.c_str())
                                 : AMediaCodec_createDecoderByType("video/avc");
        if (!c) {
            if (useName) { nameFailed_ = true; continue; }
            LOGE("video: no avc decoder");
            return false;
        }
        AMediaFormat* f = AMediaFormat_new();
        AMediaFormat_setString(f, AMEDIAFORMAT_KEY_MIME, "video/avc");
        AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_WIDTH, w);
        AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_HEIGHT, h);
        AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_MAX_INPUT_SIZE, 1024 * 1024);
        if (useLowLat) {
            AMediaFormat_setInt32(f, "priority", 0);  // realtime
            for (const char* k : kLowLatencyKeys) AMediaFormat_setInt32(f, k, 1);
        }
        media_status_t st = AMediaCodec_configure(c, f, window_, nullptr, 0);
        AMediaFormat_delete(f);
        if (st == AMEDIA_OK) st = AMediaCodec_start(c);
        if (st != AMEDIA_OK) {
            LOGW("video: configure/start failed (%d) name=%d lowlat=%d", st, useName, useLowLat);
            AMediaCodec_delete(c);
            stats().add(S_DECODER_ERRORS, 1);
            if (useLowLat) lowLatencyFailed_ = true;
            else if (useName) nameFailed_ = true;
            else return false;
            continue;
        }
        codec_ = c;
        w_ = w;
        h_ = h;
        consecutiveErrors_ = 0;
        // AMediaCodec_getName is API 28+: resolve at runtime so the library still loads on API 26/27
        using GetNameFn = media_status_t (*)(AMediaCodec*, char**);
        using RelNameFn = void (*)(AMediaCodec*, char*);
        static auto getName = reinterpret_cast<GetNameFn>(dlsym(dlopen("libmediandk.so", RTLD_NOW), "AMediaCodec_getName"));
        static auto relName = reinterpret_cast<RelNameFn>(dlsym(dlopen("libmediandk.so", RTLD_NOW), "AMediaCodec_releaseName"));
        char* name = nullptr;
        if (getName && relName && getName(c, &name) == AMEDIA_OK && name) {
            if (ev_) ev_(EV_DECODER_NAME, useLowLat ? 1 : 0, 0, name);
            relName(c, name);
        } else if (ev_) {
            ev_(EV_DECODER_NAME, useLowLat ? 1 : 0, 0, useName ? wantName_.c_str() : "default video/avc");
        }
        stats().set(S_VIDEO_W, w);
        stats().set(S_VIDEO_H, h);
        if (ev_) ev_(EV_VIDEO_SIZE, w, h, nullptr);
        outRunning_ = true;
        out_ = std::thread([this, c] { outputLoop(c); });
        LOGI("video: decoder %dx%d started (lowlat=%d)", w, h, useLowLat);
        return true;
    }
    return false;
}

void VideoDecoder::destroyCodec() {
    if (!codec_) return;
    outRunning_ = false;
    if (out_.joinable()) out_.join();
    AMediaCodec_stop(codec_);
    AMediaCodec_delete(codec_);
    codec_ = nullptr;
}

bool VideoDecoder::queue(const uint8_t* data, size_t len, int64_t waitUs) {
    ssize_t idx = AMediaCodec_dequeueInputBuffer(codec_, waitUs);
    if (idx < 0) return false;
    size_t cap = 0;
    uint8_t* buf = AMediaCodec_getInputBuffer(codec_, size_t(idx), &cap);
    if (!buf || cap < len) {
        AMediaCodec_queueInputBuffer(codec_, size_t(idx), 0, 0, 0, 0);
        return false;
    }
    memcpy(buf, data, len);
    media_status_t st = AMediaCodec_queueInputBuffer(codec_, size_t(idx), 0, len, uint64_t(nowUs()), 0);
    if (st != AMEDIA_OK) {
        stats().add(S_DECODER_ERRORS, 1);
        return false;
    }
    return true;
}

// Called on the USB reader thread: never waits for the decoder (18.12.: a busy MT8163 decoder held the
// reader up to 20 ms per frame, the dongle buffered meanwhile, picture and sound ended up 20 s behind).
void VideoDecoder::submit(const uint8_t* data, size_t len, int w, int h, uint32_t ptsMs) {
    bool idr, sps;
    nalTypes(data, len, &idr, &sps);
    bool askKey = false;
    {
        std::lock_guard<std::mutex> l(qmu_);
        if (!feeder_.joinable()) feeder_ = std::thread([this] { feedLoop(); });
        if (idr) dropUntilKey_ = false;
        if (!dropUntilKey_ && q_.size() >= kMaxQueued) {
            LOGW("video: decoder %u frames behind, dropping to the next key frame", unsigned(q_.size()));
            stats().add(S_VIDEO_DROPPED, int64_t(q_.size()));
            q_.clear();
            if (!idr) { dropUntilKey_ = true; askKey = true; }
        }
        if (dropUntilKey_) stats().add(S_VIDEO_DROPPED, 1);
        else q_.push_back(Frame{std::vector<uint8_t>(data, data + len), w, h, ptsMs});
    }
    if (askKey) { std::lock_guard<std::mutex> l(mu_); requestKey(); }
    else qcv_.notify_one();
}

void VideoDecoder::feedLoop() {
    for (;;) {
        Frame f;
        {
            std::unique_lock<std::mutex> l(qmu_);
            qcv_.wait(l, [this] { return !q_.empty(); });
            f = std::move(q_.front());
            q_.pop_front();
        }
        submitNow(f.data.data(), f.data.size(), f.w, f.h, f.pts);
    }
}

void VideoDecoder::submitNow(const uint8_t* data, size_t len, int w, int h, uint32_t ptsMs) {
    stats().add(S_VIDEO_IN, 1);
    stats().add(S_VIDEO_BYTES, int64_t(len));
    bool idr, sps;
    nalTypes(data, len, &idr, &sps);
    if (idr) LOGI("video: IDR len=%u sps=%d", len, int(sps));  // rare with AA (~1 per minute)
    std::lock_guard<std::mutex> l(mu_);
    if (!firstVideo_) {
        firstVideo_ = true;
        if (ev_) ev_(EV_FIRST_VIDEO, nowUs(), 0, nullptr);
    }
    if (idr && sps) keyCache_.assign(data, data + len);
    if (!window_) {
        stats().add(S_VIDEO_DROPPED, 1);
        return;
    }
    if (codec_ && (w != w_ || h != h_)) {
        LOGI("video: size change %dx%d -> %dx%d", w_, h_, w, h);
        destroyCodec();
        waitKey_ = true;
    }
    if (!codec_) {
        if (!(idr && sps)) {
            stats().add(S_VIDEO_DROPPED, 1);
            requestKey();
            return;
        }
        if (!createCodec(w, h)) {
            stats().add(S_VIDEO_DROPPED, 1);
            return;
        }
        waitKey_ = false;
    }
    if (waitKey_ && !idr) {
        stats().add(S_VIDEO_DROPPED, 1);
        requestKey();
        return;
    }
    // own feeder thread: waiting here no longer stalls USB reading (18.12. artifacts: a frame was dropped after 20 ms and decoding went on)
    if (queue(data, len, 150000)) {
        waitKey_ = false;
        consecutiveErrors_ = 0;
    } else {
        stats().add(S_VIDEO_DROPPED, 1);
        // a lost reference frame would corrupt the picture until the next IDR: hold the last good
        // picture instead (skip to the key frame) and ask for one
        waitKey_ = true;
        requestKey();
        if (++consecutiveErrors_ >= 10) {
            LOGW("video: decoder stuck, recreating");
            if (ev_) ev_(EV_DECODER_ERROR, consecutiveErrors_, 0, "stuck");
            destroyCodec();
            waitKey_ = true;
        }
    }
}

void VideoDecoder::outputLoop(AMediaCodec* codec) {
    int64_t winStart = nowUs();
    int winFrames = 0;
    int64_t latSum = 0, latMax = 0;
    int latN = 0;
    while (outRunning_) {
        AMediaCodecBufferInfo info{};
        ssize_t idx = AMediaCodec_dequeueOutputBuffer(codec, &info, 50000);
        int64_t t = nowUs();
        if (idx >= 0) {
            AMediaCodec_releaseOutputBuffer(codec, size_t(idx), true);
            stats().add(S_VIDEO_DECODED, 1);
            int64_t lat = t - int64_t(info.presentationTimeUs);
            if (lat >= 0 && lat < 5000000) {
                latSum += lat;
                latN++;
                if (lat > latMax) latMax = lat;
            }
            winFrames++;
            if (!firstRendered_.exchange(true) && ev_) ev_(EV_FIRST_FRAME_RENDERED, t, lat, nullptr);
        } else if (idx == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
            AMediaFormat* f = AMediaCodec_getOutputFormat(codec);
            if (f) {
                LOGI("video: output format %s", AMediaFormat_toString(f));
                AMediaFormat_delete(f);
            }
        } else if (idx != AMEDIACODEC_INFO_TRY_AGAIN_LATER && idx != AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) {
            stats().add(S_DECODER_ERRORS, 1);
        }
        if (t - winStart >= 1000000) {
            int64_t dt = t - winStart;
            stats().set(S_FPS_X100, winFrames * 100000000LL / dt);
            if (latN) {
                int64_t avg = latSum / latN;
                stats().set(S_DECODE_LAT_US_AVG, avg);
                stats().set(S_DECODE_LAT_US_MAX, latMax);
                // rough load estimate: time spent per frame vs. frame interval
                int64_t busy = winFrames ? avg * winFrames * 100 / dt : 0;
                stats().set(S_DECODE_BUSY_PCT, busy > 100 ? 100 : busy);
            }
            winStart = t;
            winFrames = 0;
            latSum = latMax = 0;
            latN = 0;
        }
    }
}

}  // namespace nk
