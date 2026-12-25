#!/usr/bin/env bash
set -Eeuo pipefail
app=io.github.t3st3st3r0n.smsrouter
out=$(mktemp /var/tmp/router.XXXXXXXX)
python3 scripts/fake_server.py "$out" &
server=$!
trap 'kill "$server"; unlink "$out"' EXIT
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
# Only report package state, job registration and timestamps, never SMS contents.
show_state() {
    adb shell dumpsys package "$app" | grep -E 'User 0:|permission.(READ_SMS|RECEIVE_SMS):' || true
    adb shell cmd jobscheduler get-job-state "$app" 2 || true
    adb shell pidof "$app" || true
}
diagnose() {
    trap - ERR
    show_state
    adb shell am broadcast -n "$app/.DebugReceiver" --ez status true
    adb shell content query --uri content://sms/inbox --projection _id:date:date_sent
}
trap diagnose ERR
check_launched() {
    adb shell dumpsys package "$app" | grep -E 'User 0:.*stopped=false notLaunched=false'
    adb shell cmd jobscheduler get-job-state "$app" 2
}
adb shell am broadcast --include-stopped-packages -n "$app/.DebugReceiver"
check_sms() {
    adb emu sms send 15550100 "$1"
    for i in {1..15}; do
        if grep -Fxq "$1" "$out"; then return; fi
        sleep 1
    done
    return 1
}
adb shell cmd appops set com.android.shell WRITE_SMS allow
adb shell content insert --uri content://sms/inbox --bind address:s:15550100 --bind body:s:SampleInbox
adb shell content query --uri content://sms/inbox --projection _id:date:date_sent
adb shell cmd appops set com.android.shell WRITE_SMS default
adb shell cmd jobscheduler run -f "$app" 2
for i in {1..15}; do grep -Fxq SampleInbox "$out" && break; sleep 1; done
grep -Fxq SampleInbox "$out"
check_sms SampleOne
adb shell am kill "$app"
check_sms SampleTwo
check_launched
# Android saves first-launch state asynchronously. Rebooting immediately after a fresh
# install can restore stopped=true, which suppresses both boot and SMS broadcasts.
sleep 15
adb reboot
adb wait-for-device
until adb shell getprop sys.boot_completed | grep -q 1; do sleep 2; done
adb shell input keyevent 82
check_launched
check_sms SampleThree
