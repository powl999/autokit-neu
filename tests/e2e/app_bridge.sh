#!/usr/bin/env bash
# E2E with the real dongle at the PC, app on an Android device via adb reverse (debug build).
# Needs: dongle on PC USB, phone in range with wireless AA paired to the dongle, device screen unlocked,
# no other bridge running. Checks only the new app session: dongle answered, phone plugged, real video
# decoded, key frame seen.
# Usage: ANDROID_SERIAL=<id> tests/e2e/app_bridge.sh [seconds]
set -euo pipefail
cd "$(dirname "$0")/../.."
ADB=${ADB:-adb}
SECS=${1:-45}
OUT=tools/out/e2e-bridge-$(date +%Y%m%d-%H%M%S)
mkdir -p "$OUT"
python3 tools/pc/neokit_pc.py bridge >"$OUT/bridge.log" 2>&1 &
BRIDGE=$!
LOGCAT=
trap 'kill $BRIDGE $LOGCAT 2>/dev/null || true' EXIT
sleep 2
if ! grep -q "bridge listening" "$OUT/bridge.log"; then
    echo "FAIL bridge did not start (port busy? dongle missing?)"; cat "$OUT/bridge.log"; exit 1
fi
$ADB reverse tcp:7788 tcp:7788 >/dev/null
# fresh process, so the session below is new
$ADB shell am force-stop app.neokit
BEFORE=$($ADB shell run-as app.neokit sh -c "'cat files/logs/neokit.log 2>/dev/null | wc -l'" | tr -d '\r ')
$ADB logcat -c
# stream it: small device ring buffers drop lines within seconds
$ADB logcat -s NeoKitNative:I >"$OUT/native.log" &
LOGCAT=$!
$ADB shell am start -n app.neokit/.ui.MainActivity --es transport bridge >/dev/null
sleep "$SECS"
$ADB shell run-as app.neokit cat files/logs/neokit.log | tail -n +"$((BEFORE + 1))" >"$OUT/app.log"
kill $LOGCAT 2>/dev/null || true
fail=0
check() { if grep -q -e "$2" "$3"; then echo "PASS $1"; else echo "FAIL $1"; fail=1; fi; }
check "new session"      "---- start" "$OUT/app.log"
check "dongle answered"  "SoftwareVersion" "$OUT/app.log"
check "streaming"        "state -> Streaming" "$OUT/app.log"
check "first frame"      "mark: FIRST_FRAME" "$OUT/app.log"
check "keyframe seen"    "video: IDR" "$OUT/native.log"
check "bridge client"    "client connected" "$OUT/bridge.log"
grep -E "mark: FIRST_FRAME" "$OUT/app.log" | tail -1 || true
echo "logs: $OUT"
exit $fail
