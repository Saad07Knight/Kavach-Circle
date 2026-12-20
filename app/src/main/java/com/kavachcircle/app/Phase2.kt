package com.kavachcircle.app

/*
 * Phase 2, the partner layer. Pure logic with no Android dependencies, unit tested on a plain JVM.
 *
 *  - [HoldPartner]: asks the bank (or NPCI) to hold a suspicious payment while it can still be stopped.
 *  - [ReportPartner]: files the case with the 1930 cyber-fraud helpline (NCRP, cybercrime.gov.in).
 *  - [Integrity]: decides whether the phone itself can be trusted (rooted, tampered, debugged).
 *  - [KeyLife]: the life of a guardian's approval key: active, due for renewal, expired, revoked when lost.
 *
 * The bank and 1930 links need a partner agreement and API access, so they sit behind small interfaces.
 * Test builds use [DemoHold] and [DemoReport], which act like a partner that said yes. Release builds use
 * [NoHold] and [NoReport]: they never claim a hold or a report that did not happen, and the app tells the
 * person to call their bank and 1930 instead, with the report ready to share. A real partner plugs in by
 * implementing the interface; nothing else changes.
 */

/** Everything a bank or the 1930 helpline needs to act on a case. Amount is 0 when the person did not say. */
data class FraudCase(
    val id: String,
    val reason: String,
    val victimName: String,
    val victimPhone: String,
    val amountPaise: Long,
    val payee: String,
    val app: String,
    /** Wall-clock time, for people to read. */
    val at: Long,
    /** Hash of the newest evidence-log entry, so the report points at a record that cannot be changed later. */
    val evidenceHead: String,
    val evidenceOk: Boolean
)

object Cases {
    const val ALERT = "ALERT"            // long call + payment app + bank OTP
    const val USER = "USER"              // the person tapped "I paid a scammer"

    /** One case per call or request: the same trigger twice does not file twice. */
    fun isNew(lastKey: String, key: String): Boolean = key.isNotEmpty() && key != lastKey

    /**
     * What guardians are told about the bank and 1930. A demo case says plainly that nothing real happened;
     * a real one claims a hold or a filing only when a partner confirmed it, and otherwise asks them to call.
     */
    fun guardianLine(demo: Boolean, held: Boolean, holdRef: String, filed: Boolean, reportRef: String): String =
        if (demo) "DEMO TEST only: no bank was contacted and no 1930 report was filed. In a real case, help them call their bank and 1930."
        else (if (held) "Their bank confirmed a hold on the payment (ref $holdRef)." else "Help them call their bank now to stop the payment.") + " " +
            (if (filed) "1930 confirmed the report (ref $reportRef)." else "Help them call 1930 now.")

    fun reasonText(reason: String): String = when (reason) {
        ALERT -> "Long call, payment app and bank OTP together (digital arrest pattern)"
        USER -> "Victim reported paying a scammer"
        else -> reason
    }
}

// ---------------------------------------------------------------- bank / NPCI payment hold

/** What a bank said about a hold. [ref] is the bank's reference, empty when nothing was placed. */
data class HoldResult(val status: Status, val ref: String, val note: String) {
    enum class Status { PLACED, REFUSED, NOT_CONNECTED }
    val placed: Boolean get() = status == Status.PLACED
}

interface HoldPartner {
    val name: String
    fun hold(case: FraudCase): HoldResult
}

/**
 * Stands in for a bank or NPCI partner in test builds. It "places" a hold of [HOLD_HOURS] hours: on the
 * named payment when the amount and payee are known, otherwise on all outgoing UPI payments.
 */
object DemoHold : HoldPartner {
    const val HOLD_HOURS = 2
    override val name = "Demo bank"
    override fun hold(case: FraudCase): HoldResult {
        val what = if (case.amountPaise > 0 && case.payee.isNotEmpty()) "${Money.format(case.amountPaise)} to ${case.payee}"
            else "all outgoing UPI payments"
        return HoldResult(HoldResult.Status.PLACED, "DEMO-HOLD-${case.id}", "TEST only, no bank contacted: would hold $what for $HOLD_HOURS h")
    }
}

