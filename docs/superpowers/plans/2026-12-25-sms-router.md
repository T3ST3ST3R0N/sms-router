# SMS Router Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A light Android app that forwards SMS, and optionally notifications, to any webhook without losing one.

**Architecture:** `core` is a plain Kotlin/JVM module with every decision that needs no Android (rules, templates, retry, matching, setup links), so it is tested on any machine. `app` holds receivers, jobs, storage, HTTP and screens, and is built and tested on GitHub Actions. Every message is stored first, then evaluated, then sent by one runner that all triggers share.

**Tech Stack:** Kotlin 2.5.0, Android Gradle Plugin 9.5.3 (built-in Kotlin, so no `kotlin-android` plugin), Gradle 9.9.4, JUnit 4.13.2, androidx.test runner 1.7.0 / ext-junit 1.3.0 / uiautomator 2.4.1 (tests only).

**Spec:** `docs/superpowers/specs/2026-12-25-forwarder-design.md`

## Global Constraints

- minSdk 26, targetSdk 36, compileSdk 36. Bytecode target 17. Application id `io.github.t3st3st3r0n.smsrouter`. App name "SMS Router" in both languages.
- No runtime dependency except the Kotlin standard library. JSON is our own small codec in `core`.
- Every visible string is in `values/strings.xml` and `values-fa/strings.xml`. Layouts work right to left.
- The message body is never trimmed or changed. No log, alert or exception text contains a body, a full address or a token.
- No real SMS in the repository, only invented samples. The word "webhook" describes any receiving server; never name a private service.
- No U+2014 or U+2013 anywhere. No attribution trailers in commits, PRs or releases.
- Commits use the account's GitHub noreply address, set only in this repository's git config.
- No Android SDK on this machine. Locally run only `core` tests, with `GRADLE_USER_HOME=/var/tmp/sms-router/gradle` and `--no-daemon`. App tests run on GitHub Actions.
- Creating the GitHub repository, making it public, enabling Pages and publishing a release each need the owner's explicit yes.

Package root for all paths below: `P` = `io/github/t3st3st3r0n/smsrouter`.

## Review Focus

