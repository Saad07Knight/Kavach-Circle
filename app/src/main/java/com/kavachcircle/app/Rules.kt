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

/** A guardian's YES/NO reply to a request (a payment, or a change such as removing a guardian). */
object GuardianReply {
    data class Reply(val yes: Boolean, val code: String)

    sealed class Outcome {
        /** No request is waiting, so the reply is ignored. */
        object NothingWaiting : Outcome()
        /** The reply has no code. Every YES or NO must carry the code from that guardian's own SMS. */
        object MissingCode : Outcome()
        /** The reply carries a code that is not this guardian's code for the waiting request. */
        object StaleCode : Outcome()
        /** The reply answers the waiting request. */
        data class Answer(val yes: Boolean) : Outcome()
    }

    private val REPLY = Regex(
        "^\\s*(yes|ok|haan|han|ha|y|nahin|nahi|no|na|n)\\b[\\s.,!:-]*(\\d+)?",
        RegexOption.IGNORE_CASE
    )
    private val YES_WORDS = setOf("yes", "ok", "haan", "han", "ha", "y")

    /** Reads "YES 482193", "no 482193", "haan 482193", "nahi". Returns null if the SMS is not a reply. */
    fun parse(body: String): Reply? {
        val m = REPLY.find(body) ?: return null
        return Reply(m.groupValues[1].lowercase() in YES_WORDS, m.groupValues[2])
    }

    /**
     * [expectedCode] is the code sent to the guardian who replied. Each guardian gets a different
     * 6-digit code, so a code read off one guardian's phone cannot be used from another number.
     */
    fun evaluate(reply: Reply, waiting: Boolean, expectedCode: String): Outcome = when {
        !waiting || expectedCode.isEmpty() -> Outcome.NothingWaiting
        reply.code.isEmpty() -> Outcome.MissingCode
        reply.code != expectedCode -> Outcome.StaleCode
        else -> Outcome.Answer(reply.yes)
    }

    enum class Route { PAYMENT, CHANGE }

    /**
     * A payment approval and a change request (remove a guardian, reset) can wait at the same time.
     * The code decides which one a reply answers. Without a matching code, the payment comes first.
     */
    fun route(replyCode: String, paymentCode: String, changeCode: String): Route = when {
        replyCode.isNotEmpty() && replyCode == changeCode -> Route.CHANGE
        replyCode.isNotEmpty() && replyCode == paymentCode -> Route.PAYMENT
        paymentCode.isNotEmpty() -> Route.PAYMENT
        changeCode.isNotEmpty() -> Route.CHANGE
        else -> Route.PAYMENT
    }
}

/** Guardian opt-in and opt-out by SMS: "JOIN 482193" to agree, "STOP" to leave, "LOST" to revoke a lost phone's key. */
object GuardianCommand {
    sealed class Command {
        data class Join(val code: String) : Command()
        object Stop : Command()
        object Lost : Command()
    }

    // "JOIN 482193", "join482193", "Join: 482 193", "JOIN #482193"
    private val JOIN = Regex("^\\s*join(?![a-z])[\\s.,!:#-]*([\\d ]*)", RegexOption.IGNORE_CASE)
    private val STOP = Regex("^\\s*(stop|leave)\\s*[.!]*\\s*$", RegexOption.IGNORE_CASE)
    private val LOST = Regex("^\\s*(lost|lost phone|stolen)\\s*[.!]*\\s*$", RegexOption.IGNORE_CASE)

    fun parse(body: String): Command? {
        JOIN.find(body)?.let { return Command.Join(it.groupValues[1].filter { ch -> ch.isDigit() }) }
        if (STOP.matches(body)) return Command.Stop
        if (LOST.matches(body)) return Command.Lost
        return null
    }

    /** JOIN only counts with the code from that guardian's own invite SMS. */
    fun joinAccepted(code: String, expected: String): Boolean = expected.isNotEmpty() && code == expected

    /**
     * True if [body] carries [expected], the 6-digit code from that guardian's own invite, in any form:
     * "482193", "482 193", "Yes 482193", "ok join 482193". Phones and people reword replies; the code
     * itself is what proves the reply came from the invited number.
     */
    fun containsCode(body: String, expected: String): Boolean {
        if (expected.length != 6) return false
        return Regex("(?<!\\d)\\d{3} ?\\d{3}(?!\\d)").findAll(body).any { it.value.replace(" ", "") == expected }
    }
}

