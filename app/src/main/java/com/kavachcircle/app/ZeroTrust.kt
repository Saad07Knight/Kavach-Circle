package com.kavachcircle.app

import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.security.SecureRandom

/*
 * Wave 2, the zero-trust core. Pure logic with no Android dependencies, so all of it is unit tested on a
 * plain JVM. The Android side (keystore keys, fingerprint prompt, QR camera, call log) lives in Keys.kt,
 * SecureStore.kt and the activities, and only feeds values into these objects.
 *
 * "Zero trust" here means the protected phone believes nothing because of where it seems to come from:
 *  - an SMS from a guardian's number is not enough to approve a large payment; it must carry a signature
 *    from the key that was paired in person, unlocked by that guardian's fingerprint;
 *  - the signature covers the exact amount, payee and request, so it cannot be reused for another payment;
 *  - a YES only counts after the guardian has actually spoken to the protected person on the phone.
 */

/** Base64 helpers that work the same on Android (API 26+) and the JVM. */
object B64 {
    fun enc(b: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(b)
    fun dec(s: String): ByteArray? = try { Base64.getDecoder().decode(s.trim().trimEnd('=')) } catch (e: IllegalArgumentException) { null }
}

/** ECDSA P-256 signature checks. Keys are X.509 (SubjectPublicKeyInfo) bytes, Base64 encoded. */
object Sig {
    const val ALG = "SHA256withECDSA"

    fun publicKey(b64: String): PublicKey? {
        val bytes = B64.dec(b64) ?: return null
        return try {
            val k = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
            if (k is ECPublicKey && k.params.curve.field.fieldSize == 256) k else null
        } catch (e: Exception) { null }
    }

    fun verify(publicKeyB64: String, data: ByteArray, sigB64: String): Boolean = try {
        val key = publicKey(publicKeyB64)
        val sig = B64.dec(sigB64)
        if (key == null || sig == null) false
        else Signature.getInstance(ALG).run { initVerify(key); update(data); verify(sig) }
    } catch (e: Exception) { false }
}

/**
 * In-person pairing by QR code. The guardian's phone makes a signing key that never leaves its secure
 * hardware and shows a QR with the public half. The protected person scans it with their own camera,
 * so the key can only arrive by being physically in front of the phone, not by SMS or a link.
 *
 * The key is attached to a guardian who is already on the list by phone number, so pairing cannot add
 * anyone new: a scammer still has to get past the JOIN reply and the 24-hour wait.
 * Both screens show the same 6-digit safety code so the two people can check they paired the right phones.
 */
object Pairing {
    const val MAGIC = "SPD-PAIR1"

    data class Card(val phone: String, val name: String, val publicKey: String)

    sealed class Result {
        data class Ok(val card: Card) : Result()
        object NotSpd : Result()
        object BadKey : Result()
        object BadPhone : Result()
    }

    fun encode(card: Card): String =
        listOf(MAGIC, Phone.norm(card.phone), B64.enc(card.name.trim().take(40).toByteArray()), card.publicKey).joinToString("|")

    fun decode(text: String): Result {
        val parts = text.trim().split("|")
        if (parts.size != 4 || parts[0] != MAGIC) return Result.NotSpd
        val phone = Phone.norm(parts[1])
        if (phone.length != 10) return Result.BadPhone
        val name = B64.dec(parts[2])?.toString(Charsets.UTF_8)?.take(40) ?: return Result.NotSpd
        if (Sig.publicKey(parts[3]) == null) return Result.BadKey
        return Result.Ok(Card(phone, name, parts[3]))
    }

    /** Six digits from a hash of the key, shown as "482 193" on both phones. */
    fun safetyCode(publicKey: String): String {
        val h = Crypto.sha256("SPD-SAFETY|" + publicKey)
        val n = h.take(12).toLong(16) % 1_000_000
        return "%06d".format(n).let { it.substring(0, 3) + " " + it.substring(3) }
    }

    /**
     * Whether a scanned card may be attached to the guardian with [savedPhone]. The phone on the card must
     * be that guardian's number. Replacing an existing key (a new phone, a lost phone) is allowed but
     * restarts the guardian's 24-hour wait; see [rekeyResetsWait].
     */
    fun matches(card: Card, savedPhone: String): Boolean = Phone.norm(card.phone) == Phone.norm(savedPhone)

