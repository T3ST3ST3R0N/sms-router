package io.github.t3st3st3r0n.smsrouter.core

import io.github.t3st3st3r0n.smsrouter.core.Condition.FromApp
import io.github.t3st3st3r0n.smsrouter.core.Condition.Group
import io.github.t3st3st3r0n.smsrouter.core.Condition.Mode
import io.github.t3st3st3r0n.smsrouter.core.Condition.SimSlot
import io.github.t3st3st3r0n.smsrouter.core.Condition.TimeOfDay
import org.junit.Assert.assertEquals
import org.junit.Test

class ConfigCheckTest {
    private val good = SampleConfig.open
    private val app = FromApp("com.example.app")
    private val none = emptyList<Problem>()

    private fun rule(c: Condition, source: Source = Source.SMS) = Rule("r1", "R", true, source, c, listOf("d1"))
    private fun check(c: Condition, source: Source = Source.SMS) = ConfigCheck.rule(rule(c, source), setOf("d1"))
    private fun nested(groups: Int): Condition = (2..groups).fold(Group(Mode.ALL, emptyList())) { c, _ -> Group(Mode.ALL, listOf(c)) }
    private fun assertOnly(where: String, kind: ProblemKind, d: Destination) =
        assertEquals("$where $kind", listOf(Problem(where, kind)), ConfigCheck.destination(d))

    @Test fun goodConfigHasNoProblems() = assertEquals(none, ConfigCheck.config(SampleConfig.config))

    @Test fun addresses() {
        val fine = listOf(
            "http://localhost", "HTTPS://example.com:65535/a?b#c", "https://[2001:db8::1]:1/", "http://my_server:8080/",
            "https://نمونه.example/", "https://user:pass@example.com/{{sender}}", "https://example.com/?chat_id=%40name",
            "https://[::]/", "https://[1:2:3:4:5:6:7:8]/", "https://[1::8]/",
        )
        for (u in fine) assertEquals(u, none, ConfigCheck.destination(good.copy(url = u)))
        val bad = listOf(
            "", "example.com", "ftp://example.com/", "file:///a", "javascript:alert(1)", "https://", "https:///a", "https://?a",
            "https://user@/", "https://./", "https://{{sender}}/", "https://example.com:0/", "https://example.com:65536/",
            "https://example.com:/", "https://example.com\\@example.org/", " https://example.com/", "https://example.com/ ",
            "https://example.com/a b", "https://example.com/\r\nX: y", "https://example.com/\u0000",
            "https://example.com/?chat_id=@name", "https://bob:12/secret@example.com/", "https://[abc]/", "https://[:]/",
            "https://[1:2]/", "https://[1::2::3]/", "https://[12345::]/", "https://[1:2:3:4:5:6:7:8:9]/", "https://[:1::]/",
            "https://[1:2:3:4:5:6:7::8]/", "https://[1.2.3.4]/", "https://[]/",
        )
        for (u in bad) assertOnly("url", ProblemKind.BAD_ADDRESS, good.copy(url = u))
    }

    @Test fun methods() {
        for (m in listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")) {
            assertEquals(m, none, ConfigCheck.destination(good.copy(method = m)))
        }
        for (m in listOf("", "post", "CONNECT", "POST ", "GET / HTTP/1.1\r\n")) {
            assertOnly("method", ProblemKind.BAD_METHOD, good.copy(method = m))
        }
    }

    @Test fun headerNames() {
        for (name in listOf("", " ", "X Key", "X-Key:", "X\r\nY", "نام")) {
            assertOnly("headers[1].name", ProblemKind.BAD_HEADER_NAME, good.copy(headers = listOf("X-A" to "", name to "")))
            assertOnly("auth.header", ProblemKind.BAD_HEADER_NAME, good.copy(auth = Auth.Hmac("fake", name)))
        }
    }

