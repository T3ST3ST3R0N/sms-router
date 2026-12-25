package io.github.t3st3st3r0n.smsrouter

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.receive.InboxJobs

class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as App
        val d = Destination("sample", "Sample", "generic", "POST", "http://10.0.2.2:8787/",
            emptyList(), Auth.None, Body.Plain("{{text}}"))
        val r = Rule("test", "Sample", true, Source.SMS, Condition.Body(TextOp.REGEX, "^Sample(One|Two|Three|Inbox)$"), listOf(d.id))
        app.config.replaceAll(Config(listOf(d), listOf(r)))
        InboxJobs.scheduleAll(app)
    }
}
