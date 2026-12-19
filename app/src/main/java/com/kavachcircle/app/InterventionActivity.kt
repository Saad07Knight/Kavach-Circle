package com.kavachcircle.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * The pause screen. It opens on top of Paytm / Google Pay / PhonePe when a payment app is opened
 * during a long call. It is a full screen of its own rather than a floating overlay, because many
 * UPI apps hide floating overlays to stop overlay attacks.
 *
 * It also defends itself against overlays: other apps' floating windows are hidden while it is in
 * front, and "Continue" ignores taps through a covering window and clicks no finger made ([TouchGuard]).
 * Once all three signals have fired, "Continue" stays locked until a guardian replies YES.
 */
class InterventionActivity : AppCompatActivity() {

    companion object {
        @Volatile var visible = false

        fun launch(c: Context, app: String, kind: Int = 0) {
            val i = Intent(c, InterventionActivity::class.java)
                .putExtra("app", app)
                .putExtra("kind", kind)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            // "Display over other apps" also lets us open this screen from the background.
            if (Settings.canDrawOverlays(c)) {
                try {
                    c.startActivity(i)
                    return
                } catch (e: Exception) { }
            }
            Notify.fullScreen(c, i, if (kind != 0) "Stop. Do not share your screen" else "Pause before you pay",
                "You are on a call and opened $app. Tap to read this first.")
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var openedAt = 0L
    private lateinit var status: TextView
    private lateinit var continueBtn: Button
    private lateinit var askBtn: Button
    private var app = "a payment app"
    private var remote = false
    private var kind = 0
    private var pulse: android.animation.Animator? = null

    private val refresh = object : Runnable {
        override fun run() {
            update()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        TouchGuard.hideOverlays(this)
        // Drop every tap that arrives while another app's window covers this screen (tapjacking).
        window.decorView.filterTouchesWhenObscured = true
        app = intent.getStringExtra("app") ?: app
        kind = intent.getIntExtra("kind", 0)
        remote = kind != 0
        openedAt = SystemClock.elapsedRealtime()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@InterventionActivity, 22), Ui.dp(this@InterventionActivity, 36), Ui.dp(this@InterventionActivity, 22), Ui.dp(this@InterventionActivity, 28))
        }
        val badge = Ui.ring(this, if (remote) Ui.RED else Ui.AMBER, 76)
        root.addView(badge)
        pulse = Ui.pulse(badge)
        root.addView(Ui.tag(this, "S.P.D"))
        if (kind == 2) {
            root.addView(Ui.title(this, "Stop sharing your screen", Ui.RED))
            root.addView(Ui.text(this,
                "Your screen is being shared in $app while you are on a call.\n\n" +
                    "The caller can see everything on your phone, including your bank apps, passwords and OTPs. " +
                    "No bank or police officer needs to see your screen. Stop sharing now. " +
                    "The caller cannot see this warning, and your family has been told.", 16f))
        } else if (remote) {
            root.addView(Ui.title(this, "Stop. Do not share your screen", Ui.RED))
            root.addView(Ui.text(this,
                "You are on a call and just opened $app.\n\n" +
                    "$app lets another person see and control your phone, including your bank apps and OTPs. " +
                    "No bank, police officer or company will ever ask you to install it on a call. Your family has been told.", 16f))
        } else if (!Engine.onCall() || Engine.minutes() < Prefs.thresholdMinutes(this)) {
            // Opened by the risk score rather than the 30-minute rule.
            root.addView(Ui.title(this, "Pause before you pay", Ui.AMBER))
            root.addView(Ui.text(this,
                "Your calls and payment activity over the last few hours look like a scam pattern: several calls, " +
                    "a payment app opened during or just after one, or a bank OTP.\n\n" +
                    "Scammers keep calls short, hang up and call back, or ask you to pay after the call. " +
                    "Real CBI, police, customs or RBI officers never ask you to pay or move money.", 16f))
        } else {
            root.addView(Ui.title(this, "Pause before you pay", Ui.AMBER))
            root.addView(Ui.text(this,
                "You have been on a call for ${Engine.minutes().toInt()} minutes and just opened $app.\n\n" +
                    "Real CBI, police, customs or RBI officers never ask you to pay, move money or \"verify\" your savings on a call. " +
                    "There is no such thing as a digital arrest.", 16f))
        }

        status = Ui.text(this, "", 14f, Ui.CYAN, true)
        root.addView(status)

        root.addView(Ui.button(this, "Call my family now", Ui.RED, Ui.DARK) { callFamily() })
        askBtn = Ui.button(this, "Ask my family to approve this payment", Ui.CYAN, Ui.DARK) { askApproval() }
        if (!remote) root.addView(askBtn)
        continueBtn = Ui.button(this, "Continue without approval") { }
        TouchGuard.protect(continueBtn) { continueAnyway() }
        root.addView(continueBtn)
        root.addView(Ui.button(this, "Go to home screen") { goHome() })
        root.addView(Ui.text(this, "This screen is hidden from screen sharing, so the caller cannot see it.", 12f, Ui.MUTED))

        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.BG); addView(root) })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { goHome() }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A different warning (payment vs screen-sharing) replaces the one on screen.
        if (intent.getIntExtra("kind", 0) != kind) {
            setIntent(intent)
            recreate()
        }
    }

    override fun onDestroy() {
        pulse?.cancel()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        visible = true
        handler.post(refresh)
    }

    override fun onPause() {
        super.onPause()
        visible = false
        handler.removeCallbacks(refresh)
    }

    private fun secondsLeft(): Int =
        Prefs.continueWaitSec(this) - ((SystemClock.elapsedRealtime() - openedAt) / 1000).toInt()

    /** All three signals have fired, so only a guardian's YES unlocks "Continue". */
    private fun locked(): Boolean = !remote && (Engine.alertSent || Engine.allThreeSignals(this))

    private fun canContinue(): Boolean {
        val st = if (remote) Engine.APPROVAL_NONE else Prefs.approvalState(this)
        return PauseRule.canContinue(locked(), st == Engine.APPROVAL_YES, st == Engine.APPROVAL_NO, secondsLeft())
    }

    private fun update() {
        val left = secondsLeft()
        val by = Prefs.approverName(this).ifBlank { "Your family" }
        when (if (remote) Engine.APPROVAL_NONE else Prefs.approvalState(this)) {
            Engine.APPROVAL_WAITING -> {
                status.text = Approvals.waitingText(this).ifBlank { "Waiting for your family to reply YES or NO…" }
                status.setTextColor(Ui.CYAN)
                askBtn.isEnabled = false
            }
            Engine.APPROVAL_YES -> {
                status.text = "$by replied YES. You can continue to the payment."
                status.setTextColor(Ui.GREEN)
                continueBtn.text = "Continue to payment"
                continueBtn.isEnabled = true
                askBtn.isEnabled = false
                return
            }
            Engine.APPROVAL_NO -> {
                status.text = "$by replied NO. Do not pay. Hang up the call."
                status.setTextColor(Ui.RED)
                continueBtn.isEnabled = false
                continueBtn.text = "Payment blocked by your family"
                askBtn.isEnabled = false
                return
            }
            else -> {
                status.text = ""
                askBtn.isEnabled = true
            }
        }
        when {
            locked() -> {
                continueBtn.isEnabled = false
                continueBtn.text = "Locked until your family replies YES"
            }
            left > 0 -> {
                continueBtn.isEnabled = false
                continueBtn.text = "Continue without approval (in ${left}s)"
            }
            else -> {
                continueBtn.isEnabled = true
                continueBtn.text = "Continue without approval"
            }
        }
    }

    private fun callFamily() {
        Messenger.toGuardians(this, "HELP", Engine.minutes().toInt(), app)
        val g = Prefs.activeGuardians(this).firstOrNull() ?: return
        val canCall = ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val i = Intent(if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.parse("tel:${g.phone}"))
        try { startActivity(i) } catch (e: Exception) { }
    }

    /**
     * The person types how much and to whom. Each guardian's approval is tied to exactly these, so a YES
     * cannot be reused for a different amount or a different account.
     */
    private fun askApproval() {
        val amount = Ui.edit(this, "How much? e.g. 5000", android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val payee = Ui.edit(this, "To whom? UPI ID or name, e.g. ramesh@okbank")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@InterventionActivity, 20), Ui.dp(this@InterventionActivity, 8), Ui.dp(this@InterventionActivity, 20), 0)
            addView(Ui.text(this@InterventionActivity, "Type exactly what the caller asked you to pay. Your family approves only this amount to this account.", 13f, Ui.MUTED))
            addView(amount); addView(payee)
        }
        AlertDialog.Builder(this).setTitle("Ask my family").setView(box)
            .setPositiveButton("Send") { _, _ ->
                val paise = Money.parse(amount.text.toString())
                val to = Payment.cleanPayee(payee.text.toString())
                if (paise == null || to.isEmpty()) { showProblem("Enter the amount and who you are paying."); return@setPositiveButton }
                when (val r = Approvals.request(this, paise, to, app, Engine.minutes().toInt())) {
                    Approvals.Start.NoGuardians -> showProblem("No guardian is active yet. A new guardian must reply JOIN and wait 24 hours.")
                    is Approvals.Start.NeedPaired -> showProblem(
                        "Payments of ${Money.format(Quorum.LARGE_PAISE)} or more need ${r.needed} guardians with the S.P.D app paired by QR code. " +
                            "You have ${r.paired}. Do not pay now. Call your family.")
                    is Approvals.Start.Sent -> update()
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showProblem(msg: String) {
        status.text = msg
        status.setTextColor(Ui.RED)
    }

    private fun continueAnyway() {
        if (!canContinue()) { update(); return }
        if (remote || Prefs.approvalState(this) != Engine.APPROVAL_YES) {
            Messenger.toGuardians(this, "CONTINUED", app = app)
        }
        if (remote) {
            Engine.remoteCleared = true
        } else {
            Engine.pauseCleared = true
            if (Engine.riskPause) Engine.riskPauseCleared(this)
            EvidenceLog.add(this, if (Prefs.approvalState(this) == Engine.APPROVAL_YES) "CONTINUED_APPROVED" else "CONTINUED_WITHOUT_APPROVAL",
                "Person continued to $app")
            Prefs.clearApproval(this)
        }
        finish()
    }

    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
