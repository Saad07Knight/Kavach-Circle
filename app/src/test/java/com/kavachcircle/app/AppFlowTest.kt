package com.kavachcircle.app

import android.Manifest
import android.app.Application
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.provider.CallLog
import android.provider.Telephony
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Duration

/**
 * End-to-end checks of the real app code on a simulated phone (Robolectric): SMS really goes through
 * [SmsReceiver] as a network PDU, the engine reads the simulated call state and foreground app, and the
 * guardians screen is the real [MainActivity]. Each test follows one flow a family would go through.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppFlowTest {
    private lateinit var c: Application
    private val sent = mutableListOf<Pair<String, String>>()
    private val me = "9876543210"
    private val ravi = "9123456780"
    private val meera = "9988776655"

    @Before fun setUp() {
        c = ApplicationProvider.getApplicationContext()
        Messenger.sentForTest = { to, text -> sent.add(to to text) }
        Engine.callStart = 0L
        Engine.alertSent = false
        Engine.paymentDuringCall = false
        Engine.otpDuringCall = false
        Engine.pauseCleared = false
        FakeCallLog.rows.clear()
        FakeSmsInbox.rows.clear()
        MainActivity.unlocked = false
        DeviceCheck.signalsForTest = Integrity.Signals()
        shadowOf(c).grantPermissions(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS, Manifest.permission.READ_CALL_LOG)
    }

    @After fun tearDown() { Messenger.sentForTest = null; DeviceCheck.signalsForTest = null }

    // ------------------------------------------------------------------ helpers

    private fun victim() {
        Prefs.setRole(c, Prefs.ROLE_VICTIM)
        Prefs.setIdentity(c, "Asha", me)
        Prefs.setPins(c, "1234", "9999")
        Prefs.setEnabled(c, true)
    }

    private fun lastTo(phone: String): String = sent.last { it.first == phone }.second
    private fun codeIn(text: String) = Regex("(?:JOIN|YES|NO|code) (\\d{6})").find(text)!!.groupValues[1]

    /** Delivers an SMS the way the phone network does: a 3GPP PDU through SmsReceiver. */
    private fun receive(from: String, body: String) {
        val intent = Intent(Telephony.Sms.Intents.SMS_RECEIVED_ACTION)
            .putExtra("pdus", arrayOf<Any>(Pdu.deliver("+91$from", body)))
            .putExtra("format", "3gpp")
        SmsReceiver().onReceive(c, intent)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitOut(ms: Long) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        Prefs.now(c)
    }

    /** Adds a guardian, has them reply JOIN, and waits out the new-guardian wait. */
    private fun activeGuardian(name: String, phone: String): Guardian {
        val g = Prefs.addGuardian(c, name, phone)
        Messenger.invite(c, g)
        receive(phone, "JOIN ${codeIn(lastTo(phone))}")
        waitOut(Prefs.newGuardianDelayMs(c) + 1000)
        return Prefs.guardianByPhone(c, phone)!!.also { assertTrue(Prefs.isActive(c, it)) }
    }

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun ecKeys(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private fun sign(k: KeyPair, data: ByteArray) = B64.enc(Signature.getInstance(Sig.ALG).run { initSign(k.private); update(data); sign() })

    /** A call with [phone] that started after the approval request and lasted [sec] seconds. */
    private fun calledBy(phone: String, sec: Long = 45) {
        Robolectric.setupContentProvider(FakeCallLog::class.java, CallLog.AUTHORITY)
        FakeCallLog.rows.add(CallCheck.Call("+91$phone", Prefs.approvalSentWall(c) + 5_000, sec))
    }

    // ------------------------------------------------------------------ guardian invite and JOIN

    @Test fun inviteHasCodeAndNoLink() {
        victim()
        val g = Prefs.addGuardian(c, "Ravi", ravi)
        Messenger.invite(c, g)
        val sms = lastTo(ravi)
        assertTrue(sms, sms.contains("Reply JOIN ${g.joinCode}"))
        assertFalse(sms.contains("http"))
    }

    @Test fun joinReplyMarksGuardianAgreed() {
        victim()
        val g = Prefs.addGuardian(c, "Ravi", ravi)
        Messenger.invite(c, g)
        receive(ravi, "JOIN ${g.joinCode}")
        val after = Prefs.guardianByPhone(c, ravi)!!
        assertTrue("guardian should be joined", after.joined)
        assertTrue(lastTo(ravi), lastTo(ravi).contains("You are now Asha's guardian"))
    }

    @Test fun joinInLowerCaseWithPunctuationWorks() {
        victim()
        val g = Prefs.addGuardian(c, "Ravi", ravi)
        receive(ravi, " join, ${g.joinCode}. ")
        assertTrue(Prefs.guardianByPhone(c, ravi)!!.joined)
    }

    @Test fun wrongJoinCodeIsRefused() {
        victim()
        Prefs.addGuardian(c, "Ravi", ravi)
        receive(ravi, "JOIN 000000")
        assertFalse(Prefs.guardianByPhone(c, ravi)!!.joined)
        assertTrue(lastTo(ravi).contains("does not match"))
    }

    @Test fun joinFromAnotherNumberIsIgnored() {
        victim()
        val g = Prefs.addGuardian(c, "Ravi", ravi)
        receive(meera, "JOIN ${g.joinCode}")
        assertFalse(Prefs.guardianByPhone(c, ravi)!!.joined)
    }

    /** The bug reported from the phone: the screen kept saying "waiting for JOIN" after the guardian agreed. */
    @Test fun guardiansScreenUpdatesWhenJoinArrives() {
        victim()
        val g = Prefs.addGuardian(c, "Ravi", ravi)
        MainActivity.unlocked = true
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        a.nav("guardians")
        assertTrue(texts(a.window.decorView).any { it.contains("waiting for them to reply JOIN") })

        receive(ravi, "JOIN ${g.joinCode}")

        val shown = texts(a.window.decorView)
        assertFalse(shown.joinToString(), shown.any { it.contains("waiting for them to reply JOIN") })
        assertTrue(shown.joinToString(), shown.any { it.contains("agreed ✓") })

        waitOut(Prefs.newGuardianDelayMs(c) + 1000)
        a.nav("guardians")
        assertTrue(texts(a.window.decorView).any { it.contains("active ✓") })
    }

    // ---- the JOIN bug on real phones: replies typed differently, or never passed to the app live ----

    @Test fun joinWithoutSpaceOrWithSpacedCodeWorks() {
        victim()
        val g = Prefs.addGuardian(c, "Ravi", ravi)
        receive(ravi, "JOIN${g.joinCode}")
        assertTrue(Prefs.guardianByPhone(c, ravi)!!.joined)
        val m = Prefs.addGuardian(c, "Meera", meera)
        receive(meera, "Join: ${m.joinCode.take(3)} ${m.joinCode.drop(3)}")
        assertTrue(Prefs.guardianByPhone(c, meera)!!.joined)
    }

    @Test fun replyWithJustTheCodeOrYesAndCodeJoins() {
        victim()
        val g = Prefs.addGuardian(c, "Ravi", ravi)
        receive(ravi, g.joinCode)
        assertTrue("bare code", Prefs.guardianByPhone(c, ravi)!!.joined)
        val m = Prefs.addGuardian(c, "Meera", meera)
        receive(meera, "Yes ${m.joinCode}")
        assertTrue("YES with the invite code", Prefs.guardianByPhone(c, meera)!!.joined)
    }

    @Test fun replyWithoutTheCodeGetsTheCodeBack() {
        victim()
        val g = Prefs.addGuardian(c, "Ravi", ravi)
        receive(ravi, "Sure, happy to help")
        assertFalse(Prefs.guardianByPhone(c, ravi)!!.joined)
        assertTrue(lastTo(ravi), lastTo(ravi).contains("reply JOIN ${g.joinCode}"))
    }

    /** The phone did not pass the SMS to S.P.D (auto-start blocked); the reply is in the inbox and is found on open. */
    @Test fun joinMissedLiveIsFoundInInboxWhenAppOpens() {
        victim()
        val g = Prefs.addGuardian(c, "Ravi", ravi)
        Robolectric.setupContentProvider(FakeSmsInbox::class.java, "sms")
        FakeSmsInbox.rows.add("+91$meera" to "JOIN ${g.joinCode}") // wrong number: ignored
        assertTrue(JoinSweep.run(c).isEmpty())
        FakeSmsInbox.rows.add("+91 ${ravi.take(5)} ${ravi.drop(5)}" to "JOIN ${g.joinCode}")
        MainActivity.unlocked = true
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(Prefs.guardianByPhone(c, ravi)!!.joined)
        a.nav("guardians")
        assertTrue(texts(a.window.decorView).any { it.contains("agreed ✓") })
        assertTrue(lastTo(ravi).contains("You are now Asha's guardian"))
    }

    /** The guardians screen shows what actually arrived, so a missing reply can be told apart from a wrong one. */
    @Test fun guardiansScreenShowsWhatArrivedFromWaitingGuardian() {
        victim()
        Prefs.addGuardian(c, "Ravi", ravi)
        MainActivity.unlocked = true
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        a.nav("guardians")
        var shown = texts(a.window.decorView)
        assertTrue(shown.joinToString(), shown.any { it.contains("No SMS from this number has reached S.P.D yet") })
        assertTrue(shown.joinToString(), shown.any { it.contains("has not passed any SMS to S.P.D yet") })

        receive(ravi, "Sure, happy to help")
        a.nav("guardians")
        shown = texts(a.window.decorView)
        assertTrue(shown.joinToString(), shown.any { it.contains("Last SMS from them") && it.contains("Sure, happy to help") })
        assertTrue(shown.joinToString(), shown.any { it.contains("S.P.D last got an SMS") })
    }

    @Test fun inboxCheckShowsNewestTextFromWaitingGuardian() {
        victim()
        Prefs.addGuardian(c, "Ravi", ravi)
        Robolectric.setupContentProvider(FakeSmsInbox::class.java, "sms")
        FakeSmsInbox.rows.add("+91$ravi" to "old text")
        FakeSmsInbox.rows.add("+91$ravi" to "JOIN 000000")
        assertTrue(JoinSweep.run(c).isEmpty())
        val d = Prefs.diag(c)
        assertEquals("JOIN 000000", d.fromGuardian[ravi]?.second)
        assertEquals(2, d.inboxFound)
        assertTrue(d.inboxReadable)
    }

    @Test fun inboxWithoutTheRightCodeJoinsNobody() {
        victim()
        Prefs.addGuardian(c, "Ravi", ravi)
        Robolectric.setupContentProvider(FakeSmsInbox::class.java, "sms")
        FakeSmsInbox.rows.add("+91$ravi" to "JOIN 000000")
        assertTrue(JoinSweep.run(c).isEmpty())
        assertFalse(Prefs.guardianByPhone(c, ravi)!!.joined)
    }

    /** A chat (RCS) or WhatsApp reply never reaches an SMS app: the person types the code instead. */
    @Test fun typedCodeJoinsOnlyWhenItMatches() {
        victim()
        val g = Prefs.addGuardian(c, "Ravi", ravi)
        assertFalse(Messenger.acceptJoinCode(c, ravi, "000000", "typed"))
        assertFalse(Prefs.guardianByPhone(c, ravi)!!.joined)
        assertTrue(Messenger.acceptJoinCode(c, ravi, g.joinCode, "typed"))
        assertTrue(Prefs.guardianByPhone(c, ravi)!!.joined)
        assertFalse("only once", Messenger.acceptJoinCode(c, ravi, g.joinCode, "typed"))
    }

    @Test fun stopRemovesGuardian() {
        victim()
        activeGuardian("Ravi", ravi)
        receive(ravi, "STOP")
        assertNull(Prefs.guardianByPhone(c, ravi))
    }

    @Test fun guardianIsSilentUntilActive() {
        victim()
        val g = Prefs.addGuardian(c, "Ravi", ravi)
        receive(ravi, "JOIN ${g.joinCode}")
        sent.clear()
        Messenger.toGuardians(c, "ALERT", 31, "PhonePe")
        assertTrue("no alert before the wait is over", sent.none { it.first == ravi })
        waitOut(Prefs.newGuardianDelayMs(c) + 1000)
        Messenger.toGuardians(c, "ALERT", 31, "PhonePe")
        assertTrue(sent.any { it.first == ravi && it.second.contains("ALERT:") })
    }

    // ------------------------------------------------------------------ the guardian's own phone

    @Test fun guardianAppLearnsWhoItProtectsFromTheInvite() {
        Prefs.setRole(c, Prefs.ROLE_GUARDIAN)
        Prefs.setIdentity(c, "Ravi", ravi)
        receive(me, SmsText.build("Asha", me, "ADDED", code = "482193"))
        assertEquals(me, Prefs.victimPhone(c))
        assertEquals("Asha", Prefs.victimName(c))
        assertEquals("INVITE", Prefs.alerts(c).first().second)
    }

    @Test fun guardianAppIgnoresOtherNumbersOnceSet() {
        Prefs.setRole(c, Prefs.ROLE_GUARDIAN)
        Prefs.setVictim(c, "Asha", me)
        receive(meera, SmsText.build("Someone", meera, "ALERT", 40, "Paytm"))
        assertTrue(Prefs.alerts(c).isEmpty())
    }

    // ------------------------------------------------------------------ payment approvals

    @Test fun smallPaymentYesCountsOnlyAfterACall() {
        victim()
        activeGuardian("Ravi", ravi)
        val r = Approvals.request(c, 2_000_00L, "shop@upi", "PhonePe", 35)
        assertTrue(r is Approvals.Start.Sent)
        val req = lastTo(ravi)
        assertTrue(req, req.contains("Rs 2,000") && req.contains("shop@upi"))

        receive(ravi, "YES ${codeIn(req)}")
        assertEquals(Engine.APPROVAL_WAITING, Prefs.approvalState(c))
        assertTrue(lastTo(ravi), lastTo(ravi).contains("counts once you have called"))

        calledBy(ravi)
        Approvals.refresh(c)
        assertEquals(Engine.APPROVAL_YES, Prefs.approvalState(c))
    }

    @Test fun anyNoBlocksThePayment() {
        victim()
        activeGuardian("Ravi", ravi)
        Approvals.request(c, 2_000_00L, "shop@upi", "PhonePe", 35)
        receive(ravi, "NO ${codeIn(lastTo(ravi))}")
        assertEquals(Engine.APPROVAL_NO, Prefs.approvalState(c))
    }

    @Test fun largePaymentNeedsPairedGuardians() {
        victim()
        activeGuardian("Ravi", ravi)
        activeGuardian("Meera", meera)
        val r = Approvals.request(c, 50_000_00L, "safe.rbi@upi", "PhonePe", 40)
        assertTrue(r is Approvals.Start.NeedPaired)
        assertEquals(Engine.APPROVAL_NONE, Prefs.approvalState(c))
    }

    @Test fun largePaymentApprovedByTwoSignedYes() {
        victim()
        activeGuardian("Ravi", ravi)
        activeGuardian("Meera", meera)
        val kr = ecKeys(); val km = ecKeys()
        Prefs.pairGuardian(c, ravi, B64.enc(kr.public.encoded))
        Prefs.pairGuardian(c, meera, B64.enc(km.public.encoded))

        assertTrue(Approvals.request(c, 50_000_00L, "safe.rbi@upi", "PhonePe", 40) is Approvals.Start.Sent)
        val parsed = Payment.parseRequestSms(lastTo(ravi))!!
        assertEquals(50_000_00L, parsed.amountPaise)

        // An SMS-code YES does not count for a large payment.
        receive(ravi, "YES ${codeIn(lastTo(ravi))}")
        assertEquals(Engine.APPROVAL_WAITING, Prefs.approvalState(c))

        calledBy(ravi); calledBy(meera)
        receive(ravi, SignedReply.build(true, parsed.id, sign(kr, Payment.signedText(me, parsed, true))))
        assertEquals(Engine.APPROVAL_WAITING, Prefs.approvalState(c))
        receive(meera, SignedReply.build(true, parsed.id, sign(km, Payment.signedText(me, parsed, true))))
        assertEquals(Engine.APPROVAL_YES, Prefs.approvalState(c))
    }

    @Test fun forgedSignatureIsIgnored() {
        victim()
        activeGuardian("Ravi", ravi)
        Prefs.pairGuardian(c, ravi, B64.enc(ecKeys().public.encoded))
        Approvals.request(c, 50_000_00L, "safe.rbi@upi", "PhonePe", 40)
        val parsed = Payment.parseRequestSms(lastTo(ravi))!!
        calledBy(ravi)
        receive(ravi, SignedReply.build(true, parsed.id, sign(ecKeys(), Payment.signedText(me, parsed, true))))
        assertEquals(Engine.APPROVAL_WAITING, Prefs.approvalState(c))
        assertTrue(Prefs.evidence(c).any { it.type == "BAD_SIGNATURE" })
    }

    @Test fun pairingANewKeyRestartsTheWait() {
        victim()
        activeGuardian("Ravi", ravi)
        Prefs.pairGuardian(c, ravi, B64.enc(ecKeys().public.encoded))
        assertTrue(Prefs.isActive(c, Prefs.guardianByPhone(c, ravi)!!))
        Prefs.pairGuardian(c, ravi, B64.enc(ecKeys().public.encoded))
        assertFalse(Prefs.isActive(c, Prefs.guardianByPhone(c, ravi)!!))
    }

    // ------------------------------------------------------------------ the scam rule, the engine and alerts

    @Test fun longCallPaymentAppAndOtpAlertGuardians() {
        victim()
        activeGuardian("Ravi", ravi)
        sent.clear()
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_CALL
        Engine.tick(c)
        assertTrue(Engine.onCall())
        waitOut(((Prefs.thresholdMinutes(c) + 1) * 60_000).toLong())

        val usm = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        // A second in the past: queryEvents() leaves out events stamped at exactly its end time.
        shadowOf(usm).addEvent("com.phonepe.app", System.currentTimeMillis() - 1_000, UsageEvents.Event.MOVE_TO_FOREGROUND)
        Engine.tick(c)
        assertTrue(Engine.paymentDuringCall)

        receive("5676791", "Your OTP for UPI transaction of Rs 50000 is 482913. Do not share.")
        assertTrue(Engine.otpDuringCall)
        assertTrue(sent.joinToString { it.second }, sent.any { it.first == ravi && it.second.contains("ALERT:") })
        assertTrue(Prefs.evidence(c).any { it.type == "SMS_ALERT" })
        am.mode = AudioManager.MODE_NORMAL
    }

    @Test fun dailyAllOkGoesOutOnce() {
        victim()
        activeGuardian("Ravi", ravi)
        sent.clear()
        Engine.tick(c)
        Engine.tick(c)
        assertEquals(1, sent.count { it.first == ravi && it.second.contains("daily check") })
    }

    @Test fun resetNeedsAGuardianYesAndKeepsEvidence() {
        victim()
        activeGuardian("Ravi", ravi)
        EvidenceLog.add(c, "TEST", "before reset")
        assertTrue(Messenger.requestChange(c, Prefs.CHANGE_RESET, null))
        assertEquals(Prefs.ROLE_VICTIM, Prefs.role(c))
        receive(ravi, "YES ${codeIn(lastTo(ravi))}")
        assertEquals("", Prefs.role(c))
        assertTrue(Prefs.evidence(c).any { it.detail == "before reset" })
    }

    @Test fun removingAGuardianNeedsAnotherGuardian() {
        victim()
        activeGuardian("Ravi", ravi)
        activeGuardian("Meera", meera)
        val r = Prefs.guardianByPhone(c, ravi)!!
        assertTrue(Messenger.requestChange(c, Prefs.CHANGE_REMOVE, r))
        assertNotNull(Prefs.guardianByPhone(c, ravi))
        receive(meera, "YES ${codeIn(lastTo(meera))}")
        assertNull(Prefs.guardianByPhone(c, ravi))
    }

    @Test fun savedDataIsReadBackAfterRestart() {
        victim()
        activeGuardian("Ravi", ravi)
        Prefs.migrate(c)
        assertEquals("Asha", Prefs.name(c))
        assertEquals(1, Prefs.guardians(c).size)
    }

    // ------------------------------------------------------------------ Phase 2

    @Test fun allThreeSignalsOpenACaseWithBankHoldAnd1930Report() {
        victim()
        activeGuardian("Ravi", ravi)
        sent.clear()
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_CALL
        Engine.tick(c)
        waitOut(((Prefs.thresholdMinutes(c) + 1) * 60_000).toLong())
        val usm = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        shadowOf(usm).addEvent("com.phonepe.app", System.currentTimeMillis() - 1_000, UsageEvents.Event.MOVE_TO_FOREGROUND)
        Engine.tick(c)
        receive("5676791", "Your OTP for UPI transaction of Rs 50000 is 482913. Do not share.")
        am.mode = AudioManager.MODE_NORMAL

        val case = Prefs.lastCase(c)
        assertNotNull("a case should be opened", case)
        assertTrue("demo build: a test case", case!!.demo)
        assertTrue(case.packet.startsWith("DEMO TEST CASE"))
        assertTrue(case.packet, case.packet.contains("1930") && case.packet.contains("PhonePe"))
        assertTrue(Prefs.evidence(c).any { it.type == "BANK_HOLD" && it.detail.contains("HOLD-") })
        assertTrue(Prefs.evidence(c).any { it.type == "REPORT_1930" })
        val caseSms = sent.last { it.first == ravi && it.second.contains("may have been scammed") }.second
        assertTrue(caseSms, caseSms.contains("DEMO TEST only") && caseSms.contains("no 1930 report was filed"))
        assertFalse(caseSms, caseSms.contains("report filed") || caseSms.contains("hold placed"))

        // The same call does not open a second case.
        val id = case.id
        Engine.tick(c)
        assertEquals(id, Prefs.lastCase(c)!!.id)
    }

    @Test fun withDemoModeOffNoHoldIsClaimed() {
        victim()
        activeGuardian("Ravi", ravi)
        Prefs.setDemo(c, false)
        sent.clear()
        val k = Partners.escalate(c, Cases.USER, "USER-1", 50_000_00L, "safe.rbi@upi", "")!!
        assertFalse(k.held)
        assertFalse(k.filed)
        assertTrue(k.holdNote.contains("Call your bank"))
        assertTrue(k.packet.contains("Rs 50,000"))
        assertFalse(k.demo)
        val sms = lastTo(ravi)
        assertTrue(sms, sms.contains("call their bank now") && sms.contains("call 1930 now"))
        assertFalse(sms, sms.lowercase().contains("filed") || sms.contains("DEMO"))
        assertNull("same trigger twice opens one case", Partners.escalate(c, Cases.USER, "USER-1", 1L, "x", ""))
    }

    @Test fun lostSmsRevokesTheGuardiansKey() {
        victim()
        activeGuardian("Ravi", ravi)
        Prefs.pairGuardian(c, ravi, B64.enc(ecKeys().public.encoded))
        assertTrue(Prefs.guardianByPhone(c, ravi)!!.paired)
        receive(ravi, "LOST")
        assertFalse(Prefs.guardianByPhone(c, ravi)!!.paired)
        assertTrue(Prefs.evidence(c).any { it.type == "KEY_REVOKED" })
        assertTrue(lastTo(ravi), lastTo(ravi).contains("old phone's key was removed"))
        // Still a guardian, still active: only the key is gone.
        assertTrue(Prefs.isActive(c, Prefs.guardianByPhone(c, ravi)!!))
    }

    @Test fun lostFromAStrangerDoesNothing() {
        victim()
        activeGuardian("Ravi", ravi)
        Prefs.pairGuardian(c, ravi, B64.enc(ecKeys().public.encoded))
        receive(meera, "LOST")
        assertTrue(Prefs.guardianByPhone(c, ravi)!!.paired)
    }

    @Test fun keyExpiresAfterAYear() {
        victim()
        activeGuardian("Ravi", ravi)
        Prefs.pairGuardian(c, ravi, B64.enc(ecKeys().public.encoded))
        waitOut(200L * 24 * 60 * 60 * 1000)
        val g = Prefs.guardianByPhone(c, ravi)!!
        assertEquals(KeyLife.State.RENEW, KeyLife.state(g.publicKey, g.pairedAt, Prefs.now(c)))
        waitOut(170L * 24 * 60 * 60 * 1000)
        val after = Prefs.guardianByPhone(c, ravi)!!
        assertFalse("expired key no longer counts", after.paired)
        assertTrue(after.keyExpired)
        assertTrue(Prefs.evidence(c).any { it.type == "KEY_EXPIRED" })
        // Pairing again brings it back.
        Prefs.pairGuardian(c, ravi, B64.enc(ecKeys().public.encoded))
        assertFalse(Prefs.guardianByPhone(c, ravi)!!.keyExpired)
    }

    @Test fun rootedPhoneTellsGuardiansAndNeedsSignedApprovals() {
        victim()
        activeGuardian("Ravi", ravi)
        DeviceCheck.signalsForTest = Integrity.Signals(suFound = true)
        val v = DeviceCheck.run(c)
        assertEquals(Integrity.Level.BAD, v.level)
        assertTrue(lastTo(ravi), lastTo(ravi).contains("failed a safety check"))
        assertEquals(Quorum.Mode.STRICT, Approvals.mode(c))
        // Ravi is not paired, so even a small payment cannot be approved by SMS any more.
        assertTrue(Approvals.request(c, 2_000_00L, "shop@upi", "PhonePe", 35) is Approvals.Start.NeedPaired)
        // Told once, not on every check.
        sent.clear()
        DeviceCheck.run(c)
        assertTrue(sent.none { it.second.contains("failed a safety check") })
    }

    @Test fun phoneCheckAndCaseShowOnScreen() {
        victim()
        MainActivity.unlocked = true
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        a.nav("check")
        assertTrue(texts(a.window.decorView).joinToString(), texts(a.window.decorView).any { it.contains("Phone is safe") })
        Partners.escalate(c, Cases.USER, "USER-9", 1_000_00L, "x@upi", "")
        a.nav("evidence")
        val shown = texts(a.window.decorView)
        assertTrue(shown.joinToString(), shown.any { it.startsWith("Case ") })
        assertTrue(shown.any { it.contains("I paid a scammer") })
    }

    // ------------------------------------------------------------------ audit fixes

    @Test fun approvedYesExpiresAfterTenMinutes() {
        victim()
        activeGuardian("Ravi", ravi)
        Approvals.request(c, 2_000_00L, "shop@upi", "PhonePe", 35)
        calledBy(ravi)
        receive(ravi, "YES ${codeIn(lastTo(ravi))}")
        assertEquals(Engine.APPROVAL_YES, Prefs.approvalState(c))
        waitOut(Prefs.APPROVED_TTL_MS + 1000)
        assertEquals(Engine.APPROVAL_NONE, Prefs.approvalState(c))
    }

    @Test fun guardianLeavingCannotLowerTheYesesNeeded() {
        victim()
        activeGuardian("Ravi", ravi)
        activeGuardian("Meera", meera)
        val kr = ecKeys(); val km = ecKeys()
        Prefs.pairGuardian(c, ravi, B64.enc(kr.public.encoded))
        Prefs.pairGuardian(c, meera, B64.enc(km.public.encoded))
        assertTrue(Approvals.request(c, 50_000_00L, "safe.rbi@upi", "PhonePe", 40) is Approvals.Start.Sent)
        val parsed = Payment.parseRequestSms(lastTo(ravi))!!
        calledBy(ravi)
        // A scammer spoofs STOP from Meera's number, then gets Ravi's single signed YES.
        receive(meera, "STOP")
        receive(ravi, SignedReply.build(true, parsed.id, sign(kr, Payment.signedText(me, parsed, true))))
        assertEquals("still needs two", Engine.APPROVAL_WAITING, Prefs.approvalState(c))
    }

    @Test fun callBeforeTheRequestNeverCountsEvenIfTheClockMovesBack() {
        victim()
        activeGuardian("Ravi", ravi)
        Robolectric.setupContentProvider(FakeCallLog::class.java, CallLog.AUTHORITY)
        // An earlier call with Ravi, logged before the request...
        FakeCallLog.rows.add(CallCheck.Call("+91$ravi", System.currentTimeMillis() + 60_000, 120))
        Approvals.request(c, 2_000_00L, "shop@upi", "PhonePe", 35)
        receive(ravi, "YES ${codeIn(lastTo(ravi))}")
        Approvals.refresh(c)
        // ...looks newer than the request by its time stamp, but is older by row: it does not count.
        assertEquals(Engine.APPROVAL_WAITING, Prefs.approvalState(c))
        calledBy(ravi)
        Approvals.refresh(c)
        assertEquals(Engine.APPROVAL_YES, Prefs.approvalState(c))
    }

    @Test fun newKeyAfterLostStillRestartsTheWait() {
        victim()
        activeGuardian("Ravi", ravi)
        Prefs.pairGuardian(c, ravi, B64.enc(ecKeys().public.encoded))
        receive(ravi, "LOST")
        Prefs.pairGuardian(c, ravi, B64.enc(ecKeys().public.encoded))
        assertFalse("a key after LOST waits 24 hours", Prefs.isActive(c, Prefs.guardianByPhone(c, ravi)!!))
    }

    @Test fun firstEverKeyDoesNotRestartTheWait() {
        victim()
        activeGuardian("Ravi", ravi)
        Prefs.pairGuardian(c, ravi, B64.enc(ecKeys().public.encoded))
        assertTrue(Prefs.isActive(c, Prefs.guardianByPhone(c, ravi)!!))
    }

    @Test fun scamAlertStillReachesAGuardianAfterABusyTenMinutes() {
        victim()
        activeGuardian("Ravi", ravi)
        sent.clear()
        repeat(SmsLimiter.PER_NUMBER) { Messenger.sms(c, ravi, "S.P.D: reply $it") }
        assertFalse(Messenger.sms(c, ravi, "S.P.D: one more ordinary reply"))
        Messenger.toGuardians(c, "ALERT", 31, "PhonePe")
        assertTrue(sent.any { it.first == ravi && it.second.contains("ALERT:") })
    }

    @Test fun otpAtTheVeryStartOfACallIsKept() {
        victim()
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_CALL
        // The engine has not ticked since the call began.
        receive("5676791", "Your OTP for UPI transaction of Rs 50000 is 482913. Do not share.")
        assertTrue(Engine.onCall())
        assertTrue(Engine.otpDuringCall)
        am.mode = AudioManager.MODE_NORMAL
    }
}