/**
 * When a guardian starts receiving alerts and can approve things. Two conditions, both required:
 * they replied JOIN (their consent), and 24 hours have passed since they were added, so a scammer
 * who gets the phone for a few minutes cannot add their own number and use it the same day.
 */
object GuardianRules {
    const val DAY_MS = 24L * 60 * 60 * 1000
    const val DEMO_WAIT_MS = 60L * 1000

    /** "in 23 h", "in 5 min", "in under a minute": the wait shown to people. */
    fun waitText(ms: Long): String = when {
        ms <= 0 -> "now"
        ms < 60_000 -> "in under a minute"
        ms < 3_600_000 -> "in ${(ms + 59_999) / 60_000} min"
        else -> "in ${(ms + 3_599_999) / 3_600_000} h"
    }

    fun waitMs(demo: Boolean): Long = if (demo) DEMO_WAIT_MS else DAY_MS

    fun isActive(joined: Boolean, activeAt: Long, now: Long): Boolean = joined && now >= activeAt

    /**
     * Who must say YES before [target] is removed (or, with no target, before the app is reset).
     * Any active guardian other than the one being removed. If the one being removed is the only
     * active guardian, they must agree to it themselves. Empty means nobody can be asked, so the PIN is enough.
     */
    fun approversFor(active: List<String>, target: String?): List<String> {
        val others = active.filter { it != target }
        return if (others.isNotEmpty()) others else active
    }
}

/**
 * A clock the phone's owner cannot move. Android's elapsedRealtime() counts from boot and cannot be
 * changed in Settings, unlike the wall clock. This keeps a running total across reboots: within one
 * boot it adds the elapsed time; after a reboot it adds the time since boot. Time while the phone
 * was off is not counted, so waits can only get longer, never shorter.
 */
object MonoClock {
    data class State(val total: Long, val lastElapsed: Long, val bootCount: Int)

    fun advance(prev: State?, elapsedNow: Long, bootCount: Int): State {
        if (prev == null) return State(0L, elapsedNow, bootCount)
        val sameBoot = bootCount == prev.bootCount && elapsedNow >= prev.lastElapsed
        val gained = if (sameBoot) elapsedNow - prev.lastElapsed else elapsedNow
        return State(prev.total + maxOf(0L, gained), elapsedNow, bootCount)
    }
}

/** The pause screen's "Continue without approval" button. */
object PauseRule {
    /**
     * Once all three signals have fired (long call, payment app, bank OTP), only a guardian's YES lets
     * the person carry on. Before that, they can continue after the countdown.
     */
    fun canContinue(allThreeSignals: Boolean, guardianSaidYes: Boolean, guardianSaidNo: Boolean, countdownLeft: Int): Boolean = when {
        guardianSaidNo -> false
        guardianSaidYes -> true
        allThreeSignals -> false
        else -> countdownLeft <= 0
    }
}

/**
 * Whether a tap on a sensitive button (continue to payment, approve) is accepted. Blocks taps that pass
 * through another app's window drawn on top (tapjacking), and clicks that no finger made, which is how
 * malware with accessibility access presses buttons. On Android 14+ the button is also marked
 * accessibility-sensitive, so only real assistive tools such as TalkBack can act on it; their clicks are allowed.
 */
object TapRule {
    const val REAL_TOUCH_MS = 1500L

    fun accept(obscured: Boolean, msSinceRealTouch: Long?, sdk: Int, screenReaderOn: Boolean): Boolean = when {
        obscured -> false
        msSinceRealTouch != null && msSinceRealTouch in 0..REAL_TOUCH_MS -> true
        sdk >= 34 && screenReaderOn -> true
        else -> false
    }
}

/**
 * Caps on outgoing SMS, so a fault or misuse cannot flood guardians or run up a bill.
 *  - at most [PER_NUMBER] messages to one number in any [WINDOW_MS] (10 minutes)
 *  - at most [PER_DAY] messages in total in any 24 hours
 *  - the same text to the same number is not sent twice within [DUPLICATE_MS]
 */
