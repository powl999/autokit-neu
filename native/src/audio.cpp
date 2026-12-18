#include "audio.h"

#include <android/api-level.h>
#include <dlfcn.h>

#include <cmath>
#include <cstring>

#include "common.h"

namespace nk {

AudioEngine& audio() {
    static AudioEngine a;
    return a;
}

namespace {

enum AudioCmd { OUTPUT_START = 1, OUTPUT_STOP = 2, INPUT_CONFIG = 3, CALL_START = 4, CALL_STOP = 5,
                NAVI_START = 6, NAVI_STOP = 7, SIRI_START = 8, SIRI_STOP = 9, MEDIA_START = 10,
                MEDIA_STOP = 11, ALERT_START = 12, ALERT_STOP = 13 };

bool formatOf(uint32_t decodeType, int* rate, int* ch) {
    switch (decodeType) {
        case 1: case 2: *rate = 44100; *ch = 2; return true;
        case 3: *rate = 8000; *ch = 1; return true;
        case 4: *rate = 48000; *ch = 2; return true;
        case 5: *rate = 16000; *ch = 1; return true;
        case 6: *rate = 24000; *ch = 1; return true;
        case 7: *rate = 16000; *ch = 2; return true;
        default: return false;
    }
}

// API 28 builder setters, looked up at runtime (library must load on API 26/27).
using SetIntFn = void (*)(AAudioStreamBuilder*, int32_t);
SetIntFn fnSetUsage = nullptr, fnSetContentType = nullptr;
void loadOptional() {
    static bool done = false;
    if (done) return;
    done = true;
    void* h = dlopen("libaaudio.so", RTLD_NOW);
    if (!h) return;
    fnSetUsage = reinterpret_cast<SetIntFn>(dlsym(h, "AAudioStreamBuilder_setUsage"));
    fnSetContentType = reinterpret_cast<SetIntFn>(dlsym(h, "AAudioStreamBuilder_setContentType"));
}

// AAUDIO_USAGE_* / AAUDIO_CONTENT_TYPE_* values (stable NDK constants)
const int32_t kUsage[R_COUNT] = {1 /*MEDIA*/, 12 /*NAVIGATION_GUIDANCE*/, 16 /*ASSISTANT*/,
                                 2 /*VOICE_COMMUNICATION*/, 6 /*NOTIFICATION_RINGTONE*/};
const int32_t kContent[R_COUNT] = {2 /*MUSIC*/, 1 /*SPEECH*/, 1 /*SPEECH*/, 1 /*SPEECH*/, 4 /*SONIFICATION*/};

aaudio_data_callback_result_t dataCb(AAudioStream*, void* user, void* data, int32_t frames) {
    audio().render(int(reinterpret_cast<intptr_t>(user)), static_cast<int16_t*>(data), frames);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

void errorCb(AAudioStream*, void* user, aaudio_result_t err);

}  // namespace

// ---- Ring ----
size_t Ring::write(const int16_t* s, size_t n) {
    size_t w = w_.load(std::memory_order_relaxed), r = r_.load(std::memory_order_acquire);
    size_t space = buf_.size() - (w - r);
    if (n > space) n = space;
    size_t pos = w & mask_;
    size_t first = n < buf_.size() - pos ? n : buf_.size() - pos;
    memcpy(&buf_[pos], s, first * 2);
    if (n > first) memcpy(&buf_[0], reinterpret_cast<const uint8_t*>(s) + first * 2, (n - first) * 2);
    w_.store(w + n, std::memory_order_release);
    return n;
}

size_t Ring::read(int16_t* d, size_t n) {
    size_t r = r_.load(std::memory_order_relaxed), w = w_.load(std::memory_order_acquire);
    size_t avail = w - r;
    if (n > avail) n = avail;
    size_t pos = r & mask_;
    size_t first = n < buf_.size() - pos ? n : buf_.size() - pos;
    memcpy(d, &buf_[pos], first * 2);
    if (n > first) memcpy(d + first, &buf_[0], (n - first) * 2);
    r_.store(r + n, std::memory_order_release);
    return n;
}

namespace {
void errorCb(AAudioStream*, void* user, aaudio_result_t err) {
    int role = int(reinterpret_cast<intptr_t>(user));
    LOGW("audio: stream error %d on role %d, reopen on next packet", err, role);
    audio().markReopen(role);  // never close from this callback
}
}  // namespace

void AudioEngine::markReopen(int role) {
    if (role >= 0 && role < R_COUNT) roles_[role].needsReopen = true;
}

// ---- Engine ----
void AudioEngine::setGains(const float* g, float duck, bool followDongle, int prebufferMs, bool forceJava) {
    for (int i = 0; i < R_COUNT; i++) userGain_[i] = g[i];
    duck_ = duck;
    followDongle_ = followDongle;
    prebufferMs_ = prebufferMs < 20 ? 20 : prebufferMs;
    if (forceJava != forceJava_) {
        forceJava_ = forceJava;
        for (auto& r : roles_) r.needsReopen = true;
    }
    for (auto& r : roles_) r.prebufferMs = prebufferMs_;
    if (!followDongle) for (auto& v : dongleVol_) v = 1.f;
}

int AudioEngine::roleOfAudioType(int audioType) const { return typeRole_[audioType & 15].load(); }

float AudioEngine::targetGain(int role) const {
    float g = userGain_[role] * dongleVol_[role].load(std::memory_order_relaxed);
    if (role == R_MEDIA) {
        int64_t t = nowUs();
        auto busy = [&](int r) {
            return roles_[r].active.load() || t - roles_[r].lastDataUs.load() < 300000;
        };
        // 19.12.: a dongle may announce naviStart and never stop it (GlassDrive opened its guidance
        // channel at setup): the music stayed at 30 % for the whole drive. Duck only while sound arrives.
        auto speaking = [&](int r) { return t - roles_[r].lastDataUs.load() < 300000; };
        if (busy(R_CALL)) g = 0.f;
        else if (speaking(R_NAVI) || speaking(R_ASSISTANT) || speaking(R_ALERT)) g *= duck_;
    }
    return g;
}

int AudioEngine::render(int role, int16_t* out, int frames) {
    RoleStream& rs = roles_[role];
    const int ch = rs.channels > 0 ? rs.channels : 2;
    const size_t need = size_t(frames) * ch;
    size_t avail = rs.ring.available();
    const size_t pre = size_t(rs.rate) * ch * rs.prebufferMs / 1000;
    // cap latency: drop backlog beyond prebuffer + 300 ms
    const size_t maxBacklog = pre + size_t(rs.rate) * ch * 3 / 10;
    if (avail > maxBacklog + need) {
        size_t drop = (avail - pre) / ch * ch;
        rs.ring.skip(drop);
        stats().add(S_AUDIO_DROPPED, int64_t(drop));
        avail -= drop;
    }
    size_t got = 0;
    if (!rs.primed) {
        if (avail >= pre && avail > 0) rs.primed = true;
    }
    if (rs.primed) got = rs.ring.read(out, need);
    // soft decay instead of a hard cut on underrun (no click)
    if (got < need) {
        if (rs.primed && got < need) {
            stats().add(S_AUDIO_UNDERRUNS, 1);
            rs.primed = false;
        }
        size_t i = got;
        float l = rs.lastL, r = rs.lastR;
        for (; i + ch - 1 < need; i += ch) {
            l *= 0.97f;
            r *= 0.97f;
            out[i] = int16_t(l);
            if (ch == 2) out[i + 1] = int16_t(r);
        }
        rs.lastL = int16_t(l);
        rs.lastR = int16_t(r);
    }
    // gain ramp (~30 ms full scale) towards the target
    float target = targetGain(role);
    float step = 1.f / (0.03f * float(rs.rate > 0 ? rs.rate : 48000));
    float g = rs.gain;
    for (size_t i = 0; i + ch - 1 < got; i += ch) {
        if (g < target) { g += step; if (g > target) g = target; }
        else if (g > target) { g -= step; if (g < target) g = target; }
        for (int c = 0; c < ch; c++) {
            float v = float(out[i + c]) * g;
            out[i + c] = int16_t(v > 32767.f ? 32767.f : (v < -32768.f ? -32768.f : v));
        }
    }
    rs.gain = g;
    if (got >= size_t(ch)) {
        rs.lastL = out[got - ch];
        rs.lastR = ch == 2 ? out[got - 1] : rs.lastL;
    }
    return frames;
}

int AudioEngine::javaRead(int role, int16_t* out, int maxFrames) {
    if (role < 0 || role >= R_COUNT) return -1;
    std::unique_lock<std::mutex> l(mu_, std::try_to_lock);
    if (!l.owns_lock()) return 0;
    RoleStream& rs = roles_[role];
    if (!rs.javaSink) return -1;
    return render(role, out, maxFrames);
}

bool AudioEngine::open(int role, int rate, int channels) {
    std::lock_guard<std::mutex> l(mu_);
    close(role);
    RoleStream& rs = roles_[role];
    rs.rate = rate;
    rs.channels = channels;
    size_t cap = 1;
    while (cap < size_t(rate) * channels) cap <<= 1;  // >= 1 s
    rs.ring.init(cap);
    rs.primed = false;
    rs.gain = 0.f;
    rs.lastL = rs.lastR = 0;
    rs.needsReopen = false;
    int api = android_get_device_api_level();
    if (!forceJava_ && api >= 28) {
        loadOptional();
        AAudioStreamBuilder* b = nullptr;
        if (AAudio_createStreamBuilder(&b) == AAUDIO_OK) {
            AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
            AAudioStreamBuilder_setSharingMode(b, AAUDIO_SHARING_MODE_SHARED);
            AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_I16);
            AAudioStreamBuilder_setChannelCount(b, channels);
            AAudioStreamBuilder_setSampleRate(b, rate);
            AAudioStreamBuilder_setDirection(b, AAUDIO_DIRECTION_OUTPUT);
            if (fnSetUsage) fnSetUsage(b, kUsage[role]);
            if (fnSetContentType) fnSetContentType(b, kContent[role]);
            void* user = reinterpret_cast<void*>(intptr_t(role));
            AAudioStreamBuilder_setDataCallback(b, dataCb, user);
            AAudioStreamBuilder_setErrorCallback(b, errorCb, user);
            AAudioStream* s = nullptr;
            aaudio_result_t res = AAudioStreamBuilder_openStream(b, &s);
            AAudioStreamBuilder_delete(b);
            if (res == AAUDIO_OK && s) {
                int32_t burst = AAudioStream_getFramesPerBurst(s);
                if (burst > 0) AAudioStream_setBufferSizeInFrames(s, burst * 2);
                if (AAudioStream_requestStart(s) == AAUDIO_OK) {
                    rs.stream = s;
                    int32_t bufFrames = AAudioStream_getBufferSizeInFrames(s);
                    stats().set(S_AUDIO_LAT_MS, rs.prebufferMs + int64_t(bufFrames) * 1000 / rate);
                    stats().add(S_AUDIO_STREAMS, 1);
                    LOGI("audio: role %d AAudio %d Hz x%d burst=%d buf=%d", role, rate, channels, burst, bufFrames);
                    if (ev_) ev_(EV_AUDIO_SINK, role, int64_t(rate) | (int64_t(channels) << 32), "aaudio");
                    return true;
                }
                AAudioStream_close(s);
            }
            LOGW("audio: AAudio open failed (%d) for role %d, using AudioTrack", res, role);
        }
    }
    rs.javaSink = true;
    stats().add(S_AUDIO_STREAMS, 1);
    stats().set(S_AUDIO_LAT_MS, rs.prebufferMs);
    if (ev_) ev_(EV_AUDIO_SINK, role, int64_t(rate) | (int64_t(channels) << 32), "java");
    return true;
}

void AudioEngine::close(int role) {
    RoleStream& rs = roles_[role];
    if (rs.stream) {
        AAudioStream_requestStop(rs.stream);
        AAudioStream_close(rs.stream);
        rs.stream = nullptr;
        stats().add(S_AUDIO_STREAMS, -1);
    }
    if (rs.javaSink) {
        rs.javaSink = false;
        stats().add(S_AUDIO_STREAMS, -1);
        if (ev_) ev_(EV_AUDIO_SINK, role, 0, "closed");
    }
}

void AudioEngine::reset() {
    for (int i = 0; i < R_COUNT; i++) {
        {
            std::lock_guard<std::mutex> l(mu_);
            close(i);
        }
        roles_[i].active = false;
        roles_[i].lastDataUs = 0;
        roles_[i].rate = roles_[i].channels = 0;
    }
    for (auto& t : typeRole_) t = R_MEDIA;
    typeRole_[2] = R_NAVI;
    for (auto& v : dongleVol_) v = 1.f;
}

void AudioEngine::onPacket(const uint8_t* p, uint32_t len) {
    uint32_t decodeType = rd32(p);
    float vol = rdf(p + 4);
    int audioType = int(rd32(p + 8)) & 15;
    uint32_t body = len - 12;
    if (body == 1) {
        int cmd = p[12];
        int role = -1, on = 0;
        switch (cmd) {
            case MEDIA_START: role = R_MEDIA; on = 1; break;
            case MEDIA_STOP: role = R_MEDIA; break;
            case NAVI_START: role = R_NAVI; on = 1; break;
            case NAVI_STOP: role = R_NAVI; break;
            case SIRI_START: role = R_ASSISTANT; on = 1; break;
            case SIRI_STOP: role = R_ASSISTANT; break;
            case CALL_START: role = R_CALL; on = 1; break;
            case CALL_STOP: role = R_CALL; break;
            case ALERT_START: role = R_ALERT; on = 1; break;
            case ALERT_STOP: role = R_ALERT; break;
            default: break;
        }
        if (role >= 0) {
            if (on) typeRole_[audioType] = role;
            else if (typeRole_[audioType] == role) typeRole_[audioType] = audioType == 2 ? R_NAVI : R_MEDIA;  // back to default
            roles_[role].active = on != 0;
            if (ev_) ev_(EV_AUDIO_ROLE, role, on, nullptr);
        }
        return;
    }
    int role = typeRole_[audioType].load();
    if (body == 4) {  // volume instruction: volume over duration
        if (followDongle_) dongleVol_[role] = vol > 0.f ? vol : 1.f;
        return;
    }
    int rate, ch;
    if (!formatOf(decodeType, &rate, &ch)) return;
    RoleStream& rs = roles_[role];
    if ((!rs.stream && !rs.javaSink) || rs.rate != rate || rs.channels != ch || rs.needsReopen) {
        open(role, rate, ch);
    }
    size_t samples = body / 2;
    samples -= samples % size_t(ch);
    // payload may be unaligned: Ring::write memcpy()s
    size_t w = rs.ring.write(reinterpret_cast<const int16_t*>(p + 12), samples);
    if (w < samples) stats().add(S_AUDIO_DROPPED, int64_t(samples - w));
    stats().add(S_AUDIO_BYTES, int64_t(body));
    rs.lastDataUs = nowUs();
}

}  // namespace nk
