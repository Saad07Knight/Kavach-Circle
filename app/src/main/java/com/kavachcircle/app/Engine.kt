package com.kavachcircle.app

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock

/**
 * The on-device rule engine. No AI: three signals, one fixed rule.
 *  1. A voice or video call has been running for the threshold (30 min, 1 min in demo mode)
 *  2. A payment or banking app was opened during that call
 *  3. A bank OTP or debit SMS arrived during that call
 * Signals 1 + 2 show the pause screen over the payment app. All three send an SMS alert to the guardians.
 *
 * Wave 2 adds a [Risk] score built up over several hours on top of the fixed rule, the daily "all OK"
 * message, and an entry in the signed evidence log for everything S.P.D sees and does.
 * Phase 2 adds the bank hold and 1930 report when all three signals fire, and the phone integrity check.
 */
object Engine {
    val PAYMENT_APPS: Map<String, String> = mapOf(
        "com.google.android.apps.nbu.paisa.user" to "Google Pay",
        "net.one97.paytm" to "Paytm",
        "com.phonepe.app" to "PhonePe",
        "in.org.npci.upiapp" to "BHIM",
        "com.sbi.lotusintouch" to "YONO SBI",
        "com.snapwork.hdfc" to "HDFC Bank",
        "com.csam.icici.bank.imobile" to "ICICI iMobile",
        "com.axis.mobile" to "Axis Mobile",
        "com.msf.kbank.mobile" to "Kotak",
        "com.dreamplug.androidapp" to "CRED",
        "com.mobikwik_new" to "MobiKwik",
        "com.freecharge.android" to "Freecharge",
        "com.bankofbaroda.mconnect" to "bob World",
        "com.amazon.mShop.android.shopping" to "Amazon Pay"
    )

    /** Screen-sharing and remote-control apps that scammers ask victims to install. */
    val REMOTE_APPS: Map<String, String> = mapOf(
        "com.anydesk.anydeskandroid" to "AnyDesk",
        "com.teamviewer.quicksupport.market" to "TeamViewer QuickSupport",
        "com.teamviewer.host.market" to "TeamViewer Host",
        "com.teamviewer.teamviewer.market.mobile" to "TeamViewer",
        "com.carriez.flutter_hbb" to "RustDesk",
        "com.sand.airdroid" to "AirDroid",
        "com.sand.airmirror" to "AirMirror",
        "com.zoho.assist.agent" to "Zoho Assist"
    )

    // approval states for the two-person rule
    const val APPROVAL_NONE = 0
    const val APPROVAL_WAITING = 1
    const val APPROVAL_YES = 2
    const val APPROVAL_NO = 3

    @Volatile var callStart = 0L
    @Volatile private var lastInCall = 0L
    @Volatile var paymentDuringCall = false
    @Volatile var otpDuringCall = false
    @Volatile var alertSent = false
    @Volatile var pauseCleared = false
    @Volatile var remoteDuringCall = false
    @Volatile var remoteCleared = false
    @Volatile var shareDuringCall = false
    @Volatile var lastApp = ""
    @Volatile private var lastFg = ""
    /** Payment app in front on the previous tick, so each opening is counted once for the risk score. */
    @Volatile private var lastPayFg = ""
    /** Tamper-proof time until which the risk-score pause stays away after the person continued past it. */
    @Volatile private var riskPauseQuietUntil = 0L
    @Volatile var riskPause = false

    private const val RISK_ALERT_GAP_MS = 2L * 60 * 60 * 1000
    private const val RISK_QUIET_MS = 10L * 60 * 1000

    /** The current risk score (0–100), counting the call running now. */
    fun riskScore(c: Context): Int = Risk.score(Prefs.riskEvents(c), Prefs.now(c), if (onCall()) minutes() else null)

    fun onCall(): Boolean = callStart != 0L
    /** Call times use elapsedRealtime(), which changing the phone's clock does not move. */
    fun minutes(): Double = if (callStart == 0L) 0.0 else (SystemClock.elapsedRealtime() - callStart) / 60000.0

    /** All three signals have fired during this call: long call, payment app, bank OTP. */
    fun allThreeSignals(c: Context): Boolean =
        ScamRule.isLongCall(onCall(), minutes(), Prefs.thresholdMinutes(c)) && paymentDuringCall && otpDuringCall

