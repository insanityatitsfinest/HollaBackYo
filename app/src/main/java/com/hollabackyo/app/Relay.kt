package com.hollabackyo.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** HTTP calls to the relay. Run these off the main thread. */
object Relay {
    data class Near(
        val id: String,
        val nick: String,
        val open: Boolean,
        val locked: Boolean,
        val distance: String,
        val seenMin: Int,
    )

    data class Request(val mode: Guard.Mode, val pin: String, val fromNick: String, val fromId: String?, val text: String)

    class RelayError(val code: String, message: String) : IOException(message)

    /** Location is optional: without one, the relay just refreshes the flags and push token. */
    fun presence(ctx: Context, lat: Double?, lon: Double?) {
        val prefs = Prefs(ctx)
        val body = auth(prefs)
            .put("nick", prefs.nickname)
            .put("open", prefs.openMode)
            .put("locked", prefs.isLocked)
            .put("visible", prefs.visibleOnRelay)
        if (lat != null && lon != null) body.put("lat", lat).put("lon", lon)
        prefs.fcmToken?.let { body.put("fcm", it) }
        post(prefs, "/v1/presence", body)
    }

    /** After a wake-up push: collect the waiting request. Null if it already expired. */
    fun fetch(ctx: Context, reqId: String): Request? {
        val prefs = Prefs(ctx)
        val o = try {
            post(prefs, "/v1/fetch", auth(prefs).put("reqId", reqId))
        } catch (e: RelayError) {
            return null
        }
        if (!o.has("mode")) return null
        return Request(
            mode = modeOf(o.optString("mode")),
            pin = o.optString("pin"),
            fromNick = o.optString("fromNick", "Someone nearby"),
            fromId = o.optString("from").takeIf { it.length == 32 },
            text = o.optString("text"),
        )
    }

    // --- friends & messages ---

    /** This phone's friend code (created on first use). */
    fun me(ctx: Context): String? {
        val prefs = Prefs(ctx)
        return post(prefs, "/v1/me", auth(prefs).put("nick", prefs.nickname)).optString("code").takeIf { it.isNotBlank() && it != "null" }
    }

    fun friendsRaw(ctx: Context): JSONObject {
        val prefs = Prefs(ctx)
        return post(prefs, "/v1/friends", auth(prefs))
    }

    /** {ok, nick} or {error: NOCODE | SELF | ALREADY} */
    fun friendRequest(ctx: Context, code: String): JSONObject {
        val prefs = Prefs(ctx)
        return post(prefs, "/v1/friend-request", auth(prefs).put("code", code))
    }

    fun friendRespond(ctx: Context, from: String, accept: Boolean, mutual: Boolean, ring: Boolean) {
        val prefs = Prefs(ctx)
        post(
            prefs, "/v1/friend-respond",
            auth(prefs).put("from", from).put("accept", accept).put("mutual", mutual).put("ring", ring),
        )
    }

    /** What [friend] may do to this phone. */
    fun friendSet(ctx: Context, friend: String, ring: Boolean, msg: Boolean) {
        val prefs = Prefs(ctx)
        post(prefs, "/v1/friend-set", auth(prefs).put("friend", friend).put("ring", ring).put("msg", msg))
    }

    fun friendRemove(ctx: Context, friend: String) {
        val prefs = Prefs(ctx)
        post(prefs, "/v1/friend-remove", auth(prefs).put("friend", friend))
    }

    fun friendCancel(ctx: Context, to: String) {
        val prefs = Prefs(ctx)
        post(prefs, "/v1/friend-cancel", auth(prefs).put("to", to))
    }

    /** SENT, HELD (their phone is offline; kept 24 h), or a ring answer for style "ring". */
    fun send(ctx: Context, to: String, style: String, text: String): String {
        val prefs = Prefs(ctx)
        val body = auth(prefs).put("to", to).put("style", style).put("text", text)
        return post(prefs, "/v1/send", body, readTimeoutMs = 30_000).optString("result", Outcome.BAD)
    }

