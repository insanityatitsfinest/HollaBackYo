package com.hollabackyo.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * A friend, seen from this phone.
 * theyAllow* = what this phone may do to theirs. iAllow* = what they may do to this phone.
 */
data class Friend(
    val id: String,
    val nick: String,
    val theyAllowRing: Boolean,
    val theyAllowMsg: Boolean,
    val theyPausedUntil: Long,
    val iAllowRing: Boolean,
    val iAllowMsg: Boolean,
) {
    val canMessage get() = theyAllowMsg
    val canRing get() = theyAllowRing
    val mutual get() = theyAllowMsg && iAllowMsg

    val theyPaused: Boolean
        get() = theyPausedUntil == -1L || theyPausedUntil * 1000 > System.currentTimeMillis()

    val relation: String
        get() = when {
            mutual -> "Mutual"
            theyAllowMsg -> "You can message them"
            iAllowMsg || iAllowRing -> "Can message you"
            else -> "Friend"
        }
}

data class FriendRequest(val id: String, val nick: String, val created: Long)

data class FriendsState(
    val code: String? = null,
    val friends: List<Friend> = emptyList(),
    val requestsIn: List<FriendRequest> = emptyList(),
    val requestsOut: List<FriendRequest> = emptyList(),
)

/** Friends live on the relay; this keeps a cached copy and refreshes it. */
object Friends {
    private val _state = MutableStateFlow(FriendsState())
    val state: StateFlow<FriendsState> = _state
    @Volatile private var loaded = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val prefs = Prefs(ctx)
        prefs.friendsJson?.let { raw ->
            try {
                _state.value = parse(JSONObject(raw)).let { s -> if (s.code == null) s.copy(code = prefs.friendCode) else s }
            } catch (e: Exception) {
            }
        }
        if (_state.value.code == null && prefs.friendCode != null) _state.value = _state.value.copy(code = prefs.friendCode)
    }

    fun find(id: String): Friend? = _state.value.friends.firstOrNull { it.id == id }

    /** Blocking: fetch from the relay. Returns the new state (or the cached one when offline). */
    fun refresh(ctx: Context): FriendsState {
        load(ctx)
        val prefs = Prefs(ctx)
        return try {
            if (prefs.friendCode == null) Relay.me(ctx)?.let { prefs.friendCode = it }
            val raw = Relay.friendsRaw(ctx)
            prefs.friendsJson = raw.toString()
            val s = parse(raw).let { if (it.code == null) it.copy(code = prefs.friendCode) else it }
            if (s.code != null && s.code != prefs.friendCode) prefs.friendCode = s.code
            _state.value = s
            // Derived lists the ring checks use.
            prefs.trusted = s.friends.filter { it.iAllowRing }.map { TrustedPhone(it.id, it.nick) }
            prefs.trustedBy = s.friends.filter { it.theyAllowRing }.map { TrustedPhone(it.id, it.nick, it.theyPausedUntil) }
            s
        } catch (e: Exception) {
            _state.value
        }
    }

    fun refreshAsync(ctx: Context, then: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        Thread {
            refresh(app)
            then?.invoke()
        }.start()
    }

    private fun parse(o: JSONObject): FriendsState {
        val friends = o.optJSONArray("friends")?.let { arr ->
            (0 until arr.length()).map { i ->
                val f = arr.getJSONObject(i)
                val they = f.optJSONObject("theyAllow")
                val mine = f.optJSONObject("iAllow")
                Friend(
                    id = f.getString("id"),
                    nick = f.optString("nick", "Friend"),
                    theyAllowRing = they?.optBoolean("ring") == true,
                    theyAllowMsg = they?.optBoolean("msg") == true,
                    theyPausedUntil = they?.optLong("pausedUntil", 0L) ?: 0L,
                    iAllowRing = mine?.optBoolean("ring") == true,
                    iAllowMsg = mine?.optBoolean("msg") == true,
                )
            }
        } ?: emptyList()
        fun requests(key: String) = o.optJSONArray(key)?.let { arr ->
            (0 until arr.length()).map { i ->
                val r = arr.getJSONObject(i)
                FriendRequest(r.getString("id"), r.optString("nick", "Someone"), r.optLong("created"))
            }
        } ?: emptyList()
        return FriendsState(
            code = o.optString("code").takeIf { it.isNotBlank() && it != "null" },
            friends = friends.sortedBy { it.nick.lowercase() },
            requestsIn = requests("requestsIn"),
            requestsOut = requests("requestsOut"),
        )
    }
}

/** Lets notifications open a chat or a tab. */
object UiNav {
    val openFriend = MutableStateFlow<String?>(null)
    /** 0 Nearby, 1 Friends, 2 Me; consumed by the UI. */
    val tab = MutableStateFlow<Int?>(null)
}
