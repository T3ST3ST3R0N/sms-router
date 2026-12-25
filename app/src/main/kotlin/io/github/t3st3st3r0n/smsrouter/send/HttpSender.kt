package io.github.t3st3st3r0n.smsrouter.send

import io.github.t3st3st3r0n.smsrouter.core.HttpRequest
import io.github.t3st3st3r0n.smsrouter.core.Proxy
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.*
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

sealed interface SendResult {
    data class Answered(val code: Int, val retryAfter: String?, val body: String) : SendResult {
        override fun toString() = "Answered($code)"
    }

    data class NoAnswer(val kind: Problem) : SendResult
}

enum class Problem { OFFLINE, DNS, REFUSED, TIMEOUT, CERTIFICATE, PROXY, HTTP_BLOCKED, OTHER }

internal class Response(val answer: SendResult.Answered, val location: String?)

class HttpSender {
    fun send(r: HttpRequest, timeoutSec: Int, proxy: Proxy?): SendResult {
        try {
            var url = URL(r.url)
            require(url.protocol == "http" || url.protocol == "https")
            if (url.protocol == "http" && !android.security.NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(url.host)) {
                return SendResult.NoAnswer(Problem.HTTP_BLOCKED)
            }
            val timeout = timeoutSec * 1000
            repeat(6) { hop ->
                val response = if (proxy != null || r.headers.any { h -> h.second.any { it.code > 127 } }) {
                    SocketRequest.exchange(url, r, timeout, proxy)
                } else {
                    direct(url, r, timeout)
                }
                val answer = response.answer
                if (answer.code == 407 && proxy != null) return SendResult.NoAnswer(Problem.PROXY)
                if (answer.code !in listOf(307, 308) || response.location == null || hop == 5) return answer
                val next = URL(url, response.location)
                // Never carry private headers or SMS to another origin or downgrade TLS.
                if (!url.host.equals(next.host, true) || url.protocol != next.protocol ||
                    url.effectivePort != next.effectivePort || next.userInfo != null) return answer
                url = next
            }
        } catch (e: Exception) {
            val kind = when {
                generateSequence<Throwable>(e) { it.cause }.take(12).any {
                    it is SSLHandshakeException || it is SSLPeerUnverifiedException || it is CertificateException
                } -> Problem.CERTIFICATE
                e is SocketTimeoutException -> Problem.TIMEOUT
                proxy != null -> Problem.PROXY
                e is UnknownHostException -> Problem.DNS
                e is ConnectException -> Problem.REFUSED
                else -> Problem.OTHER
            }
            return SendResult.NoAnswer(kind)
        }
        return SendResult.NoAnswer(Problem.OTHER)
    }

    private fun direct(url: URL, r: HttpRequest, timeout: Int): Response {
        val c = url.openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        try {
            c.connectTimeout = timeout
            c.readTimeout = timeout
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.requestMethod = r.method
            for ((name, value) in r.headers) if (userHeader(name)) c.addRequestProperty(name, value)
            r.body?.let {
                c.doOutput = true
                c.setFixedLengthStreamingMode(it.size)
                c.outputStream.use { out -> out.write(it) }
            }
            val code = c.responseCode
            require(code in 100..599)
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val body = stream?.use { it.limitedText() }.orEmpty()
            return Response(SendResult.Answered(code, c.getHeaderField("Retry-After"), body), c.getHeaderField("Location"))
        } finally {
            c.disconnect()
        }
    }
}

internal val URL.effectivePort get() = if (port == -1) defaultPort else port

internal fun userHeader(name: String) = name.lowercase() !in setOf(
    "host", "content-length", "transfer-encoding", "connection", "proxy-authorization", "proxy-connection",
)

internal const val LIMIT = 65536

internal fun InputStream.limitedText(size: Int = LIMIT): String {
    val bytes = ByteArrayOutputStream()
    copyLimited(bytes, size)
    return bytes.toString("UTF-8")
}

internal fun InputStream.copyLimited(out: ByteArrayOutputStream, count: Int) {
    val buffer = ByteArray(4096)
    var left = minOf(count, LIMIT - out.size())
    while (left > 0) {
        val read = read(buffer, 0, minOf(buffer.size, left))
        if (read < 0) break
        out.write(buffer, 0, read)
        left -= read
    }
}
