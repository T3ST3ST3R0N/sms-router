package io.github.t3st3st3r0n.smsrouter.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.Random
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupLinkTest {
    private val config = SampleConfig.config
    private val web = "https://t3st3st3r0n.github.io/sms-router/setup#v1."
    private val app = "smsrouter://setup/v1."
    private val limit = 64 * 1024

    private fun deflate(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out, Deflater(9, true)).use { it.write(data) }
        return out.toByteArray()
    }

    private fun base64(data: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(data)
    private fun link(json: String) = web + base64(deflate(json.toByteArray()))
    private fun reason(link: String) = assertThrows(SetupLinkException::class.java) { SetupLink.decode(link) }.reason

    @Test fun roundTripKeepsEverything() {
        val link = SetupLink.encode(config, SetupLink.WEB_PAGE)
        assertTrue(link, Regex("""\Q$web\E[A-Za-z0-9_-]+""").matches(link))
        assertEquals(config, SetupLink.decode(link))
        val incomplete = config.copy(incompleteIds = setOf("d1"))
        assertEquals(incomplete, SetupLink.decode(SetupLink.encode(incomplete, SetupLink.WEB_PAGE)))
    }

    @Test fun encodeCanLeaveSecretsOut() {
        val c = SetupLink.decode(SetupLink.encode(config, SetupLink.WEB_PAGE, includeSecrets = false))
        val json = Json.write(ConfigCodec.toJson(config, includeSecrets = false))
        assertEquals(ConfigCodec.fromJson(Json.parse(json)), c)
        assertEquals(Auth.Bearer(""), c.destinations[0].auth)
    }

    @Test fun acceptsWebAndAppLinks() {
        val data = SetupLink.encode(config, SetupLink.WEB_PAGE).substringAfter("#v1.")
        for (link in listOf(web + data, app + data, " \n$web$data\r\n ")) assertEquals(config, SetupLink.decode(link))
    }

    @Test fun refusesOtherLinks() {
        val data = base64(deflate("{}".toByteArray()))
        val bad = listOf(
            "", " ", "hello", data, "v1.$data", "http://t3st3st3r0n.github.io/sms-router/setup#v1.$data",
            "https://example.com/sms-router/setup#v1.$data", "https://t3st3st3r0n.github.io.example.com/sms-router/setup#v1.$data",
            "https://user@t3st3st3r0n.github.io/sms-router/setup#v1.$data", "https://t3st3st3r0n.github.io/sms-router/setup/#v1.$data",
            "https://t3st3st3r0n.github.io/sms-router/setup?a#v1.$data", "https://t3st3st3r0n.github.io/sms-router/setup",
            "https://t3st3st3r0n.github.io/other#v1.$data", "smsrouter://other/v1.$data", "smsrouter://setup#v1.$data",
            "smsrouter://setup/$data", "x $app$data", "smsrouter://setup/v.$data", "smsrouter://setup/v0.$data",
            "smsrouter://setup/v01.$data", "smsrouter://setup/v-1.$data", "smsrouter://setup/V1.$data", "smsrouter://setup/v1",
            "smsrouter://setup/v\u06f2.$data",
        )
        for (s in bad) assertEquals(s, Reason.NOT_A_LINK, reason(s))
    }

    @Test fun refusesVersion2() {
        for (v in listOf("v2.", "v2.new?&", "v10.abc", "v99999999999999999999.abc")) {
            assertEquals(v, Reason.NEWER_VERSION, reason("smsrouter://setup/$v"))
            assertEquals(v, Reason.NEWER_VERSION, reason("https://t3st3st3r0n.github.io/sms-router/setup#$v"))
        }
    }

    @Test fun refusesOver64KbUnpacked() {
        assertEquals(Config(emptyList(), emptyList()), SetupLink.decode(link("{}".padEnd(limit))))
        assertEquals(Reason.TOO_LARGE, reason(link("{}".padEnd(limit + 1))))
        // The end of the data is missing, so only a decoder that stops early says "too large".
        val bomb = deflate(ByteArray(20_000_000))
        assertEquals(Reason.TOO_LARGE, reason(app + base64(bomb.copyOf(bomb.size / 2))))
    }

    @Test fun refusesTooLongLinks() {
        assertEquals(Reason.DAMAGED, reason(app.padEnd(limit, '!')))
        assertEquals(Reason.TOO_LARGE, reason(app.padEnd(limit + 1, '!')))
        assertEquals(Reason.TOO_LARGE, reason(" ".repeat(limit + 1)))
    }

    @Test fun refusesDamagedData() {
        val packed = deflate("{}".toByteArray())
        val zlib = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write("{}".toByteArray()) } }
        val bad = listOf(
            app, "$app!", app + "A", app + base64(packed) + " x", app + base64(byteArrayOf(1, 2, 3)),
            app + Base64.getUrlEncoder().encodeToString(byteArrayOf(0)), app + "+/+/",
            app + base64(packed.copyOf(packed.size - 1)), app + base64(packed + 0), app + base64(packed + packed),
            app + base64(zlib.toByteArray()), link(""), link("{"), link("{} {}"), link("""{"rules":[],"rules":[]}"""),
            app + base64(deflate(byteArrayOf('"'.code.toByte(), 0xc3.toByte(), '"'.code.toByte()))),
            link("[".repeat(60_000)),
        )
        for (s in bad) assertEquals(s.take(200), Reason.DAMAGED, reason(s))
    }

    @Test fun refusesPadding() {
        // Without compression, the length can be chosen so that padding is needed.
        val stored = (0..2).map { n ->
            val json = "{}" + " ".repeat(n)
            val size = json.length
            byteArrayOf(1, size.toByte(), 0, size.inv().toByte(), -1) + json.toByteArray()
        }.first { it.size % 3 != 0 }
        assertEquals(Config(emptyList(), emptyList()), SetupLink.decode(app + base64(stored)))
        assertEquals(Reason.DAMAGED, reason(app + Base64.getUrlEncoder().encodeToString(stored)))
    }

    @Test fun refusesBadContent() {
        fun json(url: String = "https://example.com/", regex: String = "a", id: String = "d1") =
            """{"destinations":[{"id":"d1","name":"A","url":"$url"}],"rules":[{"id":"r1","name":"R",""" +
                """"condition":{"type":"body","op":"regex","value":"$regex"},"destinationIds":["$id"]}]}"""
        assertEquals(1, SetupLink.decode(link(json())).rules.size)
        for (s in listOf(json(url = "ftp://example.com/"), json(regex = "("), json(id = "d2"), "[]")) {
            assertEquals(s, Reason.INVALID, reason(link(s)))
        }
    }

    @Test fun refusesUnknownPresetsAndMisleadingText() {
        fun link(preset: String, name: String) = link(
            """{"destinations":[{"id":"d1","name":"$name","url":"https://example.com/","preset":"$preset"}]}""",
        )
        assertEquals(1, SetupLink.decode(link("slack", "A")).destinations.size)
        for (s in listOf(link("Slak", "A"), link("slack", ""), link("slack", """a\nb"""), link("slack", """\u202eA"""))) {
            assertEquals(Reason.INVALID, reason(s))
        }
    }

    @Test fun refusesTooManyItems() {
        val item = """{"type":"body","op":"regex","value":"a"}"""
        fun link(patterns: Int) = link(
            """{"destinations":[{"id":"d1","name":"A","url":"https://example.com/"}],"rules":[{"id":"r1","name":"R",""" +
                """"condition":{"type":"any","items":[${List(patterns) { item }.joinToString(",")}]},"destinationIds":["d1"]}]}""",
        )
        assertEquals(1, SetupLink.decode(link(50)).rules.size)
        assertEquals(Reason.TOO_LARGE, reason(link(51)))
    }

    @Test fun hostileInputOnlyGivesSetupLinkException() {
        val random = Random(1)
        val json = Json.write(ConfigCodec.toJson(config, includeSecrets = true)).toByteArray()
        val packed = deflate(json)
        fun damage(data: ByteArray) = data.copyOf().also { d ->
            repeat(1 + random.nextInt(3)) { d[random.nextInt(d.size)] = random.nextInt(256).toByte() }
        }
        repeat(1000) {
            for (data in listOf(damage(packed), deflate(damage(json)), ByteArray(random.nextInt(50)).also(random::nextBytes))) {
                try {
                    SetupLink.decode(app + base64(data))
                } catch (e: SetupLinkException) {
                    assertNull(e.cause)
                }
            }
        }
    }

    @Test fun encodeOnlyMakesLinksThatDecode() {
        fun refused(c: Config) =
            assertThrows(SetupLinkException::class.java) { SetupLink.encode(c, SetupLink.WEB_PAGE) }.reason
        assertEquals(Reason.INVALID, refused(Config(emptyList(), config.rules)))
        val many = Config(List(51) { SampleConfig.open.copy(id = "d$it") }, emptyList())
        assertEquals(Reason.TOO_LARGE, refused(many))
        for (base in listOf("", "http://x", "${SetupLink.WEB_PAGE}/", "smsrouter://setup/")) {
            val e = assertThrows(SetupLinkException::class.java) { SetupLink.encode(config, base) }
            assertEquals(base, Reason.NOT_A_LINK, e.reason)
        }
        val long = SampleConfig.open.copy(name = "a".repeat(limit))
        assertEquals(Reason.TOO_LARGE, refused(Config(listOf(long), emptyList())))
        // Fits unpacked, but random text does not get smaller, so the link is too long.
        val random = Random(1)
        val noise = String(CharArray(limit - 3000) { '#' + random.nextInt(90) })
        assertEquals(Reason.TOO_LARGE, refused(Config(listOf(SampleConfig.open.copy(name = noise)), emptyList())))
    }

    @Test fun mergeAddsWithNewIds() {
        val incoming = config.copy(incompleteIds = setOf("d2"))
        val current = config.copy(incompleteIds = setOf("d3"))
        val merged = SetupLink.merge(current, incoming)

        val oldDestinations = current.destinations.size
        val oldRules = current.rules.size
        assertEquals(current.destinations, merged.destinations.take(oldDestinations))
        assertEquals(current.rules, merged.rules.take(oldRules))

        val added = merged.destinations.drop(oldDestinations)
        val addedRules = merged.rules.drop(oldRules)
        assertEquals(incoming.destinations, added.zip(incoming.destinations) { new, old -> new.copy(id = old.id) })
        assertEquals(incoming.rules, addedRules.zip(incoming.rules) { new, old -> new.copy(id = old.id, destinationIds = old.destinationIds) })
        assertEquals(listOf(listOf(added[0].id, added[1].id), listOf(added[2].id)), addedRules.map { it.destinationIds })
        assertEquals(setOf("d3", added[1].id), merged.incompleteIds)

        val again = SetupLink.merge(merged, incoming)
        assertEquals(emptyList<Problem>(), ConfigCheck.config(again))
        assertEquals(12, again.destinations.map { it.id }.toSet().size)
    }

    @Test fun mergeNeverLinksIncomingRulesToCurrentDestinations() {
        val merged = SetupLink.merge(config, Config(emptyList(), config.rules))
        assertEquals(listOf(emptyList<String>(), emptyList()), merged.rules.drop(2).map { it.destinationIds })
    }

    @Test fun exampleInTheDocsWorks() {
        val docs = File("../docs/setup-link.md").readText()
        val json = docs.substringAfter("```json\n").substringBefore("\n```")
        val link = Regex("""\Q$web\E[A-Za-z0-9_-]+""").find(docs)!!.value
        val c = SetupLink.decode(link)
        assertEquals(ConfigCodec.fromJson(Json.parse(json)), c)
        assertEquals("https://example.com/hook", c.destinations.single().url)
    }

    @Test fun examplesInThePanelDocsWork() {
        val docs = File("../docs/panel-setup.md").readText()
        val blocks = Regex("""```json\n(.*?)\n```""", RegexOption.DOT_MATCHES_ALL).findAll(docs).map { it.groupValues[1] }.toList()
        val links = Regex("""\Q$web\E[A-Za-z0-9_-]+""").findAll(docs).map { it.value }.toList()
        assertEquals(2, blocks.size)
        assertEquals(blocks.size, links.size)
        blocks.zip(links).forEach { (json, link) ->
            assertEquals(ConfigCodec.fromJson(Json.parse(json)), SetupLink.decode(link))
            assertTrue(link.length < 500)
        }
        val deposit = SetupLink.decode(links[1])
        assertEquals(false, deposit.rules.single().skipCodes)
        assertEquals("BANK", (deposit.rules.single().condition as Condition.Sender).value)
    }
}