/** Release builds until a bank partner is signed: never pretends a hold was placed. */
object NoHold : HoldPartner {
    override val name = "Not connected"
    override fun hold(case: FraudCase) =
        HoldResult(HoldResult.Status.NOT_CONNECTED, "", "Bank link not connected. Call your bank now to block the payment.")
}

// ---------------------------------------------------------------- 1930 / NCRP report

data class ReportResult(val filed: Boolean, val ref: String, val note: String)

interface ReportPartner {
    val name: String
    fun file(case: FraudCase, packet: String): ReportResult
}

object DemoReport : ReportPartner {
    override val name = "Demo 1930"
    override fun file(case: FraudCase, packet: String) =
        ReportResult(true, "DEMO-1930-${case.id}", "TEST only, nothing was filed with 1930")
}

object NoReport : ReportPartner {
    override val name = "Not connected"
    override fun file(case: FraudCase, packet: String) =
        ReportResult(false, "", "Not filed automatically. Call 1930 and share the report.")
}

/**
 * The complaint in the shape the 1930 helpline and cybercrime.gov.in ask for (category, amount, time,
 * where the money went, which app), plus the evidence-log hash. Plain text: it can be read out on the
 * phone, shared by WhatsApp or email, or sent to a partner API as it is.
 */
object Report1930 {
    fun packet(case: FraudCase, demo: Boolean = false, fmtTime: (Long) -> String): String = buildString {
        if (demo) append("DEMO TEST CASE: NOT SENT TO 1930 OR ANY BANK\n")
        append("CYBER FRAUD REPORT (1930 / cybercrime.gov.in)\n")
        append("Case: ${case.id}\n")
        append("Category: Online financial fraud > UPI / digital arrest\n")
        append("Victim: ${case.victimName.ifBlank { "-" }}, mobile ${case.victimPhone.ifBlank { "-" }}\n")
        append("Time: ${fmtTime(case.at)}\n")
        append("Amount: ${if (case.amountPaise > 0) Money.format(case.amountPaise) else "not known yet"}\n")
        append("Paid to: ${case.payee.ifBlank { "not known yet" }}\n")
        append("App: ${case.app.ifBlank { "-" }}\n")
        append("What happened: ${Cases.reasonText(case.reason)}\n")
        append("Evidence: S.P.D signed log, ${if (case.evidenceOk) "integrity check passed" else "integrity check FAILED"}, last entry ${case.evidenceHead.take(16)}\n")
        append("Ask: freeze the beneficiary account and hold the transfer.\n")
    }
}

// ---------------------------------------------------------------- phone integrity

/**
 * Whether the phone can be trusted. A rooted or tampered phone can fake SMS, press buttons for the person
 * and read the app's keys, so S.P.D then accepts only fingerprint-signed approvals ([Quorum.Mode.STRICT])
 * and tells the guardians. Google Play Integrity adds a server-checked verdict in Phase 2 with Google;
 * these on-phone checks work today, offline.
 */
object Integrity {
    enum class Level { OK, WARN, BAD }

    /** [certOk] is null when the build has no expected certificate to compare with (test builds). */
    data class Signals(
        val suFound: Boolean = false,
        val rootApp: String = "",
        val testKeys: Boolean = false,
        val emulator: Boolean = false,
        val debuggable: Boolean = false,
        val debugger: Boolean = false,
        val certOk: Boolean? = null,
        val hardwareKeys: Boolean? = null
    )

    data class Verdict(val level: Level, val reasons: List<String>) {
        val short: String get() = when (level) {
            Level.OK -> "Safe"
            Level.WARN -> "Check: " + reasons.first()
            Level.BAD -> reasons.first().replaceFirstChar { it.uppercase() }
        }
    }

