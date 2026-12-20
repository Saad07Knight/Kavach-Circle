package com.kavachcircle.app

import com.kavachcircle.app.GuardianCommand.Command
import com.kavachcircle.app.GuardianReply.Route
import com.kavachcircle.app.SmsLimiter.Decision
import com.kavachcircle.app.SmsLimiter.Sent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests for the Wave 1 security rules. */
class SecurityRulesTest {
    private val hour = 60L * 60 * 1000
    private val ravi = "9876543210"

    // ---- 6-digit codes, different for each guardian ----

    @Test fun approvalCodesAreSixDigits() {
        repeat(500) {
            val code = Crypto.approvalCode()
            assertTrue(code, code.length == 6 && code.all { it.isDigit() })
        }
    }

    @Test fun approvalCodesDiffer() {
        val codes = (1..200).map { Crypto.approvalCode() }.toSet()
        assertTrue("codes repeat too often", codes.size > 190)
    }

    // ---- which request a reply answers ----

    @Test fun codeDecidesWhichRequestIsAnswered() {
        assertEquals(Route.CHANGE, GuardianReply.route("222222", paymentCode = "111111", changeCode = "222222"))
        assertEquals(Route.PAYMENT, GuardianReply.route("111111", paymentCode = "111111", changeCode = "222222"))
    }

    @Test fun withoutAMatchingCodePaymentComesFirst() {
        assertEquals(Route.PAYMENT, GuardianReply.route("", paymentCode = "111111", changeCode = "222222"))
        assertEquals(Route.CHANGE, GuardianReply.route("", paymentCode = "", changeCode = "222222"))
        assertEquals(Route.PAYMENT, GuardianReply.route("999999", paymentCode = "", changeCode = ""))
    }

    // ---- JOIN opt-in and STOP opt-out ----

    @Test fun joinIsParsedWithItsCode() {
        assertEquals(Command.Join("482193"), GuardianCommand.parse("JOIN 482193"))
        assertEquals(Command.Join("482193"), GuardianCommand.parse(" join, 482193"))
        assertEquals(Command.Join(""), GuardianCommand.parse("Join"))
    }

    /** How guardians actually typed it on real phones. */
    @Test fun joinIsReadHowPeopleTypeIt() {
        assertEquals(Command.Join("482193"), GuardianCommand.parse("JOIN482193"))
        assertEquals(Command.Join("482193"), GuardianCommand.parse("Join: 482 193"))
        assertEquals(Command.Join("482193"), GuardianCommand.parse("join #482193"))
        assertEquals(Command.Join("482193"), GuardianCommand.parse("JOIN 482193\n"))
    }

    @Test fun anyReplyWithTheInviteCodeCounts() {
        assertTrue(GuardianCommand.containsCode("482193", "482193"))
        assertTrue(GuardianCommand.containsCode("Yes 482193", "482193"))
        assertTrue(GuardianCommand.containsCode("ok 482 193 done", "482193"))
        assertFalse("a longer number is not the code", GuardianCommand.containsCode("94821930", "482193"))
        assertFalse(GuardianCommand.containsCode("JOIN 111111", "482193"))
        assertFalse("no invite was sent", GuardianCommand.containsCode("482193", ""))
    }

    @Test fun stopAndLeaveAreParsed() {
        assertEquals(Command.Stop, GuardianCommand.parse("STOP"))
        assertEquals(Command.Stop, GuardianCommand.parse("leave."))
    }

    @Test fun otherMessagesAreNotCommands() {
        assertNull(GuardianCommand.parse("YES 482193"))
        assertNull(GuardianCommand.parse("Joining you for dinner"))
        assertNull(GuardianCommand.parse("stop the payment please"))
    }

    @Test fun joinNeedsTheInviteCode() {
        assertTrue(GuardianCommand.joinAccepted("482193", "482193"))
        assertFalse(GuardianCommand.joinAccepted("", "482193"))
        assertFalse(GuardianCommand.joinAccepted("111111", "482193"))
        assertFalse("no invite was sent", GuardianCommand.joinAccepted("", ""))
    }

    @Test fun inviteSmsRoundTrips() {
        val invite = SmsText.build("Ravi", ravi, "ADDED", code = "048219")
        assertTrue(invite.contains("Reply JOIN 048219"))
        assertEquals("INVITE", AlertType.of(invite))
        assertEquals("048219", AlertType.code(invite))
        val join = GuardianCommand.parse("JOIN ${AlertType.code(invite)}") as Command.Join
        assertTrue(GuardianCommand.joinAccepted(join.code, "048219"))
    }

    // ---- 24-hour wait for every new guardian ----

    @Test fun newGuardianIsNotActiveBeforeJoining() =
        assertFalse(GuardianRules.isActive(joined = false, activeAt = 0L, now = 100 * hour))

