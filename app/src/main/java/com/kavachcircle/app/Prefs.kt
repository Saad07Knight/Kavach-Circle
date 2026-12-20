package com.kavachcircle.app

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/**
 * [activeAt] is on [Prefs.now]'s clock, not the wall clock. [joined] is true once the guardian replied
 * "JOIN <code>" with the [joinCode] from their invite SMS.
 */
data class Guardian(
    val name: String, val phone: String, val activeAt: Long, val joined: Boolean = false, val joinCode: String = "",
    /** The guardian phone's approval key, set by in-person QR pairing. Empty until paired. */
    val publicKey: String = "",
    /** When the key was paired, on [Prefs.now]'s clock. See [KeyLife]. */
    val pairedAt: Long = 0L,
    /** The key reached the end of its life and was dropped; the guardian must pair again. */
    val keyExpired: Boolean = false,
    /** Had a key before (now revoked, unpaired or expired): a new key then restarts the 24-hour wait. */
    val everPaired: Boolean = false
) {
    val paired: Boolean get() = publicKey.isNotEmpty()
}

object Prefs {
    const val ROLE_VICTIM = "victim"
    const val ROLE_GUARDIAN = "guardian"

    private fun p(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("kavach", Context.MODE_PRIVATE)

    /** Values that name people, numbers or what happened. They are encrypted on disk (see [SecureStore]). */
    private val SEALED = setOf("name", "phone", "guardians", "victimName", "victimPhone", "apCodes", "apReq", "apVotes", "apBy",
        "chCodes", "chTarget", "smsLog", "alerts", "risk", "evidence", "gReq", "case", "diag")

    /** Reads a sealed string. */
    private fun gs(c: Context, key: String, def: String = ""): String = SecureStore.open(p(c).getString(key, null)) ?: def
    /** Writes a sealed string. */
    private fun SharedPreferences.Editor.ps(key: String, value: String): SharedPreferences.Editor = putString(key, SecureStore.seal(value))

    /** Keys whose change should redraw an open screen (see MainActivity). */
    val LIVE_KEYS = setOf("guardians", "alerts", "lastCheckIn", "enabled", "fakeOff", "evidence", "victimName", "victimPhone", "case", "integrity", "diag")
    fun listen(c: Context, l: SharedPreferences.OnSharedPreferenceChangeListener) = p(c).registerOnSharedPreferenceChangeListener(l)
    fun unlisten(c: Context, l: SharedPreferences.OnSharedPreferenceChangeListener) = p(c).unregisterOnSharedPreferenceChangeListener(l)

    // ---- what the phone actually passed to S.P.D, shown under a guardian who has not joined yet ----

    /** Wall time of the last SMS the phone passed to S.P.D at all, and per waiting guardian the last text from them. */
    data class Diag(val anySmsAt: Long, val fromGuardian: Map<String, Pair<Long, String>>, val inboxAt: Long, val inboxFound: Int, val inboxReadable: Boolean)

    fun diag(c: Context): Diag = try {
        val o = JSONObject(gs(c, "diag", "{}"))
        val g = o.optJSONObject("g") ?: JSONObject()
        Diag(o.optLong("any", 0L), g.keys().asSequence().associateWith { k -> g.getJSONObject(k).let { it.optLong("at") to it.optString("t") } },
            o.optLong("inAt", 0L), o.optInt("inN", 0), o.optBoolean("inOk", true))
    } catch (e: Exception) { Diag(0L, emptyMap(), 0L, 0, true) }

    private fun saveDiag(c: Context, edit: (JSONObject) -> Unit) {
        val o = try { JSONObject(gs(c, "diag", "{}")) } catch (e: Exception) { JSONObject() }
        edit(o)
        p(c).edit().ps("diag", o.toString()).apply()
    }

    // nosemgrep: spd-wall-clock-security-timer -- shown to the person as a time of day, never used as a timer
    private fun wall() = System.currentTimeMillis()

    /** Called for every SMS the phone passes to S.P.D: only the time is kept, not who or what. */
    fun noteSmsSeen(c: Context) = saveDiag(c) { o -> o.put("any", wall()) }

    /** The last text from a guardian who has not joined yet (first 60 characters), so the person can see what arrived. */
    fun noteGuardianText(c: Context, phone: String, body: String, at: Long = wall()) = saveDiag(c) { o ->
        val g = o.optJSONObject("g") ?: JSONObject().also { o.put("g", it) }
        if (g.optJSONObject(phone)?.optLong("at", 0L)?.let { it > at } == true) return@saveDiag
        g.put(phone, JSONObject().put("at", at).put("t", body.take(60)))
    }

    fun noteInboxCheck(c: Context, found: Int, readable: Boolean) = saveDiag(c) { o ->
        o.put("inAt", wall()).put("inN", found).put("inOk", readable)
    }

    /** Seals values left in plain text by an older version. */
    fun migrate(c: Context) = SecureStore.migrate(c, p(c), SEALED)

    fun role(c: Context): String = p(c).getString("role", "") ?: ""
    fun setRole(c: Context, r: String) = p(c).edit().putString("role", r).apply()

    fun name(c: Context): String = gs(c, "name")
    fun phone(c: Context): String = gs(c, "phone")
    fun setIdentity(c: Context, n: String, ph: String) =
        p(c).edit().ps("name", n.trim()).ps("phone", Phone.norm(ph)).apply()

    fun enabled(c: Context): Boolean = p(c).getBoolean("enabled", false)
    fun setEnabled(c: Context, v: Boolean) = p(c).edit().putBoolean("enabled", v).apply()

    /** Duress mode: the app looks switched off but keeps protecting. */
    fun fakeOff(c: Context): Boolean = p(c).getBoolean("fakeOff", false)
    fun setFakeOff(c: Context, v: Boolean) = p(c).edit().putBoolean("fakeOff", v).apply()

    /** Demo mode exists only in test (debug) builds. A release build always uses the real timings. */
    val demoAllowed: Boolean get() = BuildConfig.DEMO_ALLOWED
    fun demo(c: Context): Boolean = demoAllowed && p(c).getBoolean("demo", demoAllowed)
    fun setDemo(c: Context, v: Boolean) = p(c).edit().putBoolean("demo", v && demoAllowed).apply()
    fun thresholdMinutes(c: Context): Double = if (demo(c)) 1.0 else 30.0
    fun continueWaitSec(c: Context): Int = if (demo(c)) 30 else 120
    fun newGuardianDelayMs(c: Context): Long = GuardianRules.waitMs(demo(c))

    // ---- a clock that changing the phone's date and time does not move (see MonoClock) ----
    private const val CLOCK_SAVE_EVERY_MS = 30_000L

    @Synchronized
    fun now(c: Context): Long {
        val sp = p(c)
        val prev = if (sp.contains("clkTotal")) MonoClock.State(
            sp.getLong("clkTotal", 0L), sp.getLong("clkElapsed", 0L), sp.getInt("clkBoot", -1)
        ) else null
        val boot = try {
            Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (e: Exception) { -1 }
        val next = MonoClock.advance(prev, SystemClock.elapsedRealtime(), boot)
        if (prev == null || next.bootCount != prev.bootCount || next.lastElapsed - prev.lastElapsed >= CLOCK_SAVE_EVERY_MS ||
            next.lastElapsed < prev.lastElapsed) {
            sp.edit().putLong("clkTotal", next.total).putLong("clkElapsed", next.lastElapsed).putInt("clkBoot", next.bootCount).apply()
        }
        return next.total
    }

    // ---- guardians (stored on the protected person's phone) ----
    fun guardians(c: Context): List<Guardian> {
        val arr = try { JSONArray(gs(c, "guardians", "[]")) } catch (e: Exception) { JSONArray() }
        val out = ArrayList<Guardian>()
        val t = now(c)
        val newlyExpired = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val key = o.optString("key", "")
            // Keys paired before key lifecycle existed have no date: their life starts now.
            val at = if (o.has("pairedAt")) o.optLong("pairedAt") else t
            val usable = KeyLife.usableKey(key, at, t)
            if (usable != key) newlyExpired.add(o.optString("name"))
            out.add(Guardian(o.optString("name"), o.optString("phone"), o.optLong("activeAtMono", 0L),
                o.optBoolean("joined", false), o.optString("joinCode", ""), usable, if (usable.isEmpty()) 0L else at,
                o.optBoolean("keyExpired", false) || usable != key, o.optBoolean("ever", key.isNotEmpty())))
        }
        if (newlyExpired.isNotEmpty() || (0 until arr.length()).any { arr.getJSONObject(it).let { o -> o.optString("key").isNotEmpty() && !o.has("pairedAt") } }) {
            saveGuardians(c, out)
            newlyExpired.forEach { EvidenceLog.add(c, "KEY_EXPIRED", "$it's phone key reached 12 months and no longer counts") }
        }
        return out
    }

    private fun saveGuardians(c: Context, list: List<Guardian>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("name", it.name).put("phone", it.phone).put("activeAtMono", it.activeAt)
                .put("joined", it.joined).put("joinCode", it.joinCode).put("key", it.publicKey)
                .apply { if (it.publicKey.isNotEmpty()) put("pairedAt", it.pairedAt) }.put("keyExpired", it.keyExpired).put("ever", it.everPaired || it.publicKey.isNotEmpty()))
        }
        p(c).edit().ps("guardians", arr.toString()).commit()
    }

    /**
     * Adds a guardian as invited. Every new guardian, the first one included, waits 24 hours (1 minute
     * in demo mode) and must reply JOIN with their code before they get alerts or can approve anything.
     */
    fun addGuardian(c: Context, name: String, phone: String): Guardian {
        val existing = guardians(c).filter { it.phone != Phone.norm(phone) }
        val g = Guardian(name.trim(), Phone.norm(phone), now(c) + newGuardianDelayMs(c), false, Crypto.approvalCode())
        saveGuardians(c, existing + g)
        return g
    }

    /** For "Resend invite": gives a guardian who has not joined yet a join code if they have none. */
    fun ensureJoinCode(c: Context, phone: String): Guardian? {
        val list = guardians(c).map { if (it.phone == phone && !it.joined && it.joinCode.isEmpty()) it.copy(joinCode = Crypto.approvalCode()) else it }
        saveGuardians(c, list)
        return list.firstOrNull { it.phone == phone }
    }

    fun markJoined(c: Context, phone: String) =
        saveGuardians(c, guardians(c).map { if (it.phone == phone) it.copy(joined = true, joinCode = "") else it })

    fun removeGuardian(c: Context, phone: String) = saveGuardians(c, guardians(c).filter { it.phone != phone })

    /**
     * Attaches the approval key scanned from a guardian's QR code. A first key keeps the guardian's place.
     * A different key replacing an old one (new or lost phone) restarts their 24-hour wait, so a stolen
     * phone's owner cannot be swapped out for an attacker's key in a few minutes.
     */
    fun pairGuardian(c: Context, phone: String, publicKey: String): Guardian? {
        val list = guardians(c).map {
            if (it.phone != Phone.norm(phone)) it
            else if (Pairing.rekeyResetsWait(it.publicKey, publicKey, it.everPaired))
                it.copy(publicKey = publicKey, pairedAt = now(c), keyExpired = false, everPaired = true, activeAt = now(c) + newGuardianDelayMs(c))
            else it.copy(publicKey = publicKey, pairedAt = if (it.publicKey == publicKey) it.pairedAt else now(c), keyExpired = false, everPaired = true)
        }
        saveGuardians(c, list)
        return list.firstOrNull { it.phone == Phone.norm(phone) }
    }

    /** Forgets a guardian's key, e.g. when they report their phone lost. They fall back to SMS codes. */
    fun unpairGuardian(c: Context, phone: String) =
        saveGuardians(c, guardians(c).map { if (it.phone == Phone.norm(phone)) it.copy(publicKey = "", pairedAt = 0L) else it })

    fun isActive(c: Context, g: Guardian): Boolean = GuardianRules.isActive(g.joined, g.activeAt, now(c))

    fun activeGuardians(c: Context): List<Guardian> {
        val t = now(c)
        return guardians(c).filter { GuardianRules.isActive(it.joined, it.activeAt, t) }
    }

    /** Milliseconds until [g]'s 24-hour wait ends, or 0. */
    fun waitLeftMs(c: Context, g: Guardian): Long = maxOf(0L, g.activeAt - now(c))

    fun guardianByPhone(c: Context, phone: String): Guardian? =
        guardians(c).firstOrNull { it.phone == Phone.norm(phone) }

    // ---- the protected person (stored on a guardian's phone, only if the guardian installs the app) ----
    fun victimName(c: Context): String = gs(c, "victimName")
    fun victimPhone(c: Context): String = gs(c, "victimPhone")
    fun setVictim(c: Context, name: String, phone: String) =
        p(c).edit().ps("victimName", name.trim()).ps("victimPhone", Phone.norm(phone)).apply()

    /** On a guardian's phone: whether this phone's approval key has been made (paired). */
    fun guardianPaired(c: Context): Boolean = p(c).getBoolean("gPaired", false) && Keys.has(Keys.APPROVE)
    fun setGuardianPaired(c: Context, v: Boolean) = p(c).edit().putBoolean("gPaired", v).apply()

    /** On a guardian's phone: wall-clock time of the last daily check-in SMS. */
    fun lastCheckIn(c: Context): Long = p(c).getLong("lastCheckIn", 0L)
    // nosemgrep: spd-wall-clock-security-timer -- compared with the guardian's own clock only, to warn them
    fun markCheckIn(c: Context) = p(c).edit().putLong("lastCheckIn", System.currentTimeMillis()).apply()

    // ---- PINs (salted SHA-256) ----
    private fun salt(c: Context): String {
        var s = p(c).getString("salt", "") ?: ""
        if (s.isEmpty()) {
            s = Crypto.randomHex(16)
            p(c).edit().putString("salt", s).apply()
        }
        return s
    }
    fun hasPins(c: Context): Boolean = (p(c).getString("pinReal", "") ?: "").isNotEmpty()
    fun setPins(c: Context, real: String, duress: String) {
        val s = salt(c)
        p(c).edit().putString("pinReal", Pins.hash(s, real)).putString("pinDuress", Pins.hash(s, duress)).apply()
    }
    /** Guardian accounts have one PIN and no duress PIN. */
    fun setPin(c: Context, real: String) {
        p(c).edit().putString("pinReal", Pins.hash(salt(c), real)).putString("pinDuress", "").apply()
    }
    /** 0 = wrong, 1 = real PIN, 2 = duress PIN */
    fun checkPin(c: Context, pin: String): Int =
        Pins.check(salt(c), pin, p(c).getString("pinReal", null), p(c).getString("pinDuress", null))

    // ---- wrong-PIN lockout, on disk and on the tamper-proof clock ----
    fun pinLockLeftMs(c: Context): Long = maxOf(0L, p(c).getLong("pinLockUntil", 0L) - now(c))
    fun recordPinFail(c: Context) {
        val fails = p(c).getInt("pinFails", 0) + 1
        p(c).edit().putInt("pinFails", fails).putLong("pinLockUntil", now(c) + PinLockout.lockMs(fails)).commit()
    }
    fun clearPinFails(c: Context) = p(c).edit().remove("pinFails").remove("pinLockUntil").apply()

    /** Checks a PIN and counts failures. Returns [PIN_LOCKED] while locked out, without checking. */
    const val PIN_LOCKED = -1
    fun tryPin(c: Context, pin: String): Int {
        if (pinLockLeftMs(c) > 0) return PIN_LOCKED
        val r = checkPin(c, pin)
        if (r == Pins.WRONG) recordPinFail(c) else clearPinFails(c)
        return r
    }

    // ---- requests waiting for guardians' YES/NO, kept on disk so they survive the call ending or Android closing the app.
    // Each guardian gets a different 6-digit code; codes are stored per phone number.
    private const val REQUEST_TTL_MS = 30L * 60 * 1000

    private fun codesJson(codes: Map<String, String>) = JSONObject().apply { codes.forEach { (k, v) -> put(k, v) } }.toString()
    private fun codesFrom(s: String?): Map<String, String> {
        val o = try { JSONObject(s ?: "{}") } catch (e: Exception) { JSONObject() }
        return o.keys().asSequence().associateWith { o.optString(it) }
    }

    /** A YES is good for this long. After that the person must ask again, so an old YES cannot cover a later payment. */
    const val APPROVED_TTL_MS = 10L * 60 * 1000

    fun approvalState(c: Context): Int {
        val st = p(c).getInt("apState", Engine.APPROVAL_NONE)
        val t = now(c)
        val age = t - p(c).getLong("apAt", 0L)
        if (st == Engine.APPROVAL_WAITING && (age > REQUEST_TTL_MS || age < 0)) return Engine.APPROVAL_NONE
        val doneAge = t - p(c).getLong("apDoneAt", t)
        if (st == Engine.APPROVAL_YES && (doneAge > APPROVED_TTL_MS || doneAge < 0)) return Engine.APPROVAL_NONE
        return st
    }
    /** YESes the waiting request needed when it was sent. */
    fun approvalNeeded(c: Context): Int = p(c).getInt("apNeed", 0)
    /** Newest call-log row id when the request was sent; only calls after it count. -1 if unknown. */
    fun approvalCallLogId(c: Context): Long = p(c).getLong("apCallId", -1L)
    fun approvalCodeFor(c: Context, phone: String): String = codesFrom(gs(c, "apCodes", "{}"))[phone] ?: ""
    fun approverName(c: Context): String = gs(c, "apBy")

    /** The payment waiting for approval, while it is still waiting. */
    fun pendingPayment(c: Context): Payment.Request? {
        if (approvalState(c) != Engine.APPROVAL_WAITING) return null
        return paymentRequest(c)
    }
    /** The last payment request, whatever its state. */
    fun paymentRequest(c: Context): Payment.Request? = try {
        val o = JSONObject(gs(c, "apReq", ""))
        Payment.Request(o.getString("id"), o.getLong("amount"), o.getString("payee"), o.getString("app"))
    } catch (e: Exception) { null }
    /** Wall-clock time the request was sent, for comparing with the call log. */
    fun approvalSentWall(c: Context): Long = p(c).getLong("apWall", 0L)

    fun startApproval(c: Context, req: Payment.Request, codes: Map<String, String>, sentWall: Long, needed: Int = 0, callLogId: Long = -1L) = p(c).edit()
        .putInt("apNeed", needed).putLong("apCallId", callLogId).remove("apDoneAt")
        .putInt("apState", Engine.APPROVAL_WAITING).ps("apCodes", codesJson(codes))
        .ps("apReq", JSONObject().put("id", req.id).put("amount", req.amountPaise).put("payee", req.payee).put("app", req.app).toString())
        .ps("apVotes", "[]").putLong("apAt", now(c)).putLong("apWall", sentWall).ps("apBy", "").commit()

    fun votes(c: Context): List<Quorum.Vote> {
        val arr = try { JSONArray(gs(c, "apVotes", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { Quorum.Vote(it.optString("p"), it.optBoolean("y"), it.optBoolean("s"), it.optBoolean("c")) }
    }
    fun saveVotes(c: Context, votes: List<Quorum.Vote>) {
        val arr = JSONArray()
        votes.forEach { arr.put(JSONObject().put("p", it.phone).put("y", it.yes).put("s", it.signed).put("c", it.calledFirst)) }
        p(c).edit().ps("apVotes", arr.toString()).commit()
    }

    fun setApprovalResult(c: Context, yes: Boolean, by: String) = p(c).edit()
        .putInt("apState", if (yes) Engine.APPROVAL_YES else Engine.APPROVAL_NO).putLong("apDoneAt", now(c)).ps("apBy", by).remove("apCodes").commit()
    fun clearApproval(c: Context) = p(c).edit()
        .remove("apState").remove("apCodes").remove("apAt").remove("apBy").remove("apReq").remove("apVotes").remove("apWall")
        .remove("apNeed").remove("apCallId").remove("apDoneAt").apply()

    /** A change that needs a guardian's YES: removing a guardian ([target] is their number) or resetting the app. */
    data class Change(val kind: String, val target: String, val codes: Map<String, String>)
    const val CHANGE_REMOVE = "REMOVE"
    const val CHANGE_RESET = "RESET"

    fun pendingChange(c: Context): Change? {
        val kind = p(c).getString("chKind", "") ?: ""
        if (kind.isEmpty()) return null
        val age = now(c) - p(c).getLong("chAt", 0L)
        if (age > REQUEST_TTL_MS || age < 0) return null
        return Change(kind, gs(c, "chTarget"), codesFrom(gs(c, "chCodes", "{}")))
    }
    fun startChange(c: Context, kind: String, target: String, codes: Map<String, String>) = p(c).edit()
        .putString("chKind", kind).ps("chTarget", target).ps("chCodes", codesJson(codes))
        .putLong("chAt", now(c)).commit()
    fun clearChange(c: Context) = p(c).edit().remove("chKind").remove("chTarget").remove("chCodes").remove("chAt").commit()

    // ---- on a guardian's phone: the payment request the app will sign, read from the SMS ----
    fun guardianRequest(c: Context): Payment.Request? = try {
        val o = JSONObject(gs(c, "gReq", ""))
        Payment.Request(o.getString("id"), o.getLong("amount"), o.getString("payee"), o.getString("app"))
    } catch (e: Exception) { null }
    fun setGuardianRequest(c: Context, r: Payment.Request?) {
        if (r == null) { p(c).edit().remove("gReq").apply(); return }
        p(c).edit().ps("gReq", JSONObject().put("id", r.id).put("amount", r.amountPaise).put("payee", r.payee).put("app", r.app).toString()).apply()
    }

    // ---- risk events for the risk score (last 6 hours, on the tamper-proof clock) ----
    @Synchronized
    fun riskEvents(c: Context): List<Risk.Event> {
        val arr = try { JSONArray(gs(c, "risk", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val k = try { Risk.Kind.valueOf(o.optString("k")) } catch (e: Exception) { null }
            k?.let { Risk.Event(it, o.optLong("t"), o.optInt("v")) }
        }
    }
    @Synchronized
    fun addRisk(c: Context, kind: Risk.Kind, value: Int = 0) {
        val t = now(c)
        val list = Risk.trim(riskEvents(c), t) + Risk.Event(kind, t, value)
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("k", it.kind.name).put("t", it.at).put("v", it.value)) }
        p(c).edit().ps("risk", arr.toString()).apply()
    }
    fun riskAlertAt(c: Context): Long = p(c).getLong("riskAlertAt", -1L)
    fun setRiskAlertAt(c: Context, t: Long) = p(c).edit().putLong("riskAlertAt", t).apply()

    // ---- Phase 2: phone integrity and the last fraud case ----
    fun integrityLevel(c: Context): Integrity.Level? =
        p(c).getString("integrity", null)?.let { s -> Integrity.Level.values().firstOrNull { it.name == s } }
    fun integrityReasons(c: Context): List<String> =
        (p(c).getString("integrityWhy", "") ?: "").split("|").filter { it.isNotEmpty() }
    fun integrityAt(c: Context): Long = p(c).getLong("integrityAt", -1L)
    fun setIntegrity(c: Context, v: Integrity.Verdict, at: Long) = p(c).edit()
        .putString("integrity", v.level.name).putString("integrityWhy", v.reasons.joinToString("|")).putLong("integrityAt", at).apply()

    fun caseKey(c: Context): String = p(c).getString("caseKey", "") ?: ""
    fun saveCase(c: Context, key: String, s: Partners.Saved) = p(c).edit().putString("caseKey", key).ps("case", JSONObject()
        .put("id", s.id).put("reason", s.reason).put("held", s.held).put("holdRef", s.holdRef).put("holdNote", s.holdNote)
        .put("filed", s.filed).put("reportRef", s.reportRef).put("reportNote", s.reportNote).put("packet", s.packet).put("demo", s.demo).toString()).commit()
    fun lastCase(c: Context): Partners.Saved? = try {
        val o = JSONObject(gs(c, "case", ""))
        Partners.Saved(o.getString("id"), o.optString("reason"), o.optBoolean("held"), o.optString("holdRef"), o.optString("holdNote"),
            o.optBoolean("filed"), o.optString("reportRef"), o.optString("reportNote"), o.optString("packet"), o.optBoolean("demo"))
    } catch (e: Exception) { null }

    // ---- daily all-OK message ----
    fun dailySentAt(c: Context): Long = p(c).getLong("dailyAt", 0L)
    fun setDailySentAt(c: Context, t: Long) = p(c).edit().putLong("dailyAt", t).apply()

    // ---- evidence log (hash-chained, signed; see Evidence) ----
    @Synchronized
    fun evidence(c: Context): List<Evidence.Entry> {
        val arr = try { JSONArray(gs(c, "evidence", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            Evidence.Entry(it.optInt("n"), it.optLong("m"), it.optLong("w"), it.optString("t"), it.optString("d"),
                it.optString("p"), it.optString("h"), it.optString("s"))
        }
    }
    @Synchronized
    fun saveEvidence(c: Context, chain: List<Evidence.Entry>) {
        val arr = JSONArray()
        chain.forEach {
            arr.put(JSONObject().put("n", it.seq).put("m", it.mono).put("w", it.wall).put("t", it.type).put("d", it.detail)
                .put("p", it.prev).put("h", it.hash).put("s", it.sig))
        }
        p(c).edit().ps("evidence", arr.toString()).commit()
    }
    // ---- outgoing SMS log for SmsLimiter (numbers and a hash of the text, last 24 hours only) ----
    @Synchronized
    fun smsLog(c: Context): List<SmsLimiter.Sent> {
        val arr = try { JSONArray(gs(c, "smsLog", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { SmsLimiter.Sent(it.optString("to"), it.optInt("h"), it.optLong("t")) }
    }
    @Synchronized
    fun logSms(c: Context, to: String, text: String) {
        val t = now(c)
        val log = SmsLimiter.trim(smsLog(c), t) + SmsLimiter.Sent(to, text.hashCode(), t)
        val arr = JSONArray()
        log.forEach { arr.put(JSONObject().put("to", it.to).put("h", it.textHash).put("t", it.at)) }
        p(c).edit().ps("smsLog", arr.toString()).apply()
    }

    // ---- alert history on a guardian's phone (newest first, last 20) ----
    fun alerts(c: Context): List<Triple<Long, String, String>> {
        val arr = try { JSONArray(gs(c, "alerts", "[]")) } catch (e: Exception) { JSONArray() }
        val out = ArrayList<Triple<Long, String, String>>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Triple(o.optLong("t"), o.optString("type"), o.optString("body")))
        }
        return out
    }
    fun addAlert(c: Context, type: String, body: String) {
        val arr = JSONArray()
        // nosemgrep: spd-wall-clock-security-timer -- shown to the guardian as the alert's time, not a timer
        arr.put(JSONObject().put("t", System.currentTimeMillis()).put("type", type).put("body", body))
        alerts(c).take(19).forEach { arr.put(JSONObject().put("t", it.first).put("type", it.second).put("body", it.third)) }
        p(c).edit().ps("alerts", arr.toString()).apply()
    }

    /** Wipes the account. The evidence log is kept, so a forced reset cannot erase what happened. */
    fun resetAll(c: Context) {
        val ev = p(c).getString("evidence", null)
        p(c).edit().clear().apply { if (ev != null) putString("evidence", ev) }.commit()
        Keys.delete(Keys.APPROVE)
    }
}
