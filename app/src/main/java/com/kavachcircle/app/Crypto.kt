package com.kavachcircle.app

import java.security.MessageDigest
import java.security.SecureRandom

/** PIN hashing and one-time approval codes. No API keys anywhere in the app. */
object Crypto {
    private val rng = SecureRandom()

    fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes)
        rng.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    /** 6-digit one-time code. Each guardian gets their own for each request. Leading zeros are kept. */
    fun approvalCode(): String = "%06d".format(rng.nextInt(1_000_000))

    fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
