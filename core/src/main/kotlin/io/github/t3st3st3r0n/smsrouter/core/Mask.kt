package io.github.t3st3st3r0n.smsrouter.core

object Mask {
    private const val HIDDEN = "..."

    // Scheme, optional login, host, optional port, and the rest. An "@" in the rest is refused, because it can mean
    // that a password holds "/", "?" or "#", and then the part before it is not the host.
    private val URL = Regex(
        """(https?)://(?:[^/?#@\\\s]*@)?([\p{L}\p{N}.\-]+|\[[0-9A-Fa-f:.]+\])(?::([0-9]{1,5}))?(?:[/?#][^@]*)?""",
        RegexOption.IGNORE_CASE,
    )

    /** Shows only the scheme, host and special port of [u], such as `https://example.com/...`. */
    fun url(u: String): String {
        val (scheme, host, port) = URL.matchEntire(u.trim())?.destructured ?: return HIDDEN
        val http = scheme.lowercase()
        val isDefault = port.isEmpty() || port.toInt() == if (http == "https") 443 else 80
        return "$http://$host${if (isDefault) "" else ":$port"}/$HIDDEN"
    }
}
