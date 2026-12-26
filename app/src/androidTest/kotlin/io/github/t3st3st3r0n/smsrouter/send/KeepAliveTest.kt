package io.github.t3st3st3r0n.smsrouter.send

import android.app.*
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import io.github.t3st3st3r0n.smsrouter.data.Settings
import org.junit.*
import org.junit.Assert.*

class KeepAliveTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val c = instrumentation.targetContext
    private val notifications = c.getSystemService(NotificationManager::class.java)!!

    @Before fun blockRunningChannel() {
        // Start with an already blocked channel. Recreating it must respect that choice.
        notifications.createNotificationChannel(NotificationChannel("running", "Running", NotificationManager.IMPORTANCE_NONE))
        if (Build.VERSION.SDK_INT >= 33) {
            val fd = instrumentation.uiAutomation.executeShellCommand(
                "pm grant ${c.packageName} android.permission.POST_NOTIFICATIONS")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
        }
    }

    private fun switch(enabled: Boolean) {
        Settings.keepAlive = enabled
        KeepAlive.apply(c)
        repeat(100) {
            val services = c.getSystemService(ActivityManager::class.java)!!.getRunningServices(100)
            if (services.any { it.service.className == KeepAliveService::class.java.name && it.foreground } == enabled) return
            Thread.sleep(50)
        }
        fail("Foreground service did not reach requested state")
    }

    @After fun stop() {
        switch(false)
        notifications.cancel(701)
    }

    @Test fun switchStartsAndStopsService() {
        switch(true)
        assertFalse(Settings.serviceRefused)
        switch(false)
    }

    @Test fun serviceRunsWithChannelBlocked() {
        switch(true)
        assertEquals(0, notifications.getNotificationChannel("running").importance)
        assertEquals("running", KeepAlive.hideNotificationIntent(c).getStringExtra(android.provider.Settings.EXTRA_CHANNEL_ID))
    }

    @Test fun problemAlertsStillShowWhenRunningChannelIsBlocked() {
        switch(true)
        assertEquals(0, notifications.getNotificationChannel("running").importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, notifications.getNotificationChannel("problems").importance)
        notifications.notify(701, Notification.Builder(c, "problems").setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Sample").build())
        repeat(100) {
            if (notifications.activeNotifications.any { it.id == 701 }) return
            Thread.sleep(50)
        }
        fail("Problem alert missing")
    }
}
