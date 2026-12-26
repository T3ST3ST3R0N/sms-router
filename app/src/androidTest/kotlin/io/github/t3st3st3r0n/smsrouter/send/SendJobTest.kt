package io.github.t3st3st3r0n.smsrouter.send

import android.app.job.JobInfo
import android.net.NetworkCapabilities.*
import android.os.Build.VERSION.SDK_INT
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class SendJobTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun jobAcceptsUnvalidatedNetwork() {
        val job = SendJob.build(context, 0)
        if (SDK_INT >= 28) {
            val request = requireNotNull(job.requiredNetwork)
            assertTrue(request.hasCapability(NET_CAPABILITY_INTERNET))
            assertFalse(request.hasCapability(NET_CAPABILITY_VALIDATED))
            assertEquals(SendJob.networkRequest(), request)
        } else {
            assertEquals(JobInfo.NETWORK_TYPE_NONE, job.networkType)
        }
        if (SDK_INT >= 31) {
            assertTrue(job.isExpedited)
            assertFalse(SendJob.build(context, 10000).isExpedited)
        }
    }

    @Test fun jobAcceptsVpn() {
        if (SDK_INT < 28) return
        // NetworkRequest.Builder adds this by default. Android itself removes it for setRequiredNetworkType.
        assertFalse(SendJob.networkRequest().hasCapability(NET_CAPABILITY_NOT_VPN))
    }
}
