package io.github.t3st3st3r0n.smsrouter.send

import io.github.t3st3st3r0n.smsrouter.core.HttpRequest
import io.github.t3st3st3r0n.smsrouter.core.userHeader
import io.github.t3st3st3r0n.smsrouter.core.Proxy
import io.github.t3st3st3r0n.smsrouter.core.ProxyType
import java.io.*
import java.net.*
import java.util.Base64
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** UTF-8 header values and proxy tunnels need control of the wire bytes, including where DNS runs. */
internal object SocketRequest {
    fun exchange(url: URL, r: HttpRequest, timeout: Int, proxy: Proxy?, attempt: Attempt): Response {
        val host = IDN.toASCII(url.host)
        val port = url.effectivePort
        val tls = url.protocol == "https"
        val authority = if (port == url.defaultPort) host else "$host:$port"
        val absolute = proxy?.type == ProxyType.HTTP && !tls
        val path = url.file.ifEmpty { "/" }.let { if (it.startsWith('?')) "/$it" else it }
        val target = (if (absolute) "http://$authority" else "") + path
        require(target.none { it.isISOControl() || it == ' ' } && host.none { it.isISOControl() })
        Socket(java.net.Proxy.NO_PROXY).use { socket ->
            attempt.watch { socket.close() }
            socket.soTimeout = timeout
            val address = InetSocketAddress(proxy?.host ?: host, proxy?.port ?: port)
            socket.connect(address, timeout)
            // Credentials are scoped to this socket. No process-wide password callback can answer a server challenge.
            val auth = if (proxy?.type == ProxyType.HTTP && proxy.user != null) {
                val pair = "${proxy.user}:${proxy.password.orEmpty()}".toByteArray()
                "Proxy-Authorization: Basic ${Base64.getEncoder().encodeToString(pair)}\r\n"
            } else ""
            if (proxy?.type == ProxyType.SOCKS5) socks(socket, proxy, host, port)
            if (proxy?.type == ProxyType.HTTP && tls) {
                socket.write("CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\n$auth\r\n")
                val input = socket.getInputStream()
                require(input.status() == 200)
                input.headers()
            }
            val connection = if (tls) secure(socket, host, port) else socket
            connection.use {
                val head = buildString {
                    append("${r.method} $target HTTP/1.1\r\nHost: $authority\r\nConnection: close\r\n")
                    if (absolute) append(auth)
                    for ((name, value) in r.headers) if (userHeader(name)) append("$name: $value\r\n")
                    r.body?.let { append("Content-Length: ${it.size}\r\n") }
                    append("\r\n")
                }
                it.write(head)
                r.body?.let { bytes -> connection.getOutputStream().write(bytes) }
                val input = it.getInputStream().buffered()
                val code = input.status()
                val headers = input.headers()
                return attempt.response(code, headers["retry-after"], headers["location"]) {
                    when {
                        r.method == "HEAD" || code == 204 || code == 304 -> ""
                        headers["transfer-encoding"].equals("chunked", true) -> input.chunks()
                        else -> input.limitedText(headers["content-length"]?.toIntOrNull() ?: LIMIT)
                    }
                }
            }
        }
    }

    private fun secure(socket: Socket, host: String, port: Int): SSLSocket {
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val tls = factory.createSocket(socket, host.removeSurrounding("[", "]"), port, true) as SSLSocket
        tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        tls.startHandshake()
        return tls
    }

    private fun socks(socket: Socket, proxy: Proxy, host: String, port: Int) {
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        fun field(text: String) {
            val bytes = text.toByteArray()
            require(bytes.size <= 255)
            output.writeByte(bytes.size)
            output.write(bytes)
        }
        val method = if (proxy.user != null) 2 else 0
        output.write(byteArrayOf(5, 1, method.toByte()))
        require(input.read() == 5 && input.read() == method)
        if (method == 2) {
            output.writeByte(1)
            field(proxy.user.orEmpty())
            field(proxy.password.orEmpty())
            require(input.read() == 1 && input.read() == 0)
        }
        output.write(byteArrayOf(5, 1, 0, 3))
        field(host)
        output.writeShort(port)
        require(input.read() == 5 && input.read() == 0 && input.read() == 0)
        val length = when (input.read()) {
            1 -> 4
            3 -> input.readUnsignedByte()
            4 -> 16
            else -> throw IOException()
        }
        input.readFully(ByteArray(length + 2))
    }

    private fun Socket.write(text: String) = getOutputStream().write(text.toByteArray())

    private fun InputStream.line(): String = buildString {
        while (length < 8192) {
            val byte = read()
            if (byte == -1) throw EOFException()
            if (byte == 10) return@buildString
            if (byte != 13) append(byte.toChar())
        }
        throw IOException()
    }

    private fun InputStream.status(): Int {
        val parts = line().split(' ', limit = 3)
        require(parts.first() in listOf("HTTP/1.0", "HTTP/1.1"))
        return parts[1].toInt().also { require(it in 200..599) }
    }

    private fun InputStream.headers(): Map<String, String> {
        val result = mutableMapOf<String, String>()
        repeat(128) {
            val line = line()
            if (line.isEmpty()) return result
            result[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
        }
        throw IOException()
    }

    private fun InputStream.chunks(): String {
        val out = ByteArrayOutputStream()
        while (out.size() < LIMIT) {
            val size = line().substringBefore(';').trim().toInt(16)
            require(size >= 0)
            if (size == 0) break
            copyLimited(out, size)
            if (out.size() < LIMIT) require(line().isEmpty())
        }
        return out.toString("UTF-8")
    }
}
