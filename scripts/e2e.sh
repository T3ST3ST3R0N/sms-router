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

serviceReturnsAfterReboot() {
    adb shell am broadcast -n "$app/.DebugReceiver" --ez keepAlive true
    wait_foreground
    adb reboot
    adb wait-for-device
    until adb shell getprop sys.boot_completed | grep -q 1; do sleep 2; done
    adb shell input keyevent 82
    wait_foreground
}
wait_foreground() {
    for i in {1..45}; do
        if adb shell dumpsys activity services "$app/.send.KeepAliveService" | grep -q 'isForeground=true'; then return; fi
        sleep 1
    done
    return 1
}
wait_status() {
    for i in {1..40}; do
        if adb shell am broadcast -n "$app/.DebugReceiver" --ez status true | grep -Eq "$1"; then return; fi
        sleep 1
    done
    return 1
}
queued_batch() {
    local group=$1 network=$2
    # The server records a POST before the client receives its 204. Do not cut
    # the connection to the preceding sample until Android has stored success.
    wait_status 'pending=0 waiting=0 failed=0 '
    adb shell svc wifi disable
    adb shell svc data disable
    wait_status 'network=offline'
    for i in 1 2 3; do adb emu sms send "15550100" "Sample$group$i"; done
    wait_status 'network=offline .*waiting=3 '
    if grep -q "^Sample$group" "$out"; then return 1; fi
    adb shell svc data enable
    # Observe the server only. A forced job or a debug broadcast could wake the app.
    for i in {1..120}; do
        if [ "$(grep -c "^Sample$group" "$out" || true)" -ge 3 ]; then break; fi
        sleep 1
    done
    test "$(grep -c "^Sample$group" "$out")" -eq 3
    wait_status "network=$network .*pending=0 waiting=0 failed=0 "
    sleep 12
    wait_status "network=$network "
    for i in 1 2 3; do test "$(grep -Fxc "Sample$group$i" "$out")" = 1; done
}
queued_batch Offline '(validated|unvalidated)'
serviceReturnsAfterReboot
# Use a closed port, including the fallback probe. Also check the actual network capability.
for key in http_url https_url fallback_url other_fallback_urls; do
    scheme=http
    if [ "$key" = https_url ]; then scheme=https; fi
    adb shell settings put global "captive_portal_$key" "$scheme://127.0.0.1:1/"
done
adb shell settings put global captive_portal_mode 1
queued_batch Blocked unvalidated
# A retry of any earlier sample would also fail the run.
test "$(wc -l < "$out")" = 10
