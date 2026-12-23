package com.hollabackyo.app

import android.content.Context

/**
 * Trusted people are friends this phone lets ring it loudly from anywhere. Adding someone from
 * the nearby list makes them a friend who may ring and message this phone. The relay holds the
 * list; this phone keeps a copy and checks it again before ringing.
 */
object Trust {
    fun isTrusted(prefs: Prefs, idOrShortId: String): Boolean =
        idOrShortId.isNotEmpty() && prefs.trusted.any { it.id.startsWith(idOrShortId) }

    /** Safe to call from the UI: lets [phone] ring and message this phone, in the background. */
    fun add(ctx: Context, phone: TrustedPhone) {
        val app = ctx.applicationContext
        val prefs = Prefs(app)
        if (phone.id == prefs.deviceId) return
        prefs.trusted = prefs.trusted.filter { it.id != phone.id } + phone
        Thread { addBlocking(app, phone) }.start()
    }

    /** Safe to call from the UI: stops [id] ringing this phone (they can still message, if allowed). */
    fun remove(ctx: Context, id: String) {
        val app = ctx.applicationContext
        val prefs = Prefs(app)
        prefs.trusted = prefs.trusted.filter { it.id != id }
        Thread {
            try {
                val canMessage = Friends.find(id)?.iAllowMsg ?: false
                Relay.friendSet(app, id, ring = false, msg = canMessage)
                Friends.refresh(app)
            } catch (e: Exception) {
            }
        }.start()
    }

    /** Blocking: phones that let this one ring them (from the relay; cached when offline). */
    fun refreshTrustedBy(ctx: Context): List<TrustedPhone> {
        Friends.refresh(ctx)
        return Prefs(ctx).trustedBy
    }

    /** Older screens call this after a change; friends now live on the relay, so just refresh. */
    fun syncAsync(ctx: Context) {
        Friends.refreshAsync(ctx)
    }

    /** Blocking. Lets [phone] ring and message this phone. */
    fun addBlocking(ctx: Context, phone: TrustedPhone): Boolean {
        val prefs = Prefs(ctx)
        if (phone.id == prefs.deviceId) return false
        return try {
            Relay.friendSet(ctx, phone.id, ring = true, msg = true)
            Friends.refresh(ctx)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Blocking. Unfriend, both directions. */
    fun removeFriendBlocking(ctx: Context, id: String): Boolean = try {
        Relay.friendRemove(ctx, id)
        Friends.refresh(ctx)
        Inbox.forgetPeer(ctx, id)
        true
    } catch (e: Exception) {
        false
    }

    /** Temporarily stop rings from anywhere, until [untilMs]. Turns back on by itself. */
    fun pause(ctx: Context, untilMs: Long) {
        val prefs = Prefs(ctx)
        val minutes = ((untilMs - System.currentTimeMillis()) / 60_000L).toInt()
        prefs.trustPausedUntil = untilMs
        prefs.lastPauseMinutes = minutes
        sendPause(ctx, untilMs / 1000)
        AnywhereTile.refresh(ctx)
    }

    fun resume(ctx: Context) {
        Prefs(ctx).trustPausedUntil = 0L
        sendPause(ctx, 0L)
        AnywhereTile.refresh(ctx)
    }

    private fun sendPause(ctx: Context, untilSec: Long) {
        val app = ctx.applicationContext
        Thread {
            try {
                Relay.pause(app, untilSec)
            } catch (e: Exception) {
            }
        }.start()
    }
}
