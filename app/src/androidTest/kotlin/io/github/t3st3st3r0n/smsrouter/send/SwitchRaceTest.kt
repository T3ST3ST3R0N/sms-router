package io.github.t3st3st3r0n.smsrouter.send

import android.app.ActivityManager
import androidx.test.platform.app.InstrumentationRegistry
import io.github.t3st3st3r0n.smsrouter.data.Settings
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class SwitchRaceTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext

    private fun switch(enabled: Boolean) {
        Settings.keepAlive = enabled
        KeepAlive.apply(c)
    }

    private fun waitFor(foreground: Boolean) {
        repeat(100) {
            val services = c.getSystemService(ActivityManager::class.java)!!.getRunningServices(100)
                .filter { it.service.className == KeepAliveService::class.java.name }
            if (if (foreground) services.any { it.foreground } else services.isEmpty()) return
            Thread.sleep(50)
        }
        fail("Service did not reach foreground=$foreground")
    }

    @After fun stop() {
        switch(false)
        waitFor(false)
    }

    /** Android crashes the app if a service stops between startForegroundService and startForeground. */
    @Test fun offBeforeTheServiceStartedDoesNotCrash() {
        repeat(5) {
            switch(true)
            switch(false)
            waitFor(false)
        }
        Thread.sleep(1000)
        assertFalse(Settings.serviceRefused)
    }

    @Test fun offWhileRunningAndStartedAgainDoesNotCrash() {
        switch(true)
        waitFor(true)
        switch(true)
        switch(false)
        waitFor(false)
        Thread.sleep(1000)
    }

    @Test fun lastSwitchWins() {
        repeat(3) {
            switch(true)
            switch(false)
            switch(true)
            Thread.sleep(300)
            waitFor(true)
            switch(false)
            switch(true)
            Thread.sleep(300)
            waitFor(true)
        }
    }
}
