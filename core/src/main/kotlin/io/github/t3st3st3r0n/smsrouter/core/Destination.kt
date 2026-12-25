package io.github.t3st3st3r0n.smsrouter.core

// Log and exception text can include toString, so here it never shows secrets.

/** How a request proves who sent it. Its header replaces the user's own header of the same name. */
sealed interface Auth {
    data object None : Auth

    data class Bearer(val token: String) : Auth {
        override fun toString() = "Bearer(...)"
    }

    data class Basic(val user: String, val password: String) : Auth {
        override fun toString() = "Basic(...)"
    }

    /** Puts `sha256=` and the hex HMAC-SHA256 of the exact body bytes in [header]. */
    data class Hmac(val secret: String, val header: String = "X-Signature") : Auth {
        override fun toString() = "Hmac(...)"
    }
}

sealed interface Body {
    /** [template] is valid JSON. Variables are replaced inside its string values, not in its keys. */
    data class JsonBody(val template: String) : Body {
        override fun toString() = "JsonBody(...)"
    }

    /** Pairs of a name and a template for its value. */
    data class Form(val fields: List<Pair<String, String>>) : Body {
        override fun toString() = "Form(...)"
    }

    data class Plain(val template: String) : Body {
        override fun toString() = "Plain(...)"
    }
}

enum class ProxyType { HTTP, SOCKS5 }

data class Proxy(val type: ProxyType, val host: String, val port: Int, val user: String?, val password: String?) {
    override fun toString() = "Proxy($type)"
}

/**
 * Where and how to send. The address, the header values and the body are templates.
 *
 * [success] and [finalFailure] are lists for [CodeList]. [maxText] is the longest `text` variable the service
 * accepts, in UTF-16 units.
 */
data class Destination(
    val id: String,
    val name: String,
    val preset: String,
    val method: String,
    val url: String,
    val headers: List<Pair<String, String>>,
    val auth: Auth,
    val body: Body,
    val success: String = "200-299",
    val finalFailure: String = "400",
    val timeoutSec: Int = 30,
    val proxy: Proxy? = null,
    val maxText: Int? = null,
) {
    override fun toString() = "Destination(id=$id, preset=$preset, url=${Mask.url(url)})"
}
