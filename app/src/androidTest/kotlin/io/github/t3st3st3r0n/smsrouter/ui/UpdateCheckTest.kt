package io.github.t3st3st3r0n.smsrouter.ui

import android.view.View
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

internal class Reply(url: URL, val status: Int, val body: String) : HttpURLConnection(url) {
    override fun connect() {}
    override fun disconnect() {}
    override fun usingProxy() = false
    override fun getResponseCode() = status
    override fun getInputStream() = body.byteInputStream()
}

class UpdateCheckTest : ScreenFixture() {
    private val original = UpdateCheck.open

    @After fun restoreTransport() {
        UpdateCheck.open = original
    }

    @Test fun updateCheckRunsOnlyOnTap() {
        val calls = AtomicInteger()
        lateinit var request: Reply
        UpdateCheck.open = {
            calls.incrementAndGet()
            Reply(it, 200, """{"tag_name":"v9.10.0","html_url":"https://example.invalid/"}""").also { request = it }
        }
        open(SettingsActivity::class.java)
        assertEquals(0, calls.get())
        assertNotNull("Missing manual check", ui { screen.page.findViewWithTag<View>("updates") })
        click("updates")
        await { "9.10.0" in text("updateStatus") }
        assertEquals(1, calls.get())
        assertEquals("https://api.github.com/repos/T3ST3ST3R0N/sms-router/releases/latest", request.url.toString())
        assertFalse(request.instanceFollowRedirects)
        assertTrue(request.connectTimeout in 1..10000 && request.readTimeout in 1..10000)
        assertEquals("SMS-Router", request.getRequestProperty("User-Agent"))
        assertTrue(ui { view("release").isShown })
        open(SettingsActivity::class.java)
        assertEquals(1, calls.get())
        assertFalse(ui { view("release").isShown })
    }

    @Test fun numericVersionsAndFixedOrigin() {
        fun checkTag(tag: String): UpdateResult {
            UpdateCheck.open = { Reply(it, 200, """{"tag_name":"$tag","html_url":"https://example.invalid/"}""") }
            return UpdateCheck.check("1.9")
        }
        val newer = checkTag("v1.10")
        assertEquals(UpdateState.NEWER, newer.state)
        assertEquals("https://github.com/T3ST3ST3R0N/sms-router/releases/tag/v1.10", newer.page)
        assertEquals(UpdateState.NEWER, checkTag("v1.9.1").state)
        for (tag in listOf("v1.9.0", "v1.8.99", "v0.10.0")) {
            assertEquals(UpdateState.CURRENT, checkTag(tag).state)
            assertNull(checkTag(tag).page)
        }
    }

    @Test fun invalidRepliesNeverOfferALink() {
        fun check(status: Int, body: String) {
            UpdateCheck.open = { Reply(it, status, body) }
            val result = UpdateCheck.check("1.0.0")
            assertEquals(if (status == 404) UpdateState.EMPTY else UpdateState.UNAVAILABLE, result.state)
            assertNull(result.page)
        }
        val valid = """{"tag_name":"v2.0.0"}"""
        for (code in listOf(301, 404, 403, 429, 500)) check(code, valid)
        for (bad in listOf("v2.0/../x", "v2.0?x", "v2.0-rc", "2.0", "v02.0", "v2.0.0.0", "v2.99999999999")) {
            check(200, """{"tag_name":"$bad"}""")
        }
        check(200, """{"tag_name":"v2.0","tag_name":"v3.0"}""")
        check(200, """{"tag_name":"v2.0","draft":true}""")
        check(200, """{"tag_name":"v2.0","prerelease":true}""")
        check(200, valid + " ".repeat(65536))
        check(200, "[")
        UpdateCheck.open = { throw java.net.SocketTimeoutException() }
        assertEquals(UpdateState.UNAVAILABLE, UpdateCheck.check("1.0").state)
    }
}
