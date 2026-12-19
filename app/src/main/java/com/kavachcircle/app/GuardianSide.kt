package com.kavachcircle.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** The guardian phone's half of Wave 2: the approval key, fingerprint signing, the pairing QR, and the check-in watch. */
object GuardianSide {

    /** Whether this phone has a strong fingerprint or face unlock that can protect the approval key. */
    fun canUseFingerprint(c: Context): Boolean =
        BiometricManager.from(c).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    /** The text in this guardian's pairing QR code. */
    fun pairingText(c: Context): String =
        Pairing.encode(Pairing.Card(Prefs.phone(c), Prefs.name(c), Keys.publicKey(Keys.APPROVE)))

    fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size) { i -> if (m.get(i % size, i / size)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    /**
     * Asks for the guardian's fingerprint, then signs a YES or NO for exactly [req] and texts it to the
     * protected person. The key cannot sign anything without a fresh fingerprint.
     */
    fun signAndSend(a: FragmentActivity, req: Payment.Request, yes: Boolean, onResult: (String?) -> Unit) {
        val sig = Keys.approveSignature()
        if (sig == null) { onResult("This phone's approval key is missing or a new fingerprint was added. Pair again in person."); return }
        val who = Prefs.victimName(a).ifBlank { "them" }
        val prompt = BiometricPrompt(a, ContextCompat.getMainExecutor(a), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                try {
                    val s = result.cryptoObject?.signature ?: throw IllegalStateException("no signature")
                    s.update(Payment.signedText(Prefs.victimPhone(a), req, yes))
                    val reply = SignedReply.build(yes, req.id, B64.enc(s.sign()))
                    Messenger.sms(a, Prefs.victimPhone(a), reply)
                    onResult(null)
                } catch (e: Exception) {
                    onResult("Signing failed. Reply by SMS or call $who.")
                }
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { onResult("Not sent: $errString") }
        })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(if (yes) "Approve ${Money.format(req.amountPaise)}?" else "Block ${Money.format(req.amountPaise)}?")
            .setSubtitle("To ${req.payee} in ${req.app}")
            .setDescription(if (yes) "Only approve if you have spoken to $who and know who this is." else "")
            .setNegativeButtonText("Cancel")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        prompt.authenticate(info, BiometricPrompt.CryptoObject(sig))
    }

    // ---- check-in watch: warns the guardian if the daily all-OK SMS stops ----
    private const val EVERY_MS = 6L * 60 * 60 * 1000

    fun scheduleCheckins(c: Context) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(c, 7, Intent(c, CheckinReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + EVERY_MS, EVERY_MS, pi)
    }

    fun overdue(c: Context): Boolean =
        // nosemgrep: spd-wall-clock-security-timer -- a reminder to the guardian, not a security timer
        DailyCheck.overdue(Prefs.lastCheckIn(c), System.currentTimeMillis())
}

class CheckinReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (Prefs.role(c) != Prefs.ROLE_GUARDIAN) return
        if (GuardianSide.overdue(c)) {
            val who = Prefs.victimName(c).ifBlank { "the person you protect" }
            Notify.info(c, "No check-in from $who", "S.P.D on their phone has not sent its daily all-OK message. It may have been switched off. Call them.")
        }
    }
}
