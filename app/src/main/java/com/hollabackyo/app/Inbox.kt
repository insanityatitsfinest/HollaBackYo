package com.hollabackyo.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One message in a chat. [at] is epoch millis. [status] is the send result for outgoing ones. */
data class Msg(
    val msgId: String,
    val peerId: String,
    val peerNick: String,
    val outgoing: Boolean,
    val style: String,
    val text: String,
    val at: Long,
    val status: String = "",
)

object MsgStyle {
    const val RING = "ring"
    const val FULL = "full"
    const val FULL_VIBE = "fullvibe"
    const val NOTIFY = "notify"

    fun label(style: String) = when (style) {
        RING -> "Ring"
        FULL -> "Full screen"
        FULL_VIBE -> "Full screen + buzz"
        else -> "Notification"
    }
}

/** Message history on this phone, plus collecting and showing new messages. */
object Inbox {
    private const val MAX = 300
    private val _messages = MutableStateFlow<List<Msg>>(emptyList())
    val messages: StateFlow<List<Msg>> = _messages
    private val _lastRead = MutableStateFlow<Map<String, Long>>(emptyMap())
    val lastRead: StateFlow<Map<String, Long>> = _lastRead
    @Volatile private var loaded = false

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val prefs = Prefs(ctx)
        _messages.value = try {
            val a = JSONArray(prefs.messagesJson ?: "[]")
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Msg(
                    msgId = o.getString("msgId"),
                    peerId = o.getString("peerId"),
                    peerNick = o.optString("peerNick", "Friend"),
                    outgoing = o.optBoolean("outgoing"),
                    style = o.optString("style", MsgStyle.NOTIFY),
                    text = o.optString("text"),
                    at = o.optLong("at"),
                    status = o.optString("status"),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
        _lastRead.value = try {
            val o = JSONObject(prefs.lastReadJson ?: "{}")
            o.keys().asSequence().associateWith { o.getLong(it) }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun forPeer(peerId: String): List<Msg> = _messages.value.filter { it.peerId == peerId }

    fun find(msgId: String): Msg? = _messages.value.firstOrNull { it.msgId == msgId }

    fun unread(peerId: String): Int {
        val since = _lastRead.value[peerId] ?: 0L
        return _messages.value.count { it.peerId == peerId && !it.outgoing && it.at > since }
    }

    fun totalUnread(): Int = _messages.value.map { it.peerId }.distinct().sumOf { unread(it) }

    @Synchronized
    fun markRead(ctx: Context, peerId: String) {
        load(ctx)
        val map = _lastRead.value + (peerId to System.currentTimeMillis())
        _lastRead.value = map
        val o = JSONObject()
        map.forEach { (k, v) -> o.put(k, v) }
        Prefs(ctx).lastReadJson = o.toString()
    }

    @Synchronized
    fun add(ctx: Context, m: Msg) {
        load(ctx)
        if (_messages.value.any { it.msgId == m.msgId }) return
        val list = (_messages.value + m).sortedBy { it.at }.takeLast(MAX)
        _messages.value = list
        save(ctx, list)
    }

    @Synchronized
    fun forgetPeer(ctx: Context, peerId: String) {
        load(ctx)
        val list = _messages.value.filter { it.peerId != peerId }
        _messages.value = list
        save(ctx, list)
    }

    private fun save(ctx: Context, list: List<Msg>) {
        val a = JSONArray()
        list.forEach {
            a.put(
                JSONObject()
                    .put("msgId", it.msgId)
                    .put("peerId", it.peerId)
                    .put("peerNick", it.peerNick)
                    .put("outgoing", it.outgoing)
                    .put("style", it.style)
                    .put("text", it.text)
                    .put("at", it.at)
                    .put("status", it.status),
            )
        }
        Prefs(ctx).messagesJson = a.toString()
    }

    /** Blocking: collect messages waiting on the relay, show them, and tell the relay they arrived. */
    fun fetch(ctx: Context) {
        load(ctx)
        val waiting = try {
            Relay.messages(ctx)
        } catch (e: Exception) {
            return
        }
        if (waiting.isEmpty()) return
        // Make sure we know about new friends before deciding what to show.
        if (waiting.any { m -> Friends.find(m.peerId) == null }) Friends.refresh(ctx)
        for (m in waiting) {
            if (find(m.msgId) != null) continue
            add(ctx, m)
            show(ctx, m)
        }
        try {
            Relay.ack(ctx, waiting.map { it.msgId })
        } catch (e: Exception) {
        }
    }

    /** Shows a received message the way the sender chose. Full-screen turns into a quiet notification while paused. */
    fun show(ctx: Context, m: Msg) {
        val paused = Prefs(ctx).trustPaused
        when (m.style) {
            MsgStyle.FULL -> if (paused) Notifications.message(ctx, m) else Notifications.messageFull(ctx, m, vibrate = false)
            MsgStyle.FULL_VIBE -> if (paused) Notifications.message(ctx, m) else Notifications.messageFull(ctx, m, vibrate = true)
            else -> Notifications.message(ctx, m)
        }
    }

    /** Blocking: send a message and record it. Returns the relay's answer code. */
    fun send(ctx: Context, friend: Friend, style: String, text: String): String {
        val code = try {
            Relay.send(ctx, friend.id, style, text)
        } catch (e: Exception) {
            "ERR:" + Relay.friendly(e)
        }
        val delivered = code == "SENT" || code == "HELD" || code == Outcome.OK
        if (delivered || style != MsgStyle.RING) {
            add(
                ctx,
                Msg(
                    msgId = "out-" + Prefs.newHex(8),
                    peerId = friend.id,
                    peerNick = friend.nick,
                    outgoing = true,
                    style = style,
                    text = text,
                    at = System.currentTimeMillis(),
                    status = code,
                ),
            )
        }
        return code
    }
}
