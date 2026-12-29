#!/usr/bin/env bash
# Run only on a fresh CI emulator.
set -euo pipefail
app=io.github.t3st3st3r0n.smsrouter
apk=app/build/outputs/apk/debug/app-debug.apk
out=$(mktemp "$RUNNER_TEMP/upgrade.XXXXXXXX")
python3 scripts/fake_server.py "$out" &
server=$!
trap 'kill "$server"; unlink "$out"' EXIT
wait_status() {
    local status
    for i in {1..45}; do
        status=$(adb shell am broadcast -n "$app/.DebugReceiver" --ez status true)
        if grep -Eq "$1" <<< "$status"; then return; fi
        sleep 1
    done
    echo "Expected $1, got $status" >&2
    adb shell dumpsys connectivity | grep -E "Active default network|NetworkAgentInfo.*(WIFI|CELLULAR)" | cut -c1-90 || true
    return 1
}
adb install -g "previous/$apk"
adb shell dumpsys package "$app" | grep 'versionName=0.1.0'
adb shell am broadcast --include-stopped-packages -n "$app/.DebugReceiver"
adb shell svc wifi disable
adb shell svc data disable
wait_status 'network=offline'
for i in 1 2 3; do adb emu sms send 15550100 "SampleOffline$i"; done
wait_status 'network=offline .*pending=0 waiting=3 failed=0 '
adb install -r "$apk"
adb shell dumpsys package "$app" | grep 'versionName=' | grep -v 'versionName=0.1.0$'
wait_status 'network=offline .*pending=0 waiting=3 failed=0 '
test ! -s "$out"
# A new match also needs the old rule and its decrypted destination.
adb emu sms send 15550100 SampleOne
wait_status 'network=offline .*pending=0 waiting=4 failed=0 '
adb shell svc data enable
adb shell svc wifi enable
# The upgraded app must drain its own queue after reconnection.
for i in {1..120}; do
    if [ "$(wc -l < "$out")" -ge 4 ]; then break; fi
    sleep 1
done
test "$(wc -l < "$out")" = 4
wait_status 'pending=0 waiting=0 failed=0 '
sleep 12
wait_status 'pending=0 waiting=0 failed=0 '
for sample in SampleOffline{1,2,3} SampleOne; do
    test "$(grep -Fxc "$sample" "$out")" = 1
done
test "$(wc -l < "$out")" = 4
echo "Upgrade kept the rule, destination and three waiting deliveries. Four unique POSTs."
