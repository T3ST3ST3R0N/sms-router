package io.github.t3st3st3r0n.smsrouter.receive

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup
import android.telephony.SubscriptionManager
import io.github.t3st3st3r0n.smsrouter.core.Sim

/** Optional permissions and provider failures must not block receipt. */
class Lookup(private val context: Context?) {
    fun requireInboxPermission() {
        if (context != null && context.checkSelfPermission(android.Manifest.permission.READ_SMS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) throw SecurityException()
    }

    fun contact(sender: String): String? = try {
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(sender))
        context?.contentResolver?.query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (_: RuntimeException) {
        null
    }

    @SuppressLint("MissingPermission")
    fun sim(subscription: Int, slot: Int = -1): Sim? {
        val info = try {
            context?.getSystemService(SubscriptionManager::class.java)?.getActiveSubscriptionInfo(subscription)
        } catch (_: RuntimeException) {
            null
        }
        val index = slot.takeIf { it >= 0 } ?: info?.simSlotIndex ?: return null
        return if (index >= 0) Sim(index, info?.displayName?.toString()) else null
    }
}
