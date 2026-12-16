#!/usr/bin/env python3
"""Tiny ELM327 emulator over TCP for testing NeoKit's WLAN transport (not a real car).
Usage: tools/elm_emu.py [port]   then on the device: adb reverse tcp:35000 tcp:35000, address 127.0.0.1:35000
Answers like an ELM327 v1.5 on CAN 11 bit: echo off after ATE0, '>' prompt, a few PIDs, two stored DTCs."""
import math, socket, sys, time

PORT = int(sys.argv[1]) if len(sys.argv) > 1 and sys.argv[1].isdigit() else 35000
T0 = time.time()

def answer(cmd, st):
    c = cmd.upper().replace(" ", "")
    if c == "ATZ": st["echo"] = True; return "\r\rELM327 v1.5"
    if c == "ATE0": st["echo"] = False; return "OK"
    if c.startswith("AT"):
        if c == "ATRV": return "12.6V"
        if c == "ATDPN": return "A6"
        return "OK"
    s = time.time() - T0
    speed = max(0, int(50 + 50 * math.sin(s / 20)))
    rpm = 800 + speed * 30
    table = {
        "0100": "41 00 18 1B 80 00", "0120": "41 20 00 00 00 00",
        "0104": "41 04 40", "0105": "41 05 5A", "010C": "41 0C %02X %02X" % ((rpm * 4) >> 8, (rpm * 4) & 255),
        "010D": "41 0D %02X" % speed, "010F": "41 0F 3C", "0110": "41 10 01 F4",
        "0103": "41 03 02 00",
        "03": "43 02 01 71 04 20", "07": "47 00", "04": "44",
    }
    if c in table: return table[c]
    if c.startswith("01"): return "NO DATA"
    return "?"

def serve(conn):
    """Eine Verbindung bis zum Ende lesen und ELM327-Antworten liefern."""
    st = {"echo": True}; buf = b""; n = 0
    print("client connected", flush=True)
    try:
        while True:
            d = conn.recv(256)
            if not d: break
            buf += d
            while b"\r" in buf:
                line, buf = buf.split(b"\r", 1)
                cmd = line.decode(errors="replace").strip()
                if not cmd: continue
                n += 1
                time.sleep(0.04)   # adapter latency
                out = (cmd + "\r" if st["echo"] else "") + answer(cmd, st) + "\r\r>"
                conn.sendall(out.encode())
    except OSError: pass
    print("client gone after %d commands" % n, flush=True)
    conn.close()

if __name__ == "__main__":
    srv = socket.socket(); srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", PORT)); srv.listen(1)
    print("ELM emulator on 127.0.0.1:%d" % PORT, flush=True)
    while True:
        conn, _ = srv.accept()
        serve(conn)
