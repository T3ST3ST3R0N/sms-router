package io.github.t3st3st3r0n.smsrouter.ui

import io.github.t3st3st3r0n.smsrouter.core.Json
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private const val REPOSITORY = "T3ST3ST3R0N/sms-router"

internal enum class UpdateState { NEWER, CURRENT, EMPTY, UNAVAILABLE }

internal data class UpdateResult(val state: UpdateState, val version: String? = null) {
    // Never use a URL supplied by the release, even when it looks like a GitHub URL.
    val page: String? get() = version?.let { "https://github.com/$REPOSITORY/releases/tag/v$it" }
}

internal object UpdateCheck {
    private const val LIMIT = 65536
    private val format = Regex("""(0|[1-9][0-9]{0,8})(\.(0|[1-9][0-9]{0,8})){1,2}""")
    private val unavailable = UpdateResult(UpdateState.UNAVAILABLE)
    private val worker = ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue(1))
    @Volatile var open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }

    // Socket timeouts alone do not bound DNS or a peer sending a byte at a time.
    fun check(installed: String): UpdateResult = try {
        val task = worker.submit(Callable { request(installed) })
        try {
            task.get(10, TimeUnit.SECONDS)
        } finally {
            task.cancel(true)
        }
    } catch (_: Exception) {
        unavailable
    }

    private fun request(installed: String): UpdateResult {
        val connection = open(URL("https://api.github.com/repos/$REPOSITORY/releases/latest"))
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.setRequestProperty("User-Agent", "SMS-Router")
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            when (connection.responseCode) {
                404 -> return UpdateResult(UpdateState.EMPTY)
                200 -> Unit
                else -> return unavailable
            }
            val bytes = ByteArray(LIMIT + 1)
            var size = 0
            connection.inputStream.use { input ->
                while (true) {
                    if (Thread.currentThread().isInterrupted) return unavailable
                    val count = input.read(bytes, size, bytes.size - size)
                    if (count < 0) break
                    size += count
                    if (size > LIMIT) return unavailable
                }
            }
            val reply = Json.parse(bytes.decodeToString(0, size, throwOnInvalidSequence = true)) as? Map<*, *>
                ?: return unavailable
            for (key in listOf("draft", "prerelease")) if (key in reply && reply[key] != false) return unavailable
            val tag = reply["tag_name"] as? String ?: return unavailable
            if (!tag.startsWith('v')) return unavailable
            val latest = tag.substring(1)
            val remote = parts(latest)
            val local = parts(installed)
            for (i in 0..2) {
                if (remote[i] > local[i]) return UpdateResult(UpdateState.NEWER, latest)
                if (remote[i] < local[i]) break
            }
            return UpdateResult(UpdateState.CURRENT)
        } finally {
            connection.disconnect()
        }
    }

    private fun parts(version: String): List<Int> {
        require(format.matches(version))
        return version.split('.').map { it.toInt() } + 0
    }
}