    fun rekeyResetsWait(oldKey: String, newKey: String, hadKeyBefore: Boolean = false): Boolean =
        (oldKey.isNotEmpty() && oldKey != newKey) || (oldKey.isEmpty() && hadKeyBefore)
}

/** Amounts are kept in paise so there is no rounding. */
object Money {
    /** "5000", "5,000", "5000.50", "Rs 5,000" → paise. Null for nonsense, zero or more than ₹1 crore. */
    fun parse(input: String): Long? {
        val s = input.trim().lowercase().removePrefix("rs.").removePrefix("rs").removePrefix("₹").replace(",", "").trim()
        if (!Regex("^\\d{1,8}(\\.\\d{1,2})?$").matches(s)) return null
        val parts = s.split(".")
        val paise = parts[0].toLong() * 100 + (parts.getOrNull(1)?.padEnd(2, '0')?.toLong() ?: 0L)
        return if (paise in 1..10_000_000_00L) paise else null
    }

    /** "Rs 5,000" or "Rs 5,000.50", Indian digit grouping. Plain "Rs" keeps the SMS in the cheaper GSM alphabet. */
    fun format(paise: Long): String {
        val r = paise / 100
        val p = paise % 100
        val digits = r.toString()
        val grouped = if (digits.length <= 3) digits else {
            val head = digits.dropLast(3)
            head.reversed().chunked(2).joinToString(",").reversed() + "," + digits.takeLast(3)
        }
        return "Rs $grouped" + if (p != 0L) ".%02d".format(p) else ""
    }
}

/**
 * A payment waiting for approval. The person types the amount and who they are paying on the pause
 * screen; each guardian's signature covers exactly these, so a YES for Rs 500 to a shop cannot be
 * replayed for Rs 5,00,000 to a "safe RBI account".
 */
object Payment {
    data class Request(val id: String, val amountPaise: Long, val payee: String, val app: String)

    /** Payee as typed, cut down to letters, digits and the characters UPI IDs use. */
    fun cleanPayee(s: String): String =
        s.trim().lowercase().replace(Regex("[^a-z0-9@._ -]"), "").replace(Regex("\\s+"), " ").take(40)

    fun newId(): String = Crypto.randomHex(4).uppercase()

    /** Exactly what a guardian signs. YES and NO are both signed so neither can be forged. */
    fun signedText(victimPhone: String, r: Request, yes: Boolean): ByteArray =
        listOf("SPD-APPROVE", "1", Phone.norm(victimPhone), r.id, r.amountPaise.toString(), cleanPayee(r.payee), if (yes) "YES" else "NO")
            .joinToString("|").toByteArray()

    private val REQ = Regex(
        "pay (Rs [0-9,]+(?:\\.\\d{2})?) to (.{1,40}?) using (.{1,30}?) during.*?Request ([0-9A-F]{8})",
        RegexOption.DOT_MATCHES_ALL
    )

    /** Reads a request back out of the SMS on the guardian's phone, so the app signs what the SMS says. */
    fun parseRequestSms(body: String): Request? {
        val m = REQ.find(body) ?: return null
        val amount = Money.parse(m.groupValues[1]) ?: return null
        return Request(m.groupValues[4], amount, cleanPayee(m.groupValues[2]), m.groupValues[3])
    }
}

/** The guardian app's signed reply: "SPD-SIG Y 1A2B3C4D <signature>". About 130 characters, one SMS. */
object SignedReply {
    data class Reply(val yes: Boolean, val requestId: String, val signature: String)

    private val RE = Regex("^\\s*SPD-SIG ([YN]) ([0-9A-F]{8}) ([A-Za-z0-9+/=]{40,120})\\s*$")

    fun build(yes: Boolean, requestId: String, signature: String) = "SPD-SIG ${if (yes) "Y" else "N"} $requestId $signature"

    fun parse(body: String): Reply? {
        val m = RE.find(body) ?: return null
        return Reply(m.groupValues[1] == "Y", m.groupValues[2], m.groupValues[3])
    }

    enum class Check { OK, WRONG_REQUEST, NOT_PAIRED, BAD_SIGNATURE }

    fun check(reply: Reply, pending: Payment.Request?, victimPhone: String, guardianKey: String): Check = when {
        pending == null || reply.requestId != pending.id -> Check.WRONG_REQUEST
        guardianKey.isEmpty() -> Check.NOT_PAIRED
        !Sig.verify(guardianKey, Payment.signedText(victimPhone, pending, reply.yes), reply.signature) -> Check.BAD_SIGNATURE
        else -> Check.OK
    }
}

/**
 * A YES only counts once the guardian has actually spoken to the protected person, in a call either way
 * that started after the request was sent and lasted at least [MIN_TALK_SEC]. A scammer who has taken
 * over a guardian's SMS, or a guardian who taps YES without thinking, cannot approve without that call.
 */
object CallCheck {
    const val MIN_TALK_SEC = 20

