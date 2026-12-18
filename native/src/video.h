// H.264 decode straight to a Surface (AMediaCodec). No Java heap, no bitmaps.
#pragma once

#include <android/native_window.h>
#include <media/NdkMediaCodec.h>

#include <atomic>
#include <condition_variable>
#include <deque>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace nk {

class VideoDecoder {
public:
    using EventFn = void (*)(int ev, int64_t a, int64_t b, const char* s);
    using KeyReqFn = void (*)();

    void setCallbacks(EventFn ev, KeyReqFn keyReq) { ev_ = ev; keyReq_ = keyReq; }
    void configure(const char* decoderName, bool lowLatency);
    // Window may be the real SurfaceView surface or a hidden placeholder; switching keeps decoder state.
    void setSurface(ANativeWindow* window);
    void submit(const uint8_t* data, size_t len, int w, int h, uint32_t ptsMs);
    void reset();  // link stopped: drop codec and caches

private:
    bool createCodec(int w, int h);
    void destroyCodec();
    void outputLoop(AMediaCodec* codec);
    bool queue(const uint8_t* data, size_t len, int64_t waitUs = 20000);
    void submitNow(const uint8_t* data, size_t len, int w, int h, uint32_t ptsMs);
    void feedLoop();

    // The USB reader only hands frames over; a feeder thread waits for the decoder. A backlog
    // beyond kMaxQueued is thrown away up to the next key frame, so latency can never pile up.
    struct Frame { std::vector<uint8_t> data; int w, h; uint32_t pts; };
    static constexpr size_t kMaxQueued = 6;
    std::mutex qmu_;
    std::condition_variable qcv_;
    std::deque<Frame> q_;
    std::thread feeder_;
    bool dropUntilKey_ = false;
    void requestKey();

    std::mutex mu_;
    AMediaCodec* codec_ = nullptr;
    ANativeWindow* window_ = nullptr;
    std::thread out_;
    std::atomic<bool> outRunning_{false};
    int w_ = 0, h_ = 0;
    bool waitKey_ = true;
    int consecutiveErrors_ = 0;
    std::string wantName_;
    bool lowLatency_ = true;
    bool lowLatencyFailed_ = false;
    bool nameFailed_ = false;
    std::vector<uint8_t> keyCache_;
    int64_t lastKeyReqUs_ = 0;
    std::atomic<bool> firstRendered_{false};
    bool firstVideo_ = false;
    EventFn ev_ = nullptr;
    KeyReqFn keyReq_ = nullptr;
};

VideoDecoder& video();

}  // namespace nk
