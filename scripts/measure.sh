#!/usr/bin/env bash
# After upgrade.sh, on a disposable API 34 emulator only. Resets emulator battery stats.
set -euo pipefail
app=io.github.t3st3st3r0n.smsrouter
apk=app/build/outputs/apk/release/app-release-unsigned.apk
seconds=${SAMPLE_SECONDS:-20}
[[ $seconds =~ ^[1-9][0-9]*$ ]]
[[ $(adb get-serialno) == emulator-* ]]
[[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') == 34 ]]
echo "Emulator API 34 $(adb shell getprop ro.product.cpu.abi), debug, screen off, after the app was opened and left"
echo "Unsigned release bytes: d27e321 $(stat -c %s "previous/$apk"), current $(stat -c %s "$apk")"
uid=$(adb shell pm list packages -U "$app" | tr -d '\r' | awk -v p="package:$app" '$1==p {sub(/^uid:/,"",$2); print $2}')
[[ $uid =~ ^[0-9]+$ ]]
trap 'adb shell dumpsys battery reset; adb shell am broadcast -n "$app/.DebugReceiver" --ez keepAlive false' EXIT
adb shell dumpsys battery unplug
for enabled in false true; do
    # Android 12 and later refuse to start the service from the background, so open the app as a
    # user would. Both modes do the same, otherwise the memory numbers cannot be compared.
    adb shell input keyevent KEYCODE_WAKEUP
    adb shell wm dismiss-keyguard
    adb shell am start -W -n "$app/.ui.HomeActivity"
    adb shell am broadcast -n "$app/.DebugReceiver" --ez keepAlive "$enabled"
    sleep 5
    adb shell input keyevent KEYCODE_HOME
    adb shell input keyevent KEYCODE_SLEEP
    sleep 10
    foreground=false
    if adb shell dumpsys activity services "$app/.send.KeepAliveService" | grep 'isForeground=true' >/dev/null; then
        foreground=true
    fi
    [[ $foreground == "$enabled" ]] || { echo "Unexpected foreground service state"; exit 1; }
    adb shell dumpsys batterystats --reset
    start=$(date +%s)
    sleep "$seconds"
    stats=$(adb shell dumpsys batterystats --checkin)
    elapsed=$(($(date +%s) - start))
    pss=$(adb shell dumpsys meminfo "$app" | awk '/TOTAL PSS:/ {print $3}')
    [[ $pss =~ ^[0-9]+$ ]] || { echo "No process PSS sample"; exit 1; }
    echo "Always running=$enabled, idle TOTAL PSS=$pss KiB"
    # Android 14 BatteryStats.dumpCheckinLocked. Missing per-UID rows mean no recorded events.
    awk -F, -v uid="$uid" -v sec="$elapsed" '
        $3=="l" && $4=="bt" { battery=1 }
        $2==uid && $3=="l" && $4=="wua" { alarms+=$6 }
        $2==uid && $3=="l" && $4=="jb" { jobs+=$7 }
        END {
            if (!battery || !sec) { print "No battery statistics"; exit 1 }
            printf "%d s observed: wakeup alarms %d, jobs %d\n", sec, alarms, jobs
        }' <<< "$stats"
done
# A short sample misses hourly work, so show what Android has registered instead of extrapolating.
echo "Registered jobs and their periods:"
adb shell dumpsys jobscheduler "$app" | tr -d '\r' | grep -E "^ +JOB #.*$app|PERIODIC: interval" | sort | uniq -c
