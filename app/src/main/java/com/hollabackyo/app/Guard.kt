package com.hollabackyo.app

import android.content.Context
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Decides whether a ring request is allowed, on the phone being rung.
 *
 * - PIN rings: 5 wrong PINs from anyone locks ALL ringing for 30 minutes.
 *   The owner can clear the lock early from the app on this phone.
 * - No-PIN rings: only if the owner turned on open mode, and at most 4 per 10 minutes.
 * - Trusted rings: only from phones the owner picked, from anywhere, with no PIN. These skip
 *   the wrong-PIN lock, so a prankster can't lock out the owner's trusted people.
 *   The sender's identity was checked by the relay, so it can't be faked.
 *
 * Returns a wire code (see [Outcome]).
 */
object Guard {
    const val MAX_TRIES = 5
    const val LOCK_MS = 30 * 60 * 1000L
    const val PIN_MIN = 4
    const val PIN_MAX = 8
    private const val OPEN_MAX = 4
    private const val OPEN_WINDOW_MS = 10 * 60 * 1000L
    private const val ITERATIONS = 20_000
    private const val TRUSTED_MAX = 10
    private const val TRUSTED_WINDOW_MS = 10 * 60 * 1000L

    enum class Mode { PIN, OPEN, TRUSTED }

    /** [fromId] is the sender's full device id, known only for rings that came through the relay. */
    @Synchronized
    fun check(ctx: Context, mode: Mode, pin: String?, fromId: String? = null): String {
        val prefs = Prefs(ctx)
        val now = System.currentTimeMillis()

        if (mode == Mode.TRUSTED) {
            if (fromId == null || prefs.trusted.none { it.id == fromId }) return Outcome.NOTTRUSTED
            if (prefs.trustPausedUntil > now) return Outcome.paused(prefs.trustPausedUntil)
            val recent = prefs.trustedRingTimes.split(',')
                .mapNotNull { it.toLongOrNull() }
                .filter { now - it < TRUSTED_WINDOW_MS }
            if (recent.size >= TRUSTED_MAX) return Outcome.LIMIT
            prefs.trustedRingTimes = (recent + now).joinToString(",")
            return Outcome.OK
        }

        if (prefs.lockedUntil > now) return Outcome.locked(prefs.lockedUntil)

        return when (mode) {
            Mode.TRUSTED -> Outcome.NOTTRUSTED // handled above
            Mode.OPEN -> {
                if (!prefs.openMode) return Outcome.CLOSED
                val recent = prefs.openRingTimes.split(',')
                    .mapNotNull { it.toLongOrNull() }
                    .filter { now - it < OPEN_WINDOW_MS }
                if (recent.size >= OPEN_MAX) return Outcome.LIMIT
                prefs.openRingTimes = (recent + now).joinToString(",")
                Outcome.OK
            }
            Mode.PIN -> {
                if (prefs.pinHash == null) return Outcome.NOPIN
                if (pin == null || !validPin(pin)) return Outcome.BAD
                if (matches(prefs, pin)) {
                    prefs.failCount = 0
                    return Outcome.OK
                }
                val fails = prefs.failCount + 1
                if (fails >= MAX_TRIES) {
                    prefs.failCount = 0
                    prefs.lockedUntil = now + LOCK_MS
                    Notifications.lockedOut(ctx, prefs.lockedUntil)
                    HollaService.refresh(ctx)
                    Outcome.locked(prefs.lockedUntil)
                } else {
                    prefs.failCount = fails
                    Outcome.wrong(MAX_TRIES - fails)
                }
            }
        }
    }

    @Synchronized
    fun clearLock(ctx: Context) {
        val prefs = Prefs(ctx)
        prefs.lockedUntil = 0L
        prefs.failCount = 0
        Notifications.cancelLockedOut(ctx)
        HollaService.refresh(ctx)
    }

    fun validPin(pin: String) = pin.length in PIN_MIN..PIN_MAX && pin.all { it in '0'..'9' }

    fun setPin(prefs: Prefs, pin: String) {
        require(validPin(pin))
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.pinSalt = Base64.encodeToString(salt, Base64.NO_WRAP)
        prefs.pinHash = Base64.encodeToString(hash(pin, salt), Base64.NO_WRAP)
        prefs.failCount = 0
    }

    private fun matches(prefs: Prefs, pin: String): Boolean {
        val salt = prefs.pinSalt?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return false
        val expected = prefs.pinHash?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return false
        return MessageDigest.isEqual(hash(pin, salt), expected)
    }

    private fun hash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }
}
