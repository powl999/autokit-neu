#!/usr/bin/env bash
# E2E with the real dongle at the PC, app on an Android device via adb reverse (debug build).
# Needs: dongle on PC USB, phone in range with wireless AA paired to the dongle, device screen unlocked.
# Checks: phone plugged, real video decoded, keyframe request answered.
# Usage: ANDROID_SERIAL=<id> tests/e2e/app_bridge.sh [seconds]
set -euo pipefail
cd "$(dirname "$0")/../.."
ADB=${ADB:-adb}
SECS=${1:-45}
OUT=tools/out/e2e-bridge-$(date +%Y%m%d-%H%M%S)
mkdir -p "$OUT"
python3 tools/pc/neokit_pc.py bridge >"$OUT/bridge.log" 2>&1 &
BRIDGE=$!
trap 'kill $BRIDGE 2>/dev/null || true' EXIT
sleep 1
$ADB reverse tcp:7788 tcp:7788 >/dev/null
$ADB logcat -c
$ADB shell am start -n app.neokit/.ui.MainActivity --es transport bridge >/dev/null
sleep "$SECS"
$ADB shell run-as app.neokit cat files/logs/neokit.log >"$OUT/app.log"
$ADB logcat -d -s NeoKitNative:I >"$OUT/native.log"
fail=0
check() { if grep -q "$2" "$3"; then echo "PASS $1"; else echo "FAIL $1"; fail=1; fi; }
check "dongle answered"  "SoftwareVersion" "$OUT/app.log"
check "streaming"        "state -> Streaming" "$OUT/app.log"
check "first frame"      "mark: FIRST_FRAME" "$OUT/app.log"
check "keyframe seen"    "video: IDR" "$OUT/native.log"
echo "logs: $OUT"
exit $fail
