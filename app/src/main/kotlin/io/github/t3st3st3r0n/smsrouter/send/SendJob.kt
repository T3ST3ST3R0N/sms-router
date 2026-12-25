package io.github.t3st3st3r0n.smsrouter.send

import android.app.job.*
import android.content.ComponentName
import android.content.Context
import kotlin.concurrent.thread

class SendJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "send-job") {
            val retry = try {
                Pipeline.fromJob(this)
                false
            } catch (_: Exception) {
                true
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val ID = 4

        fun schedule(c: Context, delayMs: Long?) {
            val scheduler = c.getSystemService(JobScheduler::class.java)!!
            if (delayMs == null) {
                scheduler.cancel(ID)
            } else {
                scheduler.schedule(JobInfo.Builder(ID, ComponentName(c, SendJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setMinimumLatency(delayMs).build())
            }
        }
    }
}
