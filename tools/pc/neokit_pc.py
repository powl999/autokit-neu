#!/usr/bin/env python3
"""NeoKit PC tool: talk to the Carlinkit CPC200 dongle on the Arch PC (pyusb).

The PC plays the head unit:  phone --wireless AA/CarPlay--> dongle --USB--> PC

Subcommands
  info      handshake only, print what the dongle reports (firmware, names, paired phones)
  capture   full session: session.log, video.h264, audio_*.pcm, session.nkcap (for the mock)
  probe     try several Open sizes / dpis, save a snapshot per combination (AA layout test)
  bridge    TCP bridge so the Android app can use this dongle via `adb reverse` (transport "PC bridge")

Needs udev rule: SUBSYSTEM=="usb", ATTR{idVendor}=="1314", MODE="0666"
"""
import argparse
import json
import os
import socket
import struct
import subprocess
import sys
import threading
import time

import usb.core
import usb.util

VID = 0x1314
PIDS = (0x1520, 0x1521)
MAGIC = 0x55AA55AA

NAMES = {1: "Open", 2: "Plugged", 3: "Phase", 4: "Unplugged", 5: "Touch", 6: "Video", 7: "Audio",
         8: "Command", 9: "LogoType", 10: "BtAddress", 12: "BtPin", 13: "BtDeviceName",
         14: "WifiDeviceName", 15: "DisconnectPhone", 18: "BtPairedList", 20: "ManufacturerInfo",
         21: "CloseDongle", 23: "MultiTouch", 24: "HiCarLink", 25: "BoxSettings", 42: "MediaData",
         0x99: "SendFile", 0xAA: "Heartbeat", 0xCC: "SoftwareVersion"}
CMD = {1: "startRecordAudio", 2: "stopRecordAudio", 3: "requestHostUI", 5: "siri", 7: "micCar",
       12: "frame", 15: "micBox", 16: "nightOn", 17: "nightOff", 22: "audioTransferOn",
       23: "audioTransferOff", 24: "wifi24g", 25: "wifi5g", 200: "home", 201: "play", 202: "pause",
       203: "playPause", 204: "next", 205: "prev", 300: "acceptCall", 301: "rejectCall",
       500: "requestVideoFocus", 501: "releaseVideoFocus", 1000: "wifiEnable",
       1001: "autoConnectEnable", 1002: "wifiConnect", 1003: "scanningDevice", 1004: "deviceFound",
       1005: "deviceNotFound", 1006: "connectDeviceFailed", 1007: "btConnected",
       1008: "btDisconnected", 1009: "wifiConnected", 1010: "wifiDisconnected",
       1011: "btPairStart", 1012: "wifiPair"}
AUDIO_CMD = {1: "outputStart", 2: "outputStop", 3: "inputConfig", 4: "phonecallStart",
             5: "phonecallStop", 6: "naviStart", 7: "naviStop", 8: "siriStart", 9: "siriStop",
             10: "mediaStart", 11: "mediaStop", 12: "alertStart", 13: "alertStop"}


def msg(mtype, payload=b""):
    return struct.pack("<IIII", MAGIC, len(payload), mtype, mtype ^ 0xFFFFFFFF) + payload


def send_file(path, content):
    n = path.encode() + b"\0"
    return msg(0x99, struct.pack("<I", len(n)) + n + struct.pack("<I", len(content)) + content)


def command(code):
    return msg(8, struct.pack("<I", code))


def init_messages(w, h, fps, dpi, night=0, box_name="NeoKit", aa_w=None, aa_h=None, wifi5g=True,
                  mic_box=False, work_mode=1, extra=None, charge=1, box_path="/etc/box_name"):
    settings = {"mediaDelay": 300, "syncTime": int(time.time()),
                "androidAutoSizeW": aa_w or w, "androidAutoSizeH": aa_h or h}
    if extra:
        settings.update(extra)
    out = [send_file("/tmp/screen_dpi", struct.pack("<I", dpi)),
           msg(1, struct.pack("<7I", w, h, fps, 5, 49152, 2, 2)),
           send_file("/tmp/night_mode", struct.pack("<I", night)),
           send_file("/tmp/hand_drive_mode", struct.pack("<I", 0)),
           send_file("/tmp/charge_mode", struct.pack("<I", charge)),
           send_file(box_path, box_name.encode()),
           msg(25, json.dumps(settings).encode()),
           command(1000), command(25 if wifi5g else 24), command(15 if mic_box else 7), command(23)]
    if work_mode is not None:
        out.append(send_file("/etc/android_work_mode", struct.pack("<I", work_mode)))
    return out


