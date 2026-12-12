// USB/stream transport, framing and dispatch. The hot path (video/audio) never touches Java.
#pragma once

#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <thread>
#include <vector>

namespace nk {

struct LinkCallbacks {
    // Control message (everything except video and audio PCM). Called on the reader thread.
    void (*onControl)(uint32_t type, const uint8_t* payload, uint32_t len) = nullptr;
    void (*onEvent)(int ev, int64_t a, int64_t b, const char* s) = nullptr;
};

class Link {
public:
    enum Kind { USB = 0, STREAM = 1 };

    explicit Link(LinkCallbacks cb) : cb_(cb) {}
    ~Link() { stop(); }

    bool start(int fd, int epIn, int epOut, Kind kind, int heartbeatMs);
    void stop();
    bool running() const { return running_; }

    // Sends one complete wire message (header included). Thread safe.
    bool send(const uint8_t* msg, size_t len);
    // Builds header + payload into a reusable buffer and sends it. Thread safe.
    bool sendMessage(uint32_t type, const uint8_t* payload, size_t len);
    // Mic: AUDIO message with decodeType/audioType 3 header + PCM. Reuses a buffer, no allocation.
    bool sendMic(const uint8_t* pcm, size_t len, int decodeType);

private:
    void readerLoop();
    void heartbeatLoop();
    int readSome(uint8_t* buf, int cap, int timeoutMs);
    bool writeRaw(const uint8_t* d, size_t len);
    void dispatch(uint32_t type, const uint8_t* p, uint32_t len);

    LinkCallbacks cb_;
    int fd_ = -1, epIn_ = 0, epOut_ = 0;
    Kind kind_ = USB;
    int heartbeatMs_ = 2000;
    volatile bool running_ = false;
    std::thread reader_, heartbeat_;
    std::mutex writeMu_;
    std::vector<uint8_t> txBuf_;
    std::mutex hbMu_;
    std::condition_variable hbCv_;
    bool firstMsg_ = false;
    bool videoPending_ = false;  // Unplugged seen, waiting for the first frame of the next session
};

}  // namespace nk
