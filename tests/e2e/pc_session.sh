#!/usr/bin/env bash
# Run a PC dongle session (tools/pc/neokit_pc.py capture ...) and record the phone's logcat meanwhile.
# Usage: PHONE=<adb serial> tests/e2e/pc_session.sh <out-dir> [neokit_pc capture args...]
set -u
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
ADB="${ADB:-$HOME/Android/Sdk/platform-tools/adb}"
OUT="$1"; shift
mkdir -p "$OUT"
LOGPID=""
if [ -n "${PHONE:-}" ]; then
  "$ADB" -s "$PHONE" logcat -T 1 -v time 'GH.*:V' 'CAR.*:V' '*:S' > "$OUT/phone-logcat.txt" 2>&1 &
  LOGPID=$!
fi
python3 "$ROOT/tools/pc/neokit_pc.py" capture --out "$OUT" "$@" > "$OUT/stdout.txt" 2>&1
RC=$?
[ -n "$LOGPID" ] && kill "$LOGPID" 2>/dev/null
grep -E "MARK|Plugged|Phase|Video [0-9]|usb error|Command (btConnected|wifiConnected|requestVideoFocus)" "$OUT/session.log" | head -30
grep -E "ConnLoggerV2" "$OUT/phone-logcat.txt" 2>/dev/null | sed -E 's/.*ConnLoggerV2\([^)]*\): //; s/Session [0-9a-f-]+, //' | cut -c1-120 | tail -25
exit $RC