    @Test fun joinedGuardianWaitsTheFullDay() {
        val addedAt = 5 * hour
        val activeAt = addedAt + GuardianRules.waitMs(demo = false)
        assertFalse(GuardianRules.isActive(true, activeAt, addedAt + 23 * hour))
        assertTrue(GuardianRules.isActive(true, activeAt, addedAt + 24 * hour))
    }

    @Test fun waitIsOneDayAndOneMinuteInDemo() {
        assertEquals(24 * hour, GuardianRules.waitMs(false))
        assertEquals(60_000L, GuardianRules.waitMs(true))
    }

    // ---- a guardian must approve removals and resets ----

    @Test fun otherGuardiansApproveARemoval() =
        assertEquals(listOf("2", "3"), GuardianRules.approversFor(listOf("1", "2", "3"), target = "1"))

    @Test fun onlyGuardianMustAgreeToTheirOwnRemoval() =
        assertEquals(listOf("1"), GuardianRules.approversFor(listOf("1"), target = "1"))

    @Test fun anyGuardianApprovesAReset() =
        assertEquals(listOf("1", "2"), GuardianRules.approversFor(listOf("1", "2"), target = null))

    @Test fun withNoActiveGuardianThePinIsEnough() =
        assertTrue(GuardianRules.approversFor(emptyList(), target = "1").isEmpty())

    @Test fun changeRequestSmsRoundTrips() {
        val removal = SmsText.build("Ravi", ravi, "CHANGE_REQ", code = "730515", target = "remove Rahul (9000000001) as a guardian")
        assertEquals("CHANGE_REQ", AlertType.of(removal))
        assertEquals("730515", AlertType.code(removal))
        val reset = SmsText.build("Ravi", ravi, "CHANGE_REQ", code = "730515", target = "reset S.P.D, which switches protection off")
        assertEquals("CHANGE_REQ", AlertType.of(reset))
    }

    // ---- time limits that do not depend on the phone's clock ----

    @Test fun clockStartsAtZero() = assertEquals(0L, MonoClock.advance(null, 5_000, 3).total)

    @Test fun clockAddsElapsedTimeWithinOneBoot() {
        val s = MonoClock.advance(MonoClock.State(1_000, 5_000, 3), 65_000, 3)
        assertEquals(61_000L, s.total)
    }

    @Test fun clockAddsUptimeAfterAReboot() {
        // Rebooted: elapsed restarted from 0 and the boot count went up. Time since boot is added; time off is not.
        val s = MonoClock.advance(MonoClock.State(10 * hour, 9 * hour, 3), 2 * hour, 4)
        assertEquals(12 * hour, s.total)
    }

    @Test fun clockTreatsElapsedGoingBackAsAReboot() {
        val s = MonoClock.advance(MonoClock.State(10 * hour, 9 * hour, -1), hour, -1)
        assertEquals(11 * hour, s.total)
    }

    @Test fun clockNeverGoesBackwards() {
        var s = MonoClock.advance(null, 0, 1)
        for (e in listOf(10L, 5L, 500L, 0L, 20L)) {
            val next = MonoClock.advance(s, e, 1)
            assertTrue(next.total >= s.total)
            s = next
        }
    }

    @Test fun movingTheWallClockForwardCannotSkipTheWait() {
        // The guardian wait is measured on MonoClock, which takes only elapsedRealtime() and the boot count.
        // Changing the date in Settings changes neither, so one real hour later the guardian is still waiting.
        val added = MonoClock.advance(null, 1_000, 1)
        val activeAt = added.total + GuardianRules.waitMs(false)
        val oneHourLater = MonoClock.advance(added, 1_000 + hour, 1)
        assertFalse(GuardianRules.isActive(true, activeAt, oneHourLater.total))
    }

    // ---- no "continue anyway" once all three signals have fired ----

    @Test fun twoSignalsAllowContinueAfterCountdown() {
        assertFalse(PauseRule.canContinue(false, false, false, countdownLeft = 10))
        assertTrue(PauseRule.canContinue(false, false, false, countdownLeft = 0))
    }

    @Test fun threeSignalsNeverAllowContinueWithoutYes() {
        assertFalse(PauseRule.canContinue(true, false, false, countdownLeft = 0))
        assertFalse(PauseRule.canContinue(true, false, false, countdownLeft = -10_000))
    }

    @Test fun guardianYesUnlocksEvenAfterThreeSignals() =
        assertTrue(PauseRule.canContinue(true, guardianSaidYes = true, guardianSaidNo = false, countdownLeft = 99))

    @Test fun guardianNoBlocksEvenAfterCountdown() =
        assertFalse(PauseRule.canContinue(false, guardianSaidYes = false, guardianSaidNo = true, countdownLeft = 0))

    // ---- protection against fake overlays and automated taps ----

    @Test fun obscuredTapIsRefused() = assertFalse(TapRule.accept(true, 10, 34, false))

    @Test fun realRecentTapIsAccepted() = assertTrue(TapRule.accept(false, 50, 30, false))