    @Test fun otherDestinationFields() {
        assertOnly("body.template", ProblemKind.BAD_BODY_JSON, good.copy(body = Body.JsonBody("{{text}}")))
        assertOnly("success", ProblemKind.BAD_CODE_LIST, good.copy(success = "2xx"))
        assertOnly("finalFailure", ProblemKind.BAD_CODE_LIST, good.copy(finalFailure = ""))
        for (t in listOf(1, 120)) assertEquals(none, ConfigCheck.destination(good.copy(timeoutSec = t)))
        for (t in listOf(0, 121, -1)) assertOnly("timeoutSec", ProblemKind.BAD_TIMEOUT, good.copy(timeoutSec = t))
        assertEquals(none, ConfigCheck.destination(good.copy(maxText = 1)))
        for (n in listOf(0, -1)) assertOnly("maxText", ProblemKind.BAD_MAX_TEXT, good.copy(maxText = n))
    }

    @Test fun proxies() {
        fun proxy(host: String, port: Int) = good.copy(proxy = Proxy(ProxyType.HTTP, host, port, null, null))
        val fine = listOf("a", "my_proxy.example", "نمونه.example", "192.0.2.1", "::1", "[::1]", "2001:db8::1")
        for (h in fine) assertEquals(h, none, ConfigCheck.destination(proxy(h, 65535)))
        val bad = listOf(
            "", " ", "http://a", "a b", "user@a", "a\n", ".", "a:1", "a/b", "a%", "{{sender}}", "[abc]", "[::1", "::1]", "1:2",
            "::ffff:192.0.2.1", "a\u200bb", "a\u200cb", "a\u200d", "\u2060a", "\ufeffa",
        )
        for (h in bad) assertOnly("proxy.host", ProblemKind.BAD_PROXY, proxy(h, 1))
        for (p in listOf(0, 65536, -1)) assertOnly("proxy.port", ProblemKind.BAD_PROXY, proxy("a", p))
    }

    @Test fun packageNames() {
        for (p in listOf("com.example.app", "android", "com.Example_2.app")) assertEquals(p, none, check(FromApp(p)))
        val bad = listOf("", " ", "com.example app", "com.example-app", "com/example", "com.ex\u0430mple", "com.example.\u06f1") +
            "\u200b\u200c\u200d\u2060\ufeff\u00ad".map { "com.example$it.app" }
        for (p in bad) assertEquals(p, listOf(Problem("condition.package", ProblemKind.BAD_PACKAGE)), check(FromApp(p)))
    }

    @Test fun presets() {
        for (p in listOf("webhook", "telegram", "ntfy", "discord", "slack")) {
            assertEquals(p, none, ConfigCheck.destination(good.copy(preset = p)))
        }
        for (p in listOf("", "Slak", "Slack", "slack ")) assertOnly("preset", ProblemKind.BAD_PRESET, good.copy(preset = p))
    }

    @Test fun textThatMisleadsTheReviewIsRefused() {
        val hidden = "\u0000\n\r\t\u001b\u007f\u0085\u2028\u2029\u061c\u200e\u200f\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069"
        for (c in hidden) {
            val code = c.code.toString(16)
            val text = "a${c}b"
            assertOnly("name", ProblemKind.BAD_NAME, good.copy(name = text))
            assertOnly("url", ProblemKind.BAD_ADDRESS, good.copy(url = "https://example.com/$text"))
            assertOnly("proxy.host", ProblemKind.BAD_PROXY, good.copy(proxy = Proxy(ProxyType.HTTP, text, 1, null, null)))
            assertOnly("headers[0].name", ProblemKind.BAD_HEADER_NAME, good.copy(headers = listOf(text to "")))
            assertEquals(code, listOf(Problem("condition.package", ProblemKind.BAD_PACKAGE)), check(FromApp(text)))
            assertEquals(
                code, listOf(Problem("name", ProblemKind.BAD_NAME)), ConfigCheck.rule(rule(app).copy(name = text), setOf("d1")),
            )
            val free = good.copy(headers = listOf("X-A" to text), body = Body.Plain(text))
            assertEquals(code, none, ConfigCheck.destination(free))
            assertEquals(code, none, check(Condition.Body(TextOp.CONTAINS, text)))
        }
    }

