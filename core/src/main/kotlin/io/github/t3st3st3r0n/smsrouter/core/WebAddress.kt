package io.github.t3st3st3r0n.smsrouter.core

/** An http or https address, split without decoding anything. [rest] starts at the path, query or fragment. */
internal class WebAddress private constructor(val scheme: String, val host: String, val port: Int?, val rest: String) {
    /** The address without login, path and query. */
    val origin get() = "$scheme://$host" + if (port == null) "" else ":$port"

    companion object {
        private val ADDRESS = Regex(
            """(https?)://(?:[^/?#@\\\s]*@)?([\p{L}\p{N}._\-]+|\[[0-9A-Fa-f:.]+\])(?::([0-9]{1,5}))?([/?#].*)?""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )

        /** Returns null if [u] is another kind of address, or has no valid host or port. The host cannot be a variable. */
        fun parse(u: String): WebAddress? {
            val (scheme, host, port, rest) = ADDRESS.matchEntire(u)?.destructured ?: return null
            val number = if (port.isEmpty()) null else port.toInt()
            if (host.none { it.isLetterOrDigit() } || number != null && number !in 1..65535) return null
            return WebAddress(scheme.lowercase(), host, number, rest)
        }
    }
}
