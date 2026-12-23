package com.hollabackyo.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Finds Holla phones in Bluetooth range. Only runs while the app is open. */
@SuppressLint("MissingPermission")
class BleScanner(private val ctx: Context) {
    data class Seen(
        val shortId: String,
        val nick: String,
        val open: Boolean,
        val locked: Boolean,
        val device: BluetoothDevice,
        val rssi: Int,
        val at: Long,
    )

    private val _seen = MutableStateFlow<Map<String, Seen>>(emptyMap())
    val seen: StateFlow<Map<String, Seen>> = _seen
    private var scanning = false

    /** Returns null when scanning started, or a reason it couldn't. */
    fun start(): String? {
        if (scanning) return null
        if (!Perms.hasBluetoothScan(ctx)) return "Allow Nearby devices to look for phones over Bluetooth."
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return "This phone has no Bluetooth."
        if (!adapter.isEnabled) return "Turn on Bluetooth to find phones right next to you."
        val scanner = adapter.bluetoothLeScanner ?: return "Bluetooth isn't ready yet."
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(Proto.SERVICE)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        return try {
            scanner.startScan(filters, settings, callback)
            scanning = true
            null
        } catch (e: Exception) {
            "Couldn't start Bluetooth scan: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun stop() {
        if (!scanning) return
        try {
            ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (e: Exception) {
        }
        scanning = false
    }

    /** Forget phones not heard from in a while. */
    fun prune(maxAgeMs: Long = 20_000) {
        val now = SystemClock.elapsedRealtime()
        val current = _seen.value
        val kept = current.filterValues { now - it.at < maxAgeMs }
        if (kept.size != current.size) _seen.value = kept
    }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { handle(it) }
        }
    }

    private fun handle(result: ScanResult) {
        // The name and id arrive in the scan response; skip until we have them.
        val adv = Proto.parseAdv(result.scanRecord?.getManufacturerSpecificData(Proto.MANUFACTURER_ID)) ?: return
        val entry = Seen(
            shortId = adv.shortId,
            nick = adv.nick,
            open = adv.open,
            locked = adv.locked,
            device = result.device,
            rssi = result.rssi,
            at = SystemClock.elapsedRealtime(),
        )
        _seen.value = _seen.value + (adv.shortId to entry)
    }
}
