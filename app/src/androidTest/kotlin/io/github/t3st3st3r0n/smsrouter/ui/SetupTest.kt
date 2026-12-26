package io.github.t3st3st3r0n.smsrouter.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import io.github.t3st3st3r0n.smsrouter.R
import org.junit.Assert.*
import org.junit.Test

class SetupTest : ScreenFixture() {
    @Test fun eachStepTurnsGreenWhenDone() {
        open(HomeActivity::class.java)
        assertTrue(ui { view("guide").isClickable })
        open(SettingsActivity::class.java)
        assertTrue(ui { view("guide").isClickable })
        open(SetupActivity::class.java)
        fun done(key: String) = ui {
            screen.ready && (view("step-$key") as android.widget.TextView).text == screen.getString(R.string.step_done)
        }
        assertTrue(done("sms"))
        assertEquals(app.getSystemService(NotificationManager::class.java)!!.areNotificationsEnabled(), done("alerts"))
        assertEquals(app.getSystemService(PowerManager::class.java)!!.isIgnoringBatteryOptimizations(app.packageName),
            done("battery"))
        assertFalse(done("vendor"))
        assertFalse(done("destination"))
        assertFalse(done("rule"))
        click("confirmVendor")
        await { done("vendor") }
        seed()
        open(SetupActivity::class.java)
        assertTrue(done("vendor"))
        assertTrue(done("destination"))
        assertTrue(done("rule"))
        assertTrue(ui { view("testDestination").isClickable })
    }

    @Test fun returningFromPhoneSettingsKeepsThePlace() {
        open(SetupActivity::class.java)
        fun scroll() = screen.page.parent as android.widget.ScrollView
        ui { scroll().scrollTo(0, 200) }
        assertEquals(200, ui { scroll().scrollY })
        ui { inst.callActivityOnResume(screen) }
        await { ui { screen.ready && !screen.page.isLayoutRequested } }
        inst.waitForIdleSync()
        assertEquals(200, ui { scroll().scrollY })
    }

    @Test fun restrictedSettingsHelpAppearsAfterRefusal() {
        for (type in listOf(HomeActivity::class.java, SetupActivity::class.java,
            RuleEditActivity::class.java, ImportActivity::class.java)) {
            open(type)
            ui {
                screen.onRequestPermissionsResult(Screen.SMS_REQUEST, arrayOf(Manifest.permission.READ_SMS),
                    intArrayOf(PackageManager.PERMISSION_DENIED))
            }
            assertEquals(screen.getString(R.string.restricted), dialog())
            val filter = IntentFilter(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { addDataScheme("package") }
            val monitor = inst.addMonitor(filter, null, true)
            try {
                accept()
                inst.waitForIdleSync()
                assertEquals(1, monitor.hits)
            } finally { inst.removeMonitor(monitor) }
        }
    }

    @Test fun missingVendorScreenFallsBackToAppInfo() {
        val attempts = mutableListOf<Intent>()
        assertTrue(VendorHelp.open(app, listOf(Intent("test.missing"))) {
            attempts.add(it)
            if (attempts.size == 1) throw SecurityException()
        })
        assertEquals(2, attempts.size)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, attempts.last().action)
        assertEquals("package:${app.packageName}", attempts.last().dataString)
        assertFalse(VendorHelp.open(app, emptyList()) { throw android.content.ActivityNotFoundException() })
    }

    @Test fun manufacturerSelectsInstructionsAndSettings() {
        val steps = listOf("XIAOMI", "Samsung", "HUAWEI", "OPPO", "vivo", "OnePlus", "other").map(VendorHelp::steps)
        assertEquals(7, steps.map { app.getString(it.textRes) }.distinct().size)
        assertTrue(steps.all { it.intents.isNotEmpty() })
    }
}
