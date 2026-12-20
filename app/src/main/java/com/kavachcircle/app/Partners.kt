package com.kavachcircle.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.SecretKeyFactory

/**
 * Phase 2 on the phone: the golden-hour response. When a scam looks real, S.P.D asks the bank to hold the
 * payment and prepares (or files) the 1930 report straight away, while the money can still be traced.
 * The rules and the partner interfaces are in Phase2.kt.
 */
object Partners {
    /** Demo partners only in a test build with demo mode on. A release build never fakes a hold or a report. */
    fun hold(c: Context): HoldPartner = if (Prefs.demo(c)) DemoHold else NoHold
    fun report(c: Context): ReportPartner = if (Prefs.demo(c)) DemoReport else NoReport

    private val fmt get() = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())

    /**
     * Opens a case once per trigger [key]: holds the payment (for [Cases.ALERT] and [Cases.USER]), files or
     * prepares the 1930 report, logs both in the evidence log and tells the guardians. Returns the case,
     * or null if this trigger already opened one.
     */
    @Synchronized
    fun escalate(c: Context, reason: String, key: String, amountPaise: Long, payee: String, app: String): Saved? {
        if (Prefs.role(c) != Prefs.ROLE_VICTIM || !Cases.isNew(Prefs.caseKey(c), key)) return null
        val chain = Prefs.evidence(c)
        val case = FraudCase(Payment.newId(), reason, Prefs.name(c), Prefs.phone(c), amountPaise, Payment.cleanPayee(payee), app,
            // nosemgrep: spd-wall-clock-security-timer -- shown to the bank and 1930 as the time of the case, not a timer
            System.currentTimeMillis(), chain.lastOrNull()?.hash ?: Evidence.GENESIS, EvidenceLog.verify(c))
        val demo = Prefs.demo(c)
        val packet = Report1930.packet(case, demo) { fmt.format(Date(it)) }
        val h = try { hold(c).hold(case) } catch (e: Exception) {
            Log.e("Kavach", "hold failed", e); HoldResult(HoldResult.Status.REFUSED, "", "Bank did not answer. Call your bank now.")
        }
        val r = try { report(c).file(case, packet) } catch (e: Exception) {
            Log.e("Kavach", "1930 report failed", e); ReportResult(false, "", "Not filed. Call 1930 and share the report.")
        }
        val saved = Saved(case.id, reason, h.placed, h.ref, h.note, r.filed, r.ref, r.note, packet, demo)
        Prefs.saveCase(c, key, saved)
        EvidenceLog.add(c, "BANK_HOLD", "Case ${case.id}: ${h.note}" + if (h.ref.isNotEmpty()) ", ref ${h.ref}" else "")
        EvidenceLog.add(c, "REPORT_1930", "Case ${case.id}: ${r.note}" + if (r.ref.isNotEmpty()) ", ref ${r.ref}" else "")
        Messenger.toGuardians(c, "CASE", target = Cases.guardianLine(demo, h.placed, h.ref, r.filed, r.ref))
        if (demo) Notify.info(c, "Demo: test case only", "No bank or 1930 was contacted. In a real case, call your bank and 1930 now.")
        else Notify.info(c, if (h.placed) "Bank confirmed a hold" else "Call your bank and 1930 now",
            if (h.placed) "Ref ${h.ref}. Now call 1930." else "Open S.P.D > Evidence to share your report.")
        return saved
    }

    /** What the app keeps about the last case, shown on the evidence page. */
    data class Saved(
        val id: String, val reason: String, val held: Boolean, val holdRef: String, val holdNote: String,
        val filed: Boolean, val reportRef: String, val reportNote: String, val packet: String,
        /** A test case from demo mode: nothing reached a bank or 1930. */
        val demo: Boolean = false
    )
}

/**
 * On-phone integrity checks: root, root apps, a modified app (signing certificate differs from the one
 * the release was built with), debugging, and whether the keystore is in secure hardware.
 */
object DeviceCheck {
    private const val EVERY_MS = 6L * 60 * 60 * 1000

    /** Tests can set the signals the check sees. */
    @androidx.annotation.VisibleForTesting
    @Volatile var signalsForTest: Integrity.Signals? = null

    fun signals(c: Context): Integrity.Signals {
        signalsForTest?.let { return it }
        val pm = c.packageManager
        val rootApp = Integrity.ROOT_APPS.entries.firstOrNull { installed(pm, it.key) }?.value ?: ""
        val release = !BuildConfig.DEBUG
        return Integrity.Signals(
            suFound = Integrity.SU_PATHS.any { File(it).exists() },
            rootApp = rootApp,
            testKeys = Build.TAGS?.contains("test-keys") == true,
            emulator = Build.FINGERPRINT.startsWith("generic") || Build.HARDWARE.contains("goldfish") || Build.HARDWARE.contains("ranchu"),
            debuggable = release && (c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            debugger = release && (Debug.isDebuggerConnected() || Debug.waitingForDebugger()),
            certOk = BuildConfig.CERT_SHA256.takeIf { it.isNotEmpty() }?.let { exp -> certSha256(c)?.let { Integrity.sameCert(exp, it) } ?: false },
            hardwareKeys = hardwareKeys()
        )
    }

    private fun installed(pm: PackageManager, pkg: String): Boolean = try {
        pm.getPackageInfo(pkg, 0); true
    } catch (e: Exception) { false }

    @Suppress("DEPRECATION")
    private fun certSha256(c: Context): String? = try {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            c.packageManager.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        } else {
            c.packageManager.getPackageInfo(c.packageName, PackageManager.GET_SIGNATURES).signatures
        }
        sigs?.firstOrNull()?.toByteArray()?.let { b -> MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) } }
    } catch (e: Exception) { null }

    /** Whether the key that seals the app's data lives in the phone's secure hardware. Null if unknown. */
    @Suppress("DEPRECATION")
    private fun hardwareKeys(): Boolean? {
        return try {
            val k = Keys.storeKey() ?: return null
            val info = SecretKeyFactory.getInstance(k.algorithm, "AndroidKeyStore").getKeySpec(k, KeyInfo::class.java) as KeyInfo
            if (Build.VERSION.SDK_INT >= 31) info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
            else info.isInsideSecureHardware
        } catch (e: Exception) { null }
    }

    /** Runs the check, saves the verdict, and alerts guardians the first time the phone fails. */
    fun run(c: Context): Integrity.Verdict {
        val v = Integrity.verdict(signals(c))
        val before = Prefs.integrityLevel(c)
        Prefs.setIntegrity(c, v, Prefs.now(c))
        if (v.level != before) EvidenceLog.add(c, "PHONE_CHECK", "${v.level}" + if (v.reasons.isEmpty()) "" else ": ${v.reasons.joinToString()}")
        if (Prefs.role(c) == Prefs.ROLE_VICTIM && Integrity.shouldAlert(before, v.level)) {
            Messenger.toGuardians(c, "INTEGRITY", target = v.reasons.joinToString())
            Notify.info(c, "This phone failed a safety check", "Only fingerprint approvals from guardians will count now.")
        }
        return v
    }

    /** Re-checks every few hours. */
    fun maybeRun(c: Context) {
        val last = Prefs.integrityAt(c)
        val now = Prefs.now(c)
        if (last < 0 || now - last >= EVERY_MS || now < last) run(c)
    }
}
