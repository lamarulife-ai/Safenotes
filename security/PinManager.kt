package com.nocbook.app.security

import java.security.SecureRandom

class PinManager(private val prefs: SecurePrefs) {

    val isConfigured: Boolean get() = prefs.isPinConfigured

    /**
     * First-time PIN setup. Generates fresh salts and returns the DB
     * passphrase. Persists all three values (pinSalt / pinHash / dbSalt)
     * in a single synchronous `commit()` so a crash or force-close right
     * after setup can't leave the user with a half-configured PIN.
     *
     * @throws IllegalStateException if the encrypted-prefs write fails —
     *   extremely rare; indicates keystore corruption. The caller should
     *   surface this to the user and let them retry.
     */
    fun setPin(pin: String): ByteArray {
        require(pin.length == PIN_LENGTH && pin.all { it.isDigit() }) { "PIN must be $PIN_LENGTH digits" }
        require(!isWeakPin(pin)) { "Choose a stronger PIN (avoid 1234567, 0000000, 7654321, 1111111)" }
        val random = SecureRandom()
        val pinSalt = ByteArray(16).also(random::nextBytes)
        val dbSalt = ByteArray(16).also(random::nextBytes)
        val pinHash = CryptoUtils.pbkdf2(pin.toCharArray(), pinSalt, bits = 256)
        val committed = prefs.commitPinRotation(pinSalt = pinSalt, pinHash = pinHash, dbSalt = dbSalt)
        check(committed) { "Could not persist PIN — encrypted storage rejected the write." }
        return derivePassphrase(pin, dbSalt)
    }

    /** Verify PIN; returns database passphrase if correct, null otherwise. */
    fun verify(pin: String): ByteArray? {
        val salt = prefs.pinSalt ?: return null
        val expected = prefs.pinHash ?: return null
        val dbSalt = prefs.dbSalt ?: return null
        val actual = CryptoUtils.pbkdf2(pin.toCharArray(), salt, bits = 256)
        if (!CryptoUtils.constantTimeEquals(expected, actual)) return null
        return derivePassphrase(pin, dbSalt)
    }

    /**
     * Rate-limited variant of [verify]. Used by the PIN unlock screen.
     *
     *   - If a cooldown is active (prefs.lockoutUntil > now), returns
     *     [UnlockResult.Locked] with the passphrase slot empty, regardless
     *     of what the user typed. This protects against a repeatedly brute-
     *     forcing attacker (or a toddler with the phone).
     *   - On correct PIN → clears the failed counter + cooldown, returns
     *     [UnlockResult.Success] with the fresh DB passphrase.
     *   - On wrong PIN → increments the failed counter. Once the counter
     *     hits [MAX_FAILED_ATTEMPTS], arms a [LOCKOUT_DURATION_MS] cooldown,
     *     resets the counter to zero, and returns [UnlockResult.Locked].
     *     Otherwise returns [UnlockResult.Wrong] with remaining attempts.
     *
     * The counter and cooldown live in EncryptedSharedPreferences so they
     * survive process death — killing the app doesn't reset the lockout.
     */
    fun tryVerify(pin: String): Outcome {
        val now = System.currentTimeMillis()
        if (prefs.lockoutUntil > now) {
            return Outcome.Locked(prefs.lockoutUntil - now)
        }
        val pass = verify(pin)
        if (pass != null) {
            prefs.failedPinAttempts = 0
            prefs.lockoutUntil = 0L
            return Outcome.Success(pass)
        }
        val attempts = prefs.failedPinAttempts + 1
        return if (attempts >= MAX_FAILED_ATTEMPTS) {
            val until = now + LOCKOUT_DURATION_MS
            prefs.lockoutUntil = until
            prefs.failedPinAttempts = 0
            Outcome.Locked(LOCKOUT_DURATION_MS)
        } else {
            prefs.failedPinAttempts = attempts
            Outcome.Wrong(remaining = MAX_FAILED_ATTEMPTS - attempts)
        }
    }

    /** Milliseconds remaining on the current lockout, or 0 if not locked. */
    fun lockoutRemainingMs(): Long =
        (prefs.lockoutUntil - System.currentTimeMillis()).coerceAtLeast(0L)

