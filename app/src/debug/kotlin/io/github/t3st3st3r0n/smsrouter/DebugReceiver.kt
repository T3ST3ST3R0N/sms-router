package io.github.t3st3st3r0n.smsrouter

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.github.t3st3st3r0n.smsrouter.send.KeepAlive
import io.github.t3st3st3r0n.smsrouter.data.Settings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.receive.InboxJobs

class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as App
        if (intent.hasExtra("keepAlive")) {
            Settings.keepAlive = intent.getBooleanExtra("keepAlive", false)
            KeepAlive.apply(app)
            return
        }
        if (intent.getBooleanExtra("status", false)) {
            val store = app.messages
            val last = store.log(1).firstOrNull()
            val counts = store.counts()
            val check = io.github.t3st3st3r0n.smsrouter.data.Settings.lastInboxCheck
            val network = app.getSystemService(ConnectivityManager::class.java)!!
            val caps = network.getNetworkCapabilities(network.activeNetwork)
            val state = when {
                caps == null -> "offline"
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> "validated"
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "unvalidated"
                else -> "local"
            }
            resultData = "network=$state checked=$check pending=${store.unevaluated().size} waiting=${counts.waiting} failed=${counts.failed} " +
                "last=${last?.kind} sent=${counts.lastSentAt}"
            return
        }
        val d = Destination("sample", "Sample", "generic", "POST", "http://10.0.2.2:8787/",
            emptyList(), Auth.None, Body.Plain("{{text}}"))
        val r = Rule("test", "Sample", true, Source.SMS, Condition.Body(TextOp.REGEX, "^Sample(One|Two|Three|Inbox|Offline[123]|Blocked[123])$"), listOf(d.id))
        app.config.replaceAll(Config(listOf(d), listOf(r)))
        InboxJobs.scheduleAll(app)
    }
}