object SmsLimiter {
    const val PER_NUMBER = 6
    const val WINDOW_MS = 10L * 60 * 1000
    const val PER_DAY = 60
    const val DAY_MS = 24L * 60 * 60 * 1000
    const val DUPLICATE_MS = 60L * 1000
    /** Scam alerts may go past [PER_NUMBER], up to this many to one number in [WINDOW_MS], and past [PER_DAY] up to [PER_DAY_URGENT]. */
    const val PER_NUMBER_URGENT = 15
    const val PER_DAY_URGENT = 100
    /** Message types that must reach guardians even after a busy few minutes of requests and replies. */
    val URGENT = setOf("ALERT", "CASE", "SOS", "DURESS", "TAMPER", "REMOTE", "SHARE", "RISK", "INTEGRITY", "HELP", "RESET", "CONTINUED")
    /** Retries after a failed send, and how long to wait before each. */
    val RETRY_DELAYS_MS = longArrayOf(30_000L, 120_000L)

    data class Sent(val to: String, val textHash: Int, val at: Long)

    enum class Decision { SEND, DUPLICATE, NUMBER_LIMIT, DAILY_LIMIT }

    fun decide(log: List<Sent>, to: String, text: String, now: Long, urgent: Boolean = false): Decision {
        val recent = log.filter { now - it.at in 0 until DAY_MS }
        return when {
            recent.any { it.to == to && it.textHash == text.hashCode() && now - it.at < DUPLICATE_MS } -> Decision.DUPLICATE
            recent.size >= (if (urgent) PER_DAY_URGENT else PER_DAY) -> Decision.DAILY_LIMIT
            recent.count { it.to == to && now - it.at < WINDOW_MS } >= (if (urgent) PER_NUMBER_URGENT else PER_NUMBER) -> Decision.NUMBER_LIMIT
            else -> Decision.SEND
        }
    }

    /** Keeps only the last 24 hours of the log. */
    fun trim(log: List<Sent>, now: Long): List<Sent> = log.filter { now - it.at in 0 until DAY_MS }

    /** Delay before retry number [attempt] (1-based), or null when there are no retries left. */
    fun retryDelay(attempt: Int): Long? = RETRY_DELAYS_MS.getOrNull(attempt - 1)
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

/**
 * Wrong-PIN lockout, shared by the lock screen and every PIN prompt, and kept on disk so killing the
 * app does not reset it. A 4-digit PIN has only 10,000 values, so the wait grows with each failure.
 */
object PinLockout {
    fun lockMs(fails: Int): Long = when {
        fails < 5 -> 0L
        fails < 10 -> 30_000L
        fails < 15 -> 5L * 60 * 1000
        else -> 30L * 60 * 1000
    }
}

/** Turns an S.P.D SMS from the protected person into the alert type shown on a guardian's phone. */
object AlertType {
    fun of(body: String): String = when {
        body.contains("URGENT") -> "DURESS"
        body.contains("ALERT:") -> "ALERT"
        body.contains("needs you now") || body.contains("SOS:") -> "HELP"
        body.contains("Reply JOIN") -> "INVITE"
        body.contains(" Request ") && body.contains("wants to pay") -> "PAY_REQ"
        body.contains("daily check:") -> "DAILY_OK"
        body.contains("wants to remove") || body.contains("wants to reset") -> "CHANGE_REQ"
        body.contains("Reply YES") -> "APPROVE_REQ"
        body.contains("removing S.P.D") -> "TAMPER"
        else -> "INFO"
    }

    fun code(body: String): String = Regex("(?:code|YES|JOIN) (\\d{6})").find(body)?.groupValues?.get(1) ?: ""
}

/** The readable SMS for each alert type. Guardians do not need the app to understand them. */
object SmsText {
    private const val PREFIX = SMS_PREFIX

    /** Added to messages that a scammer could copy. S.P.D never sends links, so a link means a fake. */
    const val NO_LINKS = "S.P.D never sends links. Never install an app from an SMS link."

