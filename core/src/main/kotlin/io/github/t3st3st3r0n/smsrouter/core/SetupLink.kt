package io.github.t3st3st3r0n.smsrouter.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Base64
import java.util.UUID
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater

/** A link or configuration cannot be used. It never quotes the content, because that can hold secrets. */
class SetupLinkException(val reason: Reason) : Exception(reason.name)

enum class Reason {
    NOT_A_LINK,

    /** Made for a later version of the app. */
    NEWER_VERSION,

    /** Changed or cut on the way. */
    DAMAGED,

    /** Too long, or with too many items. */
    TOO_LARGE,

    /** Readable, but with a wrong, missing or unknown value. */
    INVALID,
}

/**
 * A whole configuration in one link: `v1.` and the JSON of [ConfigCodec], packed with raw deflate and written in
 * base64url without padding. docs/setup-link.md describes it.
 */
object SetupLink {
    const val WEB_PAGE = "https://t3st3st3r0n.github.io/sms-router/setup"
    private const val WEB_PREFIX = "$WEB_PAGE#"
    private const val APP_PREFIX = "smsrouter://setup/"

    /** The limit for the link, in characters, and for the unpacked JSON, in bytes. */
    private const val MAX_SIZE = 64 * 1024

    private val LIMITS = setOf(
        ProblemKind.TOO_MANY_DESTINATIONS,
        ProblemKind.TOO_MANY_RULES,
        ProblemKind.TOO_MANY_CONDITIONS,
        ProblemKind.TOO_MANY_REGEXES,
        ProblemKind.REGEX_TOO_LONG,
    )

    /**
     * [base] is the address of the web page and must be [WEB_PAGE]. An exported file holds this link too.
     * Without [includeSecrets], every destination is marked as incomplete.
     *
     * Throws [SetupLinkException] with the same reason if [decode] would refuse the link.
     */
    fun encode(c: Config, base: String, includeSecrets: Boolean = true): String {
        if (base != WEB_PAGE) throw SetupLinkException(Reason.NOT_A_LINK)
        refuseProblems(c)
        val json = Json.write(ConfigCodec.toJson(c, includeSecrets)).toByteArray()
        if (json.size > MAX_SIZE) throw SetupLinkException(Reason.TOO_LARGE)
        val link = "$base#v1." + Base64.getUrlEncoder().withoutPadding().encodeToString(deflate(json))
        if (link.length > MAX_SIZE) throw SetupLinkException(Reason.TOO_LARGE)
        return link
    }

    /** Safe for a link from a stranger. Throws only [SetupLinkException], and the result has no [ConfigCheck] problem. */
    fun decode(link: String): Config {
        if (link.length > MAX_SIZE) throw SetupLinkException(Reason.TOO_LARGE)
        val json = decodeUtf8(inflate(decodeBase64(data(link.trim()))))
        return ConfigCodec.fromJson(ConfigCodec.parse(json)).also(::refuseProblems)
    }

    /**
     * Adds [incoming], which must have no [ConfigCheck] problem, after the items of [current]. Everything added gets
     * a new id, so that it can never replace or use a current item. The result can exceed a limit, so check it before
     * saving.
     */
    fun merge(current: Config, incoming: Config): Config {
        val newIds = incoming.destinations.associate { it.id to newId() }
        return Config(
            current.destinations + incoming.destinations.map { it.copy(id = newIds.getValue(it.id)) },
            current.rules + incoming.rules.map { r ->
                r.copy(id = newId(), destinationIds = r.destinationIds.mapNotNull(newIds::get))
            },
            current.incompleteIds + incoming.incompleteIds.mapNotNull(newIds::get),
        )
    }

    private fun newId() = UUID.randomUUID().toString()

    private fun refuseProblems(c: Config) {
        val problem = ConfigCheck.problems(c).firstOrNull() ?: return
        throw SetupLinkException(if (problem.kind in LIMITS) Reason.TOO_LARGE else Reason.INVALID)
    }

    /** The part of [link] after the version. */
    private fun data(link: String): String {
        val prefix = listOf(WEB_PREFIX, APP_PREFIX).firstOrNull(link::startsWith)
        val content = if (prefix == null) "" else link.substring(prefix.length)
        val version = content.substringBefore('.', "")
        return when {
            version == "v1" -> content.substringAfter('.')
            isVersion(version) -> throw SetupLinkException(Reason.NEWER_VERSION)
            else -> throw SetupLinkException(Reason.NOT_A_LINK)
        }
    }

    private fun isVersion(s: String) = s.length > 1 && s[0] == 'v' && s[1] != '0' && s.drop(1).all { it in '0'..'9' }

    private fun decodeBase64(s: String): ByteArray {
        if ('=' in s) throw SetupLinkException(Reason.DAMAGED)
        return try {
            Base64.getUrlDecoder().decode(s)
        } catch (e: IllegalArgumentException) {
            throw SetupLinkException(Reason.DAMAGED)
        }
    }

    private fun deflate(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        try {
            DeflaterOutputStream(out, deflater).use { it.write(data) }
        } finally {
            deflater.end()
        }
        return out.toByteArray()
    }

    /** Stops as soon as the result is too large. */
    private fun inflate(data: ByteArray): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(data)
            val out = ByteArray(MAX_SIZE + 1)
            var size = 0
            while (!inflater.finished()) {
                val count = inflater.inflate(out, size, out.size - size)
                size += count
                if (size > MAX_SIZE) throw SetupLinkException(Reason.TOO_LARGE)
                // No progress means that the end is missing.
                if (count == 0 && !inflater.finished()) throw SetupLinkException(Reason.DAMAGED)
            }
            if (inflater.remaining > 0) throw SetupLinkException(Reason.DAMAGED)
            return out.copyOf(size)
        } catch (e: DataFormatException) {
            throw SetupLinkException(Reason.DAMAGED)
        } finally {
            inflater.end()
        }
    }

    /** Refuses bad bytes, which `String(bytes)` would silently replace. */
    private fun decodeUtf8(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) {
        throw SetupLinkException(Reason.DAMAGED)
    }
}
