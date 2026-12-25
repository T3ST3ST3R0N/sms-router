package io.github.t3st3st3r0n.smsrouter.receive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.t3st3st3r0n.smsrouter.App

class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as App
        background {
            InboxJobs.scheduleAll(app)
            if (intent.action == Intent.ACTION_TIME_CHANGED) {
                try {
                    app.messages.correctTimes(System.currentTimeMillis(), app.scanner.newestSent())
                } catch (_: SecurityException) {
                    app.messages.correctTimes(System.currentTimeMillis())
                }
            }
        }
    }
}
