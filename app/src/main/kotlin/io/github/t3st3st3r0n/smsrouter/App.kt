package io.github.t3st3st3r0n.smsrouter

import android.app.Application
import io.github.t3st3st3r0n.smsrouter.receive.NotificationCatcher
import io.github.t3st3st3r0n.smsrouter.data.*
import io.github.t3st3st3r0n.smsrouter.receive.InboxScanner
import io.github.t3st3st3r0n.smsrouter.receive.Lookup

class App : Application() {
    internal val db by lazy { Db(this) }
    val messages by lazy { MessageStore(db) }
    val scanner by lazy { InboxScanner(contentResolver, messages, Settings, Lookup(this)) }
    val config by lazy { ConfigStore(db, Secrets(), scanner::newestSent) { NotificationCatcher.sync(this, it) } }

    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
    }
}