1. **The network works but Android marks it "not validated"** (Google's check address is blocked or filtered). Expected: sending still happens. Pinned in Task 9.
2. **The Android Keystore key is lost** (vendor bug, restored phone). Expected: no crash, waiting messages kept, an alert asks to enter the destination again. Pinned in Task 6.
3. **The phone's clock is wrong after a flat battery.** Expected: certificate errors are retried, and the alert suggests checking date and time. Pinned in Task 8.
4. **A text longer than a service allows** (Discord 2000, Telegram 4096). Expected: shortened and noted in the log, never a permanent failure. Pinned in Task 4.
5. **A regex that takes forever on one message.** Expected: other rules and messages continue, and the log names the rule. Pinned in Task 2.

---

### Task 1: Project, CI and JSON codec

**Files:**
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, wrapper files, `.gitignore`, `LICENSE` (MIT), `README.md` (one paragraph), `core/build.gradle.kts`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/kotlin/P/App.kt`, `.github/workflows/ci.yml`
- Create: `core/src/main/kotlin/P/core/Json.kt`
- Test: `core/src/test/kotlin/P/core/JsonTest.kt`

**Interfaces:**
- Produces: `object Json { fun parse(s: String): Any?; fun write(v: Any?): String }`. Objects are `LinkedHashMap<String, Any?>`, arrays `List<Any?>`, integers `Long`, other numbers `Double`. Bad input throws `JsonException(message, position)`. Nesting deeper than 32 is refused.

- [ ] **Step 1:** `git init -b main`, set the noreply address locally, get Gradle 9.9.4 into `/var/tmp/sms-router`, verify its published SHA-256, and generate the wrapper with `distributionSha256Sum`.
- [ ] **Step 2:** Write the build files. The root declares both plugins with `apply false`. `settings.gradle.kts` includes `:app` only when `ANDROID_HOME` is set, so `core` builds here. Release builds use R8 with resource shrinking.
- [ ] **Step 3: Write the failing tests**

```kotlin
@Test fun keepsExactText() { val s = "واریز\n 1,500 \t \u200c "; assertEquals(s, Json.parse(Json.write(s))) }
@Test fun escapesControlAndQuotes() = assertEquals("\"a\\\"\\\\\\n\\u0001\"", Json.write("a\"\\\n\u0001"))
@Test fun escapesLoneSurrogate() = assertEquals("\"\\ud83d\"", Json.write("\ud83d"))
@Test fun keepsKeyOrder() = assertEquals("""{"b":1,"a":[true,null]}""", Json.write(Json.parse("""{"b":1,"a":[true,null]}""")))
@Test fun refusesTrailingText() { assertThrows(JsonException::class.java) { Json.parse("{} x") } }
@Test fun refusesDeepNesting() { assertThrows(JsonException::class.java) { Json.parse("[".repeat(33) + "]".repeat(33)) } }
```

- [ ] **Step 4:** Run `./gradlew --no-daemon :core:test`. Expected: FAIL, `Json` is missing.
- [ ] **Step 5:** Implement `Json.kt`. Run again. Expected: PASS.
- [ ] **Step 6:** Write `ci.yml`: on push and pull request, JDK 21, job `core` runs `:core:test`, job `app` runs `:app:lintRelease :app:assembleDebug :app:assembleRelease` and uploads the APKs. Pin every action to a commit SHA.
- [ ] **Step 7:** Commit `chore: project skeleton, CI and JSON codec`. After the owner's yes, create the repository and push. Expected: both jobs green.

### Task 2: Messages, rules and one-time codes

**Files:**
- Create in `core/src/main/kotlin/P/core/`: `Message.kt`, `Rules.kt`, `SafeRegex.kt`, `OneTimeCode.kt`
- Test: `RulesTest.kt`, `SafeRegexTest.kt`, `OneTimeCodeTest.kt`

**Interfaces:**
- Produces:

```kotlin
enum class Source { SMS, NOTIFICATION }
data class Sim(val slot: Int, val label: String?)
data class Message(val id: String, val source: Source, val sender: String, val contact: String?, val body: String,
  val sim: Sim?, val sentAt: Long, val receivedAt: Long, val app: String? = null, val title: String? = null)
enum class TextOp { EXACT, CONTAINS, NOT_CONTAINS, REGEX }
sealed interface Condition {
  data class Sender(val op: TextOp, val value: String) : Condition   // compares number and contact name
  data class Body(val op: TextOp, val value: String) : Condition
  data class SimSlot(val slot: Int) : Condition
  data class TimeOfDay(val fromMinute: Int, val toMinute: Int) : Condition  // may cross midnight
  data class Weekdays(val days: Set<DayOfWeek>) : Condition
  data class FromApp(val packageName: String) : Condition
  data class Group(val mode: Mode, val items: List<Condition>) : Condition
  enum class Mode { ANY, ALL, NONE }
}
data class Rule(val id: String, val name: String, val enabled: Boolean, val source: Source, val condition: Condition,
  val destinationIds: List<String>, val textTemplate: String = "{{body}}", val stopAfterMatch: Boolean = false, val skipCodes: Boolean = true)
data class Trace(val condition: Condition, val matched: Boolean, val error: String?)
data class RuleResult(val rule: Rule, val outcome: Outcome, val trace: List<Trace>)
enum class Outcome { MATCHED, NOT_MATCHED, SKIPPED_CODE, NOT_REACHED, ERROR }
class RuleEngine(val zone: ZoneId, val regex: SafeRegex) { fun evaluate(rules: List<Rule>, m: Message): List<RuleResult> }
class SafeRegex(val timeoutMs: Long = 500) { fun find(pattern: String, text: String): Boolean; fun problem(pattern: String): String? }
class RegexTimeout : Exception()
object OneTimeCode { fun looksLikeCode(body: String): Boolean }
```

- [ ] **Step 1: Write the failing tests.** Each name is one test:
  - `emptyRulesMatchNothing`; `emptyAllGroupMatchesEverything`; `emptyAnyGroupMatchesNothing`
  - `exactSenderIgnoresSpacesAndDashesInNumbers`: `+98 912-000 0000` equals `+989120000000`; `BANK` equals `bank`
  - `senderMatchesContactName`; `containsIgnoresCase`; `bodyRegexSeesLineBreaksAndTrailingSpaces`
  - `timeRangeCrossesMidnight`: 22:00 to 06:00 matches 23:30 and 05:59, not 06:00; uses `receivedAt`
  - `nestedGroups`: ALL(sender, NONE(body contains "ad")); `disabledRuleIsSkipped`
  - `stopAfterMatchMarksLaterRulesNotReached`; `skippedCodeDoesNotStopLaterRules`
  - `smsRuleIgnoresNotifications`
  - `slowRegexGivesErrorAndOtherRulesStillRun`: pattern `(a+)+$` on 40 `a` plus `!`, result `ERROR` within 2 seconds, second rule `MATCHED`
  - `problemReportsBadPattern`: `problem("(")` is not null, `problem("a+")` is null
  - Codes, true: `Your code is 482913`, `کد ورود شما: ۴۸۲۹۱۳`, `رمز پویا 48291`, `123456 is your verification code`
  - Codes, false: the invented deposit sample `واریز پول\nنام عزیز، 1,500,370 ریال به حساب شما نشست.\nموجودی: 12,345,678 ریال\n۲۰:۰۲\n۱۴۰۵.۱۰.۰۳`, `Your order 482913 has shipped`, `Meeting at 1430`
- [ ] **Step 2:** Run `:core:test`. Expected: FAIL.
- [ ] **Step 3:** Implement. `SafeRegex` runs the match on a daemon thread and stops waiting at the timeout, because Android copies the input and ignores interruptible sequences. After a timeout, that pattern is refused at once for the next 10 minutes, so stuck threads cannot pile up. `OneTimeCode` needs a keyword (code, otp, verification, password, کد, رمز) plus a standalone 4 to 8 digit group, Latin, Persian or Arabic digits, without thousands separators.
- [ ] **Step 4:** Run. Expected: PASS. Commit `feat: rule engine and one-time code detection`.

### Task 3: Retry timing and duplicate matching

**Files:**
- Create in `core/.../core/`: `RetryPolicy.kt`, `SeenMatcher.kt`
- Test: `RetryPolicyTest.kt`, `SeenMatcherTest.kt`

**Interfaces:**

```kotlin
object RetryPolicy { fun delayMs(failedAttempts: Int, serverAskedMs: Long? = null): Long }
enum class Origin { BROADCAST, INBOX }
data class Seen(val key: String, val sentAt: Long, val receivedAt: Long, val byBroadcast: Boolean, val byInbox: Boolean)
data class InboxRow(val sentAt: Long, val receivedAt: Long)
object SeenMatcher {
  fun key(sender: String, body: String): String           // SHA-256 of normalized sender and exact body
  fun matchBroadcast(seen: List<Seen>, sentAt: Long, receivedAt: Long): Seen?   // seen has the same key
  fun matchInbox(seen: List<Seen>, rows: List<InboxRow>): List<Seen?>            // all rows of one scan with that key
}
```

- [ ] **Step 1: Write the failing tests**
  - `doublesFromTenSecondsToOneHour`: attempts 1, 2, 3, 9, 10, 1000 give 10, 20, 40, 2560, 3600, 3600 seconds
  - `serverDelayWinsWhenLonger`: attempt 1 with 30 s gives 30 s; a server delay is capped at 1 hour
  - `inboxCopyOfBroadcastIsMatched`, `broadcastAfterInboxIsMatched`
  - `timesUpToFiveMinutesApartMatch`; `tenMinutesApartIsNew`
  - `twoIdenticalSmsInInboxPairWithTwoEntries`: one entry already `byInbox`, one not; the second row takes the free entry, a third returns null
  - `sameBroadcastTwiceWithSameSentTimeIsMatched`: exact `sentAt` counts as a repeat even when `byBroadcast` is already set
  - `keyIgnoresNumberFormat` (last 8 digits), `keyKeepsTrailingSpaces`
- [ ] **Step 2:** Run. Expected: FAIL. **Step 3:** Implement: prefer an exact `sentAt`, then the nearest free entry within 5 minutes, comparing the smaller of the sent and received differences. Inbox rows of one scan are matched together: exact pairs first for all rows, then the closest pairs first, so no row takes an entry that belongs to another. **Step 4:** Run. Expected: PASS. Commit `feat: retry timing and duplicate matching`.

### Task 4: Destinations, templates, presets and answers

**Files:**
- Create in `core/.../core/`: `Destination.kt`, `Template.kt`, `RequestBuilder.kt`, `Answer.kt`, `Presets.kt`, `Mask.kt`
- Test: one test file for each

**Interfaces:**

```kotlin
sealed interface Auth { data object None : Auth; data class Bearer(val token: String) : Auth
  data class Basic(val user: String, val password: String) : Auth
  data class Hmac(val secret: String, val header: String = "X-Signature") : Auth }
sealed interface Body { data class JsonBody(val template: String) : Body
  data class Form(val fields: List<Pair<String, String>>) : Body; data class Plain(val template: String) : Body }
data class Proxy(val type: ProxyType, val host: String, val port: Int, val user: String?, val password: String?)
enum class ProxyType { HTTP, SOCKS5 }
data class Destination(val id: String, val name: String, val preset: String, val method: String, val url: String,
  val headers: List<Pair<String, String>>, val auth: Auth, val body: Body, val success: String = "200-299",
  val finalFailure: String = "400", val timeoutSec: Int = 30, val proxy: Proxy? = null, val maxText: Int? = null)
data class HttpRequest(val method: String, val url: String, val headers: List<Pair<String, String>>, val body: ByteArray?, val shortened: Boolean)
object RequestBuilder { fun build(d: Destination, textTemplate: String, m: Message, device: String): HttpRequest }
sealed interface Verdict { data object Accepted : Verdict; data class Final(val code: Int) : Verdict
  data class Retry(val code: Int, val afterMs: Long?) : Verdict }
object Answer { fun judge(d: Destination, code: Int, retryAfter: String?, body: String): Verdict }
object Presets { fun webhook(url: String): Destination; fun telegram(token: String, chatId: String): Destination
  fun ntfy(server: String, topic: String): Destination; fun discord(url: String): Destination; fun slack(url: String): Destination }
object Mask { fun url(u: String): String }   // "https://example.com/..." 
```

Variables: `text` (result of the rule's template), `body`, `sender`, `contact`, `sim`, `simSlot`, `sentAt`, `receivedAt` (ISO 8601 with offset), `sentAtMs`, `receivedAtMs`, `id`, `device`, `app`, `title`. Missing values are empty. Unknown names stay as written.

- [ ] **Step 1: Write the failing tests**
  - `defaultWebhookBodyIsExact`: `RequestBuilder` on `Presets.webhook` with body `"a \"b\"\nواریز  "` gives bytes equal to `{"text":"a \"b\"\nواریز  "}` in UTF-8, with `\"` and `\n` escaped as JSON
  - `valuesCannotBreakJson`: a body holding `","x":"` or `{{sender}}` stays plain text inside one string
  - `retryBuildsIdenticalBytes`; `formIsUrlEncoded`; `plainIsRaw`; `variablesInUrlAreEncoded`; `headerValuesDropLineBreaks`
  - `hmacSignsExactBody`: secret `key`, body `The quick brown fox jumps over the lazy dog`, header `sha256=f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8`
  - `longTextIsShortened`: Discord 2000 and Telegram 4096 characters, ends with `...`, `shortened` is true, never splits an emoji; the generic webhook never shortens
  - `telegramSendsPlainText` (no `parse_mode`); `ntfyPostsJsonToServerRoot`
  - `judgeDefaults`: 200 and 204 accepted, 400 final, 301, 401, 404, 429, 500 retry
  - `readsRetryAfterHeaderAndTelegramBody`: header `30`, and `{"parameters":{"retry_after":7}}` gives 7000
  - `maskHidesPathQueryAndUser`: `https://u:p@example.com/secret?k=1` becomes `https://example.com/...`
- [ ] **Step 2:** Run. Expected: FAIL. **Step 3:** Implement. JSON templates are parsed first and variables replaced inside string values, then written with `Json.write`. **Step 4:** Run. Expected: PASS. Commit `feat: destinations, templates and presets`.

### Task 5: Configuration format and setup links

**Files:**
- Create in `core/.../core/`: `Config.kt`, `SetupLink.kt`
- Test: `ConfigTest.kt`, `SetupLinkTest.kt`
- Create: `docs/setup-link.md` (the public format, with one worked example)

**Interfaces:**

```kotlin
data class Config(val destinations: List<Destination>, val rules: List<Rule>)
object ConfigCodec { fun toJson(c: Config, includeSecrets: Boolean): Map<String, Any?>; fun fromJson(v: Any?): Config
  fun destinationToJson(d: Destination): String; fun destinationFromJson(s: String): Destination
  fun ruleToJson(r: Rule): String; fun ruleFromJson(s: String): Rule }
object SetupLink { fun encode(c: Config, base: String): String; fun decode(link: String): Config
  fun merge(current: Config, incoming: Config): Config }
class SetupLinkException(val reason: Reason) : Exception()
enum class Reason { NOT_A_LINK, NEWER_VERSION, DAMAGED, TOO_LARGE, INVALID }
```

- [ ] **Step 1: Write the failing tests**
  - `roundTripKeepsEverything`, with every condition, auth and body type; `unknownFieldsAreIgnored`; `missingOptionalFieldsUseDefaults`
  - `withoutSecretsLeavesThemOut`: no URL path, token, password, HMAC secret, header value or proxy password in the output
  - `acceptsWebAndAppLinks`: `https://t3st3st3r0n.github.io/sms-router/setup#v1.X` and `smsrouter://setup/v1.X`
  - `refusesVersion2` gives `NEWER_VERSION`; `refusesOver64KbUnpacked` gives `TOO_LARGE` without unpacking it all; `refusesDamagedData`
  - `refusesBadContent`: non-http address, broken regex, or a rule pointing at a missing destination gives `INVALID`
  - `mergeAddsWithNewIds`: existing items are untouched and rule links follow the new ids
- [ ] **Step 2:** Run. Expected: FAIL. **Step 3:** Implement: JSON, raw deflate, base64url without padding. **Step 4:** Run. Expected: PASS. Commit `feat: configuration format and setup links`.

### Task 6: Storage and secrets

**Files:**
- Create in `app/src/main/kotlin/P/data/`: `Db.kt`, `Secrets.kt`, `ConfigStore.kt`, `MessageStore.kt`, `Settings.kt`
- Create: `app/src/main/res/xml/backup_rules.xml`, `data_extraction_rules.xml` (exclude everything), `.github/workflows/emulator.yml`
- Test: `app/src/androidTest/kotlin/P/data/ConfigStoreTest.kt`, `MessageStoreTest.kt`

**Interfaces:**

```kotlin
class Secrets { fun seal(plain: String): ByteArray; fun open(sealed: ByteArray): String? }  // AES-GCM, Keystore; null if key lost
class ConfigStore(db: Db, secrets: Secrets) { fun load(): Config; fun lostDestinationIds(): List<String>
  fun saveRule(r: Rule); fun saveDestination(d: Destination); fun deleteRule(id: String); fun deleteDestination(id: String); fun reorderRules(ids: List<String>) }
data class Delivery(val id: Long, val message: Message, val ruleId: String, val textTemplate: String, val destinationId: String,
  val state: State, val attempts: Int, val nextAt: Long, val createdAt: Long, val lastResult: String?)
enum class State { WAITING, SENT, FAILED }
class MessageStore(db: Db) {
  fun acceptBroadcast(m: Message): Boolean             // one transaction; false when already seen
  fun acceptInbox(rows: List<Message>): Int            // whole scan in one transaction; how many were new; claims one database row per match
  fun unevaluated(): List<Message>
  fun finishEvaluation(messageId: String, results: List<RuleResult>)  // adds deliveries and log lines
  fun due(now: Long): List<Delivery>; fun nextAt(): Long?; fun counts(): Counts
  fun markSent(id: Long, note: String?); fun markFailed(id: Long, note: String); fun markRetry(id: Long, at: Long, note: String)
  fun postpone(destinationId: String, at: Long); fun sendAgain(id: Long); fun log(limit: Int): List<LogLine>; fun prune(now: Long, keepSentDays: Int) }
data class Counts(val waiting: Int, val failed: Int, val oldestWaitingAt: Long?, val lastSentAt: Long?, val lastReceivedAt: Long?)
data class LogLine(val at: Long, val kind: String, val sender: String, val detail: String, val deliveryId: Long?)
object Settings { /* SharedPreferences: forwardingSince, lastInboxCheck, keepAlive, keepSentDays = 7, silenceHours, heartbeatMinutes, updateSeen */ }
```

- [ ] **Step 1: Write the failing tests**
  - `acceptedMessageSurvivesReopen`; `sameMessageFromInboxIsRefused`; `parallelAcceptStoresOne` (8 threads); `twoEqualEntriesAreClaimedSeparately`
  - `unmatchedBodyIsErased`: after evaluation with no match, the body text is nowhere in the database file, but the key remains
  - `deliveriesPerDestination`: 2 rules with 2 destinations give 4 deliveries; the same rule and destination never twice
  - `addressAndTokenAreNotReadableInDatabaseFile`
  - `lostKeyKeepsDeliveries`: delete the Keystore key, reopen; `lostDestinationIds` lists it, no crash, deliveries still `WAITING`
  - `pruneNeverTouchesWaitingOrFailed`; `sendAgainResetsAttempts`
- [ ] **Step 2:** `emulator.yml` runs `:app:connectedDebugAndroidTest` on API 26, 31, 34 and 36, plus 37 as a non-blocking job. Push. Expected: FAIL.
- [ ] **Step 3:** Implement: WAL mode, `synchronous=FULL` because a message must survive a power cut, and `secure_delete=ON`. Turning on the first rule sets `forwardingSince`. **Step 4:** Push. Expected: PASS. Commit `feat: storage and encrypted destinations`.

### Task 7: Catching SMS

**Files:**
- Create in `app/.../receive/`: `SmsReceiver.kt`, `InboxScanner.kt`, `InboxJobs.kt`, `SystemEventReceiver.kt`, `Lookup.kt` (contact and SIM names)
- Modify: `AndroidManifest.xml`
- Test: `androidTest/.../receive/InboxScannerTest.kt`, `SmsReceiverTest.kt`; create `scripts/e2e.sh`, `scripts/fake_server.py`, `app/src/debug/kotlin/P/DebugReceiver.kt`

**Interfaces:**
- Consumes: `MessageStore.acceptBroadcast`, `MessageStore.acceptInbox`, `Settings`.
- Produces: `class InboxScanner(resolver, store, settings) { fun scan(now: Long): Int }`; `object InboxJobs { fun scheduleAll(c: Context) }`; `object Pipeline { fun kick(c: Context, waitMs: Long = 0) }`, a stub here that Task 8 fills.

- [ ] **Step 1: Write the failing tests**
  - `joinsPartsInOrder`: three PDUs become one body; `keepsTrailingSpacesFromPdu`
  - `scanFindsMissedOnce`: two inserted rows give 2, a second scan gives 0 (the test makes itself the default SMS app through `cmd role`)
  - `scanIgnoresBeforeForwardingSince`; `scanFindsRowThatAppearsLateWithOldDate`; `scanWithoutPermissionReturnsZeroAndDoesNotMoveLastCheck`
  - `scripts/e2e.sh`: configure through `DebugReceiver`, `adb emu sms send`, and expect the exact text at the fake server on `10.0.2.2` within 15 seconds; repeat after `am kill`, and after a reboot
- [ ] **Step 2:** Push. Expected: FAIL.
- [ ] **Step 3:** Implement. The receiver stores first, schedules the sending job, then kicks the pipeline with `goAsync` and finishes within 8 seconds. `InboxJobs` has a content-trigger job on `content://sms` that schedules itself again after each run, and an hourly job **without** a network condition. Both scan and kick. `SystemEventReceiver` handles boot and app update. The scan window starts at the older of 3 days ago and `lastInboxCheck`, never before `forwardingSince`.
- [ ] **Step 4:** Push. Expected: PASS except the arrival checks in `e2e.sh`, which Task 8 turns on. Commit `feat: receive SMS and catch missed ones`.

### Task 8: Sending

**Files:**
- Create in `app/.../send/`: `HttpSender.kt`, `Pipeline.kt`, `SendJob.kt`
- Test: `androidTest/.../send/HttpSenderTest.kt`, `PipelineTest.kt`, `TinyServer.kt` (ServerSocket)

**Interfaces:**

```kotlin
sealed interface SendResult { data class Answered(val code: Int, val retryAfter: String?, val body: String) : SendResult
  data class NoAnswer(val kind: Problem) : SendResult }
enum class Problem { OFFLINE, DNS, REFUSED, TIMEOUT, CERTIFICATE, PROXY, OTHER }
class HttpSender { fun send(r: HttpRequest, timeoutSec: Int, proxy: Proxy?): SendResult }
object Pipeline { fun kick(c: Context, waitMs: Long = 0); fun runNow(c: Context): RunSummary }
data class RunSummary(val sent: Int, val failed: Int, val waiting: Int)
```

- [ ] **Step 1: Write the failing tests**
  - `sendsExactBytesAndHeaders`; `readsAtMost64KbOfAnswer`
  - `followsOnlySameHost307And308`: another host, 301 and 302 come back as answers and are retried
  - `usesHttpAndSocks5Proxy`, with and without a password; the SOCKS5 server receives the host name, not an address
  - `wrongClockGivesCertificateProblem`: a certificate that is not valid yet gives `CERTIFICATE`, state stays `WAITING`
  - `retriesUntilAccepted`: 500, 500, 200 gives one `SENT` with 2 failed attempts; `status400IsFinal`
  - `deadServerDoesNotDelayOther`; `noAnswerPostponesWholeDestination`: 50 waiting messages cause 1 connection, not 50
  - `serverErrorOnOneMessageDoesNotStopTheNext`; `offlineDoesNotCountAsAttempt`
  - `editedDestinationIsUsedForWaiting`; `parallelKicksSendOnce`
- [ ] **Step 2:** Push. Expected: FAIL.
- [ ] **Step 3:** Implement: one runner at a time per process, destinations in parallel (at most 4), oldest message first. Proxy passwords go through one `Authenticator` that answers only for the configured proxy host and port. After each run, schedule one `SendJob` for `MessageStore.nextAt()`.
- [ ] **Step 4:** Turn on the arrival checks in `e2e.sh`. Push. Expected: PASS. Commit `feat: send with retries`.

### Task 9: Surviving bad networks and vendor phones

**Files:**
- Create: `app/.../send/KeepAliveService.kt`
- Modify: `SendJob.kt`, `AndroidManifest.xml` (`specialUse` with its explanation property), `scripts/e2e.sh`
- Test: `androidTest/.../send/SendJobTest.kt`, `KeepAliveTest.kt`

**Interfaces:**
- Produces: `object KeepAlive { fun apply(c: Context); fun hideNotificationIntent(c: Context): Intent }`; `SendJob.networkRequest(): NetworkRequest`. Notification channels: `running` (minimum importance) and `problems` (high).

- [ ] **Step 1: Write the failing tests**
  - `jobAcceptsUnvalidatedNetwork`: on API 28+, the request needs `INTERNET` and does not contain `VALIDATED`; below 28 the job has no network condition
  - `e2e.sh`: offline for 3 SMS, then online, all 3 arrive once each; the same with a network that Android marks as not validated (captive portal addresses pointed at a dead host), at the latest through the hourly job, forced with `cmd jobscheduler run -f`
  - `switchStartsAndStopsService`; `serviceRunsWithChannelBlocked`; `problemAlertsStillShowWhenRunningChannelIsBlocked`; `serviceReturnsAfterReboot`
- [ ] **Step 2:** Push. Expected: FAIL. **Step 3:** Implement. The send job is expedited on API 31+ when it has no delay. While it runs, the service also watches the network and kicks the pipeline when one appears. If Android refuses to start the service, record it for Task 10 and never crash. **Step 4:** Push. Expected: PASS. Commit `feat: always running switch and unvalidated networks`.

### Task 10: Alerts and "I am alive"

**Files:**
- Create in `app/.../health/`: `Health.kt`, `Alerts.kt`, `HeartbeatJob.kt`
- Modify: `app/.../receive/InboxJobs.kt`
- Test: `androidTest/.../health/HealthTest.kt`, `androidTest/.../receive/InboxJobTest.kt`

**Interfaces:**

```kotlin
enum class Trouble { SMS_PERMISSION, BATTERY_LIMITS, STUCK, FINAL_FAILURE, NO_SMS, DESTINATION_LOST, RULE_ERROR, SERVICE_REFUSED, NOTIFICATION_ACCESS }
data class HealthState(val troubles: Map<Trouble, String>)   // detail without secrets
object Health { fun check(c: Context, now: Long): HealthState }
object Alerts { fun update(c: Context, s: HealthState) }
```

- [ ] **Step 1: Write the failing tests**
  - `hourlyJobPrunesOnlyExpiredSentMessages`: run the hourly job offline with a custom retention period. Check that expired sent texts are erased and recent sent, waiting, failed and unevaluated texts survive, including messages awaiting a rule recheck. A failed scan must not prevent cleanup, and a cleanup failure must not block sending.
  - `stuckAfter30Minutes`: 29 minutes no, 31 yes; `certificateProblemMentionsClock`
  - `alertIsShownOnceAndRemovedWhenSolved`; `revokedPermissionIsReported`; `noSmsOnlyWhenEnabled`
  - `reminderOnlyWhenNotExempt`: battery limits on and the app not opened for 5 days no, 6 days yes; never when battery is unrestricted
  - `alertNeverContainsBodyOrFullAddress`; `heartbeatSendsCountsOnly`: `{"app":"sms-router","version":..,"waiting":..,"failed":..,"lastReceivedAt":..}`, and nothing is sent when it is off
- [ ] **Step 2:** Push. Expected: FAIL. **Step 3:** Implement. Call `MessageStore.prune(now, Settings.keepSentDays)` from the hourly inbox job even when inbox permission is missing. Keep cleanup independent of sending and report any failure. Health is checked after every pipeline run and by the hourly job, and `SendJob` also wakes at the 30 minute mark of the oldest waiting message. **Step 4:** Push. Expected: PASS. Commit `feat: problem alerts and heartbeat`.

### Task 11: Notifications as a source

**Files:**
- Create: `app/.../receive/NotificationCatcher.kt`
- Test: `androidTest/.../receive/NotificationCatcherTest.kt`

**Interfaces:**
- Produces: `NotificationCatcher.toMessage(sbn): Message?`. `sender` is the app's label, `app` its package, `body` the big text or else the text.

- [ ] **Step 1: Write the failing tests:** `offByDefault`: the component is disabled until a notification rule exists; `onlyAppsNamedInRules`; `sameTextUpdateIsIgnored`; `changedTextIsNew`; `ignoresOngoingGroupSummariesAndOwn`; `emptyTextIsIgnored`.
- [ ] **Step 2:** Push. Expected: FAIL. **Step 3:** Implement. Notification rules must name at least one app. **Step 4:** Push. Expected: PASS. Commit `feat: optional notification forwarding`.

### Task 12: Screens for daily use

**Files:**
- Create in `app/.../ui/`: `HomeActivity.kt`, `RulesActivity.kt`, `RuleEditActivity.kt`, `RuleTestActivity.kt`, `DestinationsActivity.kt`, `DestinationEditActivity.kt`, `LogActivity.kt`, `SettingsActivity.kt`, their layouts, `values*/strings.xml`, light and dark themes, launcher icon
- Test: `androidTest/.../ui/ScreensTest.kt`

**Interfaces:**
- Consumes: `ConfigStore`, `MessageStore`, `RuleEngine`, `Presets`, `Pipeline`, `Health`.
- Produces: `DestinationEditActivity.test(d: Destination): SendResult`, which sends the marked sample `SMS Router test message`.

- [ ] **Step 1: Write the failing tests**
  - `createDestinationAndRuleThenHomeShowsWorking`; `brokenRegexCannotBeSaved`; `plainHttpShowsWarning`
  - `testButtonShowsRealStatusAndAnswer`; `savedAddressIsMaskedUntilRevealed`; revealed screens use `FLAG_SECURE`
  - `ruleTestShowsDecidingCondition`, on typed text and on a past SMS; `failedDeliveryCanBeSentAgain`
  - `deletingDestinationWithWaitingMessagesAsksFirst`, with the count
  - `everyStringExistsInPersian` and `layoutIsRightToLeftInPersian`; screenshots of every screen in both languages, light and dark, are uploaded as CI artifacts
- [ ] **Step 2:** Push. Expected: FAIL. **Step 3:** Implement with platform views and the Material platform themes. A new rule starts with an ALL group; nested groups are edited on their own screen. Show the owner the screenshots before going on. **Step 4:** Push. Expected: PASS. Commit `feat: main screens`.

### Task 13: Setup guide, links and export

**Files:**
- Create in `app/.../ui/`: `SetupActivity.kt`, `ImportActivity.kt`, `VendorHelp.kt`; `site/setup/index.html`
- Test: `androidTest/.../ui/SetupTest.kt`, `ImportTest.kt`

**Interfaces:**
- Consumes: `SetupLink`, `Health`. Produces: `VendorHelp.steps(manufacturer: String): VendorSteps(textRes: Int, intents: List<Intent>)`.

- [ ] **Step 1: Write the failing tests**
  - `eachStepTurnsGreenWhenDone`; `restrictedSettingsHelpAppearsAfterRefusal`; `missingVendorScreenFallsBackToAppInfo` (no crash)
  - `linkShowsRulesAndHostBeforeSaving`; `cancelSavesNothing`; `importKeepsExistingRules`; one message for each `Reason`
  - `importWarnsWhenEverythingIsForwardedOrCodesAreIncluded`; `exportWithoutSecretsByDefault`
- [ ] **Step 2:** Push. Expected: FAIL. **Step 3:** Implement. The setup page is static, loads nothing from elsewhere, never sends the part after `#`, and offers "Open in SMS Router" and "Get the app". **Step 4:** Push. Expected: PASS. Commit `feat: guided setup and setup links`.

### Task 14: Release

**Files:**
- Create: `.github/workflows/release.yml`, `scripts/measure.sh`, `docs/releasing.md`, `CHANGELOG.md`; `app/.../ui/UpdateCheck.kt`
- Modify: `README.md` (English) and create `README.fa.md`

- [ ] **Step 1:** Write `releasing.md`: how the owner creates the signing key, keeps two backups outside GitHub, and stores the CI copy as a secret in a protected environment. The key is never printed or committed.
- [ ] **Step 2:** `release.yml` runs on a `v*` tag: all tests, signed APK, `apksigner verify`, SHA-256 file, draft release. Expected: a draft with an APK and its checksum. The owner publishes it.
- [ ] **Step 3:** Test `updateCheckRunsOnlyOnTap`, and an update from the previous APK with waiting messages keeps them. Expected: PASS.
- [ ] **Step 4:** `measure.sh` reports APK size, idle memory with the switch off and on, and wake-ups per day. Put real numbers in the README. If the APK is over 2 MB, find out why before release.
- [ ] **Step 5:** README: what it does, install steps with the Play Protect block and turning scanning back on, limits (locked after reboot, force stop, RCS, codes on Android 15 and 17), webhook format, setup links, privacy, building.
- [ ] **Step 6: Real phones, with the owner:** one Xiaomi and one Samsung at least, on the switch-off setting, idle for 9 days, with a test SMS daily. Expected: every SMS arrives, or an alert explains why. Write the results in `docs/phones.md`.
- [ ] **Step 7:** With the owner's yes: public repository, Pages, release `v1.0.0`.
