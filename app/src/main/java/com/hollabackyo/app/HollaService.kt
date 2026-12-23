package com.hollabackyo.app

import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * The small always-on service that keeps this phone findable and ringable over Bluetooth.
 *
 * Battery: it sets no timers that wake the phone. The Bluetooth chip itself sends the
 * broadcast once a second and wakes the app only when another phone connects to ring it.
 * Rings from farther away come in by push (see [Push]), not through this service.
 *
 * Until Firebase push is set up, it also holds the fallback relay connection.
 */
class HollaService : Service() {

    data class Status(
        val running: Boolean = false,
        val bluetooth: String = "Off",
        val relay: String? = null,
    )

    companion object {
        private const val ACTION_REFRESH = "com.hollabackyo.app.REFRESH"
        private const val ACTION_RELAY_CHANGED = "com.hollabackyo.app.RELAY_CHANGED"
        private const val WATCHDOG = "holla-watchdog"

        private val _status = MutableStateFlow(Status())
        val status: StateFlow<Status> = _status

        @Volatile var running = false
            private set

        fun start(ctx: Context) {
            val prefs = Prefs(ctx)
            if (!prefs.setupDone || !prefs.bluetoothAlways) return
            send(ctx, Intent(ctx, HollaService::class.java))
            scheduleWatchdog(ctx)
        }

        /** Battery saver: stop the service. The phone stays ringable through the relay by push. */
        fun stop(ctx: Context) {
            try { WorkManager.getInstance(ctx).cancelUniqueWork(WATCHDOG) } catch (e: Exception) {}
            ctx.stopService(Intent(ctx, HollaService::class.java))
        }

        /** Nickname, PIN lock, open mode or visibility changed: update what we broadcast and report. */
        fun refresh(ctx: Context) {
            if (running) send(ctx, Intent(ctx, HollaService::class.java).setAction(ACTION_REFRESH))
            Presence.reportAsync(ctx, force = true)
        }

        fun relayChanged(ctx: Context) {
            if (running) send(ctx, Intent(ctx, HollaService::class.java).setAction(ACTION_RELAY_CHANGED))
            Presence.reportAsync(ctx, force = true)
        }

        private fun send(ctx: Context, intent: Intent) {
            try {
                ContextCompat.startForegroundService(ctx, intent)
            } catch (e: Exception) {
                // Android wouldn't let us start from the background right now; the watchdog retries.
            }
        }

        private fun scheduleWatchdog(ctx: Context) {
            try {
                WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                    WATCHDOG,
                    ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<WatchdogWorker>(6, TimeUnit.HOURS).build(),
                )
            } catch (e: Exception) {
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var ble: BleServer
    private var relay: RelayLink? = null
    private var started = false

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> ble.start()
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> ble.stop()
            }
            publishStatus()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
        ble = BleServer(this) { req, _ ->
            val who = req.nick.ifBlank { "A phone nearby" }
            handleRing(req.mode, req.pin, who, "over Bluetooth", null, "")
        }
        if (!Push.configured) {
            relay = RelayLink(
                this,
                scope,
                onRing = { fromId, fromNick, mode, pin, text ->
                    val trusted = mode == Guard.Mode.TRUSTED
                    val who = if (trusted) Friends.find(fromId ?: "")?.nick ?: fromNick else fromNick
                    handleRing(mode, pin, who, if (trusted) "from anywhere" else "through the relay", fromId, text)
                },
                onEvent = { type ->
                    when (type) {
                        "msg" -> Inbox.fetch(this)
                        "friend" -> friendEvent(this)
                    }
                },
            )
        }
        ContextCompat.registerReceiver(
            this,
            bluetoothReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always enter the foreground first: Android requires it after startForegroundService().
        if (!enterForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (!started) {
            started = true
            ble.start()
            relay?.start()
            // Keeps the status line current while the screen is on. Doesn't wake the phone.
            scope.launch {
                while (isActive) {
                    publishStatus()
                    delay(10_000)
                }
            }
        } else {
            when (intent?.action) {
                ACTION_REFRESH -> ble.refresh()
                ACTION_RELAY_CHANGED -> relay?.restart()
                else -> {
                    // Started again (e.g. permissions just granted): retry whatever isn't up.
                    if (ble.status != "Findable") ble.start()
                    relay?.start()
                }
            }
        }
        publishStatus()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        try { unregisterReceiver(bluetoothReceiver) } catch (e: Exception) {}
        if (::ble.isInitialized) ble.stop()
        relay?.stop()
        scope.cancel()
        _status.value = Status()
        super.onDestroy()
    }

    /** Check the request, and ring if it's allowed. */
    private fun handleRing(mode: Guard.Mode, pin: String, from: String, via: String, fromId: String?, text: String): String {
        if (mode == Guard.Mode.TRUSTED && fromId != null && Prefs(this).trusted.none { it.id == fromId }) Friends.refresh(this)
        val code = Guard.check(this, mode, pin, fromId)
        if (code == Outcome.OK) Ringer.start(this, from, via, message = text)
        return code
    }

    private fun enterForeground(): Boolean {
        // "connected device" is always allowed (CHANGE_NETWORK_STATE is in the manifest).
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        return try {
            ServiceCompat.startForeground(this, Notifications.ID_STATUS, Notifications.status(this, statusLine()), type)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun statusLine(): String {
        val s = _status.value
        return "Bluetooth: ${s.bluetooth}" + (s.relay?.let { " · Relay: $it" } ?: " · Relay: wakes by push")
    }

    private fun publishStatus() {
        if (!::ble.isInitialized) return
        val s = Status(running = running, bluetooth = ble.status, relay = relay?.status)
        if (s != _status.value) {
            _status.value = s
            if (running) Notifications.updateStatus(this, statusLine())
        }
    }
}
