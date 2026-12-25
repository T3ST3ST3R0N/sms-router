#!/usr/bin/env bash
set -euo pipefail
app=io.github.t3st3st3r0n.smsrouter
out=$(mktemp /var/tmp/router.XXXXXXXX)
python3 scripts/fake_server.py "$out" &
server=$!
trap 'kill "$server"; unlink "$out"' EXIT
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb shell am broadcast --include-stopped-packages -n "$app/.DebugReceiver"
check_sms() {
    adb emu sms send 15550100 "$1"
    for i in {1..15}; do
        if grep -Fxq "$1" "$out"; then return; fi
        sleep 1
    done
    exit 1
}
adb shell content insert --uri content://sms/inbox --bind address:s:15550100 --bind body:s:SampleInbox
adb shell cmd jobscheduler run -f "$app" 2
for i in {1..15}; do grep -Fxq SampleInbox "$out" && break; sleep 1; done
grep -Fxq SampleInbox "$out"
check_sms SampleOne
adb shell am kill "$app"
check_sms SampleTwo
adb reboot
adb wait-for-device
until adb shell getprop sys.boot_completed | grep -q 1; do sleep 2; done
adb shell input keyevent 82
check_sms SampleThree
