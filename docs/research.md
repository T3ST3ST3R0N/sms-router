# Research notes (2026-12-25)

What other SMS forwarders do, what their users complain about, and the Android rules that shape this app.
"Unverified" marks anything that rests on a third-party source or on inference.

## Other apps

| App | Size | Notes |
|---|---|---|
| pppscn/SmsForwarder (29.8k stars, Kotlin, BSD-2) | 15.7 to 18.5 MB | Most complete: SMS, calls, notifications, about 15 channels, remote control, automation. Asks for about 35 permissions, including location, camera and Bluetooth. Reports to an analytics service at start, per its README |
| NdoleStudio/httpsms (7.4k, AGPL-3.0) | 66.7 MB | SMS gateway with a cloud part |
| capcom6/android-sms-gateway (6.3k, Kotlin, Apache-2.0) | 12.9 MB | SMS gateway, webhooks with 14 retries over about 2 days, optional inbox watching |
| bogkonstantin/android_income_sms_gateway_webhook (726, Java, MIT) | 2.5 MB | Closest to our idea: SMS to URL, 10 retries, sender and text regex, heartbeat, on F-Droid |
| Google Play: com.frzinapps.smsforward (1M+, 4.3) | | Ads and purchases; a review complains of a new "ad watching requirement" |
| Google Play: com.gawk.smsforwarder (1M+, 4.1) | | Purchases; "stops working for me all the time" |
| Google Play: com.lanrensms.app (100K+, 3.9) | | Monthly free limit that looks like a failure |

## What users complain about

1. **Forwarding stops in the background.** 77 of 705 pppscn issues mention background. Typical: OPPO, OnePlus, Xiaomi forward only after the app is opened (#634, #639, #727), even with a permanent notification.
2. **A receiver registered at runtime can vanish** while the process lives (capcom6 #440). bogkonstantin moved to a receiver declared in the manifest for this reason, so the system can start the app from cold (#78).
3. **Retries run out while offline.** pppscn counts tries with no internet, so a message is dropped after about an hour (#490).
4. **Some SMS never reach the app:** vendor permission for "service SMS" on Xiaomi (pppscn #659), RCS chats (no public API, nobody can support it).
5. **Install is blocked** by Play Protect or the phone maker (bogkonstantin #67 and #82, pppscn #676).
6. **Backup breaks between versions** (pppscn #699), duplicates (#354), no edit button, no log, no filter on the text (all early bogkonstantin requests).
7. **Most wanted channels:** ntfy has the most reactions in pppscn. Many others work through a flexible webhook (its #466 thread), so a good webhook template covers most services.

## Android rules that shape the design

- **SMS arrival wakes the app.** SMS_RECEIVED may be declared in the manifest. The AOSP source (InboundSmsHandler, DeviceIdleController) gives receivers a temporary allowlist, 20 seconds by default, with network and permission to start a foreground service, even in Doze. So no permanent service is needed on phones that follow AOSP. Vendor phones must be tested.
- **Unused apps are throttled.** On Android 13 and later, 8 days without opening the app puts it in the restricted bucket: jobs once a day, one alarm a day, background network off. Setting the battery to unrestricted exempts it. A phone in a drawer hits this, so the app must check it and say so.
- **One-time codes on Android 17.** An app that targets API 37 gets ordinary SMS with a one-time code 3 hours late, in the broadcast and in the inbox. An app that targets 36 is only affected for WebOTP and SMS Retriever formats. How Android decides that a text is a code is not documented, so an ordinary SMS could be delayed too. **Target 36.**
- **Local network on Android 17.** Targeting 37 also needs ACCESS_LOCAL_NETWORK to reach a server at home. Targeting 36 avoids it for now.
- **Notifications with one-time codes are hidden** from ordinary notification listeners since Android 15, whatever the target.
- **Restricted settings.** Apps installed from a downloaded file need "Allow restricted settings" before notification access (Android 13+) and, by several reports, SMS (Android 15+, unverified). The setup guide must cover it.
- **Force stop** silences every manifest receiver until the app is opened again. On some vendors a swipe from recents does the same (unverified).

## Distribution

- **Play Protect** blocks apps that declare RECEIVE_SMS, READ_SMS or a notification listener when they are installed from a browser, messenger or file manager. Google says this covers 185 markets and does not list them. Installs from a store or by adb are not covered by that rule.
- **Google Play** allows SMS permissions only for listed uses. "Device automation" and "cross-device synchronization or transfer of SMS" are the nearest, and both include READ_SMS. Results differ: SimGate was approved with these two in 2026 (without READ_SMS), while bogkonstantin was refused repeatedly and lost the developer account.
- **Developer verification** began on 2026-09-30 for some stores in Brazil, Indonesia, Singapore and Thailand, and goes global during 2027 on Android 8+. An unregistered app then needs a one-time setup with a 24-hour wait. Registering costs 25 USD once with an ID. A free account covers 50 devices. Checks do not run on phones located in comprehensively sanctioned countries, and developers located there cannot be verified.
- **F-Droid** can ship our own signature if the build is reproducible.

## Android versions in use (StatCounter, November 2026)

Android 8 and later covers 99% of phones in Iran. Android 17 is already 11% worldwide and 3.7% in Iran.

## Main sources

- https://developer.android.com/about/versions/17/behavior-changes-17
- https://developer.android.com/about/versions/17/behavior-changes-all
- https://developer.android.com/topic/performance/appstandby
- https://developer.android.com/topic/performance/power/power-details
- https://developers.google.com/android/play-protect/warning-dev-guidance
- https://blog.google/security/keeping-google-play-android-app-ecosystem-safe-2025/
- https://support.google.com/googleplay/android-developer/answer/10208820
- https://developer.android.com/developer-verification/guides/faq
- https://www.simgate.app/blog/simgate-google-play
- https://gs.statcounter.com/android-version-market-share/mobile/iran
