# Nine-day phone test

Use one Xiaomi and one Samsung. Both must finish nine consecutive 24-hour periods. A short emulator run cannot replace this test.

1. Install the same signed 0.9.0 APK on both phones. Check its SHA-256. Record the model, Android version, vendor software version, build, battery settings and date. Keep the phones powered with stable mobile service and internet. Use test SIMs and a private HTTPS endpoint that records arrival times and a test ID and returns 204 only for the correct path.
2. Follow Guided setup. Allow SMS, alerts and unrestricted battery use. Apply the vendor steps and record exactly which ones. Leave **Always running off**, heartbeat off and notification forwarding off. Use one destination per phone. Match only SMS from the test sender containing `RouterSample`. Include `{{id}}` and `{{text}}` in the webhook JSON. Check the destination and an actual test SMS before starting.
3. Record the start time and time zone. Leave the app, lock the screen and put the phone aside. Do not open apps, unlock, swipe notifications, change settings, use ADB, reboot or send other messages. Allow no interaction except receiving the daily SMS. Observe the server remotely and note visible lock-screen alerts without touching the phone.
4. Send one ordinary SMS per phone from a separate phone at hours 23, 47, 71, 95, 119, 143, 167, 191 and 215. Disable RCS for the test conversation. Use a unique sample such as `RouterSample Xiaomi day nine`. Record a row per phone per day. Include exact send time, each POST time, count, HTTP status, any alert time and reason, outages and deviations. Never publish numbers, texts, tokens or server addresses.
5. After hour 216, check each inbox, app log and outstanding alerts against the server records. Resolve duplicates by ID for counting, record them separately, and investigate delays. If a phone was used, restarted or never received a test SMS, record the interruption and repeat its full run.
6. Pass only if both complete the full interval and every one of the 18 samples was delivered or an alert explains the failure by the end of its day. Any silent miss fails. Record explained failures separately from successful deliveries. Investigate before deciding on 1.0.0.

| Model, OS, build | Battery and vendor settings | Start, zone | Day | Sent | POST times, count, status | Alert time, reason | Inbox and log check | Deviations, result |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