/** A stand-in for Android's call log, so the "YES only after a call" rule can be checked. */
class FakeCallLog : ContentProvider() {
    companion object { val rows = mutableListOf<CallCheck.Call>() }
    override fun onCreate() = true
    /** Row ids count up from 1 in the order rows were added, as Android's call log does. */
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        if (projection?.toList() == listOf(CallLog.Calls._ID)) {
            return MatrixCursor(arrayOf(CallLog.Calls._ID)).apply { if (rows.isNotEmpty()) addRow(arrayOf<Any>(rows.size.toLong())) }
        }
        val m = MatrixCursor(arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.DURATION))
        val since = args?.getOrNull(0)?.toLongOrNull() ?: 0L
        val afterId = args?.getOrNull(1)?.toLongOrNull() ?: -1L
        rows.forEachIndexed { i, it -> if (it.startedAt >= since && i + 1L > afterId) m.addRow(arrayOf<Any>(it.number, it.startedAt, it.durationSec)) }
        return m
    }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}

/** A stand-in for the phone's SMS inbox: (address, body) rows, newest last. */
class FakeSmsInbox : ContentProvider() {
    companion object { val rows = mutableListOf<Pair<String, String>>() }
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor =
        MatrixCursor(arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE)).apply {
            rows.asReversed().forEachIndexed { i, it -> addRow(arrayOf<Any>(it.first, it.second, System.currentTimeMillis() - i * 1000L)) }
        }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}