    /** One call-log row: the other number, when it started (wall clock, ms) and how long it was connected. */
    data class Call(val number: String, val startedAt: Long, val durationSec: Long)

    fun talkedSince(calls: List<Call>, guardianPhone: String, since: Long, minSec: Int = MIN_TALK_SEC): Boolean =
        calls.any { Phone.norm(it.number) == Phone.norm(guardianPhone) && it.startedAt >= since && it.durationSec >= minSec }
}

/**
 * Who has to agree before a payment goes through.
 *  - Small payments: one guardian's YES.
 *  - Large payments (from [LARGE_PAISE]): two guardians, or every active guardian if there are fewer.
 *  - Any guardian's NO blocks the payment at once. A NO never needs a call or a signature: blocking is always safe.
 *  - A YES counts only after the guardian called (see [CallCheck]).
 *  - [Mode.HYBRID] (default): a YES by SMS code counts for small payments; large payments need signed YESes.
 *    [Mode.STRICT]: only signed YESes ever count. [Mode.OPEN]: SMS-code YESes count for any amount.
 */
object Quorum {
    const val LARGE_PAISE = 10_000_00L // Rs 10,000

    enum class Mode { HYBRID, STRICT, OPEN }
    enum class Status { WAITING, APPROVED, BLOCKED }

    data class Vote(val phone: String, val yes: Boolean, val signed: Boolean, val calledFirst: Boolean)

    fun isLarge(amountPaise: Long) = amountPaise >= LARGE_PAISE

    fun needed(amountPaise: Long, activeGuardians: Int): Int =
        if (isLarge(amountPaise)) minOf(2, activeGuardians) else minOf(1, activeGuardians)

    fun mustBeSigned(amountPaise: Long, mode: Mode): Boolean = when (mode) {
        Mode.STRICT -> true
        Mode.HYBRID -> isLarge(amountPaise)
        Mode.OPEN -> false
    }

    fun counts(v: Vote, amountPaise: Long, mode: Mode): Boolean =
        v.yes && v.calledFirst && (v.signed || !mustBeSigned(amountPaise, mode))

    /**
     * [pinned] is how many YESes the request needed when it was sent. Guardians leaving afterwards (a STOP,
     * which anyone can spoof by SMS) can never lower it: the request then waits and expires (fails closed).
     */
    fun status(amountPaise: Long, votes: List<Vote>, activeGuardians: Int, mode: Mode, pinned: Int = 0): Status {
        if (votes.any { !it.yes }) return Status.BLOCKED
        val need = maxOf(needed(amountPaise, activeGuardians), pinned)
        if (need == 0) return Status.WAITING
        val yes = votes.filter { counts(it, amountPaise, mode) }.map { it.phone }.toSet().size
        return if (yes >= need) Status.APPROVED else Status.WAITING
    }

    /** Whether the request can ever be approved with the guardians the person has. */
    fun reachable(amountPaise: Long, activeGuardians: Int, pairedActive: Int, mode: Mode): Boolean {
        val need = needed(amountPaise, activeGuardians)
        if (need == 0) return false
        return if (mustBeSigned(amountPaise, mode)) pairedActive >= need else true
    }

    /** One vote per guardian: a later answer replaces an earlier one, except that a NO can never be taken back. */
    fun record(votes: List<Vote>, v: Vote): List<Vote> {
        val old = votes.firstOrNull { it.phone == v.phone }
        if (old != null && !old.yes) return votes
        return votes.filter { it.phone != v.phone } + v
    }
}

/**
 * AES-256-GCM sealing for values kept on disk. The key lives in Android's keystore (see SecureStore),
 * so a copy of the app's files from a stolen or rooted phone shows only ciphertext. Format: "v1:<iv>:<ct>".
 */
object Sealed {
    private const val PREFIX = "v1:"
    private val rng = SecureRandom()

    fun isSealed(s: String) = s.startsWith(PREFIX)

    fun seal(key: SecretKey, plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        // Android keystore keys choose their own IV; plain JCE keys get a random one.
        try {
            c.init(Cipher.ENCRYPT_MODE, key)
        } catch (e: Exception) {
            val iv = ByteArray(12).also { rng.nextBytes(it) }
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        }
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PREFIX + B64.enc(c.iv) + ":" + B64.enc(ct)
    }

