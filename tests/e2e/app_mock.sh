#!/usr/bin/env bash
# E2E with the simulated dongle on a connected Android device (debug build).
# Checks: session reaches first frame, media keys reach the dongle.
# Usage: ANDROID_SERIAL=<id> tests/e2e/app_mock.sh   (also works with the screen locked)
set -euo pipefail
cd "$(dirname "$0")/../.."
ADB=${ADB:-adb}
APK=app/build/outputs/apk/debug/app-debug.apk
[ -f "$APK" ] || ./gradlew --offline -q :app:assembleDebug
$ADB install -r "$APK" >/dev/null
$ADB shell am force-stop app.neokit
$ADB logcat -c
$ADB shell am start -n app.neokit/.ui.MainActivity --es transport mock >/dev/null
sleep 8
# via media session service: works with screen locked too (input keyevent would go to the keyguard)
for k in next previous play-pause; do $ADB shell cmd media_session dispatch $k >/dev/null; sleep 0.5; done
sleep 1
LOG=$($ADB logcat -d -s NeoKit:I NeoKitNative:I)
fail=0
check() { if grep -q "$2" <<<"$LOG"; then echo "PASS $1"; else echo "FAIL $1"; fail=1; fi; }
check "first frame"      "mark: FIRST_FRAME"
check "decoder started"  "video: decoder"
check "media audio"      "role 0 -> "
check "key next"         "got command next (204)"
check "key prev"         "got command prev (205)"
check "key play/pause"   "got command playPause (203)"
grep -E "FIRST_FRAME|decoder .* started" <<<"$LOG" | cut -c32- || true
exit $fail
