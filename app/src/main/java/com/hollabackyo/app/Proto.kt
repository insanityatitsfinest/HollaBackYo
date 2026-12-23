package com.hollabackyo.app

import java.text.DateFormat
import java.util.Date
import java.util.UUID

/**
 * Bluetooth layout.
 *
 * Advertisement: our service UUID, so scanners can filter for Holla phones.
 * Scan response: manufacturer data (test company id 0xFFFF) =
 *   [8 bytes short id][1 byte flags][up to 16 bytes nickname, UTF-8]
 *
 * GATT service with two characteristics:
 *   RING (write):  [1 byte mode][8 bytes requester short id][1 byte pin length][pin ASCII][optional nickname]
 *   RESULT (read): the wire code for the last ring request from this connection (see [Outcome])
 */
object Proto {
    val SERVICE: UUID = UUID.fromString("5b7e1d40-6c2a-4f8e-9a31-0d4c2e8b7f10")
    val RING_CHAR: UUID = UUID.fromString("5b7e1d41-6c2a-4f8e-9a31-0d4c2e8b7f10")
    val RESULT_CHAR: UUID = UUID.fromString("5b7e1d42-6c2a-4f8e-9a31-0d4c2e8b7f10")
    /** Read: "<full device id>|<nickname>", used when adding a trusted phone over Bluetooth. */
    val ID_CHAR: UUID = UUID.fromString("5b7e1d43-6c2a-4f8e-9a31-0d4c2e8b7f10")
    const val MANUFACTURER_ID = 0xFFFF

    const val FLAG_OPEN = 1
    const val FLAG_LOCKED = 2
    const val MODE_PIN: Byte = 0
    const val MODE_OPEN: Byte = 1
    private const val NICK_BYTES = 16

    data class Adv(val shortId: String, val open: Boolean, val locked: Boolean, val nick: String)

    data class RingReq(val mode: Guard.Mode, val fromShortId: String, val pin: String, val nick: String)

    fun advPayload(shortId: String, flags: Int, nick: String): ByteArray =
        hexToBytes(shortId) + byteArrayOf(flags.toByte()) + truncUtf8(nick, NICK_BYTES)

    fun parseAdv(b: ByteArray?): Adv? {
        if (b == null || b.size < 9) return null
        val flags = b[8].toInt()
        val nick = if (b.size > 9) String(b, 9, b.size - 9, Charsets.UTF_8) else ""
        return Adv(
            shortId = bytesToHex(b.copyOfRange(0, 8)),
            open = flags and FLAG_OPEN != 0,
            locked = flags and FLAG_LOCKED != 0,
            nick = nick.ifBlank { "Phone" },
        )
    }

    /** [maxLen] is how many bytes the connection can carry in one write. */
    fun ringPayload(mode: Guard.Mode, fromShortId: String, pin: String, nick: String, maxLen: Int): ByteArray {
        val modeByte = if (mode == Guard.Mode.OPEN) MODE_OPEN else MODE_PIN
        val pinBytes = pin.toByteArray(Charsets.US_ASCII)
        val base = byteArrayOf(modeByte) + hexToBytes(fromShortId) + byteArrayOf(pinBytes.size.toByte()) + pinBytes
        val room = minOf(maxLen - base.size, NICK_BYTES)
        return if (room > 0) base + truncUtf8(nick, room) else base
    }

    fun parseRing(b: ByteArray): RingReq? {
        if (b.size < 10) return null
        val mode = when (b[0]) {
            MODE_OPEN -> Guard.Mode.OPEN
            MODE_PIN -> Guard.Mode.PIN
            else -> return null
        }
        val pinLen = b[9].toInt()
        if (pinLen < 0 || pinLen > Guard.PIN_MAX || b.size < 10 + pinLen) return null
        val pin = String(b, 10, pinLen, Charsets.US_ASCII)
        val nickStart = 10 + pinLen
        val nick = if (b.size > nickStart) String(b, nickStart, b.size - nickStart, Charsets.UTF_8) else ""
        return RingReq(mode, bytesToHex(b.copyOfRange(1, 9)), pin, nick)
    }

