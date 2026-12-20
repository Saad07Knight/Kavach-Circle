package com.kavachcircle.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import android.util.Log
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Payment approvals on the protected phone (Wave 2). The rules are in [Quorum], [SignedReply] and
 * [CallCheck]; this object stores votes, reads the call log and tells the pause screen the result.
 *
 * Hybrid mode: guardians who paired their S.P.D app approve with a fingerprint-signed reply. Guardians
 * without the app can still approve small payments with their SMS code. Large payments need signed
 * approvals from two guardians. A NO from anyone blocks the payment. A YES counts only after that
 * guardian has spoken to the person on the phone.
 */
object Approvals {
    /** Hybrid normally; strict (signed approvals only) on a phone that failed the integrity check. */
    fun mode(c: Context): Quorum.Mode = Integrity.mode(Prefs.integrityLevel(c) ?: Integrity.Level.OK, Quorum.Mode.HYBRID)

    sealed class Start {
        data class Sent(val needed: Int, val large: Boolean) : Start()
        object NoGuardians : Start()
        /** A large payment needs more paired guardians than the person has. */
        data class NeedPaired(val needed: Int, val paired: Int) : Start()
    }

    fun request(c: Context, amountPaise: Long, payee: String, app: String, mins: Int): Start {
        val gs = Prefs.activeGuardians(c)
        if (gs.isEmpty()) return Start.NoGuardians
        val need = Quorum.needed(amountPaise, gs.size)
        val paired = gs.count { it.paired }
        if (!Quorum.reachable(amountPaise, gs.size, paired, mode(c))) return Start.NeedPaired(need, paired)
        val req = Payment.Request(Payment.newId(), amountPaise, Payment.cleanPayee(payee), app)
        val codes = gs.associate { it.phone to Crypto.approvalCode() }
        val smsYes = !Quorum.mustBeSigned(amountPaise, mode(c))
        // nosemgrep: spd-wall-clock-security-timer -- compared with call-log times, which Android stores on the wall clock
        Prefs.startApproval(c, req, codes, System.currentTimeMillis(), need, newestCallId(c))
        gs.forEach {
            Messenger.sms(c, it.phone, SmsText.build(Prefs.name(c).ifBlank { "Your family member" }, Prefs.phone(c), "PAY_REQ", mins, app,
                codes.getValue(it.phone), amount = Money.format(amountPaise), payee = req.payee, requestId = req.id, needed = need, smsYes = smsYes))
        }
        EvidenceLog.add(c, "APPROVAL_ASKED", "${Money.format(amountPaise)} to ${req.payee} in $app, request ${req.id}, " +
            "needs $need of ${gs.size} guardians" + if (smsYes) "" else ", signed approvals only")
        return Start.Sent(need, Quorum.isLarge(amountPaise))
    }

    /** A fingerprint-signed reply ("SPD-SIG ...") from guardian [g]. */
    fun onSigned(c: Context, g: Guardian, reply: SignedReply.Reply) {
        val pending = Prefs.pendingPayment(c)
        when (SignedReply.check(reply, pending, Prefs.phone(c), g.publicKey)) {
            SignedReply.Check.OK -> vote(c, g, reply.yes, signed = true)
            SignedReply.Check.WRONG_REQUEST -> Messenger.sms(c, g.phone, "${SMS_PREFIX}: that approval is for a request that is no longer waiting.")
            SignedReply.Check.NOT_PAIRED -> Messenger.sms(c, g.phone, "${SMS_PREFIX}: your app is not paired with this phone. Pair in person by QR code first.")
            SignedReply.Check.BAD_SIGNATURE -> {
                EvidenceLog.add(c, "BAD_SIGNATURE", "Signed reply from ${g.name} did not verify for request ${reply.requestId}")
                Notify.info(c, "An approval failed its check", "A reply from ${g.name}'s number was not signed by their phone. It was ignored.")
                Messenger.sms(c, g.phone, "${SMS_PREFIX}: your approval did not pass the security check and was ignored. Call ${Prefs.name(c)}.")
            }
        }
    }

    /** A "YES 482193" / "NO 482193" SMS reply from guardian [g], already matched to their code. */
    fun onCode(c: Context, g: Guardian, yes: Boolean) = vote(c, g, yes, signed = false)

    private fun vote(c: Context, g: Guardian, yes: Boolean, signed: Boolean) {
        val req = Prefs.pendingPayment(c) ?: return
        val called = !yes || talked(c, g.phone)
        val v = Quorum.Vote(g.phone, yes, signed, called)
        Prefs.saveVotes(c, Quorum.record(Prefs.votes(c), v))
        EvidenceLog.add(c, "GUARDIAN_VOTE", "${g.name}: ${if (yes) "YES" else "NO"} for request ${req.id}" +
            (if (signed) ", fingerprint-signed" else ", by SMS code") + if (yes && !called) ", waiting for a call" else "")
        val me = Prefs.name(c).ifBlank { "your family member" }
        val msg = when {
            !yes -> "${SMS_PREFIX}: got your NO. $me has been told not to pay."
            !signed && Quorum.mustBeSigned(req.amountPaise, mode(c)) ->
                "${SMS_PREFIX}: a payment of ${Money.format(req.amountPaise)} needs a fingerprint approval in the S.P.D app. Your SMS YES was not counted. Reply NO ${Prefs.approvalCodeFor(c, g.phone)} to block it."
            !called -> "${SMS_PREFIX}: got your YES. It counts once you have called $me and talked for at least ${CallCheck.MIN_TALK_SEC} seconds. Call ${Prefs.phone(c)} now."
            else -> "${SMS_PREFIX}: got your YES."
        }
        Messenger.sms(c, g.phone, msg)
        refresh(c)
    }

