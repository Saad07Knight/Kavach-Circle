package com.kavachcircle.app

import com.kavachcircle.app.Quorum.Mode
import com.kavachcircle.app.Quorum.Status
import com.kavachcircle.app.Quorum.Vote
import com.kavachcircle.app.Risk.Event
import com.kavachcircle.app.Risk.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyGenerator

/** Tests for the Wave 2 zero-trust core. */
class ZeroTrustTest {
    private val asha = "9876543210"
    private val ravi = "9123456780"
    private val meera = "9988776655"
    private val hour = 60L * 60 * 1000

    private fun ecKeys(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private fun pub(k: KeyPair) = B64.enc(k.public.encoded)
    private fun sign(k: KeyPair, data: ByteArray) = B64.enc(Signature.getInstance(Sig.ALG).run { initSign(k.private); update(data); sign() })

    // ---- QR pairing ----

    @Test fun pairingCardRoundTrips() {
        val k = ecKeys()
        val text = Pairing.encode(Pairing.Card("+91 91234 56780", "Ravi Kumar", pub(k)))
        val r = Pairing.decode(text)
        assertTrue(r is Pairing.Result.Ok)
        val card = (r as Pairing.Result.Ok).card
        assertEquals(ravi, card.phone)
        assertEquals("Ravi Kumar", card.name)
        assertEquals(pub(k), card.publicKey)
    }

    @Test fun pairingRejectsOtherQrCodes() {
        assertEquals(Pairing.Result.NotSpd, Pairing.decode("https://evil.example/apk"))
        assertEquals(Pairing.Result.NotSpd, Pairing.decode("upi://pay?pa=scammer@upi"))
        assertEquals(Pairing.Result.BadKey, Pairing.decode("SPD-PAIR1|$ravi|UmF2aQ|notakey"))
        assertEquals(Pairing.Result.BadPhone, Pairing.decode("SPD-PAIR1|123|UmF2aQ|${pub(ecKeys())}"))
    }

    @Test fun pairingRejectsNonP256Keys() {
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        assertEquals(Pairing.Result.BadKey, Pairing.decode("SPD-PAIR1|$ravi|UmF2aQ|${B64.enc(rsa.public.encoded)}"))
    }

    @Test fun pairingOnlyAttachesToTheSameNumber() {
        val card = Pairing.Card(ravi, "Ravi", pub(ecKeys()))
        assertTrue(Pairing.matches(card, "+91$ravi"))
        assertFalse(Pairing.matches(card, meera))
    }

    @Test fun safetyCodeIsStableAndDiffersPerKey() {
        val a = pub(ecKeys())
        val b = pub(ecKeys())
        assertEquals(Pairing.safetyCode(a), Pairing.safetyCode(a))
        assertNotEquals(Pairing.safetyCode(a), Pairing.safetyCode(b))
        assertTrue(Regex("^\\d{3} \\d{3}$").matches(Pairing.safetyCode(a)))
    }

    @Test fun replacingAKeyRestartsTheWait() {
        assertTrue(Pairing.rekeyResetsWait("old", "new"))
        assertFalse(Pairing.rekeyResetsWait("", "new"))
        assertFalse(Pairing.rekeyResetsWait("same", "same"))
    }

    // ---- money ----

    @Test fun amountsParseToPaise() {
        assertEquals(500000L, Money.parse("5000"))
        assertEquals(500000L, Money.parse("5,000"))
        assertEquals(500050L, Money.parse("Rs 5,000.50"))
        assertEquals(500050L, Money.parse("₹5000.5"))
        assertNull(Money.parse("0"))
        assertNull(Money.parse("abc"))
        assertNull(Money.parse("-50"))
        assertNull(Money.parse("1000000000"))
    }

    @Test fun amountsFormatTheIndianWay() {
        assertEquals("Rs 500", Money.format(50000))
        assertEquals("Rs 5,000", Money.format(500000))
        assertEquals("Rs 5,00,000", Money.format(50000000))
        assertEquals("Rs 12,34,567.89", Money.format(123456789))
    }

    // ---- signed approvals ----

    private val req = Payment.Request("1A2B3C4D", 2_50_000_00L, "safe.rbi@upi", "PhonePe")

    @Test fun signedYesForThisRequestIsAccepted() {
        val k = ecKeys()
        val reply = SignedReply.Reply(true, req.id, sign(k, Payment.signedText(asha, req, true)))
        assertEquals(SignedReply.Check.OK, SignedReply.check(reply, req, asha, pub(k)))
    }

    @Test fun signatureCannotBeMovedToAnotherAmountOrPayee() {
        val k = ecKeys()
        val sig = sign(k, Payment.signedText(asha, req, true))
        val bigger = req.copy(amountPaise = req.amountPaise * 10)
        val other = req.copy(payee = "scammer@upi")
        assertEquals(SignedReply.Check.BAD_SIGNATURE, SignedReply.check(SignedReply.Reply(true, req.id, sig), bigger, asha, pub(k)))
        assertEquals(SignedReply.Check.BAD_SIGNATURE, SignedReply.check(SignedReply.Reply(true, req.id, sig), other, asha, pub(k)))
    }

    @Test fun signedNoCannotBeTurnedIntoYes() {
        val k = ecKeys()
        val noSig = sign(k, Payment.signedText(asha, req, false))
        assertEquals(SignedReply.Check.BAD_SIGNATURE, SignedReply.check(SignedReply.Reply(true, req.id, noSig), req, asha, pub(k)))
        assertEquals(SignedReply.Check.OK, SignedReply.check(SignedReply.Reply(false, req.id, noSig), req, asha, pub(k)))
    }

    @Test fun signatureFromAnotherKeyIsRejected() {
        val ravisKey = ecKeys()
        val attacker = ecKeys()
        val reply = SignedReply.Reply(true, req.id, sign(attacker, Payment.signedText(asha, req, true)))
        assertEquals(SignedReply.Check.BAD_SIGNATURE, SignedReply.check(reply, req, asha, pub(ravisKey)))
    }

    @Test fun signatureForAnOldRequestIsRejected() {
        val k = ecKeys()
        val old = req.copy(id = "DEADBEEF")
        val reply = SignedReply.Reply(true, old.id, sign(k, Payment.signedText(asha, old, true)))
        assertEquals(SignedReply.Check.WRONG_REQUEST, SignedReply.check(reply, req, asha, pub(k)))
        assertEquals(SignedReply.Check.WRONG_REQUEST, SignedReply.check(reply, null, asha, pub(k)))
    }

    @Test fun unpairedGuardianCannotSign() {
        val k = ecKeys()
        val reply = SignedReply.Reply(true, req.id, sign(k, Payment.signedText(asha, req, true)))
        assertEquals(SignedReply.Check.NOT_PAIRED, SignedReply.check(reply, req, asha, ""))
    }

    @Test fun signedReplyFitsInOneSmsAndParses() {
        val k = ecKeys()
        val text = SignedReply.build(true, req.id, sign(k, Payment.signedText(asha, req, true)))
        assertTrue("${text.length} chars", text.length <= 160)
        val r = SignedReply.parse(text)
        assertNotNull(r)
        assertTrue(r!!.yes)
        assertEquals(req.id, r.requestId)
        assertNull(SignedReply.parse("YES 482193"))
    }

    @Test fun requestSmsIsReadBackOnTheGuardianPhone() {
        val sms = SmsText.build("Asha", asha, "PAY_REQ", 34, "PhonePe", "482193",
            amount = Money.format(req.amountPaise), payee = req.payee, requestId = req.id, needed = 2)
        val parsed = Payment.parseRequestSms(sms)
        assertEquals(req, parsed)
        assertFalse(sms.contains("http"))
    }

    @Test fun payeeIsCleaned() {
        assertEquals("safe.rbi@upi", Payment.cleanPayee("  Safe.RBI@UPI "))
        assertEquals("ramesh kumar", Payment.cleanPayee("Ramesh   <Kumar>"))
        assertEquals(40, Payment.cleanPayee("a".repeat(100)).length)
    }

    // ---- called first ----

    @Test fun yesNeedsACallAfterTheRequest() {
        val sent = 1_000_000L
        val calls = listOf(CallCheck.Call("+91$ravi", sent + 5_000, 45))
        assertTrue(CallCheck.talkedSince(calls, ravi, sent))
        assertFalse(CallCheck.talkedSince(calls, meera, sent))
        assertFalse(CallCheck.talkedSince(listOf(CallCheck.Call(ravi, sent - 60_000, 300)), ravi, sent))
        assertFalse("a missed or 5-second call is not a talk", CallCheck.talkedSince(listOf(CallCheck.Call(ravi, sent + 1, 5)), ravi, sent))
    }

    // ---- 2 of 3 ----

    private val small = 2_000_00L
    private val large = 50_000_00L

    @Test fun smallPaymentNeedsOneYes() {
        val v = listOf(Vote(ravi, yes = true, signed = false, calledFirst = true))
        assertEquals(Status.APPROVED, Quorum.status(small, v, 3, Mode.HYBRID))
    }

    @Test fun largePaymentNeedsTwoSignedYes() {
        val one = listOf(Vote(ravi, true, true, true))
        assertEquals(Status.WAITING, Quorum.status(large, one, 3, Mode.HYBRID))
        val two = one + Vote(meera, true, true, true)
        assertEquals(Status.APPROVED, Quorum.status(large, two, 3, Mode.HYBRID))
    }

    @Test fun largePaymentIgnoresSmsCodeYes() {
        val v = listOf(Vote(ravi, true, true, true), Vote(meera, true, signed = false, calledFirst = true))
        assertEquals(Status.WAITING, Quorum.status(large, v, 3, Mode.HYBRID))
        assertEquals(Status.APPROVED, Quorum.status(large, v, 3, Mode.OPEN))
    }

    @Test fun strictModeNeedsSignaturesEvenForSmall() {
        val v = listOf(Vote(ravi, true, signed = false, calledFirst = true))
        assertEquals(Status.WAITING, Quorum.status(small, v, 3, Mode.STRICT))
    }

    @Test fun yesWithoutACallDoesNotCount() {
        val v = listOf(Vote(ravi, true, signed = true, calledFirst = false))
        assertEquals(Status.WAITING, Quorum.status(small, v, 3, Mode.HYBRID))
    }

    @Test fun anyNoBlocks() {
        val v = listOf(Vote(ravi, true, true, true), Vote(meera, true, true, true), Vote(asha, false, false, false))
        assertEquals(Status.BLOCKED, Quorum.status(large, v, 3, Mode.HYBRID))
    }

    @Test fun sameGuardianCannotVoteTwice() {
        val v = listOf(Vote(ravi, true, true, true), Vote(ravi, true, true, true))
        assertEquals(Status.WAITING, Quorum.status(large, v, 3, Mode.HYBRID))
    }

    @Test fun aNoCannotBeTakenBack() {
        var v = Quorum.record(emptyList(), Vote(ravi, false, false, false))
        v = Quorum.record(v, Vote(ravi, true, true, true))
        assertEquals(Status.BLOCKED, Quorum.status(small, v, 3, Mode.HYBRID))
    }

    @Test fun withOneGuardianLargeNeedsThatOneSigned() {
        assertEquals(1, Quorum.needed(large, 1))
        assertTrue(Quorum.reachable(large, 1, 1, Mode.HYBRID))
        assertFalse(Quorum.reachable(large, 3, 1, Mode.HYBRID))
        assertFalse(Quorum.reachable(small, 0, 0, Mode.HYBRID))
        assertEquals(Status.WAITING, Quorum.status(small, emptyList(), 0, Mode.HYBRID))
    }

    // ---- encrypted storage ----

    @Test fun sealedValuesOpenOnlyWithTheirKey() {
        val k1 = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val k2 = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val s = Sealed.seal(k1, """[{"name":"Ravi","phone":"$ravi"}]""")
        assertTrue(Sealed.isSealed(s))
        assertFalse(s.contains(ravi))
        assertEquals("""[{"name":"Ravi","phone":"$ravi"}]""", Sealed.open(k1, s))
        assertNull(Sealed.open(k2, s))
    }

    @Test fun tamperedSealedValueIsRejected() {
        val k = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val s = Sealed.seal(k, "hello")
        val flipped = s.dropLast(2) + (if (s.last() == 'A') "BB" else "AA")
        assertNull(Sealed.open(k, flipped))
    }

    @Test fun sealingTwiceGivesDifferentText() {
        val k = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertNotEquals(Sealed.seal(k, "same"), Sealed.seal(k, "same"))
    }

    // ---- risk score ----

    @Test fun shortCallsAndCallBacksAddUp() {
        val now = 10 * hour
        // Four 20-minute calls in 90 minutes: each under the 30-minute rule, but together suspicious.
        val events = (0 until 4).flatMap { i ->
            val start = now - 90 * 60_000L + i * 22 * 60_000L
            listOf(Event(Kind.CALL_STARTED, start), Event(Kind.CALL_ENDED, start + 20 * 60_000L, 20))
        }.filter { it.at <= now }
        val s = Risk.score(events, now)
        assertTrue("score $s", s >= Risk.PAUSE_AT)
    }

    @Test fun paymentRightAfterALongCallIsCaught() {
        val now = 10 * hour
        val events = listOf(Event(Kind.CALL_STARTED, now - 40 * 60_000L), Event(Kind.CALL_ENDED, now - 10 * 60_000L, 25))
        assertTrue(Risk.justAfterCall(events, now))
        val withPay = events + Event(Kind.PAYMENT_AFTER_CALL, now) + Event(Kind.OTP, now)
        assertTrue(Risk.score(withPay, now) >= Risk.PAUSE_AT)
    }

    @Test fun riskFadesOverHours() {
        val events = listOf(Event(Kind.REMOTE_APP, 0), Event(Kind.OTP, 0), Event(Kind.PAYMENT_IN_CALL, 0))
        val fresh = Risk.score(events, 0)
        val later = Risk.score(events, 4 * hour)
        val gone = Risk.score(events, 7 * hour)
        assertTrue(fresh >= Risk.ALERT_AT)
        assertTrue(later < fresh / 3)
        assertEquals(0, gone)
    }

    @Test fun oneNoisySignalCannotAlertAlone() {
        val otps = (0 until 20).map { Event(Kind.OTP, it * 1000L) }
        assertTrue(Risk.score(otps, 20_000L) < Risk.PAUSE_AT)
    }

    @Test fun normalDayStaysLow() {
        val now = 10 * hour
        val events = listOf(Event(Kind.CALL_STARTED, now - 2 * hour), Event(Kind.CALL_ENDED, now - 2 * hour + 5 * 60_000L, 5))
        assertEquals(0, Risk.score(events, now))
        assertFalse(Risk.justAfterCall(events, now))
    }

    @Test fun liveLongCallCounts() {
        assertEquals(30, Risk.score(emptyList(), 0, liveCallMinutes = 31.0))
    }

    // ---- daily all-OK ----

    @Test fun dailyCheckIsDueOncePerDay() {
        assertTrue(DailyCheck.due(0, 5, false))
        assertFalse(DailyCheck.due(hour, 20 * hour, false))
        assertTrue(DailyCheck.due(hour, 25 * hour, false))
        assertTrue(DailyCheck.due(hour, 2 * hour + 1, true))
        assertFalse(DailyCheck.due(hour, hour + 30 * 60_000L, true))
    }

    @Test fun guardianIsWarnedWhenCheckInStops() {
        assertFalse(DailyCheck.overdue(0, 100 * hour))
        assertFalse(DailyCheck.overdue(hour, 25 * hour))
        assertTrue(DailyCheck.overdue(hour, 28 * hour))
    }

    // ---- evidence log ----

    private fun chain(k: KeyPair, n: Int): List<Evidence.Entry> {
        var c = emptyList<Evidence.Entry>()
        repeat(n) { i -> c = c + Evidence.append(c, i * 1000L, 1_700_000_000_000L + i, "EVENT", "detail $i") { sign(k, it) } }
        return c
    }

    private fun verifier(k: KeyPair): (ByteArray, String) -> Boolean = { d, s -> Sig.verify(pub(k), d, s) }

    @Test fun evidenceChainVerifies() {
        val k = ecKeys()
        assertEquals(-1, Evidence.firstBad(chain(k, 10), verifier(k)))
    }

    @Test fun editedEntryIsCaught() {
        val k = ecKeys()
        val c = chain(k, 10).toMutableList()
        c[4] = c[4].copy(detail = "nothing happened")
        assertEquals(4, Evidence.firstBad(c, verifier(k)))
    }

    @Test fun deletedEntryIsCaught() {
        val k = ecKeys()
        val c = chain(k, 10).toMutableList()
        c.removeAt(3)
        assertEquals(3, Evidence.firstBad(c, verifier(k)))
    }

    @Test fun rehashedForgeryWithoutTheKeyIsCaught() {
        val k = ecKeys()
        val attacker = ecKeys()
        val c = chain(k, 5).toMutableList()
        val e = c[2]
        val forgedHash = Evidence.hashOf(e.seq, e.mono, e.wall, e.type, "forged", e.prev)
        c[2] = e.copy(detail = "forged", hash = forgedHash, sig = sign(attacker, forgedHash.toByteArray()))
        assertEquals(2, Evidence.firstBad(c, verifier(k)))
    }

    @Test fun cappedChainStillVerifies() {
        val k = ecKeys()
        val c = Evidence.cap(chain(k, Evidence.MAX_ENTRIES + 5))
        assertEquals(Evidence.MAX_ENTRIES, c.size)
        assertEquals(-1, Evidence.firstBad(c, verifier(k)))
    }

    @Test fun reportNamesTheHelplineAndHasNoLinks() {
        val k = ecKeys()
        val r = Evidence.report(chain(k, 3), "Asha", asha, pub(k), true) { it.toString() }
        assertTrue(r.contains("1930"))
        assertTrue(r.contains("PASSED"))
        assertFalse(r.contains("http"))
    }

    @Test fun pinnedQuorumCannotDropWhenGuardiansLeave() {
        val yes = Quorum.Vote("1", yes = true, signed = true, calledFirst = true)
        // Two were needed when sent; one guardian has since left.
        assertEquals(Quorum.Status.APPROVED, Quorum.status(50_000_00L, listOf(yes), 1, Quorum.Mode.HYBRID))
        assertEquals(Quorum.Status.WAITING, Quorum.status(50_000_00L, listOf(yes), 1, Quorum.Mode.HYBRID, pinned = 2))
    }

    @Test fun keyAfterARevokedOneRestartsTheWait() {
        assertTrue(Pairing.rekeyResetsWait("", "new", hadKeyBefore = true))
        assertFalse(Pairing.rekeyResetsWait("", "new", hadKeyBefore = false))
    }
}
