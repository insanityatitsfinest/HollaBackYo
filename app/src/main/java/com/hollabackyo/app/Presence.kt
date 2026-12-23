package com.hollabackyo.app

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Tells the relay roughly where this phone is, as cheaply as possible:
 * - "passive" location: only uses fixes the phone already got for other apps; never turns on GPS
 * - only reports after moving 250 m, or every 6 hours (batched by Android with other apps' work)
 * - also when the app is opened, and when settings or the push token change
 */
object Presence {
    private const val MOVE_M = 250f
    private const val MAX_AGE_MS = 6 * 3600_000L

    /** Blocking: call off the main thread. */
    fun report(ctx: Context, loc: Location? = null, force: Boolean = false) {
        val prefs = Prefs(ctx)
        val location = loc ?: lastKnown(ctx)
        if (!force && !due(prefs, location)) return
        try {
            Relay.presence(ctx, location?.latitude, location?.longitude)
            prefs.lastReportAt = System.currentTimeMillis()
            if (location != null) {
                prefs.lastReportLat = location.latitude
                prefs.lastReportLon = location.longitude
            }
        } catch (e: Exception) {
            // Offline: try again next time.
        }
    }

    fun reportAsync(ctx: Context, force: Boolean = false) {
        val app = ctx.applicationContext
        Thread { report(app, null, force) }.start()
    }

    /** Passive updates + the 6-hour check-in. Safe to call often. */
    fun setup(ctx: Context) {
        startPassive(ctx)
        schedule(ctx)
    }

    private fun due(prefs: Prefs, loc: Location?): Boolean {
        if (prefs.lastReportAt == 0L) return true
        if (System.currentTimeMillis() - prefs.lastReportAt > MAX_AGE_MS) return true
        if (loc == null) return false
        val previous = Location("previous").apply {
            latitude = prefs.lastReportLat
            longitude = prefs.lastReportLon
        }
        return previous.distanceTo(loc) > MOVE_M
    }

    @SuppressLint("MissingPermission")
    private fun lastKnown(ctx: Context): Location? {
        if (!Perms.hasLocation(ctx)) return null
        return try {
            Tasks.await(LocationServices.getFusedLocationProviderClient(ctx).lastLocation, 5, TimeUnit.SECONDS)
        } catch (e: Exception) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun startPassive(ctx: Context) {
        if (!Perms.hasLocation(ctx)) return
        try {
            val req = LocationRequest.Builder(Priority.PRIORITY_PASSIVE, 15 * 60_000L)
                .setMinUpdateDistanceMeters(MOVE_M)
                .build()
            LocationServices.getFusedLocationProviderClient(ctx).requestLocationUpdates(req, passiveIntent(ctx))
        } catch (e: Exception) {
        }
    }

    private fun passiveIntent(ctx: Context): PendingIntent {
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(
            ctx,
            10,
            Intent(ctx, LocationReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or mutable,
        )
    }

    private fun schedule(ctx: Context) {
        try {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                "holla-presence",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<PresenceWorker>(6, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
        } catch (e: Exception) {
        }
    }
}

/** Passive location fixes arrive here, even when the app isn't running. */
class LocationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val loc = LocationResult.extractResult(intent)?.lastLocation ?: return
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            try {
                Presence.report(app, loc)
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/** Every 6 hours: keep this phone listed on the relay with a fresh push token. */
class PresenceWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        withContext(Dispatchers.IO) { Presence.report(applicationContext, null, force = true) }
        return Result.success()
    }
}