    @Test fun clickWithNoTouchIsRefused() {
        assertFalse("accessibility click on old Android", TapRule.accept(false, null, 30, true))
        assertFalse("accessibility click without screen reader", TapRule.accept(false, null, 34, false))
    }

    @Test fun staleTouchDoesNotCount() = assertFalse(TapRule.accept(false, 10_000, 30, false))

    @Test fun screenReaderWorksOnAndroid14() = assertTrue(TapRule.accept(false, null, 34, true))

    // ---- SMS sending limit and retry ----

    @Test fun firstMessageIsSent() = assertEquals(Decision.SEND, SmsLimiter.decide(emptyList(), "1", "hi", 0))

    @Test fun sameTextToSameNumberWithinAMinuteIsDropped() {
        val log = listOf(Sent("1", "hi".hashCode(), 0))
        assertEquals(Decision.DUPLICATE, SmsLimiter.decide(log, "1", "hi", 30_000))
        assertEquals(Decision.SEND, SmsLimiter.decide(log, "1", "hi", 61_000))
        assertEquals(Decision.SEND, SmsLimiter.decide(log, "2", "hi", 30_000))
    }

    @Test fun perNumberLimitIsSixInTenMinutes() {
        val log = (0 until 6).map { Sent("1", it, it * 1000L) }
        assertEquals(Decision.NUMBER_LIMIT, SmsLimiter.decide(log, "1", "new", 10_000))
        assertEquals(Decision.SEND, SmsLimiter.decide(log, "2", "new", 10_000))
        assertEquals(Decision.SEND, SmsLimiter.decide(log, "1", "new", 11 * 60_000L))
    }

    @Test fun dailyLimitIsSixty() {
        val log = (0 until 60).map { Sent("n$it", it, it * 60_000L) }
        assertEquals(Decision.DAILY_LIMIT, SmsLimiter.decide(log, "fresh", "new", 2 * hour))
        assertEquals(Decision.SEND, SmsLimiter.decide(log, "fresh", "new", 25 * hour))
    }

    @Test fun logKeepsOnlyOneDay() {
        val log = listOf(Sent("1", 1, 0), Sent("1", 2, 20 * hour))
        assertEquals(listOf(Sent("1", 2, 20 * hour)), SmsLimiter.trim(log, 25 * hour))
    }

    @Test fun failedSendIsRetriedTwice() {
        assertEquals(30_000L, SmsLimiter.retryDelay(1))
        assertEquals(120_000L, SmsLimiter.retryDelay(2))
        assertNull(SmsLimiter.retryDelay(3))
    }

    // ---- no links in any SMS ----

    @Test fun noSmsContainsALink() {
        val types = listOf("ALERT", "HELP", "APPROVE_REQ", "REMOTE", "SHARE", "RESET", "SOS", "DURESS", "TAMPER", "DISABLED",
            "CONTINUED", "TEST", "ADDED", "JOINED", "NEW_GUARDIAN", "CHANGE_REQ", "LEFT", "REMOVED", "OTHER")
        for (t in types) {
            val sms = SmsText.build("Ravi", ravi, t, 34, "PhonePe", "482193", "Rahul")
            assertFalse("$t has a link: $sms", Regex("https?://|www\\.|\\.apk", RegexOption.IGNORE_CASE).containsMatchIn(sms))
        }
    }

    @Test fun inviteWarnsAgainstSmsLinks() =
        assertTrue(SmsText.build("Ravi", ravi, "ADDED", code = "482193").contains(SmsText.NO_LINKS))

    // ---- wrong-PIN lockout grows with each failure ----

    @Test fun firstFourWrongPinsDoNotLock() = (0..4).forEach { assertEquals(0L, PinLockout.lockMs(it)) }

    @Test fun lockoutGrows() {
        assertEquals(30_000L, PinLockout.lockMs(5))
        assertEquals(5L * 60 * 1000, PinLockout.lockMs(10))
        assertEquals(30L * 60 * 1000, PinLockout.lockMs(15))
        assertEquals(30L * 60 * 1000, PinLockout.lockMs(500))
    }

    @Test fun urgentAlertsGetTheirOwnAllowance() {
        val log = (1..SmsLimiter.PER_NUMBER).map { Sent("1", it, 1_000L * it) }
        assertEquals(Decision.NUMBER_LIMIT, SmsLimiter.decide(log, "1", "new", 10_000))
        assertEquals(Decision.SEND, SmsLimiter.decide(log, "1", "new", 10_000, urgent = true))
        val day = (1..SmsLimiter.PER_DAY).map { Sent("n$it", it, 1_000L) }
        assertEquals(Decision.DAILY_LIMIT, SmsLimiter.decide(day, "x", "new", 2_000))
        assertEquals(Decision.SEND, SmsLimiter.decide(day, "x", "new", 2_000, urgent = true))
        assertTrue("ALERT" in SmsLimiter.URGENT && "CASE" in SmsLimiter.URGENT && "DAILY_OK" !in SmsLimiter.URGENT)
    }
}
