package io.github.t3st3st3r0n.smsrouter

import android.app.Application
import io.github.t3st3st3r0n.smsrouter.data.*
import io.github.t3st3st3r0n.smsrouter.receive.InboxScanner

class App : Application() {
    private val db by lazy { Db(this) }
    val messages by lazy { MessageStore(db) }
    val scanner by lazy { InboxScanner(contentResolver, messages, Settings, io.github.t3st3st3r0n.smsrouter.receive.Lookup(this)) }
    val config by lazy { ConfigStore(db, Secrets(), scanner::newestSent) }

    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
    }
}
