package com.hollabackyo.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import java.text.DateFormat
import java.util.Date

object Notifications {
    private const val CH_STATUS = "status"
    private const val CH_RING = "ring"
    private const val CH_ALERTS = "alerts"
    private const val CH_MSG = "messages"
    private const val CH_MSG_FULL = "messages_full"
    private const val CH_MSG_FULL_VIBE = "messages_full_vibe"
    private const val CH_FRIENDS = "friends"
    private const val ID_FRIENDS = 4
    const val ID_STATUS = 1
    const val ID_RING = 2
    private const val ID_LOCKED = 3

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    fun ensureChannels(ctx: Context) {
        val nm = nm(ctx) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CH_STATUS, "Ready to be rung", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while Holla Back Yo! is listening for ring requests"
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_RING, "Ringing", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Shown while someone is ringing this phone"
                // The app plays its own alarm sound.
                setSound(null, null)
                enableVibration(false)
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, "Alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Too many wrong PINs, and other things worth knowing"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_MSG, "Messages", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Messages friends send as a normal notification"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_MSG_FULL, "Full-screen messages", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Messages friends send full screen, silently"
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_MSG_FULL_VIBE, "Full-screen messages (buzz)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Messages friends send full screen with a buzz"
                setSound(null, null)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 250, 150, 250, 150, 500)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_FRIENDS, "Friend requests", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "New friend requests and acceptances"
            },
        )
    }

    private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx,
        0,
        Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** The persistent notification Android requires for the always-on service. */
    fun status(ctx: Context, text: String): Notification =
        NotificationCompat.Builder(ctx, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat_holla)
            .setContentTitle("Ready to be rung")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(ctx))
            .build()

    fun updateStatus(ctx: Context, text: String) {
        try {
            nm(ctx)?.notify(ID_STATUS, status(ctx, text))
        } catch (e: SecurityException) {
            // Notifications not allowed; the service keeps running anyway.
        }
    }

    fun ringing(ctx: Context, from: String, via: String): Notification {
        val stop = PendingIntent.getBroadcast(
            ctx,
            2,
            Intent(ctx, StopRingReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val screen = PendingIntent.getActivity(
            ctx,
            3,
            Intent(ctx, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(ctx, CH_RING)
            .setSmallIcon(R.drawable.ic_stat_holla)
            .setContentTitle("Holla! Your phone is being rung")
            .setContentText(Ringer.lastMessage.ifBlank { "$from · $via" })
            .setSubText(if (Ringer.lastMessage.isBlank()) null else from)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(screen)
            .setFullScreenIntent(screen, true)
            .addAction(0, "Stop", stop)
            .setDeleteIntent(stop)
            .build()
    }

    fun showRinging(ctx: Context, from: String, via: String) {
        try {
            nm(ctx)?.notify(ID_RING, ringing(ctx, from, via))
        } catch (e: SecurityException) {
        }
    }

    fun cancelRinging(ctx: Context) {
        nm(ctx)?.cancel(ID_RING)
    }

    private fun openChat(ctx: Context, peerId: String): PendingIntent = PendingIntent.getActivity(
        ctx,
        peerId.hashCode(),
        Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_FRIEND, peerId)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun openFriendsTab(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx,
        7,
        Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_FRIENDS, true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notifyId(m: Msg) = 1000 + (m.peerId.hashCode() and 0xffff)

    /** A message as a normal notification. */
    fun message(ctx: Context, m: Msg) {
        ensureChannels(ctx)
        val n = NotificationCompat.Builder(ctx, CH_MSG)
            .setSmallIcon(R.drawable.ic_stat_holla)
            .setContentTitle(m.peerNick)
            .setContentText(m.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(m.text))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openChat(ctx, m.peerId))
            .build()
        post(ctx, notifyId(m), n)
    }

    /** A message that takes over the screen (when locked or off), silently or with a buzz. */
    fun messageFull(ctx: Context, m: Msg, vibrate: Boolean) {
        ensureChannels(ctx)
        val screen = PendingIntent.getActivity(
            ctx,
            m.msgId.hashCode(),
            Intent(ctx, MessageActivity::class.java)
                .putExtra(MessageActivity.EXTRA_MSG_ID, m.msgId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, if (vibrate) CH_MSG_FULL_VIBE else CH_MSG_FULL)
            .setSmallIcon(R.drawable.ic_stat_holla)
            .setContentTitle(m.peerNick)
            .setContentText(m.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(m.text))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(screen)
            .setFullScreenIntent(screen, true)
            .build()
        post(ctx, notifyId(m), n)
    }

    fun cancelMessage(ctx: Context, m: Msg) {
        nm(ctx)?.cancel(notifyId(m))
    }

    fun friendRequest(ctx: Context, nick: String) {
        ensureChannels(ctx)
        val n = NotificationCompat.Builder(ctx, CH_FRIENDS)
            .setSmallIcon(R.drawable.ic_stat_holla)
            .setContentTitle("$nick wants to be friends")
            .setContentText("Tap to accept or decline.")
            .setAutoCancel(true)
            .setContentIntent(openFriendsTab(ctx))
            .build()
        post(ctx, ID_FRIENDS, n)
    }

    fun friendAccepted(ctx: Context, friend: Friend) {
        ensureChannels(ctx)
        val text = if (friend.mutual) "You can message each other now." else "You can send them messages now."
        val n = NotificationCompat.Builder(ctx, CH_FRIENDS)
            .setSmallIcon(R.drawable.ic_stat_holla)
            .setContentTitle("${friend.nick} accepted your request")
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openChat(ctx, friend.id))
            .build()
        post(ctx, ID_FRIENDS + 1 + (friend.id.hashCode() and 0xff), n)
    }

    private fun post(ctx: Context, id: Int, n: Notification) {
        try {
            nm(ctx)?.notify(id, n)
        } catch (e: SecurityException) {
        }
    }

    fun lockedOut(ctx: Context, untilMs: Long) {
        ensureChannels(ctx)
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(untilMs))
        val n = NotificationCompat.Builder(ctx, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_holla)
            .setContentTitle("Ringing locked until $time")
            .setContentText("Someone entered the wrong PIN ${Guard.MAX_TRIES} times. Tap to unlock early.")
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx))
            .build()
        try {
            nm(ctx)?.notify(ID_LOCKED, n)
        } catch (e: SecurityException) {
        }
    }

    fun cancelLockedOut(ctx: Context) {
        nm(ctx)?.cancel(ID_LOCKED)
    }
}
