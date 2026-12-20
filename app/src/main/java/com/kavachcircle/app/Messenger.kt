package com.kavachcircle.app

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.SmsManager
import android.util.Log
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * Family alerts as plain, readable SMS. Guardians do not need the app: any phone can read them.
 * Guardians who pair the app by QR answer payment requests with fingerprint-signed replies ([Approvals]).
 *
 *  - A guardian is only messaged once they have replied JOIN with the code from their invite, and
 *    24 hours have passed since they were added.
 *  - Every request that needs a YES or NO carries a different 6-digit code for each guardian, and a
 *    reply counts only from that guardian's number with that guardian's code.
 *  - Outgoing SMS are capped by [SmsLimiter] and retried twice if the network reports a failure.
 *  - No message contains a link.
 */
object Messenger {
    const val PREFIX = SMS_PREFIX
    private const val ACTION_SENT = "com.kavachcircle.app.SMS_SENT"
    private val nextId = AtomicInteger(SecureRandom().nextInt(1 shl 20) * 16)
    private val retried = HashSet<Int>()

    /** Tests see each SMS that passed the limiter here (number, text). Unused in the app. */
    @androidx.annotation.VisibleForTesting
    @Volatile var sentForTest: ((String, String) -> Unit)? = null

    /**
     * Sends one SMS if [SmsLimiter] allows it. Returns false if it was held back by the limit.
     * Failed sends are retried by [SmsSentReceiver].
     */
    fun sms(c: Context, to: String, text: String, urgent: Boolean = false): Boolean {
        val num = Phone.norm(to)
        val decision = SmsLimiter.decide(Prefs.smsLog(c), num, text, Prefs.now(c), urgent)
        if (decision != SmsLimiter.Decision.SEND) {
            Log.w("Kavach", "SMS to $num not sent: $decision")
            return false
        }
        Prefs.logSms(c, num, text)
        sentForTest?.invoke(num, text)
        send(c.applicationContext, to, text, 1)
        return true
    }

    @Suppress("DEPRECATION")
    private fun send(c: Context, to: String, text: String, attempt: Int) {
        try {
            val sm: SmsManager = if (Build.VERSION.SDK_INT >= 31) {
                c.getSystemService(SmsManager::class.java)
            } else {
                SmsManager.getDefault()
            }
            val id = nextId.getAndAdd(16)
            val parts = sm.divideMessage(text)
            val sent = ArrayList<PendingIntent>()
            parts.indices.forEach { i ->
                val intent = Intent(c, SmsSentReceiver::class.java).setAction(ACTION_SENT)
                    .putExtra("id", id).putExtra("to", to).putExtra("text", text).putExtra("attempt", attempt)
                sent.add(PendingIntent.getBroadcast(c, id + (i % 16), intent, PendingIntent.FLAG_IMMUTABLE))
            }
            if (parts.size > 1) sm.sendMultipartTextMessage(to, null, parts, sent, null)
            else sm.sendTextMessage(to, null, text, sent[0], null)
        } catch (e: Exception) {
            Log.e("Kavach", "SMS send failed", e)
        }
    }

    /** Called by [SmsSentReceiver] when the network reports that a message (or part of it) failed. */
    fun onSendFailed(c: Context, id: Int, to: String, text: String, attempt: Int) {
        synchronized(retried) { if (!retried.add(id)) return } // one retry per message, not per part
        val delay = SmsLimiter.retryDelay(attempt)
        if (delay == null) {
            Log.e("Kavach", "SMS to $to failed after $attempt tries")
            Notify.info(c, "S.P.D could not send an SMS", "A message to $to failed. Check your balance and signal.")
            return
        }
        val app = c.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({ send(app, to, text, attempt + 1) }, delay)
    }

    private fun me(c: Context) = Prefs.name(c).ifBlank { "Your family member" }
    private fun myPhone(c: Context) = Prefs.phone(c)

    /** Builds the readable message for each alert type. */
    fun text(c: Context, type: String, mins: Int = 0, app: String = "", code: String = "", target: String = ""): String =
        SmsText.build(me(c), myPhone(c), type, mins, app, code, target)

    fun toGuardians(c: Context, type: String, mins: Int = 0, app: String = "", code: String = "", target: String = "") {
        val msg = text(c, type, mins, app, code, target)
        val gs = Prefs.activeGuardians(c)
        val urgent = type in SmsLimiter.URGENT
        gs.forEach { sms(c, it.phone, msg, urgent) }
        if (type != "TEST" && type != "DAILY_OK") EvidenceLog.add(c, "SMS_$type", "Sent to ${gs.size} guardian(s)" + if (app.isNotEmpty()) ", app: $app" else "")
    }

    /** Invites a new guardian. They must reply JOIN with the code before they get anything else. */
    fun invite(c: Context, g: Guardian) {
        sms(c, g.phone, text(c, "ADDED", code = g.joinCode))
        val warn = text(c, "NEW_GUARDIAN", target = "${g.name} (${g.phone})")
        Prefs.activeGuardians(c).filter { it.phone != g.phone }.forEach { sms(c, it.phone, warn) }
    }