    @Test fun namesAndIdsAreNotBlank() {
        for (name in listOf("", " ", "\u00a0", "\u200b", "\u200c\u200d")) {
            assertOnly("name", ProblemKind.BAD_NAME, good.copy(name = name))
            assertEquals(
                listOf(Problem("name", ProblemKind.BAD_NAME)), ConfigCheck.rule(rule(app).copy(name = name), setOf("d1")),
            )
        }
        assertEquals(none, ConfigCheck.destination(good.copy(name = "می\u200cخواهم \u200d")))
        assertOnly("id", ProblemKind.BAD_ID, good.copy(id = " "))
        assertEquals(listOf(Problem("id", ProblemKind.BAD_ID)), ConfigCheck.rule(rule(app).copy(id = ""), setOf("d1")))
    }

    /** Every pattern here is also broken, so a BAD_REGEX problem would show that it was compiled. */
    @Test fun limitsAreCheckedBeforeAnyPatternIsCompiled() {
        val broken = Condition.Body(TextOp.REGEX, "(")
        val text = Condition.Body(TextOp.CONTAINS, "a")
        fun rules(count: Int, c: Condition) = List(count) { rule(c).copy(id = "r$it") }
        fun destinations(count: Int) = List(count) { good.copy(id = "d$it") }
        fun any(count: Int, c: Condition) = Group(Mode.ANY, List(count) { c })
        fun kinds(d: List<Destination>, r: List<Rule>) = ConfigCheck.config(Config(d, r)).map { it.where to it.kind }

        assertEquals(emptyList<Any>(), kinds(destinations(50), rules(100, text)))
        assertEquals(listOf("destinations" to ProblemKind.TOO_MANY_DESTINATIONS), kinds(destinations(51), rules(1, broken)))
        assertEquals(listOf("rules" to ProblemKind.TOO_MANY_RULES), kinds(destinations(2), rules(100, text) + rule(broken)))

        // The groups count too: 2 * (1 + 249) is the limit.
        assertEquals(emptyList<Any>(), kinds(destinations(2), rules(2, any(249, text))))
        assertEquals(
            listOf("rules" to ProblemKind.TOO_MANY_CONDITIONS),
            kinds(destinations(2), rules(2, any(249, text)) + rule(broken)),
        )
        val fine = Condition.Sender(TextOp.REGEX, "a")
        assertEquals(emptyList<Any>(), kinds(destinations(2), rules(2, any(25, fine))))
        assertEquals(
            listOf("rules" to ProblemKind.TOO_MANY_REGEXES), kinds(destinations(2), rules(2, any(25, fine)) + rule(broken)),
        )

        val long = Condition.Body(TextOp.REGEX, "(".repeat(1001))
        assertEquals(none, check(Condition.Body(TextOp.REGEX, "a".repeat(1000))))
        assertEquals(none, check(Condition.Body(TextOp.CONTAINS, "a".repeat(1001))))
        assertEquals(
            listOf("rules[1].condition.items[0].value" to ProblemKind.REGEX_TOO_LONG),
            kinds(destinations(2), listOf(rule(broken), rule(any(1, long)).copy(id = "r2"))),
        )

        assertEquals(listOf(Problem("condition", ProblemKind.TOO_MANY_CONDITIONS)), check(any(500, text)))
        assertEquals(listOf(Problem("condition", ProblemKind.TOO_MANY_REGEXES)), check(any(51, broken)))
        assertEquals(
            listOf(Problem("condition.items[1].value", ProblemKind.REGEX_TOO_LONG)), check(Group(Mode.ANY, listOf(broken, long))),
        )
    }