/** Builds a GSM SMS-DELIVER PDU (7-bit text), as a phone receives from the network. */
object Pdu {
    fun deliver(from: String, text: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(0x00)          // no SMSC address
        out.write(0x04)          // SMS-DELIVER
        val digits = from.filter { it.isDigit() }
        out.write(digits.length)
        out.write(if (from.startsWith("+")) 0x91 else 0x81)
        out.write(semiOctets(digits))
        out.write(0x00)          // protocol id
        out.write(0x00)          // GSM 7-bit
        out.write(semiOctets("62121918000000")) // 2026-12-19 18:00:00 +0
        out.write(text.length)
        out.write(pack7(text))
        return out.toByteArray()
    }

    private fun semiOctets(d: String): ByteArray {
        val s = if (d.length % 2 == 1) d + "F" else d
        return ByteArray(s.length / 2) { i -> ((Character.digit(s[2 * i + 1], 16) shl 4) or Character.digit(s[2 * i], 16)).toByte() }
    }

    /** Packs ASCII letters, digits and the punctuation S.P.D uses (all the same in the GSM alphabet). */
    private fun pack7(t: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var acc = 0; var bits = 0
        for (ch in t) {
            acc = acc or ((ch.code and 0x7F) shl bits); bits += 7
            while (bits >= 8) { out.write(acc and 0xFF); acc = acc ushr 8; bits -= 8 }
        }
        if (bits > 0) out.write(acc and 0xFF)
        return out.toByteArray()
    }
}