    /** Null if the text was tampered with or sealed with another key. */
    fun open(key: SecretKey, sealed: String): String? = try {
        val parts = sealed.removePrefix(PREFIX).split(":")
        val iv = B64.dec(parts[0])!!
        val ct = B64.dec(parts[1])!!
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        String(c.doFinal(ct), Charsets.UTF_8)
    } catch (e: Exception) { null }
}

/**
 * A risk score built up over several hours instead of one fixed rule, so the known workarounds stop
 * working: keeping each call under 30 minutes, hanging up and calling back, or asking for the payment
 * right after the call ends. Each event adds points that fade by half every [HALF_LIFE_MS].
 * The fixed three-signal rule still runs as well; this only adds earlier warnings.
 */
object Risk {
    const val HALF_LIFE_MS = 2L * 60 * 60 * 1000
    const val WINDOW_MS = 6L * 60 * 60 * 1000
    const val AFTER_CALL_MS = 30L * 60 * 1000
    const val REPEAT_WINDOW_MS = 90L * 60 * 1000
    const val PAUSE_AT = 40
    const val ALERT_AT = 70

    enum class Kind { CALL_STARTED, CALL_ENDED, PAYMENT_IN_CALL, PAYMENT_AFTER_CALL, OTP, REMOTE_APP, SCREEN_SHARE }

    /** [value] is the call length in minutes for CALL_ENDED, otherwise unused. [at] is on the tamper-proof clock. */
    data class Event(val kind: Kind, val at: Long, val value: Int = 0)

    fun callPoints(minutes: Double): Int = when {
        minutes >= 30 -> 30
        minutes >= 15 -> 20
        minutes >= 8 -> 10
        else -> 0
    }

    private fun fade(points: Double, age: Long): Double =
        if (age < 0) points else points * Math.pow(0.5, age.toDouble() / HALF_LIFE_MS)

    /**
     * Score 0–100 at [now]. [liveCallMinutes] is the call running right now, if any.
     * Each kind is capped so one noisy signal cannot reach the alert level alone.
     */
    fun score(events: List<Event>, now: Long, liveCallMinutes: Double? = null): Int {
        val recent = events.filter { now - it.at in 0..WINDOW_MS }
        fun sum(kind: Kind, each: (Event) -> Int, cap: Int): Double =
            minOf(cap.toDouble(), recent.filter { it.kind == kind }.sumOf { fade(each(it).toDouble(), now - it.at) })

        val calls = minOf(40.0, recent.filter { it.kind == Kind.CALL_ENDED }.sumOf { fade(callPoints(it.value.toDouble()).toDouble(), now - it.at) } +
            (liveCallMinutes?.let { callPoints(it).toDouble() } ?: 0.0))
        val starts = recent.filter { it.kind == Kind.CALL_STARTED }.map { it.at }.sorted()
        val repeated = starts.indices.any { i -> starts.count { it in starts[i]..(starts[i] + REPEAT_WINDOW_MS) } >= 3 }
        val repeat = if (repeated) fade(20.0, now - starts.last()) else 0.0
        val total = calls + repeat +
            sum(Kind.PAYMENT_IN_CALL, { 20 }, 25) +
            sum(Kind.PAYMENT_AFTER_CALL, { 25 }, 25) +
            sum(Kind.OTP, { 20 }, 25) +
            sum(Kind.REMOTE_APP, { 40 }, 40) +
            sum(Kind.SCREEN_SHARE, { 40 }, 40)
        return minOf(100, Math.round(total).toInt())
    }

    /** Whether opening a payment app now should count as "right after a call": a call of 8+ minutes ended in the last 30 minutes. */
    fun justAfterCall(events: List<Event>, now: Long): Boolean =
        events.any { it.kind == Kind.CALL_ENDED && it.value >= 8 && now - it.at in 0..AFTER_CALL_MS }

    fun trim(events: List<Event>, now: Long): List<Event> = events.filter { now - it.at in 0..WINDOW_MS }

    fun level(score: Int): String = when {
        score >= ALERT_AT -> "high"
        score >= PAUSE_AT -> "raised"
        score > 0 -> "low"
        else -> "none"
    }
}

/**
 * The daily "all OK" message. The protected phone texts guardians once a day while protection is on.
 * If the message stops coming, the app has been switched off, uninstalled or killed, and the guardian
 * app warns its user after [OVERDUE_MS].
 */
object DailyCheck {
    const val EVERY_MS = 24L * 60 * 60 * 1000
    const val DEMO_EVERY_MS = 60L * 60 * 1000 // demo: hourly, so a test phone does not burn SMS
    const val OVERDUE_MS = 26L * 60 * 60 * 1000

