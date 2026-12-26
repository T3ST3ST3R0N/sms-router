package io.github.t3st3st3r0n.smsrouter.send

import android.app.job.*
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build.VERSION.SDK_INT
import kotlin.concurrent.thread

class SendJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "send-job") {
            val retry = try {
                if (params.jobId == HEALTH) {
                    io.github.t3st3st3r0n.smsrouter.health.Health.refresh(application as io.github.t3st3st3r0n.smsrouter.App)
                } else Pipeline.fromJob(this)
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
        private const val HEALTH = 5

        // This wakeup must also run when the phone has no network.
        internal fun scheduleHealth(c: Context, delay: Long?) {
            val scheduler = c.getSystemService(JobScheduler::class.java)!!
            if (delay == null) scheduler.cancel(HEALTH)
            else scheduler.schedule(JobInfo.Builder(HEALTH, ComponentName(c, SendJob::class.java))
                .setMinimumLatency(delay).setOverrideDeadline(delay).build())
        }

        /**
         * Like NETWORK_TYPE_ANY, but without VALIDATED. The builder demands NOT_VPN and NOT_RESTRICTED by default, and
         * JobInfo removes both too: with them, the job would never run while a VPN is on.
         */
        fun networkRequest() = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED).build()

        internal fun build(c: Context, delayMs: Long, expedite: Boolean = true): JobInfo {
            val builder = JobInfo.Builder(ID, ComponentName(c, SendJob::class.java))
            if (SDK_INT >= 28) builder.setRequiredNetwork(networkRequest())
            if (SDK_INT >= 31 && delayMs == 0L && expedite) builder.setExpedited(true)
            else builder.setMinimumLatency(delayMs)
            return builder.build()
        }

        fun schedule(c: Context, delayMs: Long?) {
            val scheduler = c.getSystemService(JobScheduler::class.java)!!
            if (delayMs == null) {
                scheduler.cancel(ID)
            } else {
                // On Oreo an unconstrained job would otherwise loop while the phone is offline.
                val delay = if (SDK_INT < 28 && delayMs == 0L &&
                    c.getSystemService(ConnectivityManager::class.java)!!.activeNetwork == null) 60000L else delayMs
                val result = scheduler.schedule(build(c, delay))
                if (SDK_INT >= 31 && delay == 0L && result == JobScheduler.RESULT_FAILURE) {
                    scheduler.schedule(build(c, delay, expedite = false))
                }
            }
        }
    }
}
