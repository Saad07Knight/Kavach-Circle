package com.kavachcircle.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 2 rules: bank hold, 1930 report, phone integrity and the guardian key lifecycle. Plain JVM. */
class Phase2Test {
    private fun case(amount: Long = 5_000_000L, payee: String = "safe.rbi@okaxis", reason: String = Cases.ALERT) =
        FraudCase("1A2B3C4D", reason, "Asha", "9876543210", amount, payee, "PhonePe", 0L, "ab".repeat(32), true)

    // ---------------------------------------------------------------- bank hold

    @Test fun demoHoldNamesTheExactPayment() {
        val r = DemoHold.hold(case())
        assertTrue(r.placed)
        assertEquals("DEMO-HOLD-1A2B3C4D", r.ref)
        assertTrue(r.note, r.note.contains("Rs 50,000 to safe.rbi@okaxis"))
        assertTrue(r.note, r.note.startsWith("TEST only, no bank contacted"))
    }

    @Test fun demoHoldWithoutDetailsHoldsAllOutgoingUpi() {
        val r = DemoHold.hold(case(amount = 0L, payee = ""))
        assertTrue(r.placed)
        assertTrue(r.note, r.note.contains("all outgoing UPI payments"))
    }

    @Test fun releaseBuildNeverClaimsAHold() {
        val r = NoHold.hold(case())
        assertFalse(r.placed)
        assertEquals("", r.ref)
        assertTrue(r.note.contains("Call your bank"))
    }

    @Test fun oneCasePerTrigger() {
        assertTrue(Cases.isNew("", "ALERT-1"))
        assertFalse(Cases.isNew("ALERT-1", "ALERT-1"))
        assertTrue(Cases.isNew("ALERT-1", "USER-2"))
        assertFalse(Cases.isNew("ALERT-1", ""))
    }

    // ---------------------------------------------------------------- 1930 report

    @Test fun reportHasWhatTheHelplineAsksFor() {
        val p = Report1930.packet(case()) { "20 Dec 2026, 14:00" }
        listOf("1930", "Case: 1A2B3C4D", "Asha", "9876543210", "20 Dec 2026, 14:00", "Rs 50,000", "safe.rbi@okaxis",
            "PhonePe", "digital arrest", "integrity check passed", "freeze the beneficiary").forEach {
            assertTrue("missing $it in\n$p", p.contains(it))
        }
        assertFalse("no links", p.contains("http"))
    }

    @Test fun reportSaysWhenAmountIsUnknown() {
        val p = Report1930.packet(case(amount = 0L, payee = "", reason = Cases.USER)) { "t" }
        assertTrue(p.contains("Amount: not known yet"))
        assertTrue(p.contains("Paid to: not known yet"))
        assertTrue(p.contains("Victim reported paying a scammer"))
    }

    @Test fun demoAndReleaseReporters() {
        val d = DemoReport.file(case(), "x")
        assertEquals("DEMO-1930-1A2B3C4D", d.ref)
        assertTrue(d.note, d.note.contains("nothing was filed"))
        val r = NoReport.file(case(), "x")
        assertFalse(r.filed)
        assertTrue(r.note.contains("Call 1930"))
    }

    // ---------------------------------------------------------------- phone integrity

    @Test fun cleanPhoneIsOk() {
        val v = Integrity.verdict(Integrity.Signals(certOk = true, hardwareKeys = true))
        assertEquals(Integrity.Level.OK, v.level)
        assertEquals("Safe", v.short)
    }

    @Test fun rootModifiedAppOrDebuggerIsBad() {
        listOf(
            Integrity.Signals(suFound = true),
            Integrity.Signals(rootApp = "Magisk"),
            Integrity.Signals(certOk = false),
            Integrity.Signals(debuggable = true),
            Integrity.Signals(debugger = true)
        ).forEach { assertEquals(it.toString(), Integrity.Level.BAD, Integrity.verdict(it).level) }
    }

    @Test fun unofficialBuildOrEmulatorIsOnlyAWarning() {
        assertEquals(Integrity.Level.WARN, Integrity.verdict(Integrity.Signals(testKeys = true)).level)
        assertEquals(Integrity.Level.WARN, Integrity.verdict(Integrity.Signals(emulator = true)).level)
        assertEquals(Integrity.Level.WARN, Integrity.verdict(Integrity.Signals(hardwareKeys = false)).level)
    }

    @Test fun unknownCertificateIsNotAFailure() {
        assertEquals(Integrity.Level.OK, Integrity.verdict(Integrity.Signals(certOk = null)).level)
    }

    @Test fun badPhoneAcceptsOnlySignedApprovals() {
        assertEquals(Quorum.Mode.STRICT, Integrity.mode(Integrity.Level.BAD, Quorum.Mode.HYBRID))
        assertEquals(Quorum.Mode.HYBRID, Integrity.mode(Integrity.Level.WARN, Quorum.Mode.HYBRID))
        // A small SMS-code YES no longer counts on a rooted phone.
        val smsYes = Quorum.Vote("9123456780", yes = true, signed = false, calledFirst = true)
        assertTrue(Quorum.counts(smsYes, 50_000L, Integrity.mode(Integrity.Level.OK, Quorum.Mode.HYBRID)))
        assertFalse(Quorum.counts(smsYes, 50_000L, Integrity.mode(Integrity.Level.BAD, Quorum.Mode.HYBRID)))
    }

