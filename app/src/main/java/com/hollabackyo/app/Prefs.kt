package com.hollabackyo.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/**
 * A phone in a trusted-people list. [id] is its full 32-hex device id.
 * [pausedUntil] (unix seconds, 0 = not paused) is only known for phones that trust you.
 */
data class TrustedPhone(val id: String, val nick: String, val pausedUntil: Long = 0)

/** Everything this phone remembers. */
class Prefs(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("holla", Context.MODE_PRIVATE)

    /** Random 128-bit id this phone is known by (hex). Never changes. */
    val deviceId: String get() = stable(K_ID, 16)

    /** Proves to the relay that requests for [deviceId] really come from this phone. */
    val deviceSecret: String get() = stable(K_SECRET, 32)

    /** First 8 bytes of [deviceId]; what Bluetooth broadcasts. */
    val shortId: String get() = deviceId.substring(0, 16)

    var setupDone: Boolean
        get() = p.getBoolean("setup_done", false)
        set(v) = p.edit().putBoolean("setup_done", v).apply()

    var nickname: String
        get() = p.getString("nickname", null) ?: "My phone"
        set(v) = p.edit().putString("nickname", v.trim().take(24)).apply()

    var pinHash: String?
        get() = p.getString("pin_hash", null)
        set(v) = p.edit().putString("pin_hash", v).apply()

    var pinSalt: String?
        get() = p.getString("pin_salt", null)
        set(v) = p.edit().putString("pin_salt", v).apply()

    /** Let anyone nearby ring this phone without the PIN. */
    var openMode: Boolean
        get() = p.getBoolean("open_mode", false)
        set(v) = p.edit().putBoolean("open_mode", v).apply()

    /** Show this phone in other people's relay list (Bluetooth is always findable while the app runs). */
    var visibleOnRelay: Boolean
        get() = p.getBoolean("visible_relay", true)
        set(v) = p.edit().putBoolean("visible_relay", v).apply()

    var failCount: Int
        get() = p.getInt("fail_count", 0)
        set(v) = p.edit().putInt("fail_count", v).apply()

    /** Epoch millis. While in the future, nobody can ring this phone. */
    var lockedUntil: Long
        get() = p.getLong("locked_until", 0L)
        set(v) = p.edit().putLong("locked_until", v).apply()

    var relayUrl: String
        get() = p.getString("relay_url", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.DEFAULT_RELAY
        set(v) = p.edit().putString("relay_url", v.trim().trimEnd('/')).apply()

    /** Recent no-PIN rings, epoch millis, comma separated. For the open-mode rate limit. */
    var openRingTimes: String
        get() = p.getString("open_rings", "") ?: ""
        set(v) = p.edit().putString("open_rings", v).apply()

    /** Keep the small Bluetooth service running so nearby phones can ring this one without internet. */
    var bluetoothAlways: Boolean
        get() = p.getBoolean("bluetooth_always", true)
        set(v) = p.edit().putBoolean("bluetooth_always", v).apply()

    /** Firebase push token the relay uses to wake this phone. */
    var fcmToken: String?
        get() = p.getString("fcm_token", null)
        set(v) = p.edit().putString("fcm_token", v).apply()

    var lastReportAt: Long
        get() = p.getLong("last_report_at", 0L)
        set(v) = p.edit().putLong("last_report_at", v).apply()

    var lastReportLat: Double
        get() = Double.fromBits(p.getLong("last_report_lat", 0L))
        set(v) = p.edit().putLong("last_report_lat", v.toRawBits()).apply()

    var lastReportLon: Double
        get() = Double.fromBits(p.getLong("last_report_lon", 0L))
        set(v) = p.edit().putLong("last_report_lon", v.toRawBits()).apply()

    /** Phones this owner lets ring this phone from anywhere, with no PIN. */
    var trusted: List<TrustedPhone>
        get() = decode(p.getString("trusted", null))
        set(v) = p.edit().putString("trusted", encode(v)).apply()

    /** Phones that let this phone ring them from anywhere (from the relay; cached). */
    var trustedBy: List<TrustedPhone>
        get() = decode(p.getString("trusted_by", null))
        set(v) = p.edit().putString("trusted_by", encode(v)).apply()

    /** Whether the relay has the latest [trusted] list. */
    var trustSynced: Boolean
        get() = p.getBoolean("trust_synced", true)
        set(v) = p.edit().putBoolean("trust_synced", v).apply()

    /** Epoch millis. While in the future, rings from anywhere are paused (say, in a meeting). */
    var trustPausedUntil: Long
        get() = p.getLong("trust_paused_until", 0L)
        set(v) = p.edit().putLong("trust_paused_until", v).apply()

    val trustPaused: Boolean get() = trustPausedUntil > System.currentTimeMillis()

    /** Length of the last pause, used by the Quick Settings tile. */
    var lastPauseMinutes: Int
        get() = p.getInt("last_pause_minutes", 60)
        set(v) = p.edit().putInt("last_pause_minutes", v.coerceIn(5, 24 * 60)).apply()

    /** This phone's friend code from the relay, like "K7Q2-9XMA". */
    var friendCode: String?
        get() = p.getString("friend_code", null)
        set(v) = p.edit().putString("friend_code", v).apply()

    /** Last friends list from the relay (raw JSON), so the app opens instantly. */
    var friendsJson: String?
        get() = p.getString("friends_json", null)
        set(v) = p.edit().putString("friends_json", v).apply()

    /** Message history (JSON). */
    var messagesJson: String?
        get() = p.getString("messages_json", null)
        set(v) = p.edit().putString("messages_json", v).apply()

    /** When each chat was last opened: {"peerId": epochMillis}. */
    var lastReadJson: String?
        get() = p.getString("last_read_json", null)
        set(v) = p.edit().putString("last_read_json", v).apply()

    /** Recent trusted rings, epoch millis, comma separated. For a gentle rate limit. */
    var trustedRingTimes: String
        get() = p.getString("trusted_rings", "") ?: ""
        set(v) = p.edit().putString("trusted_rings", v).apply()

    val isLocked: Boolean get() = lockedUntil > System.currentTimeMillis()

    private fun decode(s: String?): List<TrustedPhone> = try {
        val a = JSONArray(s ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            TrustedPhone(o.getString("id"), o.optString("nick", "Phone"), o.optLong("pausedUntil", 0L))
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun encode(v: List<TrustedPhone>): String {
        val a = JSONArray()
        v.forEach { a.put(JSONObject().put("id", it.id).put("nick", it.nick).put("pausedUntil", it.pausedUntil)) }
        return a.toString()
    }

    private fun stable(key: String, bytes: Int): String = synchronized(LOCK) {
        p.getString(key, null) ?: newHex(bytes).also { p.edit().putString(key, it).commit() }
    }

    companion object {
        private const val K_ID = "device_id"
        private const val K_SECRET = "device_secret"
        private val LOCK = Any()
        private val random = SecureRandom()

        fun newHex(bytes: Int): String {
            val b = ByteArray(bytes)
            random.nextBytes(b)
            return b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }
}
