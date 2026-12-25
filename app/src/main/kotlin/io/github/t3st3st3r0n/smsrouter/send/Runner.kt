package io.github.t3st3st3r0n.smsrouter.send

import android.os.Build
import android.os.SystemClock
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.data.*
import io.github.t3st3st3r0n.smsrouter.data.ConfigStore.Target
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

    internal fun evaluate(messages: List<Message> = store.unevaluated(), check: (RuleEngine, Message) -> List<RuleResult>) {
        val engine = RuleEngine(ZoneId.systemDefault(), regex)
        for (message in messages) {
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
        // Do not apply a stale empty rule list to a message received after setup.
        val messages = store.unevaluated()
        val rules = config.rules()
        if (rules.isNotEmpty() || Settings.databaseDamagedAt == 0L) {
            evaluate(messages) { engine, message -> engine.evaluate(rules, message) }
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
        for (delivery in group) {
            val destination = when (val target = config.target(delivery)) {
                Target.Finished -> continue
                Target.Locked -> {
                    store.postpone(id, now() + 60000)
                    return
                }
                Target.Deleted -> {
                    store.markFailed(delivery.id, "DELETED")
                    failed.incrementAndGet()
                    continue
                }
                is Target.Ready -> target.destination
            }
            if (!online()) return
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