    /**
     * Asks a guardian to approve removing [target], or resetting the app when [target] is null.
     * Returns false if there is no active guardian to ask, in which case the PIN alone is enough.
     */
    fun requestChange(c: Context, kind: String, target: Guardian?): Boolean {
        val active = Prefs.activeGuardians(c)
        val approvers = GuardianRules.approversFor(active.map { it.phone }, target?.phone)
        if (approvers.isEmpty()) return false
        val codes = approvers.associateWith { Crypto.approvalCode() }
        Prefs.startChange(c, kind, target?.phone ?: "", codes)
        val what = if (kind == Prefs.CHANGE_REMOVE && target != null) "remove ${target.name} (${target.phone}) as a guardian"
            else "reset S.P.D, which switches protection off and deletes the guardian list"
        approvers.forEach { sms(c, it, text(c, "CHANGE_REQ", code = codes.getValue(it), target = what)) }
        return true
    }

    /** Carries out a removal or reset once it is allowed. */
    fun applyChange(c: Context, kind: String, targetPhone: String) {
        Prefs.clearChange(c)
        if (kind == Prefs.CHANGE_REMOVE) {
            val g = Prefs.guardians(c).firstOrNull { it.phone == targetPhone } ?: return
            Prefs.removeGuardian(c, g.phone)
            sms(c, g.phone, text(c, "REMOVED"))
            Notify.info(c, "${g.name} removed", "${g.name} is no longer your guardian.")
        } else {
            toGuardians(c, "RESET")
            MonitorService.stop(c)
            Prefs.resetAll(c)
            Notify.info(c, "S.P.D was reset", "Set it up again to turn protection back on.")
        }
    }

    /**
     * Called on the protected phone for every incoming SMS from a saved guardian number: JOIN, STOP,
     * or a YES/NO reply with a code. Returns true if the SMS was one of these.
     */
    fun onVictimSms(c: Context, from: String, body: String): Boolean {
        val g = Prefs.guardianByPhone(c, from) ?: return false
        if (!g.joined) Prefs.noteGuardianText(c, g.phone, body)
        // Not joined yet: any reply that carries their own invite code is their YES ("482193", "Yes 482193", "join482193").
        if (!g.joined && GuardianCommand.containsCode(body, g.joinCode)) { onJoin(c, g, g.joinCode); return true }
        SignedReply.parse(body)?.let { signed ->
            if (!Prefs.isActive(c, g)) {
                sms(c, g.phone, "$PREFIX: you can approve things once you have joined and your 24-hour wait is over.")
            } else {
                Approvals.onSigned(c, g, signed)
            }
            return true
        }
        when (val cmd = GuardianCommand.parse(body)) {
            is GuardianCommand.Command.Join -> { onJoin(c, g, cmd.code); return true }
            GuardianCommand.Command.Stop -> { onStop(c, g); return true }
            GuardianCommand.Command.Lost -> { onLost(c, g); return true }
            null -> {}
        }
        val reply = GuardianReply.parse(body)
        if (reply == null) {
            if (g.joined || g.joinCode.isEmpty()) return false
            sms(c, g.phone, "$PREFIX: to agree, reply JOIN ${g.joinCode}")
            return true
        }
        if (!Prefs.isActive(c, g)) {
            sms(c, g.phone, if (!g.joined) "$PREFIX: you are not a guardian yet. Reply JOIN with the code from your invite first."
                else "$PREFIX: you can approve things once your 24-hour wait as a new guardian is over.")
            return true
        }
        val change = Prefs.pendingChange(c)
        val changeCode = change?.codes?.get(g.phone) ?: ""
        val payWaiting = Prefs.approvalState(c) == Engine.APPROVAL_WAITING
        val payCode = if (payWaiting) Prefs.approvalCodeFor(c, g.phone) else ""
        val toChange = GuardianReply.route(reply.code, payCode, changeCode) == GuardianReply.Route.CHANGE
        val expected = if (toChange) changeCode else payCode
        when (val r = GuardianReply.evaluate(reply, expected.isNotEmpty(), expected)) {
            GuardianReply.Outcome.NothingWaiting ->
                sms(c, g.phone, "$PREFIX: there is nothing waiting for your approval right now.")
            GuardianReply.Outcome.MissingCode ->
                sms(c, g.phone, "$PREFIX: please add your code. Reply YES $expected or NO $expected.")
            GuardianReply.Outcome.StaleCode ->
                sms(c, g.phone, "$PREFIX: that code is not the current one. Reply YES $expected or NO $expected.")
            is GuardianReply.Outcome.Answer -> if (toChange && change != null) {
                onChangeAnswer(c, g, change, r.yes)
            } else {
                Approvals.onCode(c, g, r.yes)
            }
        }
        return true
    }

