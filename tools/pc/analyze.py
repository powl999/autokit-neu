#!/usr/bin/env python3
"""Analyse a neokit_pc.py capture: tap -> picture latency, video pacing, audio arrival jitter.

usage: analyze.py <capture dir> [--jitter-ms 120]
"""
import os
import re
import struct
import subprocess
import sys

d = sys.argv[1]
jb = int(sys.argv[sys.argv.index("--jitter-ms") + 1]) if "--jitter-ms" in sys.argv else 120

video, audio = [], []   # (ms, bytes)
with open(os.path.join(d, "session.nkcap"), "rb") as f:
    f.read(7)   # "NKCAP1\n"
    while True:
        h = f.read(9)
        if len(h) < 9:
            break
        direction, ms, n = struct.unpack("<BII", h)
        raw = f.read(n)
        if direction != 0 or len(raw) < 16:
            continue
        t = struct.unpack("<I", raw[8:12])[0]
        p = raw[16:]
        if t == 6 and len(p) > 20:
            video.append((ms, len(p) - 20))
        elif t == 7 and len(p) > 16:
            audio.append((ms, len(p) - 12))


def pct(xs, q):
    xs = sorted(xs)
    return xs[min(len(xs) - 1, int(len(xs) * q))] if xs else 0


# ---- video pacing
if video:
    gaps = [b[0] - a[0] for a, b in zip(video, video[1:])]
    dur = (video[-1][0] - video[0][0]) / 1000 or 1
    print("video: %d frames in %.1f s = %.1f fps, gap p50 %d ms p95 %d ms max %d ms, %.0f kbit/s"
          % (len(video), dur, len(video) / dur, pct(gaps, .5), pct(gaps, .95), max(gaps or [0]),
             sum(b for _, b in video) * 8 / dur / 1000))
    big = [g for g in gaps if g > 150]
    print("video: %d gaps > 150 ms" % len(big))

# ---- audio: 48 kHz stereo s16 = 192 bytes/ms; simulate a playout buffer of `jb` ms
if audio:
    rate = 192.0
    total = sum(b for _, b in audio)
    dur = (audio[-1][0] - audio[0][0]) / 1000 or 1
    print("audio: %d chunks, %.1f s of sound in %.1f s wall (x%.3f), chunk %d bytes"
          % (len(audio), total / rate / 1000, dur, total / rate / 1000 / dur, audio[0][1]))
    gaps = [b[0] - a[0] for a, b in zip(audio, audio[1:])]
    print("audio: arrival gap p50 %d ms p95 %d ms p99 %d ms max %d ms" % (pct(gaps, .5), pct(gaps, .95), pct(gaps, .99), max(gaps)))
    for buf in (40, 80, jb, 250):
        t0 = audio[0][0] + buf   # playout starts buf ms after first chunk
        have, under, under_ms = 0.0, 0, 0
        play_ms = 0.0
        for ms, b in audio:
            # time that has been played until this arrival
            need = (ms - t0) - play_ms
            if need > 0:
                if need > have:
                    under += 1
                    under_ms += need - have
                    play_ms += need     # glitch: clock runs on, silence inserted
                    have = 0
                else:
                    have -= need
                    play_ms += need
            have += b / rate
        print("audio: playout buffer %3d ms -> %d underruns, %d ms silence" % (buf, under, under_ms))

# ---- tap -> picture latency
taps = []
log = open(os.path.join(d, "session.log")).read().splitlines()
for line in log:
    m = re.match(r"\s*(\d+) ms\s+cmd-file: (tap|hold) ", line)
    if m:
        taps.append(int(m.group(1)))
if taps and video:
    w, h = 64, 36
    out = subprocess.run(["ffmpeg", "-loglevel", "error", "-f", "h264", "-i", os.path.join(d, "video.h264"),
                          "-vf", "scale=%d:%d" % (w, h), "-f", "rawvideo", "-pix_fmt", "gray", "-"],
                         capture_output=True).stdout
    frames = [out[i:i + w * h] for i in range(0, len(out), w * h)]
    n = min(len(frames), len(video))
    print("tap: decoded %d frames (%d messages)" % (len(frames), len(video)))

    def diff(a, b):
        return sum(abs(x - y) for x, y in zip(a, b)) / len(a)

    for tap in taps:
        # cmd-file line is written after the tap was sent (tap = down, 80 ms, up): touch-down ~ tap - 80
        down = tap - 80
        i0 = next((i for i in range(n) if video[i][0] >= down), None)
        if i0 is None or i0 == 0:
            continue
        ref = frames[i0 - 1]
        hit = next((i for i in range(i0, n) if diff(frames[i], ref) > 2.0), None)
        if hit is None:
            print("tap at %d ms: no picture change" % down)
        else:
            burst = sum(1 for ms, _ in video if video[hit][0] <= ms < video[hit][0] + 500)
            print("tap at %d ms: picture changed after %d ms (frame %d), %d frames in the next 500 ms" % (down, video[hit][0] - down, hit, burst))
