// Audio from the dongle: one output stream per role (media, navigation, assistant, call, alert).
// AAudio low-latency on API 28+ (usage per role), otherwise Java AudioTrack pulls via render().
#pragma once

#include <aaudio/AAudio.h>

#include <atomic>
#include <cstdint>
#include <mutex>
#include <vector>

namespace nk {

enum Role : int { R_MEDIA = 0, R_NAVI = 1, R_ASSISTANT = 2, R_CALL = 3, R_ALERT = 4, R_COUNT = 5 };

// Single-producer single-consumer ring of int16 samples.
class Ring {
public:
    void init(size_t capacityPow2) {
        buf_.assign(capacityPow2, 0);
        mask_ = capacityPow2 - 1;
        w_ = r_ = 0;
    }
    size_t available() const { return w_.load(std::memory_order_acquire) - r_.load(std::memory_order_acquire); }
    size_t space() const { return buf_.size() - available(); }
    size_t write(const int16_t* s, size_t n);
    size_t read(int16_t* d, size_t n);
    void skip(size_t n) { r_.fetch_add(n, std::memory_order_acq_rel); }
    void clear() { r_.store(w_.load()); }

private:
    std::vector<int16_t> buf_;
    size_t mask_ = 0;
    std::atomic<size_t> w_{0}, r_{0};
};

struct RoleStream {
    Ring ring;
    int rate = 0, channels = 0;
    AAudioStream* stream = nullptr;
    bool javaSink = false;
    std::atomic<bool> needsReopen{false};
    std::atomic<bool> active{false};      // between *_START and *_STOP
    std::atomic<int64_t> lastDataUs{0};
    bool primed = false;                  // prebuffer reached
    float gain = 0.f;                     // current (ramped)
    int16_t lastL = 0, lastR = 0;         // for soft underrun decay
    int prebufferMs = 100;
};

class AudioEngine {
public:
    void setGains(const float* roleGains, float duck, bool followDongleVolume, int prebufferMs, bool forceJava);
    void onPacket(const uint8_t* p, uint32_t len);  // AUDIO payload (from reader thread)
    void reset();                                     // close all streams
    // Pull rendered PCM for a role (used by AAudio callback and the Java AudioTrack fallback).
    int render(int role, int16_t* out, int frames);
    // Java fallback: blocking-ish read of up to maxFrames, returns frames written (0 = silence filled).
    int javaRead(int role, int16_t* out, int maxFrames);
    int roleOfAudioType(int audioType) const;
    void markReopen(int role);

    void setEventFn(void (*ev)(int, int64_t, int64_t, const char*)) { ev_ = ev; }

private:
    bool open(int role, int rate, int channels);
    void close(int role);
    float targetGain(int role) const;

    RoleStream roles_[R_COUNT];
    std::mutex mu_;  // open/close only
    std::atomic<int> typeRole_[16];
    float userGain_[R_COUNT] = {1, 1, 1, 1, 1};
    float duck_ = 0.3f;
    bool followDongle_ = false;
    bool forceJava_ = false;
    int prebufferMs_ = 100;
    std::atomic<float> dongleVol_[R_COUNT];
    void (*ev_)(int, int64_t, int64_t, const char*) = nullptr;

public:
    AudioEngine() {
        for (auto& t : typeRole_) t = R_MEDIA;
        typeRole_[2] = R_NAVI;
        for (auto& v : dongleVol_) v = 1.f;
    }
};

AudioEngine& audio();

}  // namespace nk
