#!/usr/bin/env python3
"""ELM327-Emulator über klassisches Bluetooth (RFCOMM) für den NeoKit-Kopplungstest.

Aufruf: tools/elm_bt_emu.py [Kanal]      (Standard: Kanal 1)
Danach in der App: Einstellungen › OBD2 › „Adapter suchen und koppeln …“ –
der Emulator heißt „OBDII“ und taucht in der Suche auf.

Wie es funktioniert:
- RFCOMM-Server auf einem festen Kanal; antwortet wie ein ELM327 v1.5
  (die Antwort-Logik kommt aus tools/elm_emu.py, damit beide Emulatoren
  identisch bleiben).
- Der Adapter-Alias wird auf „OBDII“ gesetzt, damit die OBD-Suche der App
  den Emulator findet (Name-Regex „obd|elm|v-?link|…“).

Ehrliche Grenzen (16.12.2026 am Arch-PC belegt):
- KEIN SDP-Record: dieses BlueZ 5.88 (Arch) hat weder /var/run/sdp noch
  einen L2CAP-SDP-Server – sdp_connect() → ENOENT, connect auf die eigene
  MAC an PSM 1 → EHOSTDOWN. Die lokale Registrierung aus tools/elm_sdp_reg.c
  ist daher hier nicht möglich. Folge: createRfcommSocketToServiceRecord()
  findet den Emulator nicht – NeoKits SECURE- und INSECURE-Pfade schlagen
  gegen den Emulator designbedingt fehl. Genau das testet die Fallback-
  Kette (spp → spp-insecure → chan1) und das Weg-Gedächtnis an echter
  Hardware. Der sichere Pfad bleibt erst mit Pauls echtem Adapter belegbar.
- Pairing: BlueZ verhandelt moderne Pairing-Verfahren; ein Legacy-PIN-
  Dialog („1234“) wird hier nicht nachgebildet. Die PIN-Strategie ist per
  Unit-Test (FakeGateway in BtPairTest.kt) und den Echteste-Deckung abgedeckt.
"""
import os
import socket
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from elm_emu import serve  # ELM327-Antworten (ATZ, PIDs, DTC …) identisch zum WLAN-Emulator

BTPROTO_RFCOMM = 3


def adapter_mac():
    out = subprocess.run(["bluetoothctl", "list"], capture_output=True, text=True).stdout
    for line in out.splitlines():
        parts = line.split()
        if len(parts) >= 2 and parts[0] == "Controller":
            return parts[1]
    return None


def set_alias(name: str = "OBDII"):
    # bluetoothctl: „system-alias“ setzt den Namen, den andere Geräte (und die App-Suche) sehen.
    subprocess.run(
        ["bash", "-c", f'printf "system-alias {name}\\nexit\\n" | timeout 8 bluetoothctl'],
        capture_output=True,
    )


def bind_listen(channel: int, mac: str):
    # Bind-Format empirisch: MAC-String zuerst, dann die umgekehrte Bytefolge (bdaddr_t).
    candidates = [mac, bytes.fromhex(mac.replace(":", ""))[::-1]]
    for addr in candidates:
        s = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, BTPROTO_RFCOMM)
        try:
            s.bind((addr, channel))
            s.listen(1)
            print(f"ELM327-Emulator lauscht auf RFCOMM-Kanal {channel} (Adapter {mac})", flush=True)
            return s
        except OSError as e:
            print(f"Bind-Format {type(addr).__name__} nicht geeignet: {e}", flush=True)
            s.close()
    print("Kein bindbares Adressformat – Adapter aus? Kanal belegt?", file=sys.stderr)
    sys.exit(1)


def main():
    mac = adapter_mac()
    if not mac:
        print("Kein Bluetooth-Adapter – Emulator nicht möglich.", file=sys.stderr)
        sys.exit(1)
    set_alias()
    srv = bind_listen(int(sys.argv[1]) if len(sys.argv) > 1 else 1, mac)
    while True:
        conn, _peer = srv.accept()
        serve(conn)  # bis der Client geht (NeoKit macht nach der Prüfung closing)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        print("Emulator beendet.", flush=True)