    fun verdict(s: Signals): Verdict {
        val bad = buildList {
            if (s.suFound) add("rooted")
            if (s.rootApp.isNotEmpty()) add("root app ${s.rootApp}")
            if (s.certOk == false) add("app was modified")
            if (s.debuggable) add("app is debuggable")
            if (s.debugger) add("debugger attached")
        }
        if (bad.isNotEmpty()) return Verdict(Level.BAD, bad)
        val warn = buildList {
            if (s.testKeys) add("unofficial Android build")
            if (s.emulator) add("emulator")
            if (s.hardwareKeys == false) add("no secure key hardware")
        }
        return if (warn.isNotEmpty()) Verdict(Level.WARN, warn) else Verdict(Level.OK, emptyList())
    }

    /** On a phone that failed the check, only signed approvals count, whatever the amount. */
    fun mode(level: Level, normal: Quorum.Mode): Quorum.Mode = if (level == Level.BAD) Quorum.Mode.STRICT else normal

    /** Guardians are told when the phone turns bad, not on every check. */
    fun shouldAlert(previous: Level?, now: Level): Boolean = now == Level.BAD && previous != Level.BAD

    /** Compares two certificate SHA-256 digests, ignoring case and colons. */
    fun sameCert(expected: String, actual: String): Boolean {
        fun clean(s: String) = s.lowercase().replace(":", "").trim()
        return clean(expected).isNotEmpty() && clean(expected) == clean(actual)
    }

    val ROOT_APPS: Map<String, String> = mapOf(
        "com.topjohnwu.magisk" to "Magisk",
        "eu.chainfire.supersu" to "SuperSU",
        "com.koushikdutta.superuser" to "Superuser",
        "com.noshufou.android.su" to "Superuser",
        "me.weishu.kernelsu" to "KernelSU",
        "com.kingroot.kinguser" to "KingRoot"
    )

    val SU_PATHS = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/system/su", "/su/bin/su",
        "/data/local/su", "/data/local/bin/su", "/data/local/xbin/su", "/system/app/Superuser.apk")
}

// ---------------------------------------------------------------- key lifecycle

/**
 * A guardian's approval key over its whole life.
 *  - Paired in person by QR ([Pairing]); a new key restarts the 24-hour wait.
 *  - Due for renewal after [RENEW_MS] (6 months): the app asks to pair again; the key still works.
 *  - Expired after [EXPIRE_MS] (12 months): the key no longer counts until the guardian pairs again.
 *  - Revoked at once if the guardian texts LOST from their number, or the person unpairs it with their PIN.
 * Revoking only ever removes trust, so it needs no code or wait: the worst a fake LOST can do is make a
 * guardian pair again, and large payments stay blocked meanwhile (fails closed).
 * Lost guardian phone, recovery: the guardian texts LOST, then pairs the new phone in person.
 */
object KeyLife {
    const val RENEW_MS = 182L * 24 * 60 * 60 * 1000
    const val EXPIRE_MS = 365L * 24 * 60 * 60 * 1000

    enum class State { NONE, ACTIVE, RENEW, EXPIRED }

    fun state(publicKey: String, pairedAt: Long, now: Long): State {
        if (publicKey.isEmpty()) return State.NONE
        val age = now - pairedAt
        return when {
            age < 0 -> State.ACTIVE // clock data from before a reset: never expire early
            age >= EXPIRE_MS -> State.EXPIRED
            age >= RENEW_MS -> State.RENEW
            else -> State.ACTIVE
        }
    }

    /** The key that counts for approvals right now: none once it has expired. */
    fun usableKey(publicKey: String, pairedAt: Long, now: Long): String =
        if (state(publicKey, pairedAt, now) == State.EXPIRED) "" else publicKey

    fun label(state: State, daysLeft: Long): String = when (state) {
        State.NONE -> "Not paired"
        State.ACTIVE -> "Key OK"
        State.RENEW -> "Key renews in $daysLeft d"
        State.EXPIRED -> "Key expired · pair again"
    }

    fun daysToExpiry(pairedAt: Long, now: Long): Long = maxOf(0L, (pairedAt + EXPIRE_MS - now) / (24L * 60 * 60 * 1000))
}
