package io.github.t3st3st3r0n.smsrouter.core

import java.time.ZoneId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestBuilderTest {
    private val zone = ZoneId.of("Asia/Tehran")
    private val webhook = Presets.webhook("https://example.com/hook")

    private fun message(body: String = "hello", sender: String = "+989120000000", contact: String? = null) =
        Message("m1", Source.SMS, sender, contact, body, Sim(1, "Work"), 1_767_225_600_000, 1_767_225_601_500)

    private fun build(d: Destination, m: Message = message(), textTemplate: String = "{{body}}") =
        RequestBuilder.build(d, textTemplate, m, "Phone", zone)

    private fun plain(template: String, m: Message = message()) = bodyText(build(webhook.copy(body = Body.Plain(template)), m))
    private fun bodyText(r: HttpRequest) = String(r.body!!)
    private fun header(r: HttpRequest, name: String) = r.headers.single { it.first.equals(name, ignoreCase = true) }.second

    @Test fun reviewDetectsRawMessageOutsideRuleTemplate() {
        val d = webhook.copy(body = Body.JsonBody("""{"{{device}}":[{"v":"\u007b{body}}"}]}"""),
            url = "https://example.com/{{id}}#{{title}}",
            headers = listOf("X-Key" to "secret-{{sender}}", "Authorization" to "{{app}}"),
            auth = Auth.Bearer("hidden"))
        assertEquals(setOf("id", "sender", "body"), RequestBuilder.templateFields(d))
        assertTrue("hello" in bodyText(build(d, textTemplate = "New message")))
        for (method in listOf("GET", "HEAD")) {
            assertEquals(setOf("id", "sender"), RequestBuilder.templateFields(d.copy(method = method)))
        }
    }

    @Test fun reviewReflectsRuleOutputAndOnlyRenderedFields() {
        assertEquals(setOf("text"), RequestBuilder.templateFields(webhook))
        val form = Body.Form(listOf("{{contact}}" to "{{title}}{{device}}{{title}}"))
        assertEquals(setOf("title", "device"), RequestBuilder.templateFields(webhook.copy(body = form)))
        val plain = Body.Plain("{{sim}} {{unknown}} {{simSlot}} {{sentAtMs}}")
        assertEquals(setOf("sim", "simSlot", "sentAtMs"), RequestBuilder.templateFields(webhook.copy(body = plain)))
    }

    @Test fun defaultWebhookBodyIsExact() {
        val r = build(webhook, message("a \"b\"\nواریز  "))
        assertArrayEquals("{\"text\":\"a \\\"b\\\"\\nواریز  \"}".toByteArray(Charsets.UTF_8), r.body)
        assertEquals("https://example.com/hook", r.url)
        assertFalse(r.shortened)
    }

    @Test fun valuesCannotBreakJson() {
        for (body in listOf("\",\"x\":\"", "{{sender}}", "{{text}}", "\\", "\\u0022", "\u0000")) {
            assertEquals(mapOf("text" to body), Json.parse(bodyText(build(webhook, message(body)))))
        }
    }

    @Test fun jsonValuesAreReplacedAtAnyDepthButKeysStay() {
        val d = webhook.copy(body = Body.JsonBody("""{"a":[{"{{id}}":"{{id}}/{{text}}"},1,true,null]}"""))
        assertEquals("""{"a":[{"{{id}}":"m1/hello"},1,true,null]}""", bodyText(build(d)))
    }

    @Test fun brokenJsonTemplateIsReportedWithoutItsText() {
        val e = assertThrows(JsonException::class.java) { build(webhook.copy(body = Body.JsonBody("{fake-secret"))) }
        assertFalse(e.message!!.contains("fake-secret"))
    }

    @Test fun retryBuildsIdenticalBytes() {
        val d = webhook.copy(
            body = Body.JsonBody("""{"text":"{{text}}","at":"{{receivedAt}}"}"""), auth = Auth.Hmac("fake-secret"),
        )
        val first = build(d)
        val second = build(d)
        assertArrayEquals(first.body, second.body)
        assertEquals(first.headers, second.headers)
        assertEquals(first.url, second.url)
    }

    @Test fun allVariables() {
        val names = listOf(
            "text", "body", "sender", "contact", "sim", "simSlot", "sentAt", "receivedAt", "sentAtMs", "receivedAtMs",
            "id", "device", "app", "title",
        )
        val template = names.joinToString("|") { "{{$it}}" }
        assertEquals(
            "hello|hello|+989120000000|Ali|Work|1|2026-01-01T03:30:00+03:30|2026-01-01T03:30:01.5+03:30|" +
                "1767225600000|1767225601500|m1|Phone||",
            plain(template, message(contact = "Ali")),
        )
        val notification = Message("m2", Source.NOTIFICATION, "", null, "b", null, 0, 0, "com.example", "Title")
        assertEquals("|||com.example|Title", plain("{{contact}}|{{sim}}|{{simSlot}}|{{app}}|{{title}}", notification))
    }

    @Test fun ruleTemplateMakesTheText() {
        val r = build(webhook, message("{{device}}"), "{{sender}}: {{body}} {{text}}")
        assertEquals(mapOf("text" to "+989120000000: {{device}} {{text}}"), Json.parse(bodyText(r)))
    }

    @Test fun formIsUrlEncoded() {
        val d = webhook.copy(body = Body.Form(listOf("a b" to "{{text}}", "a b" to "{{sender}}", "e" to "")))
        val r = build(d, message("x&y=z %\nپ"))
        assertEquals("a+b=x%26y%3Dz+%25%0A%D9%BE&a+b=%2B989120000000&e=", bodyText(r))
        assertEquals("application/x-www-form-urlencoded", header(r, "Content-Type"))
    }

    @Test fun plainIsRaw() {
        val body = " \"a\"\r\n\t{{sender}} <&> واریز  "
        val r = build(webhook.copy(body = Body.Plain("{{text}}")), message(body))
        assertArrayEquals(body.toByteArray(Charsets.UTF_8), r.body)
        assertEquals("text/plain; charset=utf-8", header(r, "Content-Type"))
    }

    @Test fun variablesInUrlAreEncoded() {
        val d = webhook.copy(url = "https://example.com/{{sender}}?t={{text}}&u={{nope}}")
        val r = build(d, message("a b/c?d&e=f#g%~\r\nپ😀"))
        assertEquals(
            "https://example.com/%2B989120000000?t=a%20b%2Fc%3Fd%26e%3Df%23g%25~%0D%0A%D9%BE%F0%9F%98%80&u={{nope}}", r.url,
        )
    }

    @Test fun headerValuesDropLineBreaks() {
        val d = webhook.copy(headers = listOf("X-Text" to "a\r\nb {{text}}"))
        assertEquals("ab onetwo: 1", header(build(d, message("one\r\ntwo: 1\n")), "X-Text"))
    }

    @Test fun headerValuesDropWhatTheHttpStackRefuses() {
        val d = webhook.copy(headers = listOf("X-Text" to "{{text}}", "X-Contact" to "{{contact}}"))
        val r = build(d, message("a\u0000\u001b\u007f\tb", contact = "علی"))
        assertEquals("a\tb", header(r, "X-Text"))
        assertEquals("علی", header(r, "X-Contact"))
    }

    @Test fun headerNamesAreMadeValid() {
        val d = webhook.copy(headers = listOf(" X-Key:\n" to "1", "" to "2", "پ" to "3"))
        assertEquals(listOf("X-Key" to "1", "Content-Type" to "application/json"), build(d).headers)
        val unnamed = webhook.copy(auth = Auth.Hmac("fake-secret", " "))
        assertEquals(listOf("Content-Type" to "application/json"), build(unnamed).headers)
    }

    @Test fun usersContentTypeWins() {
        val r = build(webhook.copy(headers = listOf("content-type" to "application/vnd.example+json")))
        assertEquals("application/vnd.example+json", header(r, "Content-Type"))
    }

    @Test fun getAndHeadSendNoBody() {
        for (method in listOf("GET", "HEAD", "get")) {
            val r = build(webhook.copy(method = method))
            assertNull(r.body)
            assertEquals(method.uppercase(), r.method)
            assertEquals(emptyList<Any>(), r.headers)
        }
    }

    @Test fun bearerAndBasic() {
        assertEquals("Bearer fake-token", header(build(webhook.copy(auth = Auth.Bearer("fake-token\n"))), "Authorization"))
        // "کاربر:pass" in UTF-8
        assertEquals("Basic 2qnYp9ix2KjYsTpwYXNz", header(build(webhook.copy(auth = Auth.Basic("کاربر", "pass"))), "Authorization"))
    }

    @Test fun authReplacesHeadersOfTheSameName() {
        val d = webhook.copy(headers = listOf("authorization" to "old", "x-signature" to "old"))
        assertEquals("Bearer fake-token", header(build(d.copy(auth = Auth.Bearer("fake-token"))), "Authorization"))
        assertTrue(header(build(d.copy(auth = Auth.Hmac("fake-secret"))), "X-Signature").startsWith("sha256="))
    }

    @Test fun hmacSignsExactBody() {
        val d = webhook.copy(body = Body.Plain("{{text}}"), auth = Auth.Hmac("key"))
        val r = build(d, message("The quick brown fox jumps over the lazy dog"))
        assertEquals("sha256=f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8", header(r, "X-Signature"))
    }

    @Test fun hmacSignsNothingWhenThereIsNoBody() {
        // The published value for an empty key and an empty message.
        val empty = "sha256=b613679a0814d9ec772f95d778c35fc5ff1697c493715653c6c712144292c5ad"
        assertEquals(empty, header(build(webhook.copy(method = "GET", auth = Auth.Hmac("", "X-Sig"))), "X-Sig"))
    }

    @Test fun tinyTextLimitIsKept() {
        for (max in -1..6) {
            val r = build(webhook.copy(body = Body.Plain("{{text}}"), maxText = max), message("😀😀😀😀"))
            assertEquals(listOf("", "", ".", "..", "...", "...", "😀...", "😀...")[max + 1], bodyText(r))
            assertTrue(r.shortened)
        }
    }
}
