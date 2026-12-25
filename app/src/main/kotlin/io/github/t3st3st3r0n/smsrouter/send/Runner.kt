package io.github.t3st3st3r0n.smsrouter.send

import android.os.Build
import android.os.SystemClock
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.data.*
import io.github.t3st3st3r0n.smsrouter.data.ConfigStore.Target
import java.time.ZoneId
import java.util.concurrent.CompletableFuture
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

    private val tails = mutableMapOf<String, CompletableFuture<Unit>>()

    internal fun evaluate(
        messages: List<Message> = store.unevaluated(),
        retries: Map<String, List<MessageStore.RuleRetry>> = store.ruleRetries(),
        check: (RuleEngine, Message) -> List<RuleResult>,
    ) {
        val zone = ZoneId.systemDefault()
        // Give messages refused during cooldown a turn before the one that exhausted the time limit.
        for (message in messages.sortedBy { retries[it.id]?.maxOf { retry -> retry.attempts } ?: 0 }) {
            val original = retries[message.id]?.first()?.zone
            val engine = RuleEngine(original?.let { ZoneId.of(it) } ?: zone, regex)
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

    fun run(): RunSummary = start().get()

    /** Serialize evaluation and dispatch, never the network wait. Each destination has its own chain. */
    @Synchronized
    fun start(): CompletableFuture<RunSummary> {
        val messages = store.unevaluated()
        val rules = config.rules()
        if (rules.isNotEmpty() || Settings.databaseDamagedAt == 0L) {
            val retries = store.ruleRetries()
            evaluate(messages, retries) { engine, message ->
                val retry = retries[message.id]
                val selected = if (retry == null) rules else rules.filter { rule -> retry.any { it.ruleId == rule.id } }
                engine.evaluate(selected, message)
            }
        }
        val sent = AtomicInteger()
        val failed = AtomicInteger()
        val tasks = store.dueDestinations(now()).map { id ->
            val previous = tails[id] ?: CompletableFuture.completedFuture(Unit)
            val task = previous.handleAsync({ _, _ -> deliver(id, sent, failed) }, pool)
            tails[id] = task
            task.whenComplete { _, _ ->
                synchronized(this) { tails.remove(id, task) }
            }
        }
        return CompletableFuture.allOf(*tasks.toTypedArray()).thenApply {
            RunSummary(sent.get(), failed.get(), store.counts().waiting)
        }
    }

    private fun deliver(id: String, sent: AtomicInteger, failed: AtomicInteger) {
        // Refresh after the previous run. It may have sent or postponed the entire group.
        val group = store.due(now(), id).sortedBy { it.attempts }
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
            val request = try {
                RequestBuilder.build(destination, delivery.textTemplate, delivery.message, Build.MODEL, ZoneId.of(delivery.zone))
            } catch (_: Exception) {
                // Template errors may contain private values. Only persist a stable category.
                store.markRetry(delivery.id, now() + RetryPolicy.delayMs(delivery.attempts + 1), "REQUEST")
                continue
            }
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
