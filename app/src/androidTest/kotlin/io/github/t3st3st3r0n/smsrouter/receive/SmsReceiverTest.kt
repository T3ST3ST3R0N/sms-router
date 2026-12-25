package io.github.t3st3st3r0n.smsrouter.receive

import android.telephony.SmsMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class SmsReceiverTest {
    private fun part(char: Char): SmsMessage {
        // SMS-DELIVER, UCS-2, two characters including a trailing space.
        val bytes = byteArrayOf(0, 4, 4, -111, 33, 67, 0, 8, 98, 33, 82, 33, 0, 0, 0, 4, 0, char.code.toByte(), 0, 32)
        return SmsMessage.createFromPdu(bytes, "3gpp")!!
    }

    @Test fun joinsPartsInOrder() {
        assertEquals("A B C ", SmsReceiver.body(arrayOf(part('A'), part('B'), part('C'))))
    }

    @Test fun keepsTrailingSpacesFromPdu() {
        assertEquals("A ", SmsReceiver.body(arrayOf(part('A'))))
    }
}
