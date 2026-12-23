package com.hollabackyo.app

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.text.DateFormat
import java.util.Date

/**
 * Quick Settings tile: one tap pauses rings from anywhere (for the length you last picked,
 * 1 hour to start), another tap turns them back on. The pause always ends by itself.
 */
class AnywhereTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    override fun onClick() {
        super.onClick()
        val prefs = Prefs(this)
        if (prefs.trustPaused) {
            Trust.resume(this)
        } else {
            Trust.pause(this, System.currentTimeMillis() + prefs.lastPauseMinutes * 60_000L)
        }
        render()
    }

    private fun render() {
        val tile = qsTile ?: return
        val prefs = Prefs(this)
        val paused = prefs.trustPaused
        tile.state = if (paused) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.label = "Anywhere rings"
        val sub = if (paused) {
            "Paused till " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(prefs.trustPausedUntil))
        } else {
            "On"
        }
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = sub
        tile.contentDescription = "Rings from anywhere: $sub"
        tile.updateTile()
    }

    companion object {
        /** Ask Android to redraw the tile after a change made in the app. */
        fun refresh(ctx: Context) {
            try {
                requestListeningState(ctx, ComponentName(ctx, AnywhereTile::class.java))
            } catch (e: Exception) {
            }
        }
    }
}
