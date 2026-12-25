package io.github.t3st3st3r0n.smsrouter.core

import org.junit.Assert.assertEquals
import org.junit.Test

class MaskTest {
    @Test fun maskHidesPathQueryAndUser() =
        assertEquals("https://example.com/...", Mask.url("https://u:p@example.com/secret?k=1"))

    @Test fun hostAndSpecialPortStay() {
        val expected = mapOf(
            "https://example.com" to "https://example.com/...",
            "https://example.com:443/a" to "https://example.com/...",
            "http://example.com:80/a" to "http://example.com/...",
            "http://example.com:443/a" to "http://example.com:443/...",
            "HTTPS://192.0.2.1:8443?k=1" to "https://192.0.2.1:8443/...",
            "http://[2001:db8::1]:8080/a" to "http://[2001:db8::1]:8080/...",
            "https://example.com#secret" to "https://example.com/...",
            "https://example.com/{{sender}}/a b" to "https://example.com/...",
            "https://نمونه.example/secret" to "https://نمونه.example/...",
        )
        assertEquals(expected, expected.mapValues { Mask.url(it.key) })
    }

    @Test fun malformedAddressIsHiddenCompletely() {
        val bad = listOf(
            "", " ", "secret", "https://", "https:///secret", "https:secret", "ftp://secret.example/", "example.com/secret",
            "https://sec ret/", "https://secret:pass/", "https://secret:/", "https://secret:123456/", "https://{{sender}}/a",
            "https://user:12/34@example.com/", "https://user:1?2@example.com/", "https://user:1#2@example.com/",
            "https://user\\secret@example.com/", "https://example.com\nsecret/", "https://[secret]/", "https://[::1/secret",
        )
        for (u in bad) assertEquals(u, "...", Mask.url(u))
    }
}
