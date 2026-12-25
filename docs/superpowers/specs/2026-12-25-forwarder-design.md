# SMS Router: design

Status: approved by the owner on 2026-12-25. Background: `docs/research.md`.
Items marked (call) are the designer's choices, not requests from the owner.

## Why

Existing forwarders stop silently, show ads, or are heavy in the background. This app forwards SMS, and optionally notifications, to any service. It must be reliable enough to sit on an old phone in a drawer for months.

## Goals

- Never lose a message, and catch those missed while the app was not running.
- Say clearly when something is broken.
- Rich rules, any webhook, presets for common services.
- Light: no permanent service by default, few libraries, target size 1 to 2 MB (to be measured).
- Setup that a non-technical person can finish.

## Not goals

Sending SMS remotely, calls, MMS, RCS (no public API), cloud accounts, analytics, ads, F-Droid, Google Play.
Later, maybe: email, forwarding to another phone number, more presets.

**It fails if** it loses messages quietly, sends something the user did not choose, or leaks an address or token.

## Approaches

1. Sleep until an SMS arrives. Lightest, but some vendor phones may not wake it.
2. Always running. Heavier, permanent notification, still unreliable on some phones.
3. **Chosen by the owner:** 1 by default, with an "always running" switch, and a way to hide its notification.

## Platform (call)

Kotlin, Android's own views, SQLite, JobScheduler and HttpURLConnection. minSdk 26, targetSdk 36: targeting 37 would delay ordinary SMS with codes by 3 hours on Android 17. Persian (right to left) and English.

## Receiving

- **SMS broadcast:** receiver declared in the manifest, protected by BROADCAST_SMS. It joins multipart SMS, stores the message, then starts sending while the system still allows network.
- **Inbox check:** a job triggered by changes in the SMS inbox, an hourly job, and checks at boot, app update and app open. It looks back 3 days or to the last good check, whichever is older, because Android can reveal delayed messages late. It never goes back before the moment forwarding was first turned on.
- **Matching the two:** same sender, body and sent time, paired one to one. If the phone reports different times, same sender and body within a few minutes. When in doubt, send twice rather than lose one.
- **Before the first unlock after a reboot** the app cannot run. The inbox check picks those up after the unlock.
- **Notifications (optional, off):** a listener with a chosen list of apps. Updates with unchanged text are ignored. Missed notifications cannot be recovered, and the app says so. Android 15 and later hides codes in them.

## Rules

- Nothing is forwarded until a rule exists.
- Conditions: sender (exact, contains, regex, contact), body (contains, not contains, regex), SIM, time of day, weekday, source app. Groups: any, all, none, and groups inside groups.
- Each rule has one or more destinations, a template, an order, and "stop after match".
- "Skip one-time codes" is on for new rules and can be turned off. Skipped messages appear in the log with the reason.
- A broken regex cannot be saved, and matching has a time limit.
- Test box: try a rule on typed text or a past SMS and see which condition decided.

## Destinations

- **Webhook:** method, address, headers, authentication (none, bearer, basic, HMAC-SHA256 signature), body as JSON, form or plain text, success codes, final-failure codes, timeout, and proxy (HTTP or SOCKS5).
- **Template variables:** body, sender, contact, SIM, sent time, received time, message id, device name, source app, title. The body is the exact received text, escaped only as JSON or form encoding requires. The message id stays the same on every retry.
- **Default:** POST `{"text": body}`, 2xx is success, 400 is final, everything else is retried.
- **Presets:** generic webhook, Telegram, ntfy, Discord, Slack. A preset only fills in the webhook form, plus the service's own answer rules, such as how long to wait when it says "too many requests".
- Plain HTTP is allowed with a warning. Redirects to another host are not followed.

## Queue

- Each message and destination pair is one stored delivery, so one dead server does not hold back the others.
- Retry delays: 10 seconds, doubling to at most 1 hour, with no limit on attempts. Waiting offline does not count. When the network returns, sending starts again without waiting for the delay, as far as the system allows.
- Final failures stay visible with "send again". Sent texts are deleted after 7 days (adjustable); unsent ones are never deleted automatically.
- Edits to a destination apply to deliveries still waiting.

## Always running switch

- A `specialUse` foreground service that keeps the process alive. It starts again after boot and update.
- Its notification has its own quiet category. "Hide this notification" opens that category's system settings, because Android lets only the user turn it off. The service keeps running. Test this on real vendor phones and Android 8 to 17.
- Problem alerts use a different category, so they stay on.

## Health

- Alerts: permission removed, battery limits on, a delivery stuck for over 30 minutes, final failure, and optionally no SMS for a chosen time. One alert per problem, removed when it is solved.
- Optional "I am alive" request to a chosen address. Timing is approximate, 15 minutes at best.
- If Android has force-stopped the app it cannot warn, so only a missing "I am alive" request reveals that. The app explains this.

## Setup

- Guided steps, each checked live where Android allows: SMS permission, "Allow restricted settings" help, battery unrestricted, vendor autostart steps (Xiaomi, Samsung, Huawei, OPPO/OnePlus), destination, test.
- The test button sends a clearly marked sample and shows the real status and answer.
- **Setup link or QR**, version 1: `https://<project page>/setup#v1.<data>`, where data is compressed JSON. The part after `#` is not sent to the web server. The page hands it to the app through the app's own link scheme. The phone's camera reads the QR, so the app needs no camera permission.
- Before saving, the app shows what will be forwarded and to which host. A setup link never replaces existing rules silently, and unknown versions are refused. It may contain secrets, so whoever makes one must treat it like a password.
- Export and import use the same format. Secrets are left out unless the user includes them.

## Privacy and security

- Addresses, headers, tokens and proxy passwords are encrypted with an Android Keystore key and masked on screen and in logs. App data is excluded from system backup.
- Logs never contain message text or full addresses. There is no analytics or crash reporting. The app contacts only configured addresses, and GitHub when the user taps "check for updates".
- Required permissions: receive and read SMS, network, boot, notifications, battery exemption, foreground service. Asked only if used: phone state (SIM), contacts, notification access.

## Screens

Home (status, waiting count, last forwarded), Rules, Destinations, Log, Settings, Setup guide.

```
+--------------------------------+
| Working                        |
| Last forwarded: 2 min ago      |
| Waiting: 0     Failed: 0       |
| [ Send a test ]                |
+--------------------------------+
| Rules  Destinations  Log   ... |
+--------------------------------+
```

## Build and release

- GitHub Actions builds, tests and publishes signed APKs with checksums on GitHub Releases. No Android SDK on the owner's machine.
- The owner holds the signing key, with a backup outside GitHub. Losing it means users must uninstall to move to a new version.
- The README covers the Play Protect block and how to turn scanning back on after the install. Google's developer verification may add steps during 2027.

## Testing

- Unit tests: rules, templates (byte-exact body, trailing spaces, Persian text), retry timing, matching, setup links.
- Emulator tests in Actions against a fake server: offline for days, reboot, app update, process killed, server errors, duplicates.
- Real phones before the first release: at least one Xiaomi and one Samsung, idle for 9 days or more, to pass Android's 8-day unused limit.
- Measure and publish APK size, memory and battery use.
- Samples are invented. No real messages in the repository.

## Identity

- App name: SMS Router, the same in Persian and English.
- Repository: `T3ST3ST3R0N/sms-router`, created only after the owner's separate go-ahead.
- Application id: `io.github.t3st3st3r0n.smsrouter`. It must never change after the first release.
- License: MIT.
