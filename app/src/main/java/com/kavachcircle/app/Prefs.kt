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
data class Guardian(val name: String, val phone: String, val activeAt: Long, val joined: Boolean = false, val joinCode: String = "")

object Prefs {
    const val ROLE_VICTIM = "victim"
    const val ROLE_GUARDIAN = "guardian"

    private fun p(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("kavach", Context.MODE_PRIVATE)

    fun role(c: Context): String = p(c).getString("role", "") ?: ""
    fun setRole(c: Context, r: String) = p(c).edit().putString("role", r).apply()

    fun name(c: Context): String = p(c).getString("name", "") ?: ""
    fun phone(c: Context): String = p(c).getString("phone", "") ?: ""
    fun setIdentity(c: Context, n: String, ph: String) =
        p(c).edit().putString("name", n.trim()).putString("phone", Phone.norm(ph)).apply()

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
        val arr = try { JSONArray(p(c).getString("guardians", "[]")) } catch (e: Exception) { JSONArray() }
        val out = ArrayList<Guardian>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Guardian(o.optString("name"), o.optString("phone"), o.optLong("activeAtMono", 0L),
                o.optBoolean("joined", false), o.optString("joinCode", "")))
        }
        return out
    }

    private fun saveGuardians(c: Context, list: List<Guardian>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("name", it.name).put("phone", it.phone).put("activeAtMono", it.activeAt)
                .put("joined", it.joined).put("joinCode", it.joinCode))
        }
        p(c).edit().putString("guardians", arr.toString()).apply()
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
    fun victimName(c: Context): String = p(c).getString("victimName", "") ?: ""
    fun victimPhone(c: Context): String = p(c).getString("victimPhone", "") ?: ""
    fun setVictim(c: Context, name: String, phone: String) =
        p(c).edit().putString("victimName", name.trim()).putString("victimPhone", Phone.norm(phone)).apply()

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

    // ---- requests waiting for a guardian's YES/NO, kept on disk so they survive the call ending or Android closing the app.
    // Each guardian gets a different 6-digit code; codes are stored per phone number.
    private const val REQUEST_TTL_MS = 30L * 60 * 1000

    private fun codesJson(codes: Map<String, String>) = JSONObject().apply { codes.forEach { (k, v) -> put(k, v) } }.toString()
    private fun codesFrom(s: String?): Map<String, String> {
        val o = try { JSONObject(s ?: "{}") } catch (e: Exception) { JSONObject() }
        return o.keys().asSequence().associateWith { o.optString(it) }
    }

    fun approvalState(c: Context): Int {
        val st = p(c).getInt("apState", Engine.APPROVAL_NONE)
        val age = now(c) - p(c).getLong("apAt", 0L)
        return if (st == Engine.APPROVAL_WAITING && (age > REQUEST_TTL_MS || age < 0)) Engine.APPROVAL_NONE else st
    }
    fun approvalCodeFor(c: Context, phone: String): String = codesFrom(p(c).getString("apCodes", null))[phone] ?: ""
    fun approverName(c: Context): String = p(c).getString("apBy", "") ?: ""
    fun startApproval(c: Context, codes: Map<String, String>) = p(c).edit()
        .putInt("apState", Engine.APPROVAL_WAITING).putString("apCodes", codesJson(codes))
        .putLong("apAt", now(c)).putString("apBy", "").commit()
    fun setApprovalResult(c: Context, yes: Boolean, by: String) = p(c).edit()
        .putInt("apState", if (yes) Engine.APPROVAL_YES else Engine.APPROVAL_NO).putString("apBy", by).remove("apCodes").commit()
    fun clearApproval(c: Context) = p(c).edit()
        .remove("apState").remove("apCodes").remove("apAt").remove("apBy").apply()

    /** A change that needs a guardian's YES: removing a guardian ([target] is their number) or resetting the app. */
    data class Change(val kind: String, val target: String, val codes: Map<String, String>)
    const val CHANGE_REMOVE = "REMOVE"
    const val CHANGE_RESET = "RESET"

    fun pendingChange(c: Context): Change? {
        val kind = p(c).getString("chKind", "") ?: ""
        if (kind.isEmpty()) return null
        val age = now(c) - p(c).getLong("chAt", 0L)
        if (age > REQUEST_TTL_MS || age < 0) return null
        return Change(kind, p(c).getString("chTarget", "") ?: "", codesFrom(p(c).getString("chCodes", null)))
    }
    fun startChange(c: Context, kind: String, target: String, codes: Map<String, String>) = p(c).edit()
        .putString("chKind", kind).putString("chTarget", target).putString("chCodes", codesJson(codes))
        .putLong("chAt", now(c)).commit()
    fun clearChange(c: Context) = p(c).edit().remove("chKind").remove("chTarget").remove("chCodes").remove("chAt").commit()

    // ---- outgoing SMS log for SmsLimiter (numbers and a hash of the text, last 24 hours only) ----
    @Synchronized
    fun smsLog(c: Context): List<SmsLimiter.Sent> {
        val arr = try { JSONArray(p(c).getString("smsLog", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { SmsLimiter.Sent(it.optString("to"), it.optInt("h"), it.optLong("t")) }
    }
    @Synchronized
    fun logSms(c: Context, to: String, text: String) {
        val t = now(c)
        val log = SmsLimiter.trim(smsLog(c), t) + SmsLimiter.Sent(to, text.hashCode(), t)
        val arr = JSONArray()
        log.forEach { arr.put(JSONObject().put("to", it.to).put("h", it.textHash).put("t", it.at)) }
        p(c).edit().putString("smsLog", arr.toString()).apply()
    }

    // ---- alert history on a guardian's phone (newest first, last 20) ----
    fun alerts(c: Context): List<Triple<Long, String, String>> {
        val arr = try { JSONArray(p(c).getString("alerts", "[]")) } catch (e: Exception) { JSONArray() }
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
        p(c).edit().putString("alerts", arr.toString()).apply()
    }

    fun resetAll(c: Context) = p(c).edit().clear().apply()
}
