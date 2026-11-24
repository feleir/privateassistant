package dev.privateassistant.app.diag

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The optional Settings PIN. Only a salted PBKDF2 hash is stored, as
 * "pbkdf2-sha256$<iterations>$<salt>$<hash>" (base64). A forgotten PIN cannot be
 * recovered: the way out is clearing the app's data in Android's settings.
 */
object Pin {
    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 8
    private const val ITERATIONS = 100_000
    private const val PREFIX = "pbkdf2-sha256"

    fun isValid(pin: String): Boolean = pin.length in MIN_LENGTH..MAX_LENGTH && pin.all { it in '0'..'9' }

    /** Slow on purpose (a few hundred milliseconds): call off the main thread. */
    fun hash(pin: String, salt: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }, iterations: Int = ITERATIONS): String {
        require(isValid(pin)) { "A PIN is 4 to 8 digits" }
        val b64 = Base64.getEncoder()
        return "$PREFIX\$$iterations\$${b64.encodeToString(salt)}\$${b64.encodeToString(derive(pin, salt, iterations))}"
    }

    fun verify(pin: String, stored: String): Boolean {
        val parts = stored.split('$')
        if (parts.size != 4 || parts[0] != PREFIX || !isValid(pin)) return false
        val iterations = parts[1].toIntOrNull() ?: return false
        val salt = runCatching { Base64.getDecoder().decode(parts[2]) }.getOrNull() ?: return false
        val expected = runCatching { Base64.getDecoder().decode(parts[3]) }.getOrNull() ?: return false
        return MessageDigest.isEqual(derive(pin, salt, iterations), expected)
    }

    private fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}

/**
 * Whether Settings is currently unlocked. Held in memory only, so a restart locks it again.
 * Settings stays open while in use and for [UNLOCK_MILLIS] after it was last left.
 */
object PinSession {
    const val UNLOCK_MILLIS = 5 * 60_000L
    /** Wrong attempts allowed before a pause. */
    const val ATTEMPTS = 5
    const val PAUSE_MILLIS = 30_000L

    @Volatile private var unlockedUntil = 0L
    @Volatile private var failures = 0
    @Volatile private var pausedUntil = 0L

    fun isUnlocked(now: Long = System.currentTimeMillis()) = now < unlockedUntil

    /** Called on a correct PIN and whenever Settings is left, so it stays open for five more minutes. */
    fun unlock(now: Long = System.currentTimeMillis()) {
        unlockedUntil = now + UNLOCK_MILLIS
        failures = 0
    }

    fun extendIfUnlocked(now: Long = System.currentTimeMillis()) {
        if (isUnlocked(now)) unlockedUntil = now + UNLOCK_MILLIS
    }

    fun lock() {
        unlockedUntil = 0
    }

    /** Milliseconds until another attempt is allowed, 0 when one is allowed now. */
    fun waitMillis(now: Long = System.currentTimeMillis()): Long = (pausedUntil - now).coerceAtLeast(0)

    fun recordFailure(now: Long = System.currentTimeMillis()) {
        failures++
        if (failures >= ATTEMPTS) {
            failures = 0
            pausedUntil = now + PAUSE_MILLIS
        }
    }
}
