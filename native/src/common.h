// Shared helpers for the native link core.
#pragma once

#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <ctime>

#define NK_TAG "NeoKitNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, NK_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, NK_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, NK_TAG, __VA_ARGS__)

namespace nk {

inline int64_t nowUs() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return int64_t(ts.tv_sec) * 1000000 + ts.tv_nsec / 1000;
}

inline uint32_t rd32(const uint8_t* p) {
    return uint32_t(p[0]) | (uint32_t(p[1]) << 8) | (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
}

inline void wr32(uint8_t* p, uint32_t v) {
    p[0] = uint8_t(v); p[1] = uint8_t(v >> 8); p[2] = uint8_t(v >> 16); p[3] = uint8_t(v >> 24);
}

inline float rdf(const uint8_t* p) {
    uint32_t u = rd32(p);
    float f;
    __builtin_memcpy(&f, &u, 4);
    return f;
}

constexpr uint32_t kMagic = 0x55AA55AA;
constexpr int kHeader = 16;
constexpr uint32_t kMaxPayload = 2 * 1024 * 1024;

enum MsgType : uint32_t {
    kOpen = 0x01, kPlugged = 0x02, kPhase = 0x03, kUnplugged = 0x04, kTouch = 0x05,
    kVideo = 0x06, kAudio = 0x07, kCommand = 0x08, kHeartbeat = 0xAA,
};

// Live counters, read by Java via nativeStats(). Order must match Stats.kt.
enum Stat : int {
    S_RX_BYTES, S_RX_MSGS, S_TX_BYTES, S_TX_MSGS, S_RESYNCS, S_USB_ERRORS,
    S_VIDEO_IN, S_VIDEO_DECODED, S_VIDEO_DROPPED, S_VIDEO_BYTES, S_DECODE_LAT_US_AVG, S_DECODE_LAT_US_MAX,
    S_VIDEO_W, S_VIDEO_H, S_DECODER_ERRORS, S_KEYFRAME_REQ, S_FPS_X100,
    S_AUDIO_BYTES, S_AUDIO_UNDERRUNS, S_AUDIO_STREAMS, S_AUDIO_DROPPED,
    S_MIC_BYTES, S_LAST_RX_MS_AGO, S_DECODE_BUSY_PCT, S_AUDIO_LAT_MS,
    S_COUNT
};

struct Stats {
    std::atomic<int64_t> v[S_COUNT];
    void reset() { for (auto& x : v) x.store(0); }
    void add(Stat s, int64_t d) { v[s].fetch_add(d, std::memory_order_relaxed); }
    void set(Stat s, int64_t d) { v[s].store(d, std::memory_order_relaxed); }
};

Stats& stats();

// Events reported to Java (LinkNative.onEvent).
enum Event : int {
    EV_LINK_ERROR = 1, EV_FIRST_MESSAGE = 2, EV_FIRST_VIDEO = 3, EV_FIRST_FRAME_RENDERED = 4,
    EV_VIDEO_SIZE = 5, EV_DECODER_ERROR = 6, EV_DECODER_NAME = 7, EV_AUDIO_ROLE = 8,
    EV_NEED_KEYFRAME = 9, EV_AUDIO_SINK = 10,
    /** First video frame after an Unplugged message (a new phone session on the same link). */
    EV_VIDEO_RESUMED = 11,
};

}  // namespace nk
