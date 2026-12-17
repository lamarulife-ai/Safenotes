package com.nocbook.app.security

import java.security.MessageDigest
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object CryptoUtils {

    // ⚠️  DO NOT CHANGE THESE CONSTANTS IN A PUBLISHED BUILD.
    // The PIN hash stored on disk and the database passphrase are both
    // derived via PBKDF2 with these exact parameters. Altering the algorithm,
    // iteration count, or key length would mean every existing user cannot
    // unlock the app or decrypt their database after updating. If a hardening
    // pass ever becomes necessary, version the parameters (store the version
    // alongside the hash/salt) and migrate lazily on next successful unlock.
    private const val PBKDF2_ALGO = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 120_000
    private const val PBKDF2_KEY_BITS = 256

    fun sha256(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            // Mask to unsigned 8-bit before format — see AppContainer.changePin
            // for the full explanation. Without this, any byte >= 0x80 expands
            // to 8 hex chars instead of 2 because `%x` treats the sign-extended
            // Int as unsigned 32-bit.
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    fun pbkdf2(pin: CharArray, salt: ByteArray, bits: Int = PBKDF2_KEY_BITS): ByteArray {
        val spec = PBEKeySpec(pin, salt, PBKDF2_ITERATIONS, bits)
        return SecretKeyFactory.getInstance(PBKDF2_ALGO).generateSecret(spec).encoded
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var r = 0
        for (i in a.indices) r = r or (a[i].toInt() xor b[i].toInt())
        return r == 0
    }
}
