package com.hollabackyo.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/** Starts listening again after a reboot or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        HollaService.start(context)
        Presence.setup(context)
    }
}

/** The Stop button on the ringing notification. */
class StopRingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Ringer.stop(context)
    }
}

/** Every 15 minutes: if the service should be running but Android killed it, bring it back. */
class WatchdogWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        HollaService.start(applicationContext)
        return Result.success()
    }
}
