package com.hollabackyo.app

import android.app.Application
import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * The "wake on LAN" part. Every Android phone already keeps one connection open to Google for
 * all apps' notifications. The relay sends a high-priority push through it only when someone
 * rings this phone, so the app can sleep the rest of the time.
 *
 * The push only says "request <id> is waiting". The phone then fetches the request (with the
 * PIN) from the relay itself, so Google never sees PINs.
 */
object Push {
    val configured: Boolean
        get() = BuildConfig.FB_APP_ID.isNotEmpty() &&
            BuildConfig.FB_API_KEY.isNotEmpty() &&
            BuildConfig.FB_PROJECT_ID.isNotEmpty()

    fun init(ctx: Context) {
        if (!configured) return
        try {
            if (FirebaseApp.getApps(ctx).isEmpty()) {
                FirebaseApp.initializeApp(
                    ctx,
                    FirebaseOptions.Builder()
                        .setApplicationId(BuildConfig.FB_APP_ID)
                        .setApiKey(BuildConfig.FB_API_KEY)
                        .setProjectId(BuildConfig.FB_PROJECT_ID)
                        .setGcmSenderId(BuildConfig.FB_SENDER_ID)
                        .build(),
                )
            }
        } catch (e: Exception) {
        }
    }

    /** Makes sure the relay has this phone's current push token. */
    fun refreshToken(ctx: Context) {
        if (!configured) return
        val app = ctx.applicationContext
        try {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                if (!token.isNullOrBlank() && token != Prefs(app).fcmToken) {
                    Prefs(app).fcmToken = token
                    Presence.reportAsync(app, force = true)
                }
            }
        } catch (e: Exception) {
        }
    }

    /** Woken by a push: collect the request from the relay, check it, ring if allowed, answer. */
    fun answer(ctx: Context, reqId: String) {
        val req = try {
            Relay.fetch(ctx, reqId)
        } catch (e: Exception) {
            null
        } ?: return
        // A friend we haven't heard about yet (just accepted): refresh before deciding.
        if (req.mode == Guard.Mode.TRUSTED && req.fromId != null && Prefs(ctx).trusted.none { it.id == req.fromId }) {
            Friends.refresh(ctx)
        }
        val code = Guard.check(ctx, req.mode, req.pin, req.fromId)
        if (code == Outcome.OK) {
            if (req.mode == Guard.Mode.TRUSTED) {
                val nick = Friends.find(req.fromId ?: "")?.nick ?: req.fromNick
                Ringer.start(ctx, nick, "from anywhere", message = req.text)
                if (req.text.isNotBlank() && req.fromId != null) {
                    Inbox.add(
                        ctx,
                        Msg("ring-" + Prefs.newHex(8), req.fromId, nick, false, MsgStyle.RING, req.text, System.currentTimeMillis()),
                    )
                }
            } else {
                Ringer.start(ctx, req.fromNick, "through the relay")
            }
        }
        try {
            Relay.reply(ctx, reqId, code)
        } catch (e: Exception) {
        }
    }
}

/** Something changed with friends: refresh, and tell the user about new requests and acceptances. */
fun friendEvent(ctx: Context) {
    Friends.load(ctx)
    val before = Friends.state.value
    val after = Friends.refresh(ctx)
    after.requestsIn.filter { r -> before.requestsIn.none { it.id == r.id } }.forEach {
        Notifications.friendRequest(ctx, it.nick)
    }
    after.friends.filter { f ->
        f.theyAllowMsg && before.friends.none { it.id == f.id && it.theyAllowMsg } &&
            before.requestsOut.any { it.id == f.id }
    }.forEach { Notifications.friendAccepted(ctx, it) }
}

class HollaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Push.init(this)
        Friends.load(this)
        Inbox.load(this)
    }
}

/** Receives the wake-up pushes. Runs on a background thread. */
class HollaMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        Prefs(this).fcmToken = token
        Presence.report(this, force = true)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val data = message.data
        when (data["type"]) {
            "ring" -> data["reqId"]?.let { Push.answer(this, it) }
            "msg" -> Inbox.fetch(this)
            "friend" -> friendEvent(this)
        }
    }
}
