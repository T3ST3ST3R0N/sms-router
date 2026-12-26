package io.github.t3st3st3r0n.smsrouter.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import io.github.t3st3st3r0n.smsrouter.R

data class VendorSteps(val textRes: Int, val intents: List<Intent>)

object VendorHelp {
    // These shortcuts are version dependent. Only the user can confirm the setting.
    fun steps(manufacturer: String): VendorSteps {
        fun screen(text: Int, pkg: String, activity: String) =
            VendorSteps(text, listOf(Intent().setClassName(pkg, activity)))
        return when (manufacturer.trim().lowercase()) {
            "xiaomi", "poco", "redmi" -> screen(R.string.vendor_xiaomi, "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity")
            "samsung" -> VendorSteps(R.string.vendor_samsung, listOf(
                Intent("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY")
                    .setPackage("com.samsung.android.lool").putExtra("activity_type", 2)))
            "huawei" -> screen(R.string.vendor_huawei, "com.huawei.systemmanager",
                "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
            "oppo" -> screen(R.string.vendor_oppo, "com.coloros.safecenter",
                "com.coloros.safecenter.permission.startup.StartupAppListActivity")
            "vivo", "iqoo" -> screen(R.string.vendor_vivo, "com.vivo.permissionmanager",
                "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
            "oneplus" -> screen(R.string.vendor_oneplus, "com.oneplus.security",
                "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")
            else -> VendorSteps(R.string.vendor_other, listOf(Intent(Settings.ACTION_APPLICATION_SETTINGS)))
        }
    }

    internal fun open(context: Context, intents: List<Intent>, launch: (Intent) -> Unit): Boolean {
        val info = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        for (intent in intents + info) {
            try {
                launch(intent)
                return true
            } catch (_: RuntimeException) {
                // A vendor can remove a screen or make it private.
            }
        }
        return false
    }
}
