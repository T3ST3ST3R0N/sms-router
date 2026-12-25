package io.github.t3st3st3r0n.smsrouter.send

import io.github.t3st3st3r0n.smsrouter.core.*
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.t3st3st3r0n.smsrouter.data.TestStorage
import java.security.KeyPairGenerator
import java.util.Date
import javax.net.ssl.*
import org.junit.Assert.*
import org.junit.Test

class HttpSenderTest {
    private val body = "سلام  "
    private fun send(url: String, proxy: Proxy? = null, header: String = "Sample") = HttpSender().send(
        HttpRequest("POST", url, listOf("X-Sample" to header), body.toByteArray(), false), 4, proxy,
    )

    @Test fun sendsExactBytesAndHeaders() = TinyServer().use { server ->
        val task = server.serve {
            val request = it.answer()
            assertTrue(request.contains("X-Sample: سلام\r\n"))
            assertTrue(request.endsWith("\r\n\r\n$body"))
        }
        assertEquals(200, (send(server.url, header = "سلام") as SendResult.Answered).code)
        task.verify()
    }

    @Test fun readsAtMost64KbOfAnswer() = TinyServer().use { server ->
        val task = server.serve { it.answer(text = "a".repeat(68000)) }
        assertEquals(65536, (send(server.url) as SendResult.Answered).body.length)
        task.verify()
    }

    @Test fun followsOnlySameHost307And308() {
        for (code in listOf(301, 302, 307, 308)) TinyServer().use { server ->
            val follow = code >= 307
            val first = server.serve { it.answer(code, "Location: /next\r\n") }
            val result = java.util.concurrent.FutureTask { send(server.url) }
            Thread(result).start()
            first.verify()
            if (follow) server.serve {
                val request = it.answer()
                assertTrue(request.startsWith("POST /next "))
                assertTrue(request.endsWith(body))
            }.verify()
            assertEquals(if (follow) 200 else code, (result.get() as SendResult.Answered).code)
            val other = server.serve { it.answer(code, "Location: http://example.invalid/\r\n") }
            assertEquals(code, (send(server.url) as SendResult.Answered).code)
            other.verify()
        }
    }

