package io.github.t3st3st3r0n.smsrouter.send

import android.app.*
import android.os.Build
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import io.github.t3st3st3r0n.smsrouter.data.Settings
import org.junit.*
import org.junit.Assert.*

class KeepAliveTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val c = instrumentation.targetContext
    private val notifications = c.getSystemService(NotificationManager::class.java)!!

    @Before fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            val fd = instrumentation.uiAutomation.executeShellCommand(
                "pm grant ${c.packageName} android.permission.POST_NOTIFICATIONS")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
        }
    }

    private fun findSwitch(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isCheckable && node.isChecked && node.isVisibleToUser &&
            node.className.toString().contains("Switch")) return node
        for (i in 0 until node.childCount) findSwitch(node.getChild(i))?.let { return it }
        return null
    }

    private fun blockChannel() {
        // Android can raise app-created channels to LOW on first use. Only the user's
        // change in Settings persists across subsequent foreground service starts.
        switch(true)
        fun blocked() = notifications.getNotificationChannel("running").importance == 0
        if (!blocked()) {
            val ui = instrumentation.uiAutomation
            for (i in 1..200) {
                if (notifications.activeNotifications.any { it.notification.channelId == "running" }) break
                Thread.sleep(100)
            }
            c.startActivity(KeepAlive.hideNotificationIntent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            try {
                for (i in 1..100) {
                    Thread.sleep(100)
                    val root = ui.rootInActiveWindow ?: continue
                    if (root.packageName != "com.android.settings") continue
                    var control = findSwitch(root) ?: continue
                    while (!control.isClickable) control = control.parent ?: error("No clickable switch")
                    assertTrue(control.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    break
                }
                for (i in 1..100) {
                    if (blocked()) break
                    Thread.sleep(50)
                }
                assertTrue("System Settings did not block the channel", blocked())
            } finally {
                ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("input keyevent BACK")).use { it.readBytes() }
            }
        }
        switch(false)
        switch(true)
        assertTrue(blocked())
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
        blockChannel()
        assertEquals(0, notifications.getNotificationChannel("running").importance)
        assertEquals("running", KeepAlive.hideNotificationIntent(c).getStringExtra(android.provider.Settings.EXTRA_CHANNEL_ID))
    }

    @Test fun problemAlertsStillShowWhenRunningChannelIsBlocked() {
        blockChannel()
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