    /** Cuts [s] to at most [maxBytes] of UTF-8 without splitting a character. */
    fun truncUtf8(s: String, maxBytes: Int): ByteArray {
        val out = StringBuilder()
        var used = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val chunk = String(Character.toChars(cp))
            val size = chunk.toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            out.append(chunk)
            used += size
            i += Character.charCount(cp)
        }
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    fun bytesToHex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/** Answers a phone gives to a ring request, plus transport errors, and how to say them. */
object Outcome {
    const val OK = "OK"
    const val CLOSED = "CLOSED"
    const val NOPIN = "NOPIN"
    const val LIMIT = "LIMIT"
    const val BAD = "BAD"
    const val NOTTRUSTED = "NOTTRUSTED"

    // From the relay
    const val OFFLINE = "OFFLINE"
    const val NOREPLY = "NOREPLY"
    const val TOOFAR = "TOOFAR"
    const val NOLOCATION = "NOLOCATION"
    const val NEWPHONE = "NEWPHONE"

    // Bluetooth transport problems (worth retrying over the relay)
    val TRANSPORT = setOf("TIMEOUT", "NOCONNECT", "NOSERVICE", "WRITEFAIL", "READFAIL", "DISCONNECTED", "NOBT")

    fun wrong(left: Int) = "WRONG:$left"
    fun locked(untilMs: Long) = "LOCKED:${untilMs / 1000}"
    fun paused(untilMs: Long) = "PAUSED:${untilMs / 1000}"

    fun isTransportFailure(code: String) = code in TRANSPORT

    fun describe(code: String): String = when {
        code == OK -> "It's ringing!"
        code.startsWith("WRONG:") -> {
            val n = code.substringAfter(':').toIntOrNull() ?: 0
            "Wrong PIN. $n ${if (n == 1) "try" else "tries"} left before it locks for 30 minutes."
        }
        code.startsWith("LOCKED:") -> {
            val until = code.substringAfter(':').toLongOrNull()?.times(1000)
            val time = until?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) }
            "Locked after too many wrong PINs." + (time?.let { " Try again after $it." } ?: "")
        }
        code == CLOSED -> "This phone only rings with its owner's PIN."
        code == NOPIN -> "This phone hasn't set a PIN yet."
        code == NOTTRUSTED -> "That phone doesn't have you as a trusted person anymore."
        code == "NORING" -> "They allow messages, but not loud rings."
        code == "NOTFRIEND" -> "They haven't accepted you yet, or you're not friends anymore."
        code == "SENT" -> "Sent!"
        code == "HELD" -> "Their phone is offline. It'll arrive when it's back on (within 24 hours)."
        code.startsWith("PAUSED:") -> {
            val until = code.substringAfter(':').toLongOrNull()?.takeIf { it > 0 }?.times(1000)
            val time = until?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) }
            "They've paused rings from anywhere" + (time?.let { " until $it." } ?: " for now.")
        }
        code == LIMIT -> "It's been rung a lot just now. Wait a few minutes and try again."
        code == OFFLINE -> "That phone isn't connected to the relay right now."
        code == NOREPLY -> "That phone didn't answer in time. It may be asleep, so try again."
        code == TOOFAR -> "That phone isn't close enough to ring through the relay."
        code == NOLOCATION -> "Turn on location so the relay knows you're nearby."
        code == NEWPHONE -> "New phones can see and ring nearby strangers after their first hour. Friends and trusted people work right away."
        code == "NOBT" -> "Turn on Bluetooth and allow Nearby devices."
        code.startsWith("ERR:") -> code.substringAfter(':')
        isTransportFailure(code) -> "Couldn't reach that phone over Bluetooth."
        else -> "Something went wrong ($code)."
    }
}
