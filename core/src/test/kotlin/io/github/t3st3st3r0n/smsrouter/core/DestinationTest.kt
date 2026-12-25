package io.github.t3st3st3r0n.smsrouter.core

import org.junit.Assert.assertFalse
import org.junit.Test

class DestinationTest {
    private val auths = listOf(
        Auth.Bearer("fake-secret"),
        Auth.Basic("fake-secret-user", "fake-secret"),
        Auth.Hmac("fake-secret"),
    )
    private val bodies = listOf(
        Body.JsonBody("""{"key":"fake-secret"}"""),
        Body.Form(listOf("key" to "fake-secret")),
        Body.Plain("fake-secret"),
    )
    private val proxy = Proxy(ProxyType.HTTP, "fake-secret.example", 8080, "fake-secret-user", "fake-secret")

    @Test fun textFormsHideSecrets() {
        val destinations = auths.flatMap { auth ->
            bodies.map { body ->
                Destination(
                    "d1", "Mine", "webhook", "POST", "https://fake-secret-user@example.com/fake-secret?k=fake-secret",
                    listOf("X-Key" to "fake-secret"), auth, body, proxy = proxy,
                )
            }
        }
        val request = HttpRequest(
            "POST", "https://example.com/fake-secret", listOf("Authorization" to "Bearer fake-secret"),
            "fake-secret".toByteArray(), false,
        )
        for (o in auths + bodies + destinations + proxy + request) {
            assertFalse(o.javaClass.simpleName, o.toString().contains("fake-secret"))
        }
    }
}