    /**
     * Re-checks waiting YES votes against the call log and settles the request once enough guardians
     * agree, or anyone says NO. Called after each vote and every few seconds by the engine while waiting.
     */
    fun refresh(c: Context) {
        val req = Prefs.pendingPayment(c) ?: return
        var votes = Prefs.votes(c)
        if (votes.any { it.yes && !it.calledFirst }) {
            val calls = recentCalls(c, Prefs.approvalSentWall(c))
            val updated = votes.map { if (it.yes && !it.calledFirst && CallCheck.talkedSince(calls, it.phone, Prefs.approvalSentWall(c))) it.copy(calledFirst = true) else it }
            if (updated != votes) { votes = updated; Prefs.saveVotes(c, votes) }
        }
        val active = Prefs.activeGuardians(c)
        val names = { pred: (Quorum.Vote) -> Boolean -> votes.filter(pred).mapNotNull { v -> active.firstOrNull { it.phone == v.phone }?.name ?: Prefs.guardianByPhone(c, v.phone)?.name }.joinToString(" and ") }
        when (Quorum.status(req.amountPaise, votes, active.size, mode(c), Prefs.approvalNeeded(c))) {
            Quorum.Status.APPROVED -> {
                val by = names { Quorum.counts(it, req.amountPaise, mode(c)) }
                EvidenceLog.add(c, "APPROVED", "Request ${req.id} approved by $by")
                Engine.onApproval(c, true, by)
            }
            Quorum.Status.BLOCKED -> {
                val by = names { !it.yes }
                EvidenceLog.add(c, "BLOCKED", "Request ${req.id} blocked by $by")
                Engine.onApproval(c, false, by)
            }
            Quorum.Status.WAITING -> {}
        }
    }

    /** One line for the pause screen while a request is waiting. */
    fun waitingText(c: Context): String {
        val req = Prefs.pendingPayment(c) ?: return ""
        val active = Prefs.activeGuardians(c)
        val need = maxOf(Quorum.needed(req.amountPaise, active.size), Prefs.approvalNeeded(c))
        val votes = Prefs.votes(c)
        val counted = votes.count { Quorum.counts(it, req.amountPaise, mode(c)) }
        val waitingCall = votes.filter { it.yes && !it.calledFirst }.mapNotNull { v -> active.firstOrNull { it.phone == v.phone }?.name }
        val sb = StringBuilder("Asking your family about ${Money.format(req.amountPaise)} to ${req.payee}. $counted of $need YES so far.")
        if (waitingCall.isNotEmpty()) sb.append(" ${waitingCall.joinToString(" and ")} said YES: pick up when they call, it counts after you talk.")
        if (Quorum.mustBeSigned(req.amountPaise, mode(c))) sb.append(" Guardians approve with their fingerprint in the S.P.D app.")
        return sb.toString()
    }

    private fun talked(c: Context, phone: String): Boolean =
        CallCheck.talkedSince(recentCalls(c, Prefs.approvalSentWall(c)), phone, Prefs.approvalSentWall(c))

    private fun canReadCalls(c: Context) =
        ContextCompat.checkSelfPermission(c, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    /**
     * The newest call-log row when a request is sent. Rows only ever get higher ids, so "after this row"
     * still means "after the request" even if the phone's clock is moved back to make an older call look new.
     */
    fun newestCallId(c: Context): Long {
        if (!canReadCalls(c)) return -1L
        return try {
            c.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls._ID), null, null, "${CallLog.Calls._ID} DESC")?.use { cur ->
                val i = cur.getColumnIndex(CallLog.Calls._ID)
                if (i >= 0 && cur.moveToFirst()) cur.getLong(i) else -1L
            } ?: -1L
        } catch (e: Exception) { -1L }
    }

    /**
     * Calls in either direction since [since] (wall clock) that were also logged after the request (row id).
     * Empty without call-log permission, so a YES then waits (fails closed).
     */
    fun recentCalls(c: Context, since: Long): List<CallCheck.Call> {
        if (!canReadCalls(c)) return emptyList()
        val out = ArrayList<CallCheck.Call>()
        val afterId = Prefs.approvalCallLogId(c)
        try {
            c.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                "${CallLog.Calls.DATE} >= ? AND ${CallLog.Calls._ID} > ?", arrayOf(since.toString(), afterId.toString()), null
            )?.use { cur ->
                while (cur.moveToNext()) out.add(CallCheck.Call(cur.getString(0) ?: "", cur.getLong(1), cur.getLong(2)))
            }
        } catch (e: Exception) {
            Log.w("Kavach", "call log read failed", e)
        }
        return out
    }
}

/** Android side of the tamper-proof evidence log. See [Evidence]. */
object EvidenceLog {
    @Synchronized
    fun add(c: Context, type: String, detail: String) {
        if (Prefs.role(c) != Prefs.ROLE_VICTIM) return
        val chain = Prefs.evidence(c)
        // nosemgrep: spd-wall-clock-security-timer -- shown to people as the time of the entry; ordering uses the tamper-proof clock
        val e = Evidence.append(chain, Prefs.now(c), System.currentTimeMillis(), type, detail) { Keys.deviceSign(it) }
        Prefs.saveEvidence(c, Evidence.cap(chain + e))
    }

    fun verify(c: Context): Boolean {
        val key = Keys.devicePublicKey()
        return Evidence.firstBad(Prefs.evidence(c)) { d, s -> Sig.verify(key, d, s) } == -1
    }

    fun report(c: Context): String {
        val fmt = SimpleDateFormat("d MMM yyyy, HH:mm:ss", Locale.getDefault())
        return Evidence.report(Prefs.evidence(c), Prefs.name(c), Prefs.phone(c), Keys.devicePublicKey(), verify(c)) { fmt.format(Date(it)) }
    }
}