    /**
     * [target] names who or what a change request is about, e.g. the guardian being removed.
     * No message contains a link.
     */
    fun build(
        n: String, ph: String, type: String, mins: Int = 0, app: String = "", code: String = "", target: String = "",
        amount: String = "", payee: String = "", requestId: String = "", needed: Int = 1, smsYes: Boolean = true
    ): String {
        return when (type) {
            "PAY_REQ" -> "$PREFIX: $n wants to pay $amount to $payee using $app during a $mins-min call. Request $requestId. " +
                "Call $n on $ph first. Then approve in the S.P.D app with your fingerprint" +
                (if (code.isEmpty()) "." else if (smsYes) ", or reply YES $code / NO $code." else ". To block, reply NO $code.") +
                (if (needed > 1) " $needed guardians must agree." else "") + " Your YES counts only after you call."
            "RISK" -> "$PREFIX ALERT: $n's phone has shown scam warning signs over the last few hours ($target). Call $n now on $ph."
            "DAILY_OK" -> "$PREFIX daily check: protection is ON for $n. $target If this message stops coming, call $n: the app may have been switched off."
            "CASE" -> "$PREFIX ALERT: $n may have been scammed. $target Call $n now on $ph."
            "INTEGRITY" -> "$PREFIX ALERT: $n's phone failed a safety check ($target). Only fingerprint approvals from the S.P.D app count now. Call $ph."
            "LOST_OK" -> "$PREFIX: your old phone's key was removed from $n's S.P.D. Pair your new phone with $n in person."
            "PAIRED" -> "$PREFIX: your S.P.D app is now paired with $n's phone. Safety code $target. Large payments now need your fingerprint. Lost this phone? Text LOST to $ph."
            "ALERT" -> "$PREFIX ALERT: $n has been on a call for $mins min, opened $app and just got a bank OTP. This looks like a digital arrest scam. Call $n now on $ph."
            "HELP" -> "$PREFIX: $n needs you now. They tapped \"Call my family\" during a $mins-min call while opening $app. Call $ph."
            "APPROVE_REQ" -> "$PREFIX: $n wants to pay using $app during a $mins-min call. Reply YES $code to allow or NO $code to block. The code is yours only. If unsure, call $ph first."
            "REMOTE" -> "$PREFIX ALERT: $n opened $app, a screen-sharing app, during a call. Scammers use these apps to control a phone and empty the bank account. Call $n now on $ph."
            "SHARE" -> "$PREFIX ALERT: $n is sharing their phone screen in $app during a call. Scammers use this to watch bank apps and OTPs. Call $n now on $ph."
            "RESET" -> "$PREFIX: the app was reset on $n's phone, so protection is off until it is set up again. If you did not expect this, call $ph."
            "SOS" -> "$PREFIX SOS: $n pressed the help button and may be on a scam call right now. Call $ph now."
            "DURESS" -> "$PREFIX URGENT: $n entered the duress PIN. Someone may be forcing them to switch off protection. Call $ph now."
            "TAMPER" -> "$PREFIX: someone is removing S.P.D from $n's phone. Call $ph."
            "DISABLED" -> "$PREFIX: $n turned protection off with their PIN."
            "CONTINUED" -> "$PREFIX: $n waited out the pause and continued to $app without your approval. Call $ph."
            "TEST" -> "$PREFIX: test message. You are $n's guardian and will get an SMS like this if a call looks like a scam."
            "ADDED" -> "$PREFIX: $n wants you as a guardian, to get an SMS if a call looks like a scam. Reply JOIN $code to agree, or ignore this to say no. You can reply STOP at any time. $NO_LINKS"
            "JOINED" -> "$PREFIX: thank you. You are now $n's guardian. Alerts start $target. Reply STOP at any time to leave."
            "NEW_GUARDIAN" -> "$PREFIX: $target is being added as $n's guardian and will be active in 24 hours. If you did not expect this, call $ph."
            "CHANGE_REQ" -> "$PREFIX: $n wants to $target. Reply YES $code to allow or NO $code to refuse. If unsure, call $ph first."
            "LEFT" -> "$PREFIX: $target has stopped being $n's guardian."
            "REMOVED" -> "$PREFIX: $n removed you as a guardian."
            else -> "$PREFIX: message from $n."
        }
    }
}