    @Test fun conditions() {
        val bad = listOf(
            Condition.Body(TextOp.REGEX, "("), app, Condition.Sender(TextOp.REGEX, "["), SimSlot(-1), SimSlot(4),
            TimeOfDay(-1, 0), TimeOfDay(0, 1440), Condition.Body(TextOp.EXACT, "("), SimSlot(0), SimSlot(3), TimeOfDay(0, 1439),
        )
        assertEquals(
            listOf(
                Problem("condition.items[0].value", ProblemKind.BAD_REGEX),
                Problem("condition.items[2].value", ProblemKind.BAD_REGEX),
                Problem("condition.items[3].slot", ProblemKind.BAD_SIM_SLOT),
                Problem("condition.items[4].slot", ProblemKind.BAD_SIM_SLOT),
                Problem("condition.items[5].fromMinute", ProblemKind.BAD_TIME),
                Problem("condition.items[6].toMinute", ProblemKind.BAD_TIME),
            ),
            check(Group(Mode.ANY, bad)),
        )
    }

    @Test fun groupsNestAtMostFiveDeep() {
        assertEquals(none, check(nested(5)))
        val deep = Problem("condition" + ".items[0]".repeat(5), ProblemKind.TOO_DEEP)
        assertEquals(listOf(deep), check(nested(6)))
        assertEquals(listOf(deep), check(nested(1000)))
    }

    @Test fun notificationRulesMustAlwaysBeLimitedToAnApp() {
        val text = Condition.Body(TextOp.CONTAINS, "a")
        val limited = listOf(
            app, Group(Mode.ALL, listOf(text, app)), Group(Mode.ANY, listOf(app, FromApp("com.example.other"))),
            Group(Mode.ANY, listOf(app, Group(Mode.ALL, listOf(app, text)))),
            Group(Mode.ALL, listOf(text, Group(Mode.ANY, listOf(app)))),
        )
        for (c in limited) assertEquals(none, check(c, Source.NOTIFICATION))
        val open = listOf(
            text, Group(Mode.ALL, emptyList()), Group(Mode.ANY, emptyList()), Group(Mode.ANY, listOf(app, text)),
            Group(Mode.NONE, listOf(app)), Group(Mode.NONE, listOf(Group(Mode.NONE, listOf(app)))),
        )
        for (c in open) {
            assertEquals(listOf(Problem("condition", ProblemKind.NO_APP)), check(c, Source.NOTIFICATION))
            assertEquals(none, check(c))
        }
        assertEquals(
            listOf(Problem("condition", ProblemKind.NO_APP), Problem("condition.package", ProblemKind.BAD_PACKAGE)),
            check(FromApp(" "), Source.NOTIFICATION),
        )
    }

    @Test fun ruleDestinations() {
        val r = rule(app)
        assertEquals(
            listOf(Problem("destinationIds", ProblemKind.NO_DESTINATION)),
            ConfigCheck.rule(r.copy(destinationIds = emptyList()), setOf("d1")),
        )
        assertEquals(
            listOf(Problem("destinationIds[1]", ProblemKind.MISSING_DESTINATION), Problem("destinationIds[2]", ProblemKind.DUPLICATE_ID)),
            ConfigCheck.rule(r.copy(destinationIds = listOf("d1", "d2", "d1")), setOf("d1")),
        )
    }

    @Test fun configNamesTheItemButNotItsContent() {
        val hidden = "fake-secret"
        val c = Config(
            listOf(good.copy(id = hidden), good.copy(id = hidden, url = hidden)),
            listOf(rule(app), rule(Condition.Body(TextOp.REGEX, "$hidden("))),
        )
        val problems = ConfigCheck.config(c)
        assertEquals(
            setOf(
                Problem("destinations[1].id", ProblemKind.DUPLICATE_ID),
                Problem("destinations[1].url", ProblemKind.BAD_ADDRESS),
                Problem("rules[0].destinationIds[0]", ProblemKind.MISSING_DESTINATION),
                Problem("rules[1].id", ProblemKind.DUPLICATE_ID),
                Problem("rules[1].destinationIds[0]", ProblemKind.MISSING_DESTINATION),
                Problem("rules[1].condition.value", ProblemKind.BAD_REGEX),
            ),
            problems.toSet(),
        )
        assertEquals(6, problems.size)
    }
}
