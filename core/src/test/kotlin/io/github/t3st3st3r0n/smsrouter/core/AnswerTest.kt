package io.github.t3st3st3r0n.smsrouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AnswerTest {
    private val webhook = Presets.webhook("https://example.com/hook")

    private fun judge(code: Int, d: Destination = webhook) = Answer.judge(d, code, null, "")
    private fun retryMs(header: String?, body: String = "") =
        (Answer.judge(webhook, 429, header, body) as Verdict.Retry).afterMs

    @Test fun judgeDefaults() {
        for (code in listOf(200, 204, 299)) assertEquals(Verdict.Accepted, judge(code))
        assertEquals(Verdict.Final(400), judge(400))
        for (code in listOf(199, 300, 301, 401, 404, 429, 500)) assertEquals(Verdict.Retry(code, null), judge(code))
    }

    @Test fun listsHoldCodesAndRanges() {
        val d = webhook.copy(success = "200-299, 304", finalFailure = " 400 , 410 - 420,250")
        for (code in listOf(200, 250, 299, 304)) assertEquals(Verdict.Accepted, judge(code, d))
        for (code in listOf(400, 410, 415, 420)) assertEquals(Verdict.Final(code), judge(code, d))
        for (code in listOf(303, 305, 409, 421)) assertEquals(Verdict.Retry(code, null), judge(code, d))
    }

    private val badLists =
        listOf("", " ", "abc", "200,", ",200", "200;201", "200-", "-299", "299-200", "99", "600", "2000", "200-250-299", "20x")

    @Test fun badListsAreReported() {
        for (list in badLists) assertNotNull(list, CodeList.problem(list))
        for (list in listOf("200", "200-200", "200-299,304", " 200 - 299 , 304 ")) assertNull(list, CodeList.problem(list))
    }

    @Test fun badListsFallBackToDefaults() {
        for (list in badLists) {
            val d = webhook.copy(success = list, finalFailure = list)
            assertEquals(Verdict.Accepted, judge(204, d))
            assertEquals(Verdict.Final(400), judge(400, d))
            assertEquals(Verdict.Retry(500, null), judge(500, d))
        }
    }

    @Test fun readsRetryAfterHeaderAndTelegramBody() {
        assertEquals(30_000L, retryMs("30"))
        assertEquals(7000L, retryMs(null, """{"parameters":{"retry_after":7}}"""))
    }

    @Test fun readsDecimalSeconds() {
        assertEquals(1500L, retryMs(" 1.5 "))
        assertEquals(64_570L, retryMs(null, """{"message":"slow down","retry_after":64.57,"global":false}"""))
    }

    @Test fun headerWinsAndBadHeaderFallsBackToBody() {
        val body = """{"retry_after":7}"""
        assertEquals(30_000L, retryMs("30", body))
        assertEquals(7000L, retryMs("Wed, 21 Oct 2026 07:28:00 GMT", body))
    }

    @Test fun badRetryAfterIsIgnored() {
        for (h in listOf("", "soon", "-5", "NaN", "Infinity", "1e3", "0x10", "5f", "1.", "Wed, 21 Oct 2026 07:28:00 GMT")) {
            assertNull(h, retryMs(h))
        }
        val bodies = listOf(
            "", "<html>", "{", "null", "[7]", "7", "{}", """{"retry_after":null}""", """{"retry_after":"7"}""",
            """{"retry_after":-7}""", """{"retry_after":[7]}""", """{"parameters":7}""", """{"parameters":{"retry_after":{}}}""",
            "[".repeat(100_000),
        )
        for (b in bodies) assertNull(b.take(50), retryMs(null, b))
    }

    @Test fun hugeRetryAfterDoesNotOverflow() {
        assertEquals(Long.MAX_VALUE, retryMs("9".repeat(400)))
        assertEquals(Long.MAX_VALUE, retryMs(null, """{"retry_after":${Long.MAX_VALUE}}"""))
    }
}