    sealed class Outcome {
        // NOT a data class (unlike Wrong / Locked below). Reason: a
        // ByteArray field in a data class triggers Android Studio's
        // "Array in data class" lint because the generated equals()
        // would use reference equality on the array, which surprises
        // most readers. We don't need equals/hashCode/copy/toString
        // on Success anywhere in the app — it's only ever pattern-
        // matched right after tryVerify returns — so dropping `data`
        // is both simpler and warning-free, with no call-site changes
        // required (`is Outcome.Success` and `.passphrase` access work
        // identically on a regular class).
        class Success(val passphrase: ByteArray) : Outcome()
        data class Wrong(val remaining: Int) : Outcome()
        data class Locked(val msLeft: Long) : Outcome()
    }

    val is2FaEnabled: Boolean get() = prefs.is2FaEnabled

    fun setPasskey(passkey: String) {
        require(isValidPasskey(passkey)) {
            "Passkey must be $PASSKEY_LENGTH characters and cannot contain ','"
        }
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val hash = CryptoUtils.pbkdf2(passkey.toCharArray(), salt, bits = 256)
        val committed = prefs.commitPasskeySetup(passkeySalt = salt, passkeyHash = hash)
        check(committed) { "Could not persist passkey — encrypted storage rejected the write." }
    }

    fun disable2Fa() {
        prefs.clearPasskey()
    }

    fun tryVerifyPasskey(passkey: String): PasskeyOutcome {
        val now = System.currentTimeMillis()
        if (prefs.passkeyLockoutUntil > now) {
            return PasskeyOutcome.Locked(prefs.passkeyLockoutUntil - now)
        }
        val salt = prefs.passkeySalt
        val expected = prefs.passkeyHash
        val ok = salt != null && expected != null &&
            isValidPasskey(passkey) &&
            CryptoUtils.constantTimeEquals(
                expected,
                CryptoUtils.pbkdf2(passkey.toCharArray(), salt, bits = 256),
            )
        if (ok) {
            prefs.failedPasskeyAttempts = 0
            prefs.passkeyLockoutUntil = 0L
            return PasskeyOutcome.Success
        }
        val attempts = prefs.failedPasskeyAttempts + 1
        return if (attempts >= MAX_FAILED_ATTEMPTS) {
            val until = now + LOCKOUT_DURATION_MS
            prefs.passkeyLockoutUntil = until
            prefs.failedPasskeyAttempts = 0
            PasskeyOutcome.Locked(LOCKOUT_DURATION_MS)
        } else {
            prefs.failedPasskeyAttempts = attempts
            PasskeyOutcome.Wrong(remaining = MAX_FAILED_ATTEMPTS - attempts)
        }
    }

    fun passkeyLockoutRemainingMs(): Long =
        (prefs.passkeyLockoutUntil - System.currentTimeMillis()).coerceAtLeast(0L)

    sealed class PasskeyOutcome {
        data object Success : PasskeyOutcome()
        data class Wrong(val remaining: Int) : PasskeyOutcome()
        data class Locked(val msLeft: Long) : PasskeyOutcome()
    }

    private fun derivePassphrase(pin: String, dbSalt: ByteArray): ByteArray =
        CryptoUtils.pbkdf2(pin.toCharArray(), dbSalt, bits = 256)

    companion object {
        const val PIN_LENGTH = 7
        const val PASSKEY_LENGTH = 8

        private val DISALLOWED_PINS = setOf("1234567", "0000000", "7654321", "1111111")

        fun isWeakPin(pin: String): Boolean = pin in DISALLOWED_PINS

        fun isValidPasskey(passkey: String): Boolean =
            passkey.length == PASSKEY_LENGTH &&
                !passkey.contains(',') &&
                passkey.any { it.isUpperCase() } &&
                passkey.any { it.isLowerCase() } &&
                passkey.any { it.isDigit() } &&
                passkey.any { !it.isLetterOrDigit() }
        /**
         * Shown on the first-launch screen so anyone (including Play's app
         * reviewers) can get in without creating a PIN. Home nags until the
         * user replaces it — it also encrypts the notes and exported PDFs.
         */
        const val DEFAULT_PIN = "1234567"
        const val MAX_FAILED_ATTEMPTS = 5
        /** 10 minutes — product-defined cooldown. */
        const val LOCKOUT_DURATION_MS = 10 * 60 * 1000L
    }
}
