package io.github.t3st3st3r0n.smsrouter.core

object Mask {
    private const val HIDDEN = "..."

    /** Shows only the scheme, host and special port of [u], such as `https://example.com/...`. */
    fun url(u: String): String {
        val address = WebAddress.parse(u.trim()) ?: return HIDDEN
        val isDefault = address.port == if (address.scheme == "https") 443 else 80
        return (if (isDefault) "${address.scheme}://${address.host}" else address.origin) + "/$HIDDEN"
    }
}