    private fun resetCall() {
        paymentDuringCall = false
        otpDuringCall = false
        alertSent = false
        pauseCleared = false
        remoteDuringCall = false
        remoteCleared = false
        shareDuringCall = false
    }

    fun inCall(c: Context): Boolean {
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.mode == AudioManager.MODE_IN_COMMUNICATION || am.mode == AudioManager.MODE_IN_CALL
    }

    @Suppress("DEPRECATION")
    fun foreground(c: Context): String {
        try {
            val usm = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            // nosemgrep: spd-wall-clock-security-timer -- UsageStatsManager takes wall-clock times; not a security timer
            val now = System.currentTimeMillis()
            val events = usm.queryEvents(now - 15_000, now)
            val e = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) lastFg = e.packageName ?: lastFg
            }
        } catch (ex: Exception) {
            // usage access not granted yet
        }
        return lastFg
    }

    fun tick(c: Context) {
        if (Prefs.role(c) != Prefs.ROLE_VICTIM || !Prefs.enabled(c)) return
        val mono = Prefs.now(c) // keeps the tamper-proof clock moving
        val now = SystemClock.elapsedRealtime()
        if (inCall(c)) {
            if (callStart == 0L) {
                callStart = now
                resetCall()
                Prefs.clearApproval(c)
                Prefs.addRisk(c, Risk.Kind.CALL_STARTED)
                EvidenceLog.add(c, "CALL_STARTED", "A call started")
            }
            lastInCall = now
        } else if (callStart != 0L && now - lastInCall > 20_000) {
            val mins = ((lastInCall - callStart) / 60000.0)
            Prefs.addRisk(c, Risk.Kind.CALL_ENDED, mins.toInt())
            EvidenceLog.add(c, "CALL_ENDED", "Call ended after about ${mins.toInt()} min")
            callStart = 0L
            resetCall()
        }

        // Daily "all OK" message: if it stops, guardians know protection is off.
        if (DailyCheck.due(Prefs.dailySentAt(c), mono, Prefs.demo(c)) && Prefs.activeGuardians(c).isNotEmpty()) {
            Prefs.setDailySentAt(c, mono)
            val n = Prefs.activeGuardians(c).size
            Messenger.toGuardians(c, "DAILY_OK", target = "$n guardian${if (n == 1) "" else "s"} active, risk level ${Risk.level(riskScore(c))}.")
        }

        DeviceCheck.maybeRun(c)

        if (Prefs.approvalState(c) == APPROVAL_WAITING) Approvals.refresh(c)

        val fg = foreground(c)
        val app = PAYMENT_APPS[fg]

        // Remote-access shield: a screen-sharing app opened during ANY call is treated as an attack at once.
        val remote = REMOTE_APPS[fg]
        if (onCall() && remote != null) {
            if (!remoteDuringCall) {
                remoteDuringCall = true
                Prefs.addRisk(c, Risk.Kind.REMOTE_APP)
                Messenger.toGuardians(c, "REMOTE", minutes().toInt(), remote)
                Notify.info(c, "S.P.D alerted your family", "You opened $remote during a call. Scammers use it to control your phone.")
            }
            if (!remoteCleared && !InterventionActivity.visible) InterventionActivity.launch(c, remote, 1)
        }

        // Screen-share watch: WhatsApp, Meet, Zoom and others show an ongoing notification while the
        // screen is being shared. Seeing one during a call is treated the same way.
        val share = ShareWatch.sharing()
        if (onCall() && share != null) {
            if (!shareDuringCall) {
                shareDuringCall = true
                Prefs.addRisk(c, Risk.Kind.SCREEN_SHARE)
                Messenger.toGuardians(c, "SHARE", minutes().toInt(), share)
                Notify.info(c, "S.P.D alerted your family", "Your screen is being shared in $share during a call.")
            }
            if (!remoteCleared && !InterventionActivity.visible) InterventionActivity.launch(c, share, 2)
        }
        val newlyOpened = app != null && fg != lastPayFg
        lastPayFg = if (app != null) fg else ""
        if (onCall() && app != null) {
            if (!paymentDuringCall) EvidenceLog.add(c, "PAYMENT_APP", "$app opened during a ${minutes().toInt()}-min call")
            if (newlyOpened) Prefs.addRisk(c, Risk.Kind.PAYMENT_IN_CALL)
            paymentDuringCall = true
            lastApp = app
        } else if (app != null && newlyOpened && Risk.justAfterCall(Prefs.riskEvents(c), mono)) {
            Prefs.addRisk(c, Risk.Kind.PAYMENT_AFTER_CALL)
            EvidenceLog.add(c, "PAYMENT_APP", "$app opened soon after a long call")
            lastApp = app
        }
        val longCall = ScamRule.isLongCall(onCall(), minutes(), Prefs.thresholdMinutes(c))

        if (ScamRule.shouldPause(longCall, app != null, pauseCleared, InterventionActivity.visible)) {
            EvidenceLog.add(c, "PAUSED", "Pause screen shown over $app (long call)")
            InterventionActivity.launch(c, app!!)
        }

        // Risk built up over the last few hours: catches short calls, call-backs and paying right after a call.
        val score = riskScore(c)
        if (app != null && score >= Risk.PAUSE_AT && !InterventionActivity.visible && mono >= riskPauseQuietUntil &&
            !(onCall() && pauseCleared)) {
            riskPause = true
            EvidenceLog.add(c, "PAUSED", "Pause screen shown over $app (risk score $score)")
            InterventionActivity.launch(c, app)
        }
        val lastRiskAlert = Prefs.riskAlertAt(c)
        if (score >= Risk.ALERT_AT && (lastRiskAlert < 0 || mono - lastRiskAlert >= RISK_ALERT_GAP_MS || mono < lastRiskAlert) && !alertSent) {
            Prefs.setRiskAlertAt(c, mono)
            Messenger.toGuardians(c, "RISK", target = "risk score $score of 100")
            Notify.info(c, "S.P.D alerted your family", "Calls and payment activity over the last few hours look like a scam pattern.")
        }
        if (ScamRule.shouldAlert(longCall, paymentDuringCall, otpDuringCall, alertSent)) {
            alertSent = true
            // All three signals: the pause screen comes back even if it was cleared, now without "continue anyway".
            pauseCleared = false
            if (app != null && !InterventionActivity.visible) InterventionActivity.launch(c, app)
            Messenger.toGuardians(c, "ALERT", minutes().toInt(), lastApp.ifBlank { "a payment app" })
            Notify.info(c, "S.P.D alerted your family", "A long call, a payment app and a bank OTP together look like a scam.")
            // Phase 2, the golden hour: ask the bank to hold and prepare the 1930 report while money can be traced.
            val req = Prefs.paymentRequest(c)
            Partners.escalate(c, Cases.ALERT, "ALERT-$mono", req?.amountPaise ?: 0L, req?.payee ?: "", lastApp.ifBlank { "a payment app" })
        }
    }

    /** The person continued past a risk-score pause: leave them alone for 10 minutes. */
    fun riskPauseCleared(c: Context) {
        riskPause = false
        riskPauseQuietUntil = Prefs.now(c) + RISK_QUIET_MS
    }

    fun onOtp(c: Context) {
        if (Prefs.role(c) == Prefs.ROLE_VICTIM && Prefs.enabled(c) &&
            (onCall() || inCall(c) || Risk.justAfterCall(Prefs.riskEvents(c), Prefs.now(c)))) {
            Prefs.addRisk(c, Risk.Kind.OTP)
        }
        if (onCall() || inCall(c)) {
            // Start the call first if the engine has not seen it yet, or starting it would wipe this signal.
            if (!onCall()) tick(c)
            otpDuringCall = true
            tick(c)
        }
    }

    fun onApproval(c: Context, yes: Boolean, who: String) {
        if (Prefs.approvalState(c) != APPROVAL_WAITING) return
        Prefs.setApprovalResult(c, yes, who)
        Notify.info(c, if (yes) "$who approved the payment" else "$who said do not pay",
            if (yes) "You can continue to the payment." else "Do not pay. Hang up the call.")
        // Bring the pause screen to the front so the answer shows on the main phone straight away.
        InterventionActivity.launch(c, lastApp.ifBlank { "a payment app" })
    }
}
