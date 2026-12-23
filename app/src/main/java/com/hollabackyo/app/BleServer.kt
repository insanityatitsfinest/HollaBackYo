package com.hollabackyo.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.ParcelUuid
import java.util.concurrent.ConcurrentHashMap

/**
 * Makes this phone findable over Bluetooth and accepts ring requests.
 * [onRing] gets the request and the sender's address and returns a wire code.
 */
@SuppressLint("MissingPermission")
class BleServer(
    private val ctx: Context,
    private val onRing: (Proto.RingReq, String) -> String,
) {
    private val manager = ctx.getSystemService(BluetoothManager::class.java)
    private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertising = false
    private val results = ConcurrentHashMap<String, ByteArray>()

    @Volatile var status: String = "Off"
        private set

    fun start() {
        if (!Perms.hasBluetoothServer(ctx)) {
            status = "Needs Nearby devices permission"
            return
        }
        val adapter = manager?.adapter
        if (adapter == null) {
            status = "No Bluetooth on this phone"
            return
        }
        if (!adapter.isEnabled) {
            status = "Bluetooth is off"
            return
        }
        try {
            if (server == null) openServer()
            startAdvertising()
        } catch (e: Exception) {
            status = "Bluetooth error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun stop() {
        stopAdvertising()
        try { server?.close() } catch (e: Exception) {}
        server = null
        results.clear()
        status = "Off"
    }

    /** Re-broadcast with the current nickname / open / locked flags. */
    fun refresh() {
        if (server == null) {
            start()
            return
        }
        stopAdvertising()
        try {
            startAdvertising()
        } catch (e: Exception) {
            status = "Bluetooth error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun openServer() {
        val s = manager?.openGattServer(ctx, callback) ?: throw IllegalStateException("couldn't open GATT server")
        val service = BluetoothGattService(Proto.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                Proto.RING_CHAR,
                BluetoothGattCharacteristic.PROPERTY_WRITE,
                BluetoothGattCharacteristic.PERMISSION_WRITE,
            ),
        )
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                Proto.ID_CHAR,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ,
            ),
        )
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                Proto.RESULT_CHAR,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ,
            ),
        )
        s.addService(service)
        server = s
    }

    private fun startAdvertising() {
        val adv = manager?.adapter?.bluetoothLeAdvertiser
        if (adv == null) {
            status = "This phone can't broadcast over Bluetooth"
            return
        }
        advertiser = adv
        val prefs = Prefs(ctx)
        var flags = 0
        if (prefs.openMode) flags = flags or Proto.FLAG_OPEN
        if (prefs.isLocked) flags = flags or Proto.FLAG_LOCKED

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(Proto.SERVICE))
            .build()
        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(Proto.MANUFACTURER_ID, Proto.advPayload(prefs.shortId, flags, prefs.nickname))
            .build()
        adv.startAdvertising(settings, data, scanResponse, advCallback)
    }

    private fun stopAdvertising() {
        if (!advertising && advertiser == null) return
        try { advertiser?.stopAdvertising(advCallback) } catch (e: Exception) {}
        advertising = false
    }

    private val advCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            advertising = true
            status = "Findable"
        }

        override fun onStartFailure(errorCode: Int) {
            advertising = errorCode == ADVERTISE_FAILED_ALREADY_STARTED
            status = when (errorCode) {
                ADVERTISE_FAILED_ALREADY_STARTED -> "Findable"
                ADVERTISE_FAILED_DATA_TOO_LARGE -> "Bluetooth error: name too long"
                ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "Bluetooth busy (too many apps broadcasting)"
                ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "This phone can't broadcast over Bluetooth"
                else -> "Bluetooth error $errorCode"
            }
        }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED) results.remove(device.address)
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            if (characteristic.uuid != Proto.RING_CHAR || preparedWrite || offset != 0 || value == null) {
                if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_WRITE_NOT_PERMITTED, 0, null)
                return
            }
            val code = try {
                val req = Proto.parseRing(value)
                if (req == null) Outcome.BAD else onRing(req, device.address)
            } catch (e: Exception) {
                Outcome.BAD
            }
            results[device.address] = code.toByteArray(Charsets.UTF_8)
            if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val v = when (characteristic.uuid) {
                Proto.RESULT_CHAR -> results[device.address] ?: "NONE".toByteArray(Charsets.UTF_8)
                Proto.ID_CHAR -> Prefs(ctx).let { "${it.deviceId}|${it.nickname}" }.toByteArray(Charsets.UTF_8)
                else -> {
                    respond(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, 0, null)
                    return
                }
            }
            val slice = if (offset < v.size) v.copyOfRange(offset, v.size) else ByteArray(0)
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
        }
    }

    private fun respond(device: BluetoothDevice, requestId: Int, status: Int, offset: Int, value: ByteArray?) {
        try {
            server?.sendResponse(device, requestId, status, offset, value)
        } catch (e: Exception) {
        }
    }
}