def describe(mtype, p):
    name = NAMES.get(mtype, "type%d" % mtype)
    if mtype == 8 and len(p) >= 4:
        c = struct.unpack("<I", p[:4])[0]
        return "Command %s (%d)" % (CMD.get(c, "?"), c)
    if mtype == 7 and len(p) >= 12:
        dt, vol, at = struct.unpack("<IfI", p[:12])
        body = len(p) - 12
        if body == 1:
            return "Audio cmd=%s audioType=%d decode=%d vol=%.2f" % (AUDIO_CMD.get(p[12], p[12]), at, dt, vol)
        if body == 4:
            return "Audio volume=%.2f duration=%.2f audioType=%d decode=%d" % (vol, struct.unpack("<f", p[12:16])[0], at, dt)
        return "Audio pcm=%d decode=%d audioType=%d vol=%.2f" % (body, dt, at, vol)
    if mtype == 6 and len(p) >= 20:
        w, h, fl, ln, unk = struct.unpack("<5I", p[:20])
        return "Video %dx%d flags=%d len=%d unk=%d data=%d" % (w, h, fl, ln, unk, len(p) - 20)
    if mtype in (1,) and len(p) >= 28:
        return "Open " + str(struct.unpack("<7I", p[:28]))
    if mtype in (2, 3, 20) and len(p) >= 4:
        vals = struct.unpack("<%dI" % (len(p) // 4), p[:len(p) // 4 * 4])
        return "%s %s" % (name, vals)
    if p and all(32 <= c < 127 or c in (0, 9, 10, 13) for c in p):
        return "%s \"%s\"" % (name, p.decode("ascii", "replace").strip("\0").replace("\n", " | "))
    return "%s len=%d %s" % (name, len(p), p[:48].hex())


class Dongle:
    def __init__(self, wait_s=60, log=print):
        self.log = log
        dev = None
        for _ in range(wait_s):
            for pid in PIDS:
                dev = usb.core.find(idVendor=VID, idProduct=pid)
                if dev is not None:
                    break
            if dev is not None:
                break
            time.sleep(1)
        if dev is None:
            sys.exit("dongle 1314:1520/1521 not found")
        try:
            if dev.is_kernel_driver_active(0):
                dev.detach_kernel_driver(0)
        except (usb.core.USBError, NotImplementedError):
            pass
        try:
            dev.set_configuration()
        except usb.core.USBError as e:
            # already configured (e.g. right after a previous session in this process): keep it
            if e.errno != 16:
                raise
        usb.util.claim_interface(dev, 0)
        intf = dev.get_active_configuration()[(0, 0)]
        self.ep_out = usb.util.find_descriptor(intf, custom_match=lambda e: usb.util.endpoint_direction(e.bEndpointAddress) == usb.util.ENDPOINT_OUT)
        self.ep_in = usb.util.find_descriptor(intf, custom_match=lambda e: usb.util.endpoint_direction(e.bEndpointAddress) == usb.util.ENDPOINT_IN)
        self.dev = dev
        self.lock = threading.Lock()
        self.buf = bytearray()
        self.resyncs = 0
        try:
            self.usb_info = "%04x:%04x %s / %s / serial %s / bcdDevice %x" % (
                dev.idVendor, dev.idProduct, usb.util.get_string(dev, dev.iManufacturer),
                usb.util.get_string(dev, dev.iProduct), usb.util.get_string(dev, dev.iSerialNumber), dev.bcdDevice)
        except Exception as e:  # noqa
            self.usb_info = "%04x:%04x (%s)" % (dev.idVendor, dev.idProduct, e)

    def write(self, data):
        with self.lock:
            self.ep_out.write(data, timeout=1000)

    def read_raw(self, timeout=200):
        return bytes(self.ep_in.read(65536, timeout=timeout))

    def recv(self, timeout=200):
        """Return (type, payload) or None on timeout. Buffered with resync."""
        while True:
            m = self._parse()
            if m:
                return m
            try:
                self.buf += self.read_raw(timeout)
            except usb.core.USBTimeoutError:
                return None

    def _parse(self):
        b = self.buf
        while len(b) >= 16:
            magic, ln, t, chk = struct.unpack_from("<IIII", b, 0)
            if magic != MAGIC or chk != (t ^ 0xFFFFFFFF) or ln > 4 * 1024 * 1024:
                self.resyncs += 1
                i = b.find(b"\xaa\x55\xaa\x55", 1)
                del b[:i if i > 0 else len(b) - 3]
                continue
            if len(b) < 16 + ln:
                return None
            p = bytes(b[16:16 + ln])
            raw = bytes(b[:16 + ln])
            del b[:16 + ln]
            self.last_raw = raw
            return t, p
        return None

    def close(self):
        try:
            usb.util.release_interface(self.dev, 0)
        except Exception:  # noqa
            pass
        try:
            usb.util.dispose_resources(self.dev)
        except Exception:  # noqa
            pass


class Recorder:
    """Writes session.log, video.h264, audio_<type>_<decode>.pcm and session.nkcap."""

    def __init__(self, out):
        os.makedirs(out, exist_ok=True)
        self.out = out
        self.t0 = time.time()
        self.log_f = open(os.path.join(out, "session.log"), "w")
        self.video = open(os.path.join(out, "video.h264"), "wb")
        self.cap = open(os.path.join(out, "session.nkcap"), "wb")
        self.cap.write(b"NKCAP1\n")
        self.audio = {}
        self.marks = {}

    def ms(self):
        return int((time.time() - self.t0) * 1000)

    def say(self, s):
        line = "%7d ms  %s" % (self.ms(), s)
        print(line, flush=True)
        self.log_f.write(line + "\n")
        self.log_f.flush()

    def mark(self, name):
        if name not in self.marks:
            self.marks[name] = self.ms()
            self.say("MARK %s" % name)

    def record(self, direction, raw):
        self.cap.write(struct.pack("<BII", direction, self.ms(), len(raw)) + raw)

    def audio_pcm(self, p):
        dt, vol, at = struct.unpack("<IfI", p[:12])
        key = (at, dt)
        f = self.audio.get(key)
        if f is None:
            f = self.audio[key] = open(os.path.join(self.out, "audio_t%d_d%d.pcm" % key), "wb")
        f.write(p[12:])

    def close(self):
        for f in [self.log_f, self.video, self.cap] + list(self.audio.values()):
            f.close()
        with open(os.path.join(self.out, "marks.json"), "w") as f:
            json.dump(self.marks, f, indent=1)


def run_session(a, rec, until=None, on_video=None):
    """Generic session loop. until(state) -> True stops."""
    d = Dongle(log=rec.say)
    rec.mark("usb_found")
    rec.say("USB " + d.usb_info)
    state = {"frames": 0, "video_size": None, "plugged": None, "audio": 0, "sw": None, "box": [],
             "stop": False, "first_frame_bytes": None, "infos": {}}
    extra = json.loads(a.extra) if getattr(a, "extra", None) else None
    aa = (a.aa_size.split("x") if getattr(a, "aa_size", None) else (None, None))
    for m in init_messages(a.width, a.height, a.fps, a.dpi, night=a.night, aa_w=aa[0] and int(aa[0]),
                           aa_h=aa[1] and int(aa[1]), mic_box=getattr(a, "mic_box", False),
                           wifi5g=not getattr(a, "wifi24g", False),
                           work_mode=None if a.no_work_mode else 1, extra=extra,
                           charge=a.charge, box_path=a.box_path):
        d.write(m)
        rec.record(1, m)
    rec.mark("init_sent")
    rec.say("init sent: %dx%d@%d dpi=%d aa=%s extra=%s" % (a.width, a.height, a.fps, a.dpi, aa, extra))

    def follow():
        time.sleep(1.0)
        try:
            d.write(command(1002))
        except usb.core.USBError:
            pass

    if not a.no_wifi_connect:
        threading.Thread(target=follow, daemon=True).start()

    def hb():
        while not state["stop"]:
            time.sleep(2)
            try:
                d.write(msg(0xAA))
            except usb.core.USBError as e:
                rec.say("heartbeat usb error: %s" % e)
                state["stop"] = True

    threading.Thread(target=hb, daemon=True).start()
    end = time.time() + a.seconds
    cmd_file = os.path.join(rec.out, "cmd")
    next_connect = time.time() + max(getattr(a, "retry_connect", 0), 1) + 1
    try:
        while time.time() < end and not state["stop"]:
            if os.path.exists(cmd_file):
                handle_cmd_file(cmd_file, d, rec, state)
            if getattr(a, "retry_connect", 0) and state["plugged"] is None and state["frames"] == 0 and time.time() > next_connect:
                next_connect = time.time() + a.retry_connect
                d.write(command(1002))
                rec.say("retry wifiConnect (1002)")
            try:
                m = d.recv()
            except usb.core.USBError as e:
                rec.say("usb error: %s" % e)
                break
            if m is None:
                continue
            t, p = m
            rec.record(0, d.last_raw)
            if "first_msg" not in rec.marks:
                rec.mark("first_msg")
            if t == 6:
                state["frames"] += 1
                if len(p) > 20:
                    rec.video.write(p[20:])
                    if on_video:
                        on_video(p)
                vs = struct.unpack("<II", p[:8])
                if state["frames"] == 1:
                    rec.mark("first_video")
                    state["video_size"] = vs
                    rec.say(describe(t, p))
                elif vs != state["video_size"]:
                    rec.say("video size change -> %s" % (vs,))
                    state["video_size"] = vs
                elif state["frames"] % 300 == 0:
                    rec.say("video frames=%d" % state["frames"])
            elif t == 7 and len(p) == 13 and getattr(a, "pause_media", False) and p[12] == 10 and not state.get("paused"):
                state["paused"] = True
                d.write(command(202))
                rec.say(describe(t, p) + " -> sent pause (202)")
            elif t == 7 and len(p) > 16:
                state["audio"] += 1
                rec.audio_pcm(p)
                if state["audio"] == 1 or state["audio"] % 1000 == 0:
                    rec.say(describe(t, p) + " chunks=%d" % state["audio"])
            else:
                rec.say(describe(t, p))
                if t == 2:
                    state["plugged"] = struct.unpack("<I", p[:4])[0]
                    rec.mark("plugged")
                if t == 0xCC:
                    state["sw"] = p.decode("ascii", "replace").strip("\0")
                if t == 25:
                    state["box"].append(p.decode("utf-8", "replace"))
                if t in (10, 12, 13, 14, 18, 20):
                    state["infos"][NAMES.get(t)] = describe(t, p)
            if until and until(state):
                break
    finally:
        state["stop"] = True
        state["resyncs"] = d.resyncs
        d.close()
    return state


def handle_cmd_file(cmd_file, d, rec, state):
    taken = cmd_file + ".taken"
    try:
        os.replace(cmd_file, taken)
    except OSError:
        return
    with open(taken) as f:
        lines = f.read().splitlines()
    os.remove(taken)
    vw, vh = state["video_size"] or (1, 1)
    for line in lines:
        parts = line.split()
        if not parts:
            continue
        if parts[0] == "tap" and len(parts) == 3:
            x, y = int(parts[1]) * 10000 // vw, int(parts[2]) * 10000 // vh
            for act in (14, 16):
                d.write(msg(5, struct.pack("<4I", act, x, y, 0)))
                time.sleep(0.08)
        elif parts[0] == "mtap" and len(parts) == 3:
            x, y = float(parts[1]) / vw, float(parts[2]) / vh
            for act in (1, 0):
                d.write(msg(23, struct.pack("<ffII", x, y, act, 0)))
                time.sleep(0.08)
        elif parts[0] == "hold" and len(parts) == 4:   # long press: hold x y ms
            x, y = int(parts[1]) * 10000 // vw, int(parts[2]) * 10000 // vh
            d.write(msg(5, struct.pack("<4I", 14, x, y, 0)))
            time.sleep(int(parts[3]) / 1000)
            d.write(msg(5, struct.pack("<4I", 16, x, y, 0)))
        elif parts[0] == "snap" and len(parts) == 2:   # remember the frame number; decode afterwards
            with open(os.path.join(rec.out, "snaps.txt"), "a") as f:
                f.write("%s %d\n" % (parts[1], state["frames"]))
            rec.say("snap %s at frame %d" % (parts[1], state["frames"]))
        elif parts[0] == "cmd" and len(parts) == 2:
            d.write(command(int(parts[1])))
        elif parts[0] == "night" and len(parts) == 2:
            d.write(send_file("/tmp/night_mode", struct.pack("<I", int(parts[1]))))
        elif parts[0] == "raw" and len(parts) >= 2:
            d.write(bytes.fromhex(parts[1]))
        elif parts[0] == "msg" and len(parts) >= 2:
            # msg <type> [payload-hex]: framed message, type decimal or 0x..
            d.write(msg(int(parts[1], 0), bytes.fromhex(parts[2]) if len(parts) > 2 else b""))
        rec.say("cmd-file: " + line)


def snapshot(out, name, at_s=None):
    """Decode the last frame of video.h264 into a PNG."""
    src = os.path.join(out, "video.h264")
    png = os.path.join(out, name)
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-sseof", "-0.5", "-i", src, "-update", "1", "-frames:v", "1", png],
                   check=False)
    if not os.path.exists(png):
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", src, "-update", "1", png], check=False)
    return png if os.path.exists(png) else None


def cmd_info(a):
    a.seconds = a.seconds or 8
    rec = Recorder(a.out)
    st = run_session(a, rec, until=None)
    rec.close()
    print(json.dumps({"software_version": st["sw"], "box_settings": st["box"], "plugged": st["plugged"],
                      "infos": st["infos"], "marks": rec.marks}, indent=1))


def cmd_capture(a):
    rec = Recorder(a.out)
    until = None
    if a.stop_after_video:
        t_video = {}

        def until(st):
            if st["frames"] >= 1 and "t" not in t_video:
                t_video["t"] = time.time()
            return "t" in t_video and time.time() - t_video["t"] > a.stop_after_video
    st = run_session(a, rec, until=until)
    rec.close()
    snapshot(a.out, "last_frame.png")
    print(json.dumps({"frames": st["frames"], "video_size": st["video_size"], "plugged": st["plugged"],
                      "software_version": st["sw"], "resyncs": st.get("resyncs"), "marks": rec.marks}, indent=1))


def cmd_probe(a):
    """For each (size, dpi): run `capture` in a fresh process (clean USB handles), stop a few seconds
    after the first video frame, snapshot, record requested vs. delivered size."""
    results = []
    res_path = os.path.join(a.out, "probe.json")
    os.makedirs(a.out, exist_ok=True)
    if os.path.exists(res_path):
        results = json.load(open(res_path))
    done = {(r["req"], r["dpi"], r.get("aa")) for r in results}
    for size in a.sizes.split(","):
        for dpi in [int(x) for x in a.dpis.split(",")]:
            if (size, dpi, a.aa_size) in done:
                continue
            w, h = [int(x) for x in size.split("x")]
            sub = os.path.join(a.out, "%s_dpi%d" % (size, dpi) + ("_aa" + a.aa_size if a.aa_size else ""))
            cmd = [sys.executable, os.path.abspath(__file__), "capture", "--out", sub, "--seconds", str(a.seconds),
                   "--width", str(w), "--height", str(h), "--dpi", str(dpi), "--fps", str(a.fps),
                   "--stop-after-video", str(a.settle), "--pause-media", "--retry-connect", "8"]
            if a.aa_size:
                cmd += ["--aa-size", a.aa_size]
            if a.extra:
                cmd += ["--extra", a.extra]
            subprocess.run(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.STDOUT, check=False)
            try:
                marks = json.load(open(os.path.join(sub, "marks.json")))
            except (OSError, ValueError):
                marks = {}
            vs = None
            for line in open(os.path.join(sub, "session.log")) if os.path.exists(os.path.join(sub, "session.log")) else []:
                if " Video " in line and "flags=" in line:
                    vs = line.split(" Video ")[1].split()[0]
                    break
            r = {"req": size, "dpi": dpi, "aa": a.aa_size, "video": vs, "marks": marks,
                 "png": os.path.join(sub, "last_frame.png") if vs else None}
            print("PROBE", json.dumps(r), flush=True)
            results.append(r)
            json.dump(results, open(res_path, "w"), indent=1)
            time.sleep(a.gap)


def cmd_bridge(a):
    """Pump raw bytes between one TCP client and the dongle. The app does all protocol work."""
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", a.port))
    srv.listen(1)
    print("bridge listening on 127.0.0.1:%d (use: adb reverse tcp:%d tcp:%d)" % (a.port, a.port, a.port), flush=True)
    while True:
        conn, _ = srv.accept()
        conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        print("client connected", flush=True)
        d = Dongle()
        stop = threading.Event()
        stats = {"in": 0, "out": 0}

        def up():
            buf = bytearray()
            try:
                while not stop.is_set():
                    data = conn.recv(65536)
                    if not data:
                        break
                    buf += data
                    # forward whole messages only (one USB write per message, like the app)
                    while len(buf) >= 16:
                        ln = struct.unpack_from("<I", buf, 4)[0]
                        if len(buf) < 16 + ln:
                            break
                        d.write(bytes(buf[:16 + ln]))
                        stats["out"] += 16 + ln
                        del buf[:16 + ln]
            except (OSError, usb.core.USBError) as e:
                print("up error:", e, flush=True)
            stop.set()

        threading.Thread(target=up, daemon=True).start()
        try:
            while not stop.is_set():
                try:
                    data = d.read_raw(200)
                except usb.core.USBTimeoutError:
                    continue
                conn.sendall(data)
                stats["in"] += len(data)
        except (OSError, usb.core.USBError) as e:
            print("down error:", e, flush=True)
        stop.set()
        conn.close()
        d.close()
        print("client gone, bytes in=%d out=%d" % (stats["in"], stats["out"]), flush=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    here = os.path.dirname(os.path.abspath(__file__))
    default_out = os.path.join(here, "..", "out")

    def common(p, seconds):
        p.add_argument("--out", default=None)
        p.add_argument("--seconds", type=int, default=seconds)
        p.add_argument("--width", type=int, default=1280)
        p.add_argument("--height", type=int, default=720)
        p.add_argument("--fps", type=int, default=30)
        p.add_argument("--dpi", type=int, default=160)
        p.add_argument("--night", type=int, default=0)
        p.add_argument("--aa-size", default=None, help="androidAutoSizeW x H, e.g. 1280x600")
        p.add_argument("--extra", default=None, help="extra BoxSettings JSON")
        p.add_argument("--mic-box", action="store_true")
        p.add_argument("--no-work-mode", action="store_true", help="don't send /etc/android_work_mode")
        p.add_argument("--charge", type=int, default=1)
        p.add_argument("--box-path", default="/etc/box_name")
        p.add_argument("--wifi24g", action="store_true", help="command 24 instead of 25 (2.4 GHz instead of 5 GHz)")
        p.add_argument("--no-wifi-connect", action="store_true", help="don't send wifiConnect after 1 s")
        p.add_argument("--pause-media", action="store_true", help="send pause once the phone starts media (keeps the phone quiet)")
        p.add_argument("--retry-connect", type=float, default=0, help="resend wifiConnect every N s until a phone is plugged")

    p = sub.add_parser("info"); common(p, 8)
    p = sub.add_parser("capture"); common(p, 60)
    p.add_argument("--stop-after-video", type=float, default=0, help="stop N s after the first video frame")
    p = sub.add_parser("probe"); common(p, 90)
    p.add_argument("--sizes", default="800x480,1280x720,1920x1080")
    p.add_argument("--dpis", default="160")
    p.add_argument("--settle", type=float, default=10.0)
    p.add_argument("--gap", type=float, default=3.0)
    p = sub.add_parser("bridge")
    p.add_argument("--port", type=int, default=7788)
    a = ap.parse_args()
    if getattr(a, "out", "x") is None:
        a.out = os.path.join(default_out, "%s-%s" % (a.cmd, time.strftime("%Y%m%d-%H%M%S")))
    {"info": cmd_info, "capture": cmd_capture, "probe": cmd_probe, "bridge": cmd_bridge}[a.cmd](a)


if __name__ == "__main__":
    main()
