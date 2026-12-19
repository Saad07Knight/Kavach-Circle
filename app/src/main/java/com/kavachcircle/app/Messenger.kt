package com.kavachcircle.app

import android.content.Context
import android.os.Build
import android.telephony.SmsManager
import android.util.Log

/**
 * Family alerts as plain, readable SMS. Guardians do not need the app: any phone can read them.
 * Payment approvals are protected by a one-time 4-digit code that only the guardian's SMS contains,
 * and replies are accepted only from a saved guardian number.
 */
object Messenger {
    const val PREFIX = SMS_PREFIX

    @Suppress("DEPRECATION")
    fun sms(c: Context, to: String, text: String) {
        try {
            val sm: SmsManager = if (Build.VERSION.SDK_INT >= 31) {
                c.getSystemService(SmsManager::class.java)
            } else {
                SmsManager.getDefault()
            }
            val parts = sm.divideMessage(text)
            if (parts.size > 1) sm.sendMultipartTextMessage(to, null, parts, null, null)
            else sm.sendTextMessage(to, null, text, null, null)
        } catch (e: Exception) {
            Log.e("Kavach", "SMS send failed", e)
        }
    }

    private fun me(c: Context) = Prefs.name(c).ifBlank { "Your family member" }
    private fun myPhone(c: Context) = Prefs.phone(c)

    /** Builds the readable message for each alert type. */
    fun text(c: Context, type: String, mins: Int = 0, app: String = "", code: String = ""): String =
        SmsText.build(me(c), myPhone(c), type, mins, app, code)

    fun toGuardians(c: Context, type: String, mins: Int = 0, app: String = "", code: String = "") {
        val msg = text(c, type, mins, app, code)
        Prefs.activeGuardians(c).forEach { sms(c, it.phone, msg) }
    }

    /**
     * Called on the protected phone for every incoming SMS. Handles a guardian's reply to a payment
     * request: "YES", "NO", "YES 4821", "no 4821", "haan", "nahi". Returns true if it was a reply.
     */
    fun onVictimSms(c: Context, from: String, body: String): Boolean {
        val g = Prefs.guardianByPhone(c, from) ?: return false
        val reply = GuardianReply.parse(body) ?: return false
        val expected = Prefs.approvalCode(c)
        when (val r = GuardianReply.evaluate(reply, Prefs.approvalState(c) == Engine.APPROVAL_WAITING, expected)) {
            GuardianReply.Outcome.NothingWaiting ->
                sms(c, g.phone, "$PREFIX: there is no payment waiting for your approval right now.")
            GuardianReply.Outcome.StaleCode ->
                sms(c, g.phone, "$PREFIX: that code is from an older request. Reply YES $expected or NO $expected.")
            is GuardianReply.Outcome.Answer -> {
                Engine.onApproval(c, r.yes, g.name)
                sms(c, g.phone, if (r.yes) "$PREFIX: got your YES. ${me(c)} can continue the payment."
                    else "$PREFIX: got your NO. ${me(c)} has been told not to pay.")
            }
        }
        return true
    }

    /** Called on a guardian phone that has the app: turns the protected person's SMS into a full-screen alert. */
    fun onGuardianSms(c: Context, from: String, body: String) {
        if (Phone.norm(from) != Prefs.victimPhone(c) || !body.startsWith(PREFIX)) return
        val type = AlertType.of(body)
        val code = AlertType.code(body)
        Prefs.addAlert(c, type, body)
        AlertActivity.launch(c, type, body, code)
    }
}
