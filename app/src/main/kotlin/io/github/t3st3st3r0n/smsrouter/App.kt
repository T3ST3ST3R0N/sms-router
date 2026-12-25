package io.github.t3st3st3r0n.smsrouter

import android.app.Application
import io.github.t3st3st3r0n.smsrouter.data.Settings

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
    }
}
