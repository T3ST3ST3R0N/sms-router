package io.github.t3st3st3r0n.smsrouter.receive

import io.github.t3st3st3r0n.smsrouter.send.KeepAlive
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.t3st3st3r0n.smsrouter.App

class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as App
        background {
            if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                KeepAlive.apply(app)
            }
            try {
                if (intent.action == Intent.ACTION_TIME_CHANGED) {
                    val newest = try {
                        app.scanner.newestSent()
                    } catch (_: SecurityException) {
                        null
                    }
                    app.messages.correctTimes(System.currentTimeMillis(), newest)
                }
            } finally {
                // A failed provider query must not prevent a later scan with complete clock evidence.
                InboxJobs.scheduleAll(app)
            }
        }
    }
}
