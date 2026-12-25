package io.github.t3st3st3r0n.smsrouter.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** All samples are invented. */
class OneTimeCodeTest {
    private fun code(body: String) = assertTrue(body, OneTimeCode.looksLikeCode(body))
    private fun notCode(body: String) = assertFalse(body, OneTimeCode.looksLikeCode(body))

    @Test fun englishCode() = code("Your code is 482913")
    @Test fun persianLoginCode() = code("کد ورود شما: ۴۸۲۹۱۳")
    @Test fun persianDynamicPassword() = code("رمز پویا 48291")
    @Test fun codeBeforeKeyword() = code("123456 is your verification code")

    @Test fun deposit() = notCode("واریز پول\nنام عزیز، 1,500,370 ریال به حساب شما نشست.\nموجودی: 12,345,678 ریال\n۲۰:۰۲\n۱۴۰۵.۱۰.۰۳")
    @Test fun orderNumber() = notCode("Your order 482913 has shipped")
    @Test fun meetingTime() = notCode("Meeting at 1430")

    @Test fun otherSpellings() {
        code("OTP:4829")
        code("Password: 48291357.")
        code("G-482913 is your verification code")
        code("كد ورود: ٤٨٢٩١٣") // Arabic kaf and digits
    }

    @Test fun codeOnItsOwnLine() {
        code("Your verification code:\n\n482913\n\nDo not share it")
        code("کد ورود شما\n\u200f۴۸۲۹۱۳")
    }

    @Test fun purchasePasswordWithAmount() = code("خرید\nمبلغ: 1,500,000 ریال\nرمز پویا: 482913")

    @Test fun lengthIsFourToEight() {
        notCode("Your code is 482")
        code("Your code is 48291357")
        notCode("Your code is 482913570")
    }

    @Test fun keywordInsideAnotherWord() {
        notCode("Barcode 482913")
        notCode("کدام شعبه 48291") // "which", starts with the keyword
    }

    @Test fun numbersThatAreNotStandalone() {
        for (n in listOf("1405/10/03", "1405-10-03", "150,0000", "12٬3456", "4829.50", "+50000", "50000-", "**4829", "x4829")) {
            notCode("Your password was used, $n")
        }
    }

    @Test fun amounts() {
        notCode("رمز کارت خود را به کسی ندهید، واریز 50000 ریال")
        notCode("Never share your password, you received $5000")
        notCode("Never share your password, you received 5000 USD")
    }

    @Test fun warningInAnotherSentence() {
        notCode("Account 12345678 was credited. Never share your password.")
        notCode("واریز به حساب 12345678\nرمز خود را به کسی ندهید")
    }

    @Test fun otherKindsOfCode() {
        notCode("واریز انجام شد\nکد پیگیری: 482913")
        notCode("كد پيگيري 482913") // Arabic letters
        notCode("Tracking code 482913")
        notCode("Your discount code: 4829")
    }

    @Test fun emptyBody() = notCode("")
}