    fun messages(ctx: Context): List<Msg> {
        val prefs = Prefs(ctx)
        val arr = post(prefs, "/v1/messages", auth(prefs)).optJSONArray("messages") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val m = arr.getJSONObject(i)
            Msg(
                msgId = m.getString("msgId"),
                peerId = m.getString("from"),
                peerNick = m.optString("fromNick", "Friend"),
                outgoing = false,
                style = m.optString("style", MsgStyle.NOTIFY),
                text = m.optString("text"),
                at = m.optLong("at") * 1000,
            )
        }
    }

    fun ack(ctx: Context, ids: List<String>) {
        val prefs = Prefs(ctx)
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        post(prefs, "/v1/messages-ack", auth(prefs).put("ids", arr))
    }

    /** Pause rings from anywhere until [untilSec] (unix seconds; 0 = on). */
    fun pause(ctx: Context, untilSec: Long) {
        val prefs = Prefs(ctx)
        post(prefs, "/v1/pause", auth(prefs).put("pausedUntil", untilSec))
    }

    fun modeOf(s: String): Guard.Mode = when (s) {
        "open" -> Guard.Mode.OPEN
        "trusted" -> Guard.Mode.TRUSTED
        else -> Guard.Mode.PIN
    }

    private fun modeName(m: Guard.Mode) = when (m) {
        Guard.Mode.OPEN -> "open"
        Guard.Mode.TRUSTED -> "trusted"
        Guard.Mode.PIN -> "pin"
    }

    /** Uploads who this phone trusts, so the relay can pass their rings along from anywhere. */
    fun trust(ctx: Context) {
        val prefs = Prefs(ctx)
        val ids = JSONArray()
        prefs.trusted.forEach { ids.put(it.id) }
        val paused = if (prefs.trustPaused) prefs.trustPausedUntil / 1000 else 0L
        post(
            prefs, "/v1/trust",
            auth(prefs).put("nick", prefs.nickname).put("trusted", ids).put("pausedUntil", paused),
        )
    }

    /** Phones that trust this one. */
    fun trustedBy(ctx: Context): List<TrustedPhone> {
        val prefs = Prefs(ctx)
        val arr = post(prefs, "/v1/trusted-by", auth(prefs)).optJSONArray("phones") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val p = arr.getJSONObject(i)
            TrustedPhone(p.getString("id"), p.optString("nick", "Phone"), p.optLong("pausedUntil", 0L))
        }
    }

    fun reply(ctx: Context, reqId: String, code: String) {
        val prefs = Prefs(ctx)
        post(prefs, "/v1/reply", auth(prefs).put("reqId", reqId).put("result", code))
    }

    fun nearby(ctx: Context): List<Near> {
        val prefs = Prefs(ctx)
        val o = post(prefs, "/v1/nearby", auth(prefs))
        val err = o.optString("error")
        if (err == Outcome.NOLOCATION || err == Outcome.NEWPHONE) throw RelayError(err, Outcome.describe(err))
        val arr = o.optJSONArray("phones") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val p = arr.getJSONObject(i)
            Near(
                id = p.getString("id"),
                nick = p.optString("nick", "Phone"),
                open = p.optBoolean("open"),
                locked = p.optBoolean("locked"),
                distance = p.optString("distance"),
                seenMin = p.optInt("seenMin", 0),
            )
        }
    }

    /** Returns the target phone's wire code, or a relay code (OFFLINE, TOOFAR, ...). */
    fun ring(ctx: Context, to: String, mode: Guard.Mode, pin: String): String {
        val prefs = Prefs(ctx)
        val body = auth(prefs)
            .put("to", to)
            .put("mode", modeName(mode))
            .put("pin", if (mode == Guard.Mode.PIN) pin else "")
        // The relay waits up to 20 s for a sleeping phone to wake up and answer.
        return post(prefs, "/v1/ring", body, readTimeoutMs = 30_000).optString("result", Outcome.BAD)
    }

    private fun auth(prefs: Prefs) = JSONObject()
        .put("id", prefs.deviceId)
        .put("secret", prefs.deviceSecret)

    private fun post(prefs: Prefs, path: String, body: JSONObject, readTimeoutMs: Int = 15_000): JSONObject {
        val c = URL(prefs.relayUrl + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = readTimeoutMs
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("User-Agent", "HollaBackYo-Android/${BuildConfig.VERSION_NAME}")
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            val o = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
            // Ring answers like BAD come back with 400 but are still answers.
            if (o.has("result")) return o
            if (code == 401) throw RelayError("AUTH", "The relay didn't accept this phone")
            if (code == 429) throw RelayError(Outcome.LIMIT, "Relay is busy, try again in a minute")
            if (code !in 200..299) throw RelayError("HTTP$code", "Relay error $code")
            return o
        } finally {
            c.disconnect()
        }
    }

    fun friendly(e: Throwable): String = when (e) {
        is RelayError -> e.message ?: e.code
        is UnknownHostException -> "No internet connection"
        is SocketTimeoutException -> "Relay timed out"
        else -> e.message ?: e.javaClass.simpleName
    }
}

