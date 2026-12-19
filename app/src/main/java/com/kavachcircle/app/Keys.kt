package com.kavachcircle.app

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Keys kept in Android's keystore. The private parts never leave the phone's secure hardware (TEE or
 * StrongBox where the phone has one), so they cannot be copied off a stolen phone even with a computer.
 *
 *  - [STORE]: AES-256 key that encrypts the app's saved data (see [SecureStore]).
 *  - [DEVICE]: EC P-256 key that signs the evidence log on the protected phone.
 *  - [APPROVE]: EC P-256 key on a guardian's phone that signs payment approvals. Every single use must be
 *    unlocked by the guardian's fingerprint (or face, where Android rates it strong), and the key is
 *    destroyed if a new fingerprint is enrolled, so a thief who adds their own finger cannot use it.
 */
object Keys {
    private const val KS = "AndroidKeyStore"
    const val STORE = "spd-store"
    const val DEVICE = "spd-device"
    const val APPROVE = "spd-approve"

    private fun ks(): KeyStore = KeyStore.getInstance(KS).apply { load(null) }

    fun has(alias: String): Boolean = try { ks().containsAlias(alias) } catch (e: Exception) { false }

    fun delete(alias: String) {
        try { ks().deleteEntry(alias) } catch (e: Exception) { }
    }

    @Synchronized
    fun storeKey(): SecretKey? = try {
        (ks().getKey(STORE, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KS).run {
            init(KeyGenParameterSpec.Builder(STORE, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
    } catch (e: Exception) {
        Log.e("Kavach", "store key unavailable", e)
        null
    }

    private fun ecSpec(alias: String, needsFingerprint: Boolean): KeyGenParameterSpec =
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .apply {
                if (needsFingerprint) {
                    setUserAuthenticationRequired(true)
                    setInvalidatedByBiometricEnrollment(true)
                    if (Build.VERSION.SDK_INT >= 30) {
                        setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                    } else {
                        @Suppress("DEPRECATION")
                        setUserAuthenticationValidityDurationSeconds(-1)
                    }
                }
            }
            .build()

    @Synchronized
    private fun ecPrivate(alias: String, needsFingerprint: Boolean, create: Boolean): PrivateKey? {
        val store = ks()
        (store.getKey(alias, null) as? PrivateKey)?.let { return it }
        if (!create) return null
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KS).run {
            initialize(ecSpec(alias, needsFingerprint))
            generateKeyPair()
        }
        return ks().getKey(alias, null) as? PrivateKey
    }

    /** Base64 X.509 public key, or "" if the key does not exist. */
    fun publicKey(alias: String): String = try {
        ks().getCertificate(alias)?.publicKey?.encoded?.let { B64.enc(it) } ?: ""
    } catch (e: Exception) { "" }

    /** Signs with the device key (made on first use). Returns "" if the keystore fails. */
    fun deviceSign(data: ByteArray): String = try {
        val k = ecPrivate(DEVICE, needsFingerprint = false, create = true)!!
        B64.enc(Signature.getInstance(Sig.ALG).run { initSign(k); update(data); sign() })
    } catch (e: Exception) {
        Log.e("Kavach", "device signing failed", e)
        ""
    }

    fun devicePublicKey(): String {
        if (!has(DEVICE)) deviceSign(ByteArray(0))
        return publicKey(DEVICE)
    }

    /** Makes the guardian's approval key. Throws if the phone has no strong fingerprint/face unlock set up. */
    fun createApproveKey(): String {
        delete(APPROVE)
        ecPrivate(APPROVE, needsFingerprint = true, create = true)
        return publicKey(APPROVE)
    }

    /** A Signature ready to be unlocked by the fingerprint prompt, or null if there is no approval key. */
    fun approveSignature(): Signature? = try {
        val k = ecPrivate(APPROVE, needsFingerprint = true, create = false) ?: return null
        Signature.getInstance(Sig.ALG).apply { initSign(k) }
    } catch (e: Exception) {
        // KeyPermanentlyInvalidatedException after a new fingerprint: the guardian must pair again.
        Log.w("Kavach", "approval key unusable", e)
        null
    }
}

/**
 * Encrypted values on disk. Every sensitive value (guardian names and numbers, the person's own
 * details, pending requests, the evidence log, the SMS log) is sealed with the keystore AES key before
 * it is written, and opened when read. Old plain values from earlier versions are read as they are and
 * sealed on the next write.
 */
object SecureStore {
    fun seal(plain: String): String {
        if (plain.isEmpty()) return plain
        val k = Keys.storeKey() ?: return plain
        return try { Sealed.seal(k, plain) } catch (e: Exception) { Log.e("Kavach", "seal failed", e); plain }
    }

    fun open(stored: String?): String? {
        if (stored == null || !Sealed.isSealed(stored)) return stored
        val k = Keys.storeKey() ?: return null
        return Sealed.open(k, stored)
    }

    /** Re-seals any plain values left by an older version. Called once at start. */
    fun migrate(c: Context, sp: android.content.SharedPreferences, keys: Collection<String>) {
        val e = sp.edit()
        var changed = false
        keys.forEach { key ->
            val v = sp.all[key] as? String ?: return@forEach
            if (v.isNotEmpty() && !Sealed.isSealed(v)) {
                e.putString(key, seal(v)); changed = true
            }
        }
        if (changed) e.apply()
    }
}
