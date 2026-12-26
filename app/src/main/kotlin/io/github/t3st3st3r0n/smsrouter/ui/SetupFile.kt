package io.github.t3st3st3r0n.smsrouter.ui

import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.data.ConfigStore
import java.io.InputStream

internal fun Reason.description() = when (this) {
    Reason.NOT_A_LINK -> R.string.link_expected
    Reason.NEWER_VERSION -> R.string.link_newer
    Reason.DAMAGED -> R.string.link_damaged
    Reason.TOO_LARGE -> R.string.link_large
    Reason.INVALID -> R.string.link_invalid
}

internal object SetupFile {
    fun export(store: ConfigStore, includeSecrets: Boolean = false): String =
        SetupLink.encode(store.load(requireAll = true), SetupLink.WEB_PAGE, includeSecrets)

    // Exported links are ASCII. Never trust a provider's length or read an unbounded stream.
    fun read(input: InputStream): Config {
        val bytes = ByteArray(65536 + 1)
        var used = 0
        while (used < bytes.size) {
            val count = input.read(bytes, used, bytes.size - used)
            if (count < 0) return SetupLink.decode(String(bytes, 0, used, Charsets.US_ASCII))
            if (count == 0) throw SetupLinkException(Reason.DAMAGED)
            used += count
        }
        throw SetupLinkException(Reason.TOO_LARGE)
    }
}