    fun due(lastSentAt: Long, now: Long, demo: Boolean): Boolean =
        lastSentAt <= 0L || now - lastSentAt >= (if (demo) DEMO_EVERY_MS else EVERY_MS) || now < lastSentAt

    /** On the guardian's phone, on its wall clock: has the last check-in been too long ago? */
    fun overdue(lastSeenAt: Long, now: Long): Boolean = lastSeenAt > 0L && now - lastSeenAt > OVERDUE_MS
}

/**
 * The tamper-proof evidence log. Every entry carries the hash of the one before it and a signature from
 * a key in the phone's secure hardware, so an entry cannot be changed, removed or inserted later without
 * the check failing. The exported report gives the bank or the 1930 helpline a timeline they can trust.
 * No call contents, messages or OTPs are logged; only what S.P.D saw and did.
 */
object Evidence {
    val GENESIS = "0".repeat(64)
    const val MAX_ENTRIES = 500

    /** [mono] is the tamper-proof clock, [wall] the phone's clock (for people to read; it can be wrong). */
    data class Entry(val seq: Int, val mono: Long, val wall: Long, val type: String, val detail: String, val prev: String, val hash: String, val sig: String)

    fun hashOf(seq: Int, mono: Long, wall: Long, type: String, detail: String, prev: String): String =
        Crypto.sha256(listOf(seq, mono, wall, type, detail.replace("\n", " "), prev).joinToString("|"))

    fun append(chain: List<Entry>, mono: Long, wall: Long, type: String, detail: String, sign: (ByteArray) -> String): Entry {
        val last = chain.lastOrNull()
        val seq = (last?.seq ?: 0) + 1
        val prev = last?.hash ?: GENESIS
        val clean = detail.replace("\n", " ").take(300)
        val h = hashOf(seq, mono, wall, type, clean, prev)
        return Entry(seq, mono, wall, type, clean, prev, h, sign(h.toByteArray()))
    }

    /** Keeps the newest [MAX_ENTRIES]. The first kept entry still names the hash before it, so the rest still checks. */
    fun cap(chain: List<Entry>): List<Entry> = if (chain.size > MAX_ENTRIES) chain.takeLast(MAX_ENTRIES) else chain

    /**
     * Returns the index of the first entry that fails, or -1 if the whole chain checks out.
     * Checks the hash, the link to the previous entry, the order and the signature.
     */
    fun firstBad(chain: List<Entry>, verify: (ByteArray, String) -> Boolean): Int {
        chain.forEachIndexed { i, e ->
            if (hashOf(e.seq, e.mono, e.wall, e.type, e.detail, e.prev) != e.hash) return i
            if (i > 0) {
                val p = chain[i - 1]
                if (e.prev != p.hash || e.seq != p.seq + 1 || e.mono < p.mono) return i
            } else if (e.seq == 1 && e.prev != GENESIS) return i
            if (!verify(e.hash.toByteArray(), e.sig)) return i
        }
        return -1
    }

    /** A plain-text report the person can share with their bank, the police or the 1930 helpline. */
    fun report(chain: List<Entry>, owner: String, ownerPhone: String, publicKey: String, verified: Boolean, fmtTime: (Long) -> String): String {
        val sb = StringBuilder()
        sb.append("S.P.D evidence report\n")
        sb.append("Phone owner: $owner ($ownerPhone)\n")
        sb.append("Entries: ${chain.size}. Integrity check: ${if (verified) "PASSED" else "FAILED"}\n")
        sb.append("Report a cyber fraud: call 1930 or visit cybercrime.gov.in. Call your bank too and ask them to block the transfer.\n\n")
        chain.forEach { e -> sb.append("#${e.seq}  ${fmtTime(e.wall)}  ${e.type}  ${e.detail}\n") }
        sb.append("\n--- For checking ---\n")
        sb.append("Each line is SHA-256 hash-chained to the one before and signed (ECDSA P-256) by a key kept in this phone's secure hardware.\n")
        sb.append("Device public key: $publicKey\n")
        chain.forEach { e -> sb.append("${e.seq}|${e.mono}|${e.wall}|${e.type}|${e.detail}|${e.prev}|${e.hash}|${e.sig}\n") }
        return sb.toString()
    }
}
