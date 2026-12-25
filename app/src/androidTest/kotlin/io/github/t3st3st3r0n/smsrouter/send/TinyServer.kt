package io.github.t3st3st3r0n.smsrouter.send

import java.io.Closeable
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class TinyServer : Closeable {
    private val listener = ServerSocket(0)
    val port = listener.localPort
    val url = "http://127.0.0.1:$port/test"

    fun serve(work: (Socket) -> Unit): FutureTask<Unit> {
        val task = FutureTask {
            listener.soTimeout = 8000
            listener.accept().use {
                it.soTimeout = 5000
                work(it)
            }
        }
        thread(isDaemon = true) { task.run() }
        return task
    }

    override fun close() = listener.close()
}

fun FutureTask<Unit>.verify() { get(10, TimeUnit.SECONDS) }

fun InputStream.bytes(n: Int) = ByteArray(n) { read().also { check(it >= 0) }.toByte() }

fun Socket.answer(code: Int = 200, extra: String = "", text: String = ""): String {
    val input = getInputStream()
    val head = ArrayList<Byte>()
    while (head.takeLast(4) != listOf<Byte>(13, 10, 13, 10)) head.add(input.bytes(1)[0])
    val headers = head.toByteArray().toString(Charsets.UTF_8)
    val length = Regex("(?i)Content-Length: *(\\d+)").find(headers)?.groupValues?.get(1)?.toInt() ?: 0
    val body = input.bytes(length)
    val response = "HTTP/1.1 $code Answer\r\nConnection: close\r\n${extra}Content-Length: ${text.toByteArray().size}\r\n\r\n$text"
    getOutputStream().write(response.toByteArray())
    return headers + body.toString(Charsets.UTF_8)
}
