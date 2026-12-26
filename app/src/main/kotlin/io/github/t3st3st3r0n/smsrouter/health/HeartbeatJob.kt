package io.github.t3st3st3r0n.smsrouter.health

import android.app.job.*
import android.content.ComponentName
import android.content.Context
import android.os.Build
import io.github.t3st3st3r0n.smsrouter.App
import io.github.t3st3st3r0n.smsrouter.core.HttpRequest
import io.github.t3st3st3r0n.smsrouter.core.Json
import io.github.t3st3st3r0n.smsrouter.data.MessageStore
import io.github.t3st3st3r0n.smsrouter.data.Settings
import io.github.t3st3st3r0n.smsrouter.send.*
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class HeartbeatJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "heartbeat") {
            try {
                send(this, (application as App).messages)
            } catch (_: Exception) {
                // The next period is a new heartbeat. Never put these in the message queue.
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val ID = 6

        fun schedule(c: Context) {
            val scheduler = c.getSystemService(JobScheduler::class.java)!!
            val minutes = Settings.heartbeatMinutes
            if (minutes <= 0) {
                scheduler.cancel(ID)
                return
            }
            val interval = TimeUnit.MINUTES.toMillis(minutes.coerceAtLeast(15).toLong())
            if (scheduler.getPendingJob(ID)?.intervalMillis == interval) return
            val builder = JobInfo.Builder(ID, ComponentName(c, HeartbeatJob::class.java))
                .setPersisted(true).setPeriodic(interval)
            if (Build.VERSION.SDK_INT >= 28) builder.setRequiredNetwork(SendJob.networkRequest())
            scheduler.schedule(builder.build())
        }

        internal fun send(c: Context, store: MessageStore): SendResult? {
            if (Settings.heartbeatMinutes <= 0) return null
            val address = Settings.heartbeatAddress ?: return null
            val counts = store.counts()
            val version = c.packageManager.getPackageInfo(c.packageName, 0).versionName
            val data = Json.write(mapOf("app" to "sms-router", "version" to version,
                "waiting" to counts.waiting, "failed" to counts.failed, "lastReceivedAt" to counts.lastReceivedAt))
            val request = HttpRequest("POST", address, listOf("Content-Type" to "application/json"), data.toByteArray(), false)
            return HttpSender().send(request, 15, null)
        }
    }
}
