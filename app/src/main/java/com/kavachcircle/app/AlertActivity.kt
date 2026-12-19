package com.kavachcircle.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** Full-screen alert on the guardian's phone. Serious alerts auto-call the protected person. */
class AlertActivity : AppCompatActivity() {

    companion object {
        private val AUTO_CALL = setOf("ALERT", "HELP", "DURESS", "TAMPER")

        fun launch(c: Context, type: String, body: String, code: String) {
            val i = Intent(c, AlertActivity::class.java)
                .putExtra("type", type)
                .putExtra("body", body)
                .putExtra("code", code)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val title = titleFor(type)
            if (Settings.canDrawOverlays(c)) {
                try {
                    c.startActivity(i)
                    Notify.info(c, title, body)
                    return
                } catch (e: Exception) { }
            }
            Notify.fullScreen(c, i, title, body)
        }

        fun titleFor(type: String): String = when (type) {
            "ALERT" -> "COERCION ALERT"
            "HELP" -> "They need you now"
            "APPROVE_REQ", "PAY_REQ" -> "Payment approval needed"
            "RISK" -> "Scam warning signs"
            "CHANGE_REQ" -> "Approve a change to S.P.D?"
            "INVITE" -> "Guardian invite"
            "DURESS" -> "DURESS PIN USED"
            "TAMPER" -> "S.P.D is being removed"
            else -> "S.P.D"
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var countdown = -1
    private var countdownView: TextView? = null
    private val tickRunnable = object : Runnable {
        override fun run() {
            if (countdown < 0) return
            if (countdown == 0) {
                countdown = -1
                callVictim()
                return
            }
            countdownView?.text = "Calling ${Prefs.victimName(this@AlertActivity)} automatically in ${countdown}s"
            countdown--
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        TouchGuard.hideOverlays(this)
        // Drop every tap that arrives while another app's window covers this screen (tapjacking).
        window.decorView.filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        build()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        build()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        super.onDestroy()
    }

    private fun build() {
        handler.removeCallbacks(tickRunnable)
        val type = intent.getStringExtra("type") ?: ""
        val body = intent.getStringExtra("body") ?: ""
        val code = intent.getStringExtra("code") ?: ""
        val title = titleFor(type)
        val serious = type in AUTO_CALL
        val color = when (type) {
            "DURESS", "TAMPER" -> Ui.RED
            "ALERT", "HELP", "APPROVE_REQ", "PAY_REQ", "CHANGE_REQ", "RISK" -> Ui.AMBER
            else -> Ui.CYAN
        }
        vibrate(serious)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@AlertActivity, 22), Ui.dp(this@AlertActivity, 36), Ui.dp(this@AlertActivity, 22), Ui.dp(this@AlertActivity, 28))
        }
        root.addView(Ui.tag(this, "S.P.D · GUARDIAN"))
        root.addView(Ui.title(this, title, color))
        root.addView(Ui.text(this, body, 16f))

        if (serious) {
            val cd = Ui.text(this, "", 14f, Ui.AMBER, true)
            countdownView = cd
            root.addView(cd)
            countdown = 15
            handler.post(tickRunnable)
        }

        root.addView(Ui.button(this, "Call ${Prefs.victimName(this).ifBlank { "them" }} now", Ui.CYAN, Ui.DARK) { callVictim() })
        if (type == "APPROVE_REQ" && code.isNotEmpty()) {
            root.addView(Ui.button(this, "Block this payment", Ui.RED, Ui.DARK) {
                Messenger.sms(this, Prefs.victimPhone(this), "NO $code")
                done("You blocked the payment. They have been told not to pay.")
            })
            root.addView(Ui.button(this, "Approve this payment") { }.also { b ->
                TouchGuard.protect(b) {
                    Messenger.sms(this, Prefs.victimPhone(this), "YES $code")
                    done("You approved the payment.")
                }
            })
        }
        if (type == "PAY_REQ") payRequestButtons(root, body, code)
        if (type == "CHANGE_REQ" && code.isNotEmpty()) {
            root.addView(Ui.button(this, "Refuse this change", Ui.RED, Ui.DARK) {
                Messenger.sms(this, Prefs.victimPhone(this), "NO $code")
                done("You refused. Nothing was changed.")
            })
            root.addView(Ui.button(this, "Allow this change") { }.also { b ->
                TouchGuard.protect(b) {
                    Messenger.sms(this, Prefs.victimPhone(this), "YES $code")
                    done("You allowed the change.")
                }
            })
        }
        if (type == "INVITE" && code.isNotEmpty()) {
            root.addView(Ui.button(this, "Agree to be a guardian", Ui.CYAN, Ui.DARK) {
                Messenger.sms(this, Prefs.victimPhone(this), "JOIN $code")
                done("You agreed. Alerts start after a 24-hour wait.")
            })
        }
        if (serious) {
            root.addView(Ui.button(this, "Stop the automatic call") {
                countdown = -1
                handler.removeCallbacks(tickRunnable)
                countdownView?.text = "Automatic call stopped."
            })
        }
        root.addView(Ui.button(this, "Close") { finish() })
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.BG); addView(root) })
    }

    /**
     * A payment request. Blocking is always one tap. Approving a large payment needs this phone's paired key
     * and the guardian's fingerprint; the signature covers the exact amount and payee shown here.
     */
    private fun payRequestButtons(root: LinearLayout, body: String, code: String) {
        val req = Prefs.guardianRequest(this)?.takeIf { body.contains("Request ${it.id}") }
        val who = Prefs.victimName(this).ifBlank { "them" }
        if (req != null) {
            val box = Ui.card(this, Ui.AMBER)
            box.addView(Ui.text(this, Money.format(req.amountPaise), 26f, Ui.AMBER, true))
            box.addView(Ui.text(this, "to ${req.payee} in ${req.app}", 15f))
            box.addView(Ui.text(this, "1. Call $who and ask who they are paying and why.\n2. Only approve if you are sure. Your YES counts only after that call.", 13f, Ui.MUTED))
            root.addView(box)
        }
        if (code.isNotEmpty()) root.addView(Ui.button(this, "Block this payment", Ui.RED, Ui.DARK) {
            Messenger.sms(this, Prefs.victimPhone(this), "NO $code")
            done("You blocked the payment. They have been told not to pay.")
        })
        val smsYes = body.contains("reply YES")
        if (req != null && Prefs.guardianPaired(this)) {
            root.addView(Ui.button(this, "Approve with my fingerprint") { }.also { b ->
                TouchGuard.protect(b) {
                    GuardianSide.signAndSend(this, req, true) { err ->
                        if (err == null) done("Approved with your fingerprint. It counts once you have called $who.") else toast(err)
                    }
                }
            })
        } else if (smsYes && code.isNotEmpty()) {
            root.addView(Ui.button(this, "Approve this payment") { }.also { b ->
                TouchGuard.protect(b) {
                    Messenger.sms(this, Prefs.victimPhone(this), "YES $code")
                    done("You approved the payment. It counts once you have called $who.")
                }
            })
        } else {
            root.addView(Ui.text(this, "This is a large payment. It needs a fingerprint approval from a guardian whose S.P.D app is paired with $who's phone in person.", 13f, Ui.MUTED))
        }
    }

    private fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show()

    private fun done(msg: String) {
        countdown = -1
        handler.removeCallbacks(tickRunnable)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@AlertActivity, 22), Ui.dp(this@AlertActivity, 48), Ui.dp(this@AlertActivity, 22), Ui.dp(this@AlertActivity, 28))
        }
        root.addView(Ui.title(this, msg, Ui.GREEN))
        root.addView(Ui.button(this, "Call ${Prefs.victimName(this).ifBlank { "them" }} now", Ui.CYAN, Ui.DARK) { callVictim() })
        root.addView(Ui.button(this, "Close") { finish() })
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.BG); addView(root) })
    }

    private fun callVictim() {
        countdown = -1
        handler.removeCallbacks(tickRunnable)
        val ph = Prefs.victimPhone(this)
        if (ph.isEmpty()) return
        val canCall = ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        try {
            startActivity(Intent(if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.parse("tel:$ph")))
        } catch (e: Exception) { }
    }

    @Suppress("DEPRECATION")
    private fun vibrate(strong: Boolean) {
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            val pattern = if (strong) longArrayOf(0, 600, 300, 600, 300, 600) else longArrayOf(0, 300)
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, -1)) else v.vibrate(pattern, -1)
        } catch (e: Exception) { }
    }
}
