package io.github.t3st3st3r0n.smsrouter.core

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetsTest {
    private val telegram = Presets.telegram("0000:fake-token", "@example")
    private val ntfy = Presets.ntfy("https://ntfy.example.com", "fake-topic")
    private val discord = Presets.discord("https://discord.example.com/fake")
    private val slack = Presets.slack("https://slack.example.com/fake")
    private val webhook = Presets.webhook("https://example.com/hook")

    private fun build(d: Destination, body: String, textTemplate: String = "{{body}}") = RequestBuilder.build(
        d, textTemplate, Message("m1", Source.SMS, "A&B", null, body, null, 0, 0), "Phone", ZoneOffset.UTC,
    )

    private fun json(r: HttpRequest) = Json.parse(String(r.body!!)) as Map<*, *>

    @Test fun telegramSendsPlainText() {
        val r = build(telegram, "*hi* <b>")
        assertEquals("https://api.telegram.org/bot0000:fake-token/sendMessage", r.url)
        val expected = mapOf(
            "chat_id" to "@example",
            "text" to "*hi* <b>",
            "link_preview_options" to mapOf("is_disabled" to true),
        )
        assertEquals(expected, json(r))
    }

    @Test fun ntfyPostsJsonToServerRoot() {
        for (server in listOf("https://ntfy.example.com", "https://ntfy.example.com/")) {
            val r = build(Presets.ntfy(server, "fake-topic"), "hi")
            assertEquals("https://ntfy.example.com/", r.url)
            assertEquals(mapOf("topic" to "fake-topic", "message" to "hi"), json(r))
        }
    }

    @Test fun discordMentionsNobody() {
        val r = build(discord, "@everyone <@1>")
        assertEquals(mapOf("content" to "@everyone <@1>", "allowed_mentions" to mapOf("parse" to emptyList<Any>())), json(r))
    }

    @Test fun discordReportsUnsavedMessages() {
        val hook = "https://discord.example.com/fake"
        val expected = mapOf(
            hook to "$hook?wait=true",
            "$hook?" to "$hook?wait=true",
            "$hook?thread_id=1" to "$hook?thread_id=1&wait=true",
            "$hook?wait=false" to "$hook?wait=true",
            "$hook?wait=false&thread_id=1&wait" to "$hook?thread_id=1&wait=true",
            "$hook?await=1" to "$hook?await=1&wait=true",
            "$hook#fragment" to "$hook?wait=true#fragment",
            "$hook?thread_id=1#a?wait=false" to "$hook?thread_id=1&wait=true#a?wait=false",
        )
        assertEquals(expected, expected.mapValues { build(Presets.discord(it.key), "hi").url })
    }

    @Test fun webhookTrimsPastedValues() = assertEquals(webhook, Presets.webhook(" https://example.com/hook\r\n"))

    @Test fun telegramTrimsPastedValues() = assertEquals(telegram, Presets.telegram(" 0000:fake-token\n", "\t@example "))

    @Test fun ntfyTrimsPastedValues() = assertEquals(ntfy, Presets.ntfy(" https://ntfy.example.com/ \n", " fake-topic\n"))

    @Test fun discordTrimsPastedValues() = assertEquals(discord, Presets.discord(" https://discord.example.com/fake\n"))

    @Test fun slackTrimsPastedValues() = assertEquals(slack, Presets.slack(" https://slack.example.com/fake\n"))

    @Test fun slackEscapesControlCharactersOnce() {
        val r = build(slack, "<!channel> &amp;", "{{sender}}: {{body}}")
        assertEquals(mapOf("text" to "A&amp;B: &lt;!channel&gt; &amp;amp;"), json(r))
    }

    @Test fun slackKeepsTheUsersOwnMarkup() {
        val d = slack.copy(body = Body.JsonBody("""{"text":"<!here> {{sender}}"}"""))
        assertEquals(mapOf("text" to "<!here> A&amp;B"), json(build(d, "")))
    }

    @Test fun settingsCannotBreakTheJson() {
        val odd = "a\"b\\c"
        assertEquals(odd, json(build(Presets.telegram("0000:fake-token", odd), ""))["chat_id"])
        assertEquals(odd, json(build(Presets.ntfy("https://ntfy.example.com", odd), ""))["topic"])
    }

    @Test fun allPostJson() {
        for (d in listOf(webhook, telegram, ntfy, discord, slack)) {
            val r = build(d, "hi")
            assertEquals("POST", r.method)
            assertEquals(listOf("Content-Type" to "application/json"), r.headers)
        }
    }

    @Test fun longTextIsShortened() {
        val fields = mapOf(discord to ("content" to 2000), telegram to ("text" to 4096), ntfy to ("message" to 1300))
        for ((d, field) in fields) {
            val (name, max) = field
            val fits = build(d, "x".repeat(max))
            assertEquals("x".repeat(max), json(fits)[name])
            assertFalse(fits.shortened)

            val long = build(d, "x".repeat(max + 1))
            assertEquals("x".repeat(max - 3) + "...", json(long)[name])
            assertTrue(long.shortened)

            // The last place before the dots falls in the middle of an emoji.
            val emoji = build(d, "x".repeat(max - 4) + "😀".repeat(10))
            assertEquals("x".repeat(max - 4) + "...", json(emoji)[name])
        }
    }

    @Test fun webhookAndSlackNeverShorten() {
        val body = "x".repeat(100_000)
        for (d in listOf(webhook, slack)) {
            assertNull(d.maxText)
            val r = build(d, body)
            assertEquals(body, json(r)["text"])
            assertFalse(r.shortened)
        }
    }

    @Test fun shortenedNtfyTextFitsItsByteLimit() {
        val text = json(build(ntfy, "پ€".repeat(5000)))["message"] as String
        assertTrue(text.toByteArray().size <= 4096)
    }
}
