package io.github.t3st3st3r0n.smsrouter.core

/** An http or https address, split without decoding anything. */
internal class WebAddress private constructor(val scheme: String, val host: String, val port: Int?) {
    /** The address without login, path and query. */
    val origin get() = "$scheme://$host" + if (port == null) "" else ":$port"

    companion object {
        private const val HOST = """[\p{L}\p{N}._\-]+|\[[0-9A-Fa-f:]+\]"""
        private val WHOLE_HOST = Regex(HOST)

        // An "@" after the host is refused, because it can mean that a password holds "/", "?" or "#", and then the
        // part before it is not the host. A path or query can use "%40" instead.
        private val ADDRESS = Regex(
            """(https?)://(?:[^/?#@\\\s]*@)?($HOST)(?::([0-9]{1,5}))?(?:[/?#][^@]*)?""",
            RegexOption.IGNORE_CASE,
        )

        /** Returns null if [u] is another kind of address, or has no valid host or port. The host cannot be a variable. */
        fun parse(u: String): WebAddress? {
            val (scheme, host, port) = ADDRESS.matchEntire(u)?.destructured ?: return null
            val number = if (port.isEmpty()) null else port.toInt()
            if (!isHost(host) || number != null && number !in 1..65535) return null
            return WebAddress(scheme.lowercase(), host, number)
        }

        /** True for the host of a proxy. It follows the rule for addresses, but IPv6 may also come without brackets. */
        fun isProxyHost(host: String) = if (':' in host && '[' !in host) isIpv6(host) else WHOLE_HOST.matches(host) && isHost(host)

        private fun isHost(host: String) =
            if (host.startsWith("[")) isIpv6(host.substring(1, host.length - 1)) else host.any { it.isLetterOrDigit() }

        /** Eight groups of hex digits, or fewer with one "::". The form that ends in an IPv4 address is refused. */
        private fun isIpv6(s: String): Boolean {
            val halves = s.split("::")
            val groups = halves.flatMap { if (it.isEmpty()) emptyList() else it.split(":") }
            val sizeFits = if (halves.size == 1) groups.size == 8 else halves.size == 2 && groups.size < 8
            return sizeFits && groups.all { it.length in 1..4 && it.all(::isHexDigit) }
        }

        private fun isHexDigit(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
    }
}