/**
 * Fallback only, used until Firebase push is set up: a connection kept open to the relay so
 * ring requests can reach this phone when nobody's in Bluetooth range. Costs more battery
 * than the push wake-up. Reconnects on its own.
 */
class RelayLink(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val onRing: (fromId: String?, fromNick: String, mode: Guard.Mode, pin: String, text: String) -> String,
    private val onEvent: (type: String) -> Unit = {},
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        // WebSocket pings keep the connection (and phone carrier NAT) alive.
        .pingInterval(3, TimeUnit.MINUTES)
        .build()

    private var socket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var backoffMs = 5_000L
    @Volatile private var wanted = false

    @Volatile var status: String = "Off"
        private set

    fun start() {
        wanted = true
        if (socket == null) connect()
    }

    fun stop() {
        wanted = false
        reconnectJob?.cancel()
        socket?.close(1000, "bye")
        socket = null
        status = "Off"
    }

    /** Drop and reopen, e.g. after the relay address changed. */
    fun restart() {
        stop()
        start()
    }

    private fun connect() {
        val prefs = Prefs(ctx)
        val url = prefs.relayUrl + "/v1/connect?id=" + URLEncoder.encode(prefs.deviceId, "UTF-8")
        val req = try {
            Request.Builder()
                .url(url)
                .header("X-Device-Secret", prefs.deviceSecret)
                .header("User-Agent", "HollaBackYo-Android/${BuildConfig.VERSION_NAME}")
                .build()
        } catch (e: IllegalArgumentException) {
            status = "Bad relay address"
            return
        }
        status = "Connecting…"
        socket = client.newWebSocket(req, listener)
    }

    private fun scheduleReconnect() {
        socket = null
        if (!wanted) return
        reconnectJob?.cancel()
        val wait = backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(5 * 60_000L)
        reconnectJob = scope.launch {
            delay(wait)
            if (wanted && socket == null) connect()
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            backoffMs = 5_000L
            status = "Connected"
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val m = try { JSONObject(text) } catch (e: Exception) { return }
            val type = m.optString("type")
            if (type == "msg" || type == "friend") {
                Thread { onEvent(type) }.start()
                return
            }
            if (type != "ring") return
            val reqId = m.optString("reqId")
            val mode = Relay.modeOf(m.optString("mode"))
            val fromId = m.optString("from").takeIf { it.length == 32 }
            val code = try {
                onRing(fromId, m.optString("fromNick", "Someone nearby"), mode, m.optString("pin"), m.optString("text"))
            } catch (e: Exception) {
                Outcome.BAD
            }
            webSocket.send(JSONObject().put("type", "ringResult").put("reqId", reqId).put("result", code).toString())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (webSocket !== socket) return
            status = "Disconnected"
            scheduleReconnect()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (webSocket !== socket) return
            status = when (response?.code) {
                401 -> "Relay didn't accept this phone"
                429 -> "Relay busy, retrying"
                else -> "Offline, retrying"
            }
            scheduleReconnect()
        }
    }
}
