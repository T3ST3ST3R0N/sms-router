package io.github.t3st3st3r0n.smsrouter.receive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Telephony.Sms.Intents
import android.telephony.SmsMessage
import io.github.t3st3st3r0n.smsrouter.App
import io.github.t3st3st3r0n.smsrouter.core.Message
import io.github.t3st3st3r0n.smsrouter.core.Source
import io.github.t3st3st3r0n.smsrouter.send.Pipeline
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intents.SMS_RECEIVED_ACTION) return
        val now = System.currentTimeMillis()
        val app = context.applicationContext as App
        backgroundAsync { finish ->
            try {
                val parts = Intents.getMessagesFromIntent(intent)
                val first = parts.first()
                val sender = first.originatingAddress.orEmpty()
                val lookup = Lookup(app)
                val sub = intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", intent.getIntExtra("subscription", -1))
                val slot = intent.getIntExtra("android.telephony.extra.SLOT_INDEX", intent.getIntExtra("slot", -1))
                app.messages.acceptBroadcast(
                    Message(UUID.randomUUID().toString(), Source.SMS, sender, lookup.contact(sender),
                        body(parts), lookup.sim(sub, slot), first.timestampMillis, now),
                )
                Pipeline.kick(app).whenComplete { _, _ -> finish.run() }
            } catch (_: Exception) {
                InboxJobs.scheduleAll(app)
                finish.run()
            }
        }
    }

    companion object {
        fun body(parts: Array<out SmsMessage>) = parts.joinToString("") { it.messageBody.orEmpty() }
    }
}

private val workers = Executors.newFixedThreadPool(2)

internal fun BroadcastReceiver.background(work: () -> Unit) {
    backgroundAsync { finish ->
        work()
        finish.run()
    }
}

// Release the receiver worker immediately after storage, even if a send is still in flight.
private fun BroadcastReceiver.backgroundAsync(work: (Runnable) -> Unit) {
    val result = goAsync()
    val done = AtomicBoolean()
    val finish = Runnable { if (done.compareAndSet(false, true)) result.finish() }
    val handler = Handler(Looper.getMainLooper())
    handler.postDelayed(finish, 7800)
    workers.execute {
        try {
            work(Runnable {
                handler.removeCallbacks(finish)
                finish.run()
            })
        } catch (_: Exception) {
            // Provider, scheduler and storage errors are retried by the persisted hourly scan.
            handler.removeCallbacks(finish)
            finish.run()
        }
    }
}
