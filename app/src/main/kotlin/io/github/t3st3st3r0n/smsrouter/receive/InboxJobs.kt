package io.github.t3st3st3r0n.smsrouter.receive

import android.app.job.*
import android.content.ComponentName
import android.content.Context
import android.provider.Telephony.Sms
import io.github.t3st3st3r0n.smsrouter.App
import io.github.t3st3st3r0n.smsrouter.send.Pipeline
import io.github.t3st3st3r0n.smsrouter.data.MessageStore
import io.github.t3st3st3r0n.smsrouter.data.Settings
import io.github.t3st3st3r0n.smsrouter.health.Health
import io.github.t3st3st3r0n.smsrouter.health.HeartbeatJob
import java.util.concurrent.Executors

object InboxJobs {
    internal const val CHANGE = 1
    internal const val HOURLY = 2
    private const val CHECK = 3

    fun scheduleAll(c: Context) {
        val scheduler = c.getSystemService(JobScheduler::class.java)!!
        val service = ComponentName(c, InboxJob::class.java)
        if (scheduler.getPendingJob(HOURLY)?.isPersisted != true) {
            scheduler.schedule(JobInfo.Builder(HOURLY, service).setPersisted(true).setPeriodic(3600000).build())
        }
        if (scheduler.getPendingJob(CHANGE) == null) listen(c)
        scheduler.schedule(JobInfo.Builder(CHECK, service).setMinimumLatency(0).build())
        HeartbeatJob.schedule(c)
    }

    internal fun listen(c: Context) {
        val trigger = JobInfo.TriggerContentUri(Sms.CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS)
        c.getSystemService(JobScheduler::class.java)!!.schedule(
            JobInfo.Builder(CHANGE, ComponentName(c, InboxJob::class.java)).addTriggerContentUri(trigger).build(),
        )
    }
}

class InboxJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        worker.execute {
            var retry = false
            try {
                val app = application as App
                val now = System.currentTimeMillis()
                retry = process(params.jobId, now, app.messages, { app.scanner.scan(now) },
                    { Pipeline.kick(app) }, { Health.refresh(app) })
                if (params.jobId == InboxJobs.CHANGE) InboxJobs.listen(app)
            } catch (_: Exception) {
                retry = true
            } finally {
                jobFinished(params, retry)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        internal fun process(id: Int, now: Long, store: MessageStore, scan: () -> Unit,
                             kick: () -> Unit, checkHealth: () -> Unit): Boolean {
            var retry = runCatching(scan).isFailure
            if (runCatching(kick).isFailure) retry = true
            if (id == InboxJobs.HOURLY) {
                val failed = runCatching { store.prune(now, Settings.keepSentDays) }.isFailure
                if (failed) retry = true
                if (runCatching { Settings.cleanupFailed = failed }.isFailure) retry = true
                if (runCatching(checkHealth).isFailure) retry = true
            }
            return retry
        }

        private val worker = Executors.newSingleThreadExecutor()
    }
}