    @Test fun guardiansAreToldOnceWhenThePhoneTurnsBad() {
        assertTrue(Integrity.shouldAlert(null, Integrity.Level.BAD))
        assertTrue(Integrity.shouldAlert(Integrity.Level.OK, Integrity.Level.BAD))
        assertFalse(Integrity.shouldAlert(Integrity.Level.BAD, Integrity.Level.BAD))
        assertFalse(Integrity.shouldAlert(Integrity.Level.OK, Integrity.Level.WARN))
    }

    @Test fun certificateCompareIgnoresCaseAndColons() {
        assertTrue(Integrity.sameCert("AB:CD:EF", "abcdef"))
        assertFalse(Integrity.sameCert("abcdef", "abcdee"))
        assertFalse(Integrity.sameCert("", ""))
    }

    // ---------------------------------------------------------------- key lifecycle

    private val day = 24L * 60 * 60 * 1000

    @Test fun keyLifeStages() {
        assertEquals(KeyLife.State.NONE, KeyLife.state("", 0, 0))
        assertEquals(KeyLife.State.ACTIVE, KeyLife.state("k", 0, 30 * day))
        assertEquals(KeyLife.State.RENEW, KeyLife.state("k", 0, 200 * day))
        assertEquals(KeyLife.State.EXPIRED, KeyLife.state("k", 0, 366 * day))
    }

    @Test fun expiredKeyNoLongerCounts() {
        assertEquals("k", KeyLife.usableKey("k", 0, 364 * day))
        assertEquals("", KeyLife.usableKey("k", 0, 365 * day))
    }

    @Test fun clockBeforePairingNeverExpiresEarly() {
        assertEquals(KeyLife.State.ACTIVE, KeyLife.state("k", 1_000 * day, 0))
    }

    @Test fun daysLeftAndLabels() {
        assertEquals(165L, KeyLife.daysToExpiry(0, 200 * day))
        assertEquals("Key renews in 165 d", KeyLife.label(KeyLife.State.RENEW, 165))
        assertEquals("Key expired · pair again", KeyLife.label(KeyLife.State.EXPIRED, 0))
    }

    @Test fun lostCommandParses() {
        assertEquals(GuardianCommand.Command.Lost, GuardianCommand.parse("LOST"))
        assertEquals(GuardianCommand.Command.Lost, GuardianCommand.parse(" lost phone! "))
        assertEquals(GuardianCommand.Command.Lost, GuardianCommand.parse("Stolen"))
        assertNull(GuardianCommand.parse("I lost my keys, call me"))
    }

    // ---------------------------------------------------------------- SMS

    @Test fun newMessagesHaveNoLinksAndFitInTwoSms() {
        listOf(
            SmsText.build("Asha", "9876543210", "CASE", target = Cases.guardianLine(true, true, "DEMO-HOLD-1A2B3C4D", true, "DEMO-1930-1A2B3C4D")),
            SmsText.build("Asha", "9876543210", "CASE", target = Cases.guardianLine(false, false, "", false, "")),
            SmsText.build("Asha", "9876543210", "INTEGRITY", target = "rooted, root app Magisk"),
            SmsText.build("Asha", "9876543210", "LOST_OK"),
            SmsText.build("Asha", "9876543210", "PAIRED", target = "482 193")
        ).forEach {
            assertFalse(it, it.contains("http"))
            assertTrue("${it.length}: $it", it.length <= 306)
        }
        assertEquals("ALERT", AlertType.of(SmsText.build("Asha", "9876543210", "CASE", target = "x")))
        assertEquals("ALERT", AlertType.of(SmsText.build("Asha", "9876543210", "INTEGRITY", target = "x")))
    }

    // ---------------------------------------------------------------- what guardians are told

    @Test fun demoCaseSmsSaysNothingRealHappened() {
        val t = Cases.guardianLine(demo = true, held = true, holdRef = "DEMO-HOLD-1", filed = true, reportRef = "DEMO-1930-1")
        assertTrue(t, t.startsWith("DEMO TEST only"))
        assertTrue(t, t.contains("no bank was contacted") && t.contains("no 1930 report was filed"))
        assertFalse("never names a ref that looks real", t.contains("DEMO-HOLD-1"))
    }

    @Test fun realBuildWithoutPartnerAsksThemToCall() {
        val t = Cases.guardianLine(demo = false, held = false, holdRef = "", filed = false, reportRef = "")
        assertEquals("Help them call their bank now to stop the payment. Help them call 1930 now.", t)
        assertFalse(t.lowercase().contains("filed"))
        assertFalse(t.lowercase().contains("hold placed"))
    }

    @Test fun realPartnerConfirmationIsReportedWithItsRef() {
        val t = Cases.guardianLine(demo = false, held = true, holdRef = "SBI-77", filed = true, reportRef = "NCRP-9")
        assertTrue(t, t.contains("confirmed a hold") && t.contains("SBI-77") && t.contains("NCRP-9"))
    }

    @Test fun demoPacketIsMarkedAsATest() {
        assertTrue(Report1930.packet(case(), demo = true) { "t" }.startsWith("DEMO TEST CASE: NOT SENT TO 1930 OR ANY BANK"))
        assertFalse(Report1930.packet(case()) { "t" }.contains("DEMO"))
    }
}
