package io.github.t3st3st3r0n.smsrouter.send

import io.github.t3st3st3r0n.smsrouter.core.HttpRequest
import io.github.t3st3st3r0n.smsrouter.core.Proxy
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.*
import java.security.cert.CertificateException
import java.util.concurrent.*
import javax.net.ssl.SSLPeerUnverifiedException

sealed interface SendResult {
    data class Answered(val code: Int, val retryAfter: String?, val body: String) : SendResult {
        override fun toString() = "Answered($code)"
    }

    data class NoAnswer(val kind: Problem) : SendResult
}

enum class Problem { OFFLINE, DNS, REFUSED, TIMEOUT, CERTIFICATE, PROXY, HTTP_BLOCKED, OTHER }

internal class Response(val answer: SendResult.Answered, val location: String?)

/** One budget across DNS, connect, writes, response and all redirects. */
internal class Attempt {
    @Volatile private var aborted = false
    @Volatile private var close: Runnable? = null
    @Volatile var received: SendResult.Answered? = null
        private set

    fun beginHop() {
        received = null
        if (aborted) throw SocketTimeoutException()
    }

    fun watch(action: Runnable) {
        close = action
        if (aborted) throw SocketTimeoutException()
    }

    fun abort() {
        aborted = true
        // Some platform implementations block disconnect until a read returns.
        close?.let { action ->
            cleanup.execute {
                try {
                    action.run()
                } catch (_: Exception) {
                    // The network worker also closes the connection when it exits.
                }
            }
        }
    }

    /** The body is optional retry advice. Reading or closing it cannot undo the server's status. */
    fun response(code: Int, retryAfter: String?, location: String?, body: () -> String): Response {
        val headers = SendResult.Answered(code, retryAfter, "")
        if (code != 407) received = headers
        val answer = try {
            headers.copy(body = body())
        } catch (_: Exception) {
            headers
        }
        return Response(answer, location)
    }

    private companion object {
        val cleanup = Executors.newFixedThreadPool(2)
    }
}

class HttpSender {
    fun send(r: HttpRequest, timeoutSec: Int, proxy: Proxy?): SendResult {
        val attempt = Attempt()
        val task = try {
            network.submit(Callable { exchange(r, timeoutSec * 1000, proxy, attempt) })
        } catch (_: RejectedExecutionException) {
            return SendResult.NoAnswer(Problem.TIMEOUT)
        }
        try {
            return task.get(timeoutSec.toLong(), TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            return attempt.received ?: SendResult.NoAnswer(Problem.TIMEOUT)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return attempt.received ?: SendResult.NoAnswer(Problem.OTHER)
        } finally {
            if (task.cancel(true)) attempt.abort()
        }
    }

    private fun exchange(r: HttpRequest, timeout: Int, proxy: Proxy?, attempt: Attempt): SendResult {
        try {
            var url = URL(r.url)
            require(url.protocol == "http" || url.protocol == "https")
            if (url.protocol == "http" && !android.security.NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(url.host)) {
                return SendResult.NoAnswer(Problem.HTTP_BLOCKED)
            }
            repeat(6) { hop ->
                attempt.beginHop()
                val response = if (proxy != null || r.headers.any { h -> h.second.any { it.code > 127 } }) {
                    SocketRequest.exchange(url, r, timeout, proxy, attempt)
                } else {
                    direct(url, r, timeout, attempt)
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
            return attempt.received ?: SendResult.NoAnswer(problem(e, proxy != null))
        }
        return SendResult.NoAnswer(Problem.OTHER)
    }

    private fun direct(url: URL, r: HttpRequest, timeout: Int, attempt: Attempt): Response {
        val c = url.openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        try {
            attempt.watch { c.disconnect() }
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
            return attempt.response(code, c.getHeaderField("Retry-After"), c.getHeaderField("Location")) {
                val stream = if (code >= 400) c.errorStream else c.inputStream
                stream?.use { it.limitedText() }.orEmpty()
            }
        } finally {
            c.disconnect()
        }
    }

    private companion object {
        // Four active sends plus bounded headroom for timed-out platform calls still unwinding.
        val network = ThreadPoolExecutor(0, 8, 30, TimeUnit.SECONDS, SynchronousQueue())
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

internal fun problem(e: Exception, viaProxy: Boolean): Problem = when {
    generateSequence<Throwable>(e) { it.cause }.take(12).any {
        it is SSLPeerUnverifiedException || it is CertificateException || it is java.security.cert.CertPathValidatorException
    } -> Problem.CERTIFICATE
    e is SocketTimeoutException -> Problem.TIMEOUT
    viaProxy -> Problem.PROXY
    e is UnknownHostException -> Problem.DNS
    e is ConnectException -> Problem.REFUSED
    else -> Problem.OTHER
}
