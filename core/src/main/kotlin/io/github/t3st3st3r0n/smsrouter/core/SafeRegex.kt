package io.github.t3st3st3r0n.smsrouter.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** [refused] means no match ran because another message triggered the cooldown. */
class RegexTimeout(val refused: Boolean = false) : Exception("Regex took too long")

/**
 * Runs regular expressions with a time limit.
 *
 * A running match cannot be stopped, on Android least of all, so each one gets its own daemon thread and the
 * caller stops waiting. The pattern is then refused for 10 minutes, so that stuck threads cannot pile up.
 *
 * [nanoTime] measures those minutes. Android must pass `SystemClock.elapsedRealtimeNanos`: the default stops
 * while the phone sleeps, so a refusal could last for hours.
 */
class SafeRegex(val timeoutMs: Long = 500, private val nanoTime: () -> Long = System::nanoTime) {
    /** Patterns that timed out, and when. */
    private val slow = ConcurrentHashMap<String, Long>()

    /**
     * True if [pattern] matches anywhere in [text].
     *
     * Throws [RegexTimeout] after the time limit, or at once while the pattern is refused,
     * [PatternSyntaxException] for a bad pattern, and [IllegalStateException] if the match fails in another way.
     * On Android, a text far longer than any SMS can run out of memory for backtracking, which looks like no match.
     */
    fun find(pattern: String, text: String): Boolean {
        val since = slow[pattern]
        if (since != null) {
            if (nanoTime() - since < REFUSED_NANOS) throw RegexTimeout(refused = true)
            slow.remove(pattern, since)
        }
        return limited(pattern) { Pattern.compile(pattern).matcher(text).find() }
    }

    /** Says what is wrong with [pattern], or returns null if it can be used. */
    fun problem(pattern: String): String? = try {
        limited(pattern) { Pattern.compile(pattern) }
        null
    } catch (e: PatternSyntaxException) {
        e.description ?: "Bad regex"
    } catch (e: RegexTimeout) {
        e.message
    } catch (e: IllegalStateException) {
        e.message
    }

    private fun <T> limited(pattern: String, work: () -> T): T {
        val task = FutureTask(work)
        val thread = Thread(task, "regex")
        thread.isDaemon = true
        thread.start()
        try {
            return task.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            slow[pattern] = nanoTime()
            thread.priority = Thread.MIN_PRIORITY
            throw RegexTimeout()
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is OutOfMemoryError) throw cause
            if (cause is InterruptedException) throw cause
            if (cause is PatternSyntaxException) throw cause
            // Only the type: the message of an unknown error could quote the text.
            throw IllegalStateException("Regex failed: ${cause?.javaClass?.simpleName}")
        }
    }

    private companion object {
        val REFUSED_NANOS = TimeUnit.MINUTES.toNanos(10)
    }
}