    @Test fun usesHttpAndSocks5Proxy() {
        for (type in ProxyType.entries) for (auth in listOf(false, true)) TinyServer().use { server ->
            val proxy = Proxy(type, "127.0.0.1", server.port, if (auth) "demo" else null, if (auth) "test" else null)
            val task = server.serve { socket ->
                if (type == ProxyType.SOCKS5) {
                    val input = socket.getInputStream()
                    val out = socket.getOutputStream()
                    assertEquals(5, input.read())
                    val method = if (auth) 2.toByte() else 0.toByte()
                    assertTrue(method in input.bytes(input.read()))
                    out.write(byteArrayOf(5, method))
                    if (auth) {
                        assertEquals(1, input.read())
                        assertEquals("demo", String(input.bytes(input.read())))
                        assertEquals("test", String(input.bytes(input.read())))
                        out.write(byteArrayOf(1, 0))
                    }
                    assertArrayEquals(byteArrayOf(5, 1, 0, 3), input.bytes(4))
                    assertEquals("example.invalid", String(input.bytes(input.read())))
                    assertArrayEquals(byteArrayOf(0, 80), input.bytes(2))
                    out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 80))
                }
                val request = socket.answer()
                assertEquals(type == ProxyType.HTTP, request.startsWith("POST http://example.invalid/"))
                assertEquals(auth && type == ProxyType.HTTP, request.contains("Proxy-Authorization: Basic ZGVtbzp0ZXN0"))
            }
            assertEquals(200, (send("http://example.invalid/", proxy) as SendResult.Answered).code)
            task.verify()
        }
    }

    @Test fun wrongClockGivesCertificateProblem() {
        val tomorrow = System.currentTimeMillis() + TestStorage.DAY
        val alias = "future-test"
        val keys = TestStorage.androidKeys()
        try {
            KeyPairGenerator.getInstance("EC", "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    // Android TLS passes the already hashed handshake to the signing key.
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                    .setCertificateNotBefore(Date(tomorrow))
                    .setCertificateNotAfter(Date(tomorrow + TestStorage.DAY))
                    .build())
                generateKeyPair()
            }
            val cert = keys.getCertificate(alias) as java.security.cert.X509Certificate
            assertThrows(java.security.cert.CertificateNotYetValidException::class.java) { cert.checkValidity() }
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            managers.init(keys, null)
            val tls = SSLContext.getInstance("TLS")
            tls.init(managers.keyManagers, null, null)
            tls.serverSocketFactory.createServerSocket(0).use { server ->
                server.soTimeout = 8000
                val handshake = java.util.concurrent.FutureTask {
                    (server.accept() as SSLSocket).use {
                        try {
                            it.startHandshake()
                        } catch (_: SSLException) {
                            // The client must reject the certificate.
                        }
                    }
                }
                Thread(handshake).start()
                val result = send("https://127.0.0.1:${server.localPort}/")
                assertEquals(SendResult.NoAnswer(Problem.CERTIFICATE), result)
                handshake.verify()
            }
        } finally {
            keys.deleteEntry(alias)
        }
    }

    @Test fun handshakeNeedsCertificateEvidence() {
        val cut = SSLHandshakeException("cut").apply { initCause(java.io.EOFException()) }
        assertEquals(Problem.OTHER, problem(cut, false))
        val early = SSLHandshakeException("early").apply { initCause(java.security.cert.CertificateNotYetValidException()) }
        assertEquals(Problem.CERTIFICATE, problem(early, false))
    }

    @Test fun cutHandshakeIsNotACertificateProblem() = TinyServer().use { server ->
        val task = server.serve { it.getInputStream().read() }
        val result = send(server.url.replace("http:", "https:"))
        task.verify()
        assertTrue(result is SendResult.NoAnswer)
        assertNotEquals(SendResult.NoAnswer(Problem.CERTIFICATE), result)
    }

    private fun timedRequest(header: String, response: String, drip: Boolean): SendResult = TinyServer().use { server ->
        val task = server.serve { socket ->
            val input = socket.getInputStream().bufferedReader()
            while (!input.readLine().isNullOrEmpty()) Unit
            val out = socket.getOutputStream()
            out.write(response.toByteArray())
            if (drip) {
                try {
                    repeat(15) {
                        Thread.sleep(200)
                        out.write(65)
                        out.flush()
                    }
                } catch (_: java.io.IOException) {
                    // The client closed the socket at its deadline.
                }
            }
        }
        val start = android.os.SystemClock.elapsedRealtime()
        val result = HttpSender().send(HttpRequest("GET", server.url, listOf("X-Sample" to header), null, false), 1, null)
        val elapsed = android.os.SystemClock.elapsedRealtime() - start
        task.verify()
        assertTrue("took $elapsed ms", elapsed < 2200)
        result
    }

    @Test fun totalDeadlineCoversDrippingHeaders() {
        for (header in listOf("Sample", "سلام")) {
            val result = timedRequest(header, "HTTP/1.1 200 OK\r\nX-Drip: ", true)
            assertEquals(SendResult.NoAnswer(Problem.TIMEOUT), result)
        }
    }

    @Test fun acceptedStatusSurvivesBrokenBody() {
        for (header in listOf("Sample", "سلام")) {
            val result = timedRequest(header, "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\ninvalid\r\n", false)
            assertEquals(200, (result as SendResult.Answered).code)
        }
    }

    @Test fun acceptedStatusSurvivesDrippingBody() {
        for (header in listOf("Sample", "سلام")) {
            val result = timedRequest(header, "HTTP/1.1 202 OK\r\nContent-Length: 15\r\n\r\n", true)
            assertEquals(202, (result as SendResult.Answered).code)
        }
    }
}
