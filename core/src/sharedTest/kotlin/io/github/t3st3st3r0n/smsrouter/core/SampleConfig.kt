package io.github.t3st3st3r0n.smsrouter.core

import java.time.DayOfWeek

/** Uses every condition, auth, body and proxy type, and no default value where another one is possible. */
internal object SampleConfig {
    val hook = Destination(
        "d1", "سرور من", "webhook", "PUT", "https://user:fake-secret@example.com:8443/fake-secret/{{sender}}?k=fake-secret",
        listOf("X-Key" to "fake-secret", "X-Key" to "fake-secret 2"), Auth.Bearer("fake-secret"),
        Body.JsonBody("""{"text":"{{text}} ","n":[1,null]}"""),
        success = "200,204", finalFailure = "400-410", timeoutSec = 120,
        proxy = Proxy(ProxyType.HTTP, "proxy.example", 8080, "fake-secret-user", "fake-secret"), maxText = 4096,
    )
    val form = Destination(
        "d2", "Form", "ntfy", "POST", "http://192.0.2.1/", emptyList(), Auth.Basic("fake-secret-user", "fake-secret"),
        Body.Form(listOf("a" to "{{text}}", "a" to " ")),
        proxy = Proxy(ProxyType.SOCKS5, "127.0.0.1", 9050, null, null),
    )
    val plain = Destination(
        "d3", "Plain", "slack", "POST", "https://example.org", emptyList(), Auth.Hmac("fake-secret", "X-Sign"),
        Body.Plain("{{text}}\n"),
    )
    val open = plain.copy(id = "d4", auth = Auth.None)

    private val texts = TextOp.entries.flatMap { listOf(Condition.Sender(it, "a+ "), Condition.Body(it, "واریز")) }
    private val group = Condition.Group(
        Condition.Mode.ALL,
        listOf(
            Condition.Group(Condition.Mode.ANY, texts),
            Condition.Group(Condition.Mode.NONE, listOf(Condition.SimSlot(1))),
            Condition.TimeOfDay(1320, 480),
            Condition.Weekdays(DayOfWeek.entries.toSet()),
        ),
    )
    val sms = Rule("r1", "Bank", false, Source.SMS, group, listOf("d1", "d2"), "{{sender}}: {{body}} ", true, false)
    val notification = Rule("r2", "App", true, Source.NOTIFICATION, Condition.FromApp("com.example.app"), listOf("d3"))

    val config = Config(listOf(hook, form, plain, open), listOf(sms, notification))
}
