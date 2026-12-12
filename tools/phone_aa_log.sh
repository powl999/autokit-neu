#!/usr/bin/env bash
# Record Android Auto's log on the phone during a drive (the phone leaves the home WLAN while
# wireless AA runs, so adb cannot stream it). Run "start" at home before driving, "pull" back at home.
# The log stays on the phone in /data/local/tmp until "pull" (which also deletes it).
# Usage: tools/phone_aa_log.sh start|pull|status   (ADB, ANDROID_SERIAL as usual)
set -euo pipefail
cd "$(dirname "$0")/.."
ADB=${ADB:-adb}
F=/data/local/tmp/neokit-aa.log
case "${1:-}" in
start)
    $ADB shell "rm -f $F*; nohup logcat -v time -f $F -r 16384 -n 3 >/dev/null 2>&1 & echo \$! > $F.pid"
    sleep 1
    $ADB shell "ls -la $F" && echo "recording; drive, then: $0 pull"
    ;;
pull)
    OUT=tools/out/phone-aa-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$OUT"
    # stop only our own logcat
    $ADB shell "p=\$(cat $F.pid 2>/dev/null); [ -n \"\$p\" ] && kill \$p 2>/dev/null; true"
    for f in $($ADB shell "ls $F $F.[0-9]* 2>/dev/null" | tr -d '\r'); do $ADB pull "$f" "$OUT/" >/dev/null; done
    $ADB shell "rm -f $F*"
    cat "$OUT"/neokit-aa.log* > "$OUT/all.log" 2>/dev/null || true
    # lines that matter for the driving lock-out
    grep -hE '(CAR|GH)\.' "$OUT/all.log" | grep -iE 'driv|restrict|park|speed|uxr|sensor|location|lockout|bump|limit' \
        > "$OUT/driving.txt" || true
    echo "saved: $OUT ($(wc -l < "$OUT/driving.txt") driving-related lines)"
    ;;
status)
    $ADB shell "ls -la $F* 2>/dev/null; p=\$(cat $F.pid 2>/dev/null); [ -n \"\$p\" ] && ls -d /proc/\$p 2>/dev/null && echo running" || true
    ;;
*)
    echo "usage: $0 start|pull|status"; exit 2
    ;;
esac
