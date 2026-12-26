package io.github.t3st3st3r0n.smsrouter.send

import android.content.Context
import android.net.ConnectivityManager
import io.github.t3st3st3r0n.smsrouter.App
import java.util.concurrent.*

object Pipeline {
    private val healthWorker = Executors.newSingleThreadExecutor()
    private val worker = Executors.newSingleThreadExecutor()
    private var runner: Runner? = null

    /** Store first. A process death during the first attempt must leave another wakeup behind. */
    fun kick(c: Context, waitMs: Long = 0): CompletableFuture<RunSummary> {
        val task = enqueue(c)
        if (waitMs > 0) {
            try {
                task.get(waitMs, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                // Keep sending after the broadcast finishes when Android lets us.
            }
        }
        return task
    }

    fun runNow(c: Context): RunSummary = enqueue(c).get()

    internal fun fromJob(c: Context) = enqueue(c, fromJob = true).get()

    @Synchronized
    private fun enqueue(c: Context, fromJob: Boolean = false): CompletableFuture<RunSummary> {
        val app = c.applicationContext as App
        if (!fromJob) SendJob.schedule(app, 10000)
        return CompletableFuture.supplyAsync({
            val network = app.getSystemService(ConnectivityManager::class.java)!!
            val active = runner ?: Runner(app.messages, app.config, System::currentTimeMillis,
                { network.activeNetwork != null }, HttpSender()::send).also { runner = it }
            active.start()
        }, worker).thenCompose { it }.thenApplyAsync({ result ->
            synchronized(this) {
                val now = System.currentTimeMillis()
                val next = app.messages.nextAt(now)
                val delay = listOfNotNull(next?.let { (it - now).coerceAtLeast(0) }, app.messages.evaluationDelay()).minOrNull()
                if (!fromJob || delay != null) SendJob.schedule(app, delay)
            }
            result
        }, worker).whenComplete { _, _ ->
            healthWorker.execute {
                runCatching { io.github.t3st3st3r0n.smsrouter.health.Health.refresh(app) }
            }
        }
    }
}
