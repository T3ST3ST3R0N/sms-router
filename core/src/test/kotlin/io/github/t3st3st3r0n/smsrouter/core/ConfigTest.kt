package io.github.t3st3st3r0n.smsrouter.core

import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class ConfigTest {
    private val config = SampleConfig.config

    private fun read(json: String) = ConfigCodec.fromJson(Json.parse(json))
    private fun reason(work: () -> Unit) = assertThrows(SetupLinkException::class.java) { work() }.reason

    private fun destination(fields: String) = """{"id":"d1","name":"A","url":"https://example.com/"$fields}"""
    private fun rule(condition: String, fields: String = "") =
        """{"id":"r1","name":"R","condition":$condition,"destinationIds":["d1"]$fields}"""

    @Test fun roundTripKeepsEverything() {
        assertEquals(config, read(Json.write(ConfigCodec.toJson(config, includeSecrets = true))))
        for (d in config.destinations) assertEquals(d, ConfigCodec.destinationFromJson(ConfigCodec.destinationToJson(d)))
        for (r in config.rules) assertEquals(r, ConfigCodec.ruleFromJson(ConfigCodec.ruleToJson(r)))
    }

    /** The format is public. If this test fails, change the code and not the test. */
    @Test fun formatNeverChanges() {
        fun write(d: Destination) = ConfigCodec.destinationToJson(d)
        assertEquals(
            """{"id":"d1","name":"سرور من","preset":"webhook","method":"PUT",""" +
                """"url":"https://user:fake-secret@example.com:8443/fake-secret/{{sender}}?k=fake-secret",""" +
                """"headers":[{"name":"X-Key","value":"fake-secret"},{"name":"X-Key","value":"fake-secret 2"}],""" +
                """"auth":{"type":"bearer","token":"fake-secret"},""" +
                """"body":{"type":"json","template":"{\"text\":\"{{text}} \",\"n\":[1,null]}"},""" +
                """"success":"200,204","finalFailure":"400-410","timeoutSec":120,""" +
                """"proxy":{"type":"http","host":"proxy.example","port":8080,"user":"fake-secret-user",""" +
                """"password":"fake-secret"},"maxText":4096}""",
            write(SampleConfig.hook),
        )
        assertEquals(
            """{"id":"d2","name":"Form","preset":"ntfy","method":"POST","url":"http://192.0.2.1/","headers":[],""" +
                """"auth":{"type":"basic","user":"fake-secret-user","password":"fake-secret"},""" +
                """"body":{"type":"form","fields":[{"name":"a","value":"{{text}}"},{"name":"a","value":" "}]},""" +
                """"success":"200-299","finalFailure":"400","timeoutSec":30,""" +
                """"proxy":{"type":"socks5","host":"127.0.0.1","port":9050}}""",
            write(SampleConfig.form),
        )
        assertEquals(
            """{"id":"d3","name":"Plain","preset":"slack","method":"POST","url":"https://example.org","headers":[],""" +
                """"auth":{"type":"hmac","secret":"fake-secret","header":"X-Sign"},""" +
                """"body":{"type":"text","template":"{{text}}\n"},""" +
                """"success":"200-299","finalFailure":"400","timeoutSec":30}""",
            write(SampleConfig.plain),
        )
        val texts = listOf("exact", "contains", "excludes", "regex").joinToString(",") {
            """{"type":"sender","op":"$it","value":"a+ "},{"type":"body","op":"$it","value":"واریز"}"""
        }
        val days = DayOfWeek.entries.joinToString(",") { "\"${it.name.lowercase()}\"" }
        assertEquals(
            """{"id":"r1","name":"Bank","enabled":false,"source":"sms","condition":{"type":"all","items":[""" +
                """{"type":"any","items":[$texts]},{"type":"none","items":[{"type":"sim","slot":1}]},""" +
                """{"type":"time","fromMinute":1320,"toMinute":480},{"type":"weekdays","days":[$days]}]},""" +
                """"destinationIds":["d1","d2"],"textTemplate":"{{sender}}: {{body}} ","stopAfterMatch":true,""" +
                """"skipCodes":false}""",
            ConfigCodec.ruleToJson(SampleConfig.sms),
        )
        assertEquals(
            """{"id":"r2","name":"App","enabled":true,"source":"notification",""" +
                """"condition":{"type":"app","package":"com.example.app"},"destinationIds":["d3"],""" +
                """"textTemplate":"{{body}}","stopAfterMatch":false,"skipCodes":true}""",
            ConfigCodec.ruleToJson(SampleConfig.notification),
        )
        assertEquals("""{"destinations":[],"rules":[]}""", Json.write(ConfigCodec.toJson(Config(emptyList(), emptyList()), true)))
    }

    @Test fun unknownFieldsAreIgnored() {
        val json = """{"new":1,"destinations":[${destination(""","new":{},"auth":{"type":"none","new":1}""")}],""" +
            """"rules":[${rule("""{"type":"all","items":[],"new":1}""", ""","new":[]""")}]}"""
        assertEquals("d1", read(json).destinations.single().id)
        assertEquals("r1", read(json).rules.single().id)
    }

    @Test fun missingOptionalFieldsUseDefaults() {
        val d = Destination(
            "d1", "A", "webhook", "POST", "https://example.com/", emptyList(), Auth.None,
            Body.JsonBody("""{"text":"{{text}}"}"""),
        )
        assertEquals(d, ConfigCodec.destinationFromJson(destination("")))
        assertEquals(d, ConfigCodec.destinationFromJson(destination(""","auth":null,"proxy":null,"maxText":null""")))
        assertEquals(
            Rule("r1", "R", true, Source.SMS, Condition.Group(Condition.Mode.ALL, emptyList()), listOf("d1")),
            ConfigCodec.ruleFromJson(rule("""{"type":"all","items":[]}""")),
        )
        assertEquals(Auth.Hmac("x"), ConfigCodec.destinationFromJson(destination(""","auth":{"type":"hmac","secret":"x"}""")).auth)
        assertEquals(Config(emptyList(), emptyList()), read("{}"))
    }

    @Test fun withoutSecretsLeavesThemOut() {
        val json = Json.write(ConfigCodec.toJson(config, includeSecrets = false))
        assertFalse(json, json.contains("fake-secret"))

        val read = read(json)
        assertEquals(setOf("d1", "d2", "d3", "d4"), read.incompleteIds)
        assertEquals(config.rules, read.rules)
        assertEquals(config.destinations.map { it.body }, read.destinations.map { it.body })
        assertEquals(
            listOf("https://example.com:8443", "http://192.0.2.1", "https://example.org", "https://example.org"),
            read.destinations.map { it.url },
        )
        val hook = read.destinations[0]
        assertEquals(listOf("X-Key" to "", "X-Key" to ""), hook.headers)
        assertEquals(Proxy(ProxyType.HTTP, "proxy.example", 8080, "", ""), hook.proxy)
        assertEquals(
            listOf(Auth.Bearer(""), Auth.Basic("", ""), Auth.Hmac("", "X-Sign"), Auth.None),
            read.destinations.map { it.auth },
        )
        assertEquals(emptyList<Problem>(), ConfigCheck.config(read))
    }

    @Test fun anUnreadableAddressIsLeftOutCompletely() {
        val broken = Config(listOf(SampleConfig.open.copy(url = "ftp://fake-secret")), emptyList())
        assertFalse(Json.write(ConfigCodec.toJson(broken, includeSecrets = false)).contains("fake-secret"))
        // The login holds a "/", so the part before it only looks like a host and port.
        val login = Config(listOf(SampleConfig.open.copy(url = "https://bob:12/fake@host.example/")), emptyList())
        assertFalse(Json.write(ConfigCodec.toJson(login, includeSecrets = false)).contains("bob"))
    }

    @Test fun incompleteMarkIsKept() {
        val c = config.copy(incompleteIds = setOf("d2"))
        assertEquals(c, read(Json.write(ConfigCodec.toJson(c, includeSecrets = true))))
    }

    @Test fun wrongTypesAndUnknownWordsAreInvalid() {
        val destinations = listOf(
            "1", "null", "{}", """{"name":"A","url":"https://example.com/"}""", """{"id":"d1","name":"A"}""",
            """{"id":1,"name":"A","url":"https://example.com/"}""", """{"id":null,"name":"A","url":"https://example.com/"}""",
        ) + listOf(
            """"headers":{}""", """"headers":["a"]""", """"headers":[{"name":"a"}]""", """"auth":"none"""", """"auth":{}""",
            """"auth":{"type":"digest"}""", """"auth":{"type":"Bearer","token":"x"}""", """"auth":{"type":"bearer"}""",
            """"body":{"type":"xml"}""", """"body":{"type":"json","template":{}}""", """"body":{"type":"form"}""",
            """"timeoutSec":"30"""", """"timeoutSec":30.0""", """"timeoutSec":4294967326""", """"timeoutSec":true""",
            """"proxy":{"type":"ftp","host":"a","port":1}""", """"proxy":{"type":"http","host":"a"}""",
        ).map { destination(",$it") }
        for (s in destinations) {
            assertEquals(s, Reason.INVALID, reason { ConfigCodec.destinationFromJson(s) })
            assertEquals(s, Reason.INVALID, reason { read("""{"destinations":[$s]}""") })
        }

        val all = """{"type":"all","items":[]}"""
        val rules = listOf(
            "[]", """{"id":"r1","name":"R","destinationIds":["d1"]}""", """{"id":"r1","name":"R","condition":$all}""",
            rule(all, ""","source":"rcs""""), rule(all, ""","enabled":1"""), rule(all, ""","skipCodes":"false""""),
            """{"id":"r1","name":"R","condition":$all,"destinationIds":[1]}""",
            """{"id":"r1","name":"R","condition":$all,"destinationIds":"d1"}""",
        ) + listOf(
            "null", "[]", "{}", """{"type":"country"}""", """{"type":"ALL","items":[]}""", """{"type":"any"}""",
            """{"type":"all","items":[null]}""", """{"type":"all","items":[{"type":"new"}]}""",
            """{"type":"body","value":"a"}""", """{"type":"body","op":"exact"}""", """{"type":"body","op":"like","value":"a"}""",
            """{"type":"sender","op":"EXACT","value":"a"}""", """{"type":"sim"}""", """{"type":"sim","slot":"1"}""",
            """{"type":"time","fromMinute":1}""", """{"type":"weekdays"}""", """{"type":"weekdays","days":["mon"]}""",
            """{"type":"weekdays","days":["MONDAY"]}""", """{"type":"weekdays","days":[1]}""", """{"type":"app"}""",
        ).map { rule(it) }
        for (s in rules) assertEquals(s, Reason.INVALID, reason { ConfigCodec.ruleFromJson(s) })

        for (s in listOf("null", "[]", "1", """{"rules":{}}""", """{"destinations":""}""", """{"destinations":[${destination(""","incomplete":1""")}]}""")) {
            assertEquals(s, Reason.INVALID, reason { read(s) })
        }
    }

    @Test fun textThatIsNotJsonIsDamaged() {
        assertEquals(Reason.DAMAGED, reason { ConfigCodec.destinationFromJson("{") })
        assertEquals(Reason.DAMAGED, reason { ConfigCodec.ruleFromJson("") })
    }
}
