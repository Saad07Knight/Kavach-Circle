package com.kavachcircle.app

/*
 * Pure decision logic with no Android dependencies, kept apart from the services and activities so it
 * can be unit tested on a plain JVM. The Android classes call into these objects.
 */

/** Text every S.P.D SMS starts with. */
const val SMS_PREFIX = "S.P.D"

object Phone {
    /** Last 10 digits, so +91 98xxxxxxxx and 98xxxxxxxx match. */
    fun norm(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length > 10) digits.takeLast(10) else digits
    }
}

/** The fixed three-signal scam rule. See [Engine] for how the signals are collected. */
object ScamRule {
    /** Signal 1: a call has been running for at least the threshold. */
    fun isLongCall(onCall: Boolean, minutes: Double, thresholdMinutes: Double): Boolean =
        onCall && minutes >= thresholdMinutes

    /** Signals 1 + 2: show the pause screen over the payment app that is open right now. */
    fun shouldPause(longCall: Boolean, paymentAppOpen: Boolean, pauseCleared: Boolean, pauseVisible: Boolean): Boolean =
        longCall && paymentAppOpen && !pauseCleared && !pauseVisible

    /** Signals 1 + 2 + 3: SMS the guardians, once per call. */
    fun shouldAlert(longCall: Boolean, paymentDuringCall: Boolean, otpDuringCall: Boolean, alertSent: Boolean): Boolean =
        longCall && paymentDuringCall && otpDuringCall && !alertSent
}

object Otp {
    private val digits = Regex("\\b\\d{4,8}\\b")
    private val words = listOf("otp", "one time", "one-time", "verification code", "debited", "debit", "upi", "transfer", "transaction")

    /** Checks only whether a message looks like a bank OTP or debit alert. Nothing is stored. */
    fun looksLikeOtp(body: String): Boolean {
        val b = body.lowercase()
        return !body.startsWith(SMS_PREFIX) && digits.containsMatchIn(b) && words.any { b.contains(it) }
    }
}

/** A guardian's YES/NO reply to a payment approval request. */
object GuardianReply {
    data class Reply(val yes: Boolean, val code: String)

    sealed class Outcome {
        /** No request is waiting, so the reply is ignored. */
        object NothingWaiting : Outcome()
        /** The reply carries the code of an older request. */
        object StaleCode : Outcome()
        /** The reply answers the waiting request. */
        data class Answer(val yes: Boolean) : Outcome()
    }

    private val REPLY = Regex(
        "^\\s*(yes|ok|haan|han|ha|y|nahin|nahi|no|na|n)\\b[\\s.,!]*(\\d{4})?",
        RegexOption.IGNORE_CASE
    )
    private val YES_WORDS = setOf("yes", "ok", "haan", "han", "ha", "y")

    /** Reads "YES", "NO", "YES 4821", "no 4821", "haan", "nahi". Returns null if the SMS is not a reply. */
    fun parse(body: String): Reply? {
        val m = REPLY.find(body) ?: return null
        return Reply(m.groupValues[1].lowercase() in YES_WORDS, m.groupValues[2])
    }

    /** A reply without a code is accepted; a reply with a code must match the waiting request's code. */
    fun evaluate(reply: Reply, waiting: Boolean, expectedCode: String): Outcome = when {
        !waiting -> Outcome.NothingWaiting
        reply.code.isNotEmpty() && reply.code != expectedCode -> Outcome.StaleCode
        else -> Outcome.Answer(reply.yes)
    }
}

/** Real PIN and duress PIN handling. */
object Pins {
    const val WRONG = 0
    const val REAL = 1
    const val DURESS = 2

    fun hash(salt: String, pin: String): String = Crypto.sha256(salt + pin)

    /** Compares an entered PIN with the stored hashes. The real PIN wins if both hashes match. */
    fun check(salt: String, pin: String, realHash: String?, duressHash: String?): Int {
        val h = hash(salt, pin)
        return when (h) {
            realHash -> REAL
            duressHash -> DURESS
            else -> WRONG
        }
    }

    /**
     * Checks the two PINs typed when setting up. A protected person sets a real PIN and a different
     * duress PIN; a guardian types one PIN twice. Returns the problem to show, or null if they are fine.
     */
    fun setupProblem(first: String, second: String, victim: Boolean): String? = when {
        !isPin(first) || !isPin(second) -> "Both must be 4 digits"
        victim && first == second -> "The duress PIN must be different"
        !victim && first != second -> "The two PINs do not match"
        else -> null
    }

    private fun isPin(s: String) = s.length == 4
}

/** Turns an S.P.D SMS from the protected person into the alert type shown on a guardian's phone. */
object AlertType {
    fun of(body: String): String = when {
        body.contains("URGENT") -> "DURESS"
        body.contains("ALERT:") -> "ALERT"
        body.contains("needs you now") || body.contains("SOS:") -> "HELP"
        body.contains("Reply YES") -> "APPROVE_REQ"
        body.contains("removing S.P.D") -> "TAMPER"
        else -> "INFO"
    }

    fun code(body: String): String = Regex("code (\\d{4})").find(body)?.groupValues?.get(1) ?: ""
}

/** The readable SMS for each alert type. Guardians do not need the app to understand them. */
object SmsText {
    const val APK_LINK = "https://github.com/Saad07Knight/Kavach-Circle/releases/latest/download/SPD.apk"
    private const val PREFIX = SMS_PREFIX

    fun build(n: String, ph: String, type: String, mins: Int = 0, app: String = "", code: String = ""): String {
        return when (type) {
            "ALERT" -> "$PREFIX ALERT: $n has been on a call for $mins min, opened $app and just got a bank OTP. This looks like a digital arrest scam. Call $n now on $ph."
            "HELP" -> "$PREFIX: $n needs you now. They tapped \"Call my family\" during a $mins-min call while opening $app. Call $ph."
            "APPROVE_REQ" -> "$PREFIX: $n wants to pay using $app during a $mins-min call. Reply YES to allow or NO to block (code $code). If unsure, call $ph first."
            "REMOTE" -> "$PREFIX ALERT: $n opened $app, a screen-sharing app, during a call. Scammers use these apps to control a phone and empty the bank account. Call $n now on $ph."
            "SHARE" -> "$PREFIX ALERT: $n is sharing their phone screen in $app during a call. Scammers use this to watch bank apps and OTPs. Call $n now on $ph."
            "RESET" -> "$PREFIX: the app was reset on $n's phone, so protection is off until it is set up again. If you did not expect this, call $ph."
            "SOS" -> "$PREFIX SOS: $n pressed the help button and may be on a scam call right now. Call $ph now."
            "DURESS" -> "$PREFIX URGENT: $n entered the duress PIN. Someone may be forcing them to switch off protection. Call $ph now."
            "TAMPER" -> "$PREFIX: someone is removing S.P.D from $n's phone. Call $ph."
            "DISABLED" -> "$PREFIX: $n turned protection off with their PIN."
            "CONTINUED" -> "$PREFIX: $n waited out the pause and continued to $app without your approval. Call $ph."
            "TEST" -> "$PREFIX: test message. You are $n's guardian and will get an SMS like this if a call looks like a scam."
            "ADDED" -> "$PREFIX: $n added you as a guardian. You will get an SMS if a call looks like a scam. Optional, for full-screen alerts: $APK_LINK"
            "REMOVED" -> "$PREFIX: $n removed you as a guardian."
            else -> "$PREFIX: message from $n."
        }
    }
}
