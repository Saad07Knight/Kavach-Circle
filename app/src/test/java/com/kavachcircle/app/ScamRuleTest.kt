package com.kavachcircle.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScamRuleTest {
    private val real = 30.0
    private val demo = 1.0

    // ---- signal 1: long call ----

    @Test fun callAtThresholdIsLong() = assertTrue(ScamRule.isLongCall(true, 30.0, real))
    @Test fun callPastThresholdIsLong() = assertTrue(ScamRule.isLongCall(true, 45.5, real))
    @Test fun callJustUnderThresholdIsNotLong() = assertFalse(ScamRule.isLongCall(true, 29.99, real))
    @Test fun noCallIsNeverLong() = assertFalse(ScamRule.isLongCall(false, 120.0, real))
    @Test fun demoThresholdIsOneMinute() {
        assertTrue(ScamRule.isLongCall(true, 1.0, demo))
        assertFalse(ScamRule.isLongCall(true, 0.9, demo))
    }

    // ---- signals 1 + 2: pause screen ----

    @Test fun longCallWithPaymentAppOpenShowsPause() =
        assertTrue(ScamRule.shouldPause(longCall = true, paymentAppOpen = true, pauseCleared = false, pauseVisible = false))

    @Test fun shortCallWithPaymentAppDoesNotPause() =
        assertFalse(ScamRule.shouldPause(longCall = false, paymentAppOpen = true, pauseCleared = false, pauseVisible = false))

    @Test fun longCallWithoutPaymentAppDoesNotPause() =
        assertFalse(ScamRule.shouldPause(longCall = true, paymentAppOpen = false, pauseCleared = false, pauseVisible = false))

    @Test fun pauseIsNotShownAgainOnceCleared() =
        assertFalse(ScamRule.shouldPause(longCall = true, paymentAppOpen = true, pauseCleared = true, pauseVisible = false))

    @Test fun pauseIsNotStackedWhenAlreadyVisible() =
        assertFalse(ScamRule.shouldPause(longCall = true, paymentAppOpen = true, pauseCleared = false, pauseVisible = true))

    // ---- signals 1 + 2 + 3: guardian alert ----

    @Test fun allThreeSignalsAlertGuardians() =
        assertTrue(ScamRule.shouldAlert(longCall = true, paymentDuringCall = true, otpDuringCall = true, alertSent = false))

    @Test fun noAlertWithoutLongCall() =
        assertFalse(ScamRule.shouldAlert(longCall = false, paymentDuringCall = true, otpDuringCall = true, alertSent = false))

    @Test fun noAlertWithoutPaymentApp() =
        assertFalse(ScamRule.shouldAlert(longCall = true, paymentDuringCall = false, otpDuringCall = true, alertSent = false))

    @Test fun noAlertWithoutOtp() =
        assertFalse(ScamRule.shouldAlert(longCall = true, paymentDuringCall = true, otpDuringCall = false, alertSent = false))

    @Test fun alertIsSentOnlyOncePerCall() =
        assertFalse(ScamRule.shouldAlert(longCall = true, paymentDuringCall = true, otpDuringCall = true, alertSent = true))

    @Test fun paymentAndOtpBeforeThresholdAlertOnceCallBecomesLong() {
        // Payment app and OTP both seen at minute 10; nothing fires until the call crosses 30 minutes.
        assertFalse(ScamRule.shouldAlert(ScamRule.isLongCall(true, 10.0, real), true, true, false))
        assertTrue(ScamRule.shouldAlert(ScamRule.isLongCall(true, 30.0, real), true, true, false))
    }

    // ---- signal 3: what counts as a bank OTP or debit SMS ----

    @Test fun bankOtpLooksLikeOtp() =
        assertTrue(Otp.looksLikeOtp("482913 is your OTP for a transaction of Rs 50,000 at SBI. Do not share it."))

    @Test fun debitAlertLooksLikeOtp() =
        assertTrue(Otp.looksLikeOtp("Rs.25000.00 debited from A/c XX1234 on 19-12-26 via UPI ref 6312."))

    @Test fun verificationCodeIsCaseInsensitive() =
        assertTrue(Otp.looksLikeOtp("Your VERIFICATION CODE is 7731"))

    @Test fun otpWordWithoutCodeIsIgnored() =
        assertFalse(Otp.looksLikeOtp("Never share your OTP with anyone."))

    @Test fun codeWithoutBankWordsIsIgnored() =
        assertFalse(Otp.looksLikeOtp("Meet me at gate 2045 tomorrow"))

    @Test fun tooShortOrTooLongNumbersAreIgnored() {
        assertFalse(Otp.looksLikeOtp("Your OTP is 123"))
        assertFalse(Otp.looksLikeOtp("UPI transaction id 1234567890123"))
    }

    @Test fun ownSpdMessagesAreNeverTreatedAsOtp() =
        assertFalse(Otp.looksLikeOtp("S.P.D: Ravi wants to pay using PhonePe. Reply YES to allow or NO to block (code 4821)."))
}