    private fun onChangeAnswer(c: Context, g: Guardian, ch: Prefs.Change, yes: Boolean) {
        if (yes) {
            sms(c, g.phone, "$PREFIX: got your YES. The change has been made.")
            applyChange(c, ch.kind, ch.target)
        } else {
            Prefs.clearChange(c)
            sms(c, g.phone, "$PREFIX: got your NO. Nothing was changed.")
            Notify.info(c, "${g.name} said no", if (ch.kind == Prefs.CHANGE_RESET) "S.P.D was not reset." else "The guardian was not removed.")
        }
    }

    /**
     * Agreement that reached the phone some other way than a live SMS broadcast: found in the SMS inbox
     * ([JoinSweep]) or typed in by the person after the guardian told them the code. Same code check as JOIN.
     * Returns true if the guardian is now joined.
     */
    fun acceptJoinCode(c: Context, phone: String, code: String, how: String): Boolean {
        val g = Prefs.guardianByPhone(c, phone) ?: return false
        if (g.joined || !GuardianCommand.joinAccepted(code, g.joinCode)) return false
        onJoin(c, g, code)
        EvidenceLog.add(c, "GUARDIAN_JOINED", "${g.name} agreed ($how)")
        return true
    }

    private fun onJoin(c: Context, g: Guardian, code: String) {
        when {
            g.joined -> sms(c, g.phone, "$PREFIX: you are already ${me(c)}'s guardian. Reply STOP to leave.")
            GuardianCommand.joinAccepted(code, g.joinCode) -> {
                Prefs.markJoined(c, g.phone)
                val left = Prefs.waitLeftMs(c, g)
                val start = GuardianRules.waitText(left)
                sms(c, g.phone, text(c, "JOINED", target = start))
                Notify.info(c, "${g.name} agreed to be your guardian", "They start getting alerts $start.")
            }
            else -> sms(c, g.phone, "$PREFIX: that code does not match. Reply JOIN followed by the 6-digit code from your invite.")
        }
    }

    /** A guardian may leave at any time. This is their choice, so no approval is needed. */
    private fun onStop(c: Context, g: Guardian) {
        Prefs.removeGuardian(c, g.phone)
        Prefs.pendingChange(c)?.let { if (it.target == g.phone) Prefs.clearChange(c) }
        sms(c, g.phone, "$PREFIX: you are no longer ${me(c)}'s guardian and will get no more messages.")
        Notify.info(c, "${g.name} stopped being your guardian", "They replied STOP. Add another guardian to stay protected.")
        if (g.joined) toGuardians(c, "LEFT", target = g.name)
    }

    /**
     * The guardian lost their phone: their approval key is revoked at once, with no code and no wait,
     * because removing trust is always safe. They pair a new phone in person to approve again.
     */
    private fun onLost(c: Context, g: Guardian) {
        if (g.paired) {
            Prefs.unpairGuardian(c, g.phone)
            EvidenceLog.add(c, "KEY_REVOKED", "${g.name} reported their phone lost; its key was removed")
            Notify.info(c, "${g.name}'s phone key removed", "${g.name} reported their phone lost. Pair their new phone in person.")
        }
        sms(c, g.phone, text(c, "LOST_OK"))
    }

    private val INVITE_NAME = Regex("^S\\.P\\.D: (.{1,40}?) wants you as a guardian")

    /**
     * Called on a guardian phone that has the app: turns the protected person's SMS into a full-screen alert.
     * If this guardian app has not been told who it protects yet, the first invite fills that in, so the
     * "Agree" button can reply to the right number.
     */
    fun onGuardianSms(c: Context, from: String, body: String) {
        if (!body.startsWith(PREFIX)) return
        if (Prefs.victimPhone(c).isEmpty() && AlertType.of(body) == "INVITE" && Phone.norm(from).length == 10) {
            Prefs.setVictim(c, INVITE_NAME.find(body)?.groupValues?.get(1) ?: "Family member", from)
        }
        if (Phone.norm(from) != Prefs.victimPhone(c)) return
        val type = AlertType.of(body)
        val code = AlertType.code(body)
        if (type == "DAILY_OK") { Prefs.markCheckIn(c); return }
        Prefs.markCheckIn(c) // any S.P.D message shows the app is still running
        if (type == "PAY_REQ") Prefs.setGuardianRequest(c, Payment.parseRequestSms(body))
        Prefs.addAlert(c, type, body)
        AlertActivity.launch(c, type, body, code)
    }
}

/** Gets the result of each SMS send and retries failures with [Messenger.onSendFailed]. */
class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (resultCode == Activity.RESULT_OK) return
        Messenger.onSendFailed(
            c,
            intent.getIntExtra("id", 0),
            intent.getStringExtra("to") ?: return,
            intent.getStringExtra("text") ?: return,
            intent.getIntExtra("attempt", 1)
        )
    }
}
