package io.github.t3st3st3r0n.smsrouter.send

import android.os.Build
import android.os.SystemClock
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.data.*
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

data class RunSummary(val sent: Int, val failed: Int, val waiting: Int)

internal class Runner(
    private val store: MessageStore,
    private val config: ConfigStore,
    private val now: () -> Long,
    private val online: () -> Boolean,
    private val send: (HttpRequest, Int, Proxy?) -> SendResult,
) {
    private val regex = SafeRegex(nanoTime = SystemClock::elapsedRealtimeNanos)

    internal fun evaluate(check: (RuleEngine, Message) -> List<RuleResult>) {
        val engine = RuleEngine(ZoneId.systemDefault(), regex)
        for (message in store.unevaluated()) {
            val results = try {
                check(engine, message)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            } catch (_: OutOfMemoryError) {
                return
            }
            store.finishEvaluation(message.id, results, engine.zone)
        }
    }

    @Synchronized
    fun run(): RunSummary {
        val rules = config.load().rules
        if (rules.isNotEmpty() || Settings.databaseDamagedAt == 0L) {
            evaluate { engine, message -> engine.evaluate(rules, message) }
        }
        val sent = AtomicInteger()
        val failed = AtomicInteger()
        val groups = store.due(now()).groupBy { it.destinationId }
        val tasks = groups.values.map { deliveries ->
            Callable { deliver(deliveries, sent, failed) }
        }
        // Wait for all groups even if one failed. A second run must never race a late worker.
        val futures = tasks.map { pool.submit(it) }
        var interrupted = false
        var failure: Exception? = null
        for (future in futures) {
            while (true) {
                try {
                    future.get()
                    break
                } catch (_: InterruptedException) {
                    interrupted = true
                } catch (e: java.util.concurrent.ExecutionException) {
                    failure = e
                    break
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
        failure?.let { throw it }
        return RunSummary(sent.get(), failed.get(), store.counts().waiting)
    }

    private fun deliver(group: List<Delivery>, sent: AtomicInteger, failed: AtomicInteger) {
        val id = group.first().destinationId
        val current = config.load()
        val destination = current.destinations.find { it.id == id }
        if (destination == null || id in current.incompleteIds) {
            if (config.containsDestination(id)) {
                store.postpone(id, now() + 60000)
            } else {
                for (delivery in group) {
                    store.markFailed(delivery.id, "DELETED")
                    failed.incrementAndGet()
                }
            }
            return
        }
        for (delivery in group) {
            if (!online()) return
            if (!config.containsDestination(id)) return
            val request = RequestBuilder.build(
                destination, delivery.textTemplate, delivery.message, Build.MODEL, ZoneId.of(delivery.zone),
            )
            when (val result = send(request, destination.timeoutSec, destination.proxy)) {
                is SendResult.NoAnswer -> {
                    if (result.kind == Problem.OFFLINE || !online()) return
                    val at = now() + RetryPolicy.delayMs(delivery.attempts + 1)
                    store.markRetry(delivery.id, at, result.kind.name)
                    store.postpone(id, at)
                    return
                }
                is SendResult.Answered -> {
                    val note = result.code.toString()
                    when (val verdict = Answer.judge(destination, result.code, result.retryAfter, result.body)) {
                        Verdict.Accepted -> {
                            store.markSent(delivery.id, if (request.shortened) "$note SHORTENED" else note)
                            sent.incrementAndGet()
                        }
                        is Verdict.Final -> {
                            store.markFailed(delivery.id, note)
                            failed.incrementAndGet()
                        }
                        is Verdict.Retry -> {
                            val delay = RetryPolicy.delayMs(delivery.attempts + 1, verdict.afterMs)
                            store.markRetry(delivery.id, now() + delay, note)
                        }
                    }
                }
            }
        }
    }

    private companion object {
        val pool = Executors.newFixedThreadPool(4)
    }
}
