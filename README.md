# SMS Router

[فارسی](README.fa.md) | [Releases](https://github.com/T3ST3ST3R0N/sms-router/releases) | [MIT](LICENSE)

Forward selected SMS from Android 8 or later to your server, Telegram, ntfy, Discord or Slack. You can also forward notifications from selected apps. No SMS Router account, ads or analytics. It cannot send SMS, forward calls or read RCS chats as SMS.

<img src="docs/images/en-guide.webp" width="30%" alt="Guided setup"> <img src="docs/images/en-rule.webp" width="30%" alt="A rule with two destinations"> <img src="docs/images/en-home.webp" width="30%" alt="Home shows which delivery failed">

## Install and test

1. When a build is published, download `sms-router.apk` and its `.sha256` file from Releases above. Check the source and compare the checksum, for example with `sha256sum -c sms-router.apk.sha256`. Stop if it differs. A matching checksum checks file integrity only.
2. Open the APK. Android warns about installing unknown apps. If you trust this build, choose **Allow from this source** for this browser or file manager only for this install. Turn that permission off afterwards.
3. Play Protect may block downloaded apps with SMS access. Keep scanning on whenever possible. If the warning is specifically about this restriction and you verified the APK, you can temporarily turn off **Scan apps with Play Protect** in Play Store > profile > Play Protect > Settings, if allowed. Retry once. **Turn scanning back on immediately, even if installation fails.** Stop if another warning appears or the block remains.
4. Open Guided setup. If SMS access is blocked, try Android Settings > Apps > SMS Router > three dots > Allow restricted settings, then Permissions > SMS > Allow. Menu names vary. Allow alerts, check battery limits and add a trusted HTTPS destination. Test it, then create and test a rule. No rule means no automatic forwarding. Tap **+** on Home or **Add destination** in Destinations. Choose **Scan QR code**, **Paste setup link** or **Manual setup**. Check the hosts and rules before adding them.

## What can go wrong

- Unlock once after reboot. After Force stop, open the app again. The app checks the SMS inbox to catch up. Missed notifications cannot be recovered. Phone makers can delay background work even with Always running on.
- Android 15 and later can hide codes in notifications. Android 17 can delay some verification SMS. **Skip one-time codes** is a guess. To keep codes private, exclude their senders from every forwarding rule and check notification rules too. For bank SMS forwarding, turn this switch off on the specific bank rule so it does not skip genuine notices. This can forward bank codes too.
- The default webhook sends a JSON POST such as `{"text":"Parcel ready"}`. Any 2xx counts as delivered by default. Return 404 for a wrong path. A 200 there hides mistakes. A message can arrive twice. Use `{"id":"{{id}}","text":"{{text}}"}` and ignore repeated IDs on the server. Retries keep the ID. Separate detections can have different IDs.

## Size and background use

Before adding the scanner, the unsigned release APK was about 219 KB. On an Android 14 emulator (x86_64, debug build, screen off, 20 second samples), the app used about 36 MB of memory (PSS) after its screen was opened and left, and about 37 MB with Always running on. Before its screen was opened it used about 20 MB. No wake-up alarms or jobs ran during the samples. One check of the SMS inbox is scheduled every hour, and Android may delay it. Real phones will differ and have not been measured yet. See [the script](scripts/measure.sh).

## Privacy and updates

The app contacts configured destinations, proxies and the optional heartbeat server. Only tapping **Settings > Check for updates** asks `api.github.com` for the latest stable release. GitHub sees the connection IP. Open `github.com` yourself from the result to download an update. Install it over the old version. The app never downloads or installs updates.

In Settings, review hosts and rules before importing a [setup link or file](docs/setup-link.md). A service can show that link as a QR code. The in-app scanner asks for camera permission only when you choose to scan. It reads the code locally without saving a photo. You can also use your phone camera or paste the link. Export saves rules and destinations. Queued messages stay on the phone. Even without secrets, rules and templates may contain private data. Exports with secrets are readable by anyone holding the file. A panel that makes these links can follow [the panel notes](docs/panel-setup.md).

## Build

Use JDK 21, Android SDK 36 and `ANDROID_HOME`. Run `./gradlew --no-daemon :core:test :app:assembleDebug`. The debug APK is under `app/build/outputs/apk/debug/`. Use a separate test device for debug builds. See [releasing](docs/releasing.md) and [phone tests](docs/phones.md).
