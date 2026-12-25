package io.github.t3st3st3r0n.smsrouter.receive

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.*
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class RecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun replaceNonPersistentHourlyJob() {
        val scheduler = context.getSystemService(JobScheduler::class.java)!!
        val service = ComponentName(context, InboxJob::class.java)
        try {
            scheduler.schedule(JobInfo.Builder(2, service).setPeriodic(3600000).build())
            InboxJobs.scheduleAll(context)
            val job = scheduler.getPendingJob(2)!!
            assertTrue(job.isPeriodic)
            assertTrue(job.isPersisted)
            assertEquals(JobInfo.NETWORK_TYPE_NONE, job.networkType)
        } finally {
            for (id in 1..3) scheduler.cancel(id)
        }
    }

    @Test fun backgroundFailureDoesNotEscapeReceiver() {
        val complete = CountDownLatch(1)
        val escaped = CountDownLatch(1)
        var worker: Thread? = null
        var previous: Thread.UncaughtExceptionHandler? = null
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                background {
                    worker = Thread.currentThread()
                    previous = worker?.uncaughtExceptionHandler
                    Thread.currentThread().uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, _ ->
                        escaped.countDown()
                    }
                    throw IllegalStateException("Provider unavailable")
                }
            }
        }
        val done = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = complete.countDown()
        }
        val action = context.packageName + ".TEST"
        val filter = IntentFilter(action)
        if (android.os.Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
        try {
            context.sendOrderedBroadcast(Intent(action).setPackage(context.packageName), null, done, null, 0, null, null)
            assertTrue(complete.await(4, TimeUnit.SECONDS))
            assertFalse(escaped.await(500, TimeUnit.MILLISECONDS))
        } finally {
            worker?.uncaughtExceptionHandler = previous
            context.unregisterReceiver(receiver)
        }
    }
}
