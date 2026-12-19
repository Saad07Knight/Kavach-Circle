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
        MainActivity.unlocked = false
        shadowOf(c).grantPermissions(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_CALL_LOG)
    }

    @After fun tearDown() { Messenger.sentForTest = null }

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
}

/** A stand-in for Android's call log, so the "YES only after a call" rule can be checked. */
class FakeCallLog : ContentProvider() {
    companion object { val rows = mutableListOf<CallCheck.Call>() }
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val m = MatrixCursor(arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.DURATION))
        val since = args?.firstOrNull()?.toLongOrNull() ?: 0L
        rows.filter { it.startedAt >= since }.forEach { m.addRow(arrayOf<Any>(it.number, it.startedAt, it.durationSec)) }
        return m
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
