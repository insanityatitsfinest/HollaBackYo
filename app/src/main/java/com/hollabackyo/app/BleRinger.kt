package com.hollabackyo.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Sends one ring request to a nearby phone over Bluetooth and returns its answer (a wire code). */
@SuppressLint("MissingPermission")
object BleRinger {
    private const val TIMEOUT_MS = 15_000L

    suspend fun ring(ctx: Context, device: BluetoothDevice, build: (maxLen: Int) -> ByteArray): String {
        if (!Perms.hasBluetoothScan(ctx) || !Perms.bluetoothOn(ctx)) return "NOBT"
        val first = attempt(ctx, device, build)
        // Android Bluetooth often fails the first connection; one retry clears most of those.
        return if (first == "NOCONNECT" || first == "TIMEOUT") attempt(ctx, device, build) else first
    }

    private suspend fun attempt(ctx: Context, device: BluetoothDevice, build: (Int) -> ByteArray): String {
        var gatt: BluetoothGatt? = null
        val result = withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine<String> { cont ->
                val done = AtomicBoolean(false)
                fun finish(code: String) {
                    if (done.compareAndSet(false, true) && cont.isActive) cont.resume(code)
                }

                val cb = object : BluetoothGattCallback() {
                    var mtu = 23

                    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            if (!g.requestMtu(64)) g.discoverServices()
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                            finish(if (status == BluetoothGatt.GATT_SUCCESS) "DISCONNECTED" else "NOCONNECT")
                        }
                    }

                    override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                        if (status == BluetoothGatt.GATT_SUCCESS) this.mtu = mtu
                        g.discoverServices()
                    }

                    override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                        val ch = g.getService(Proto.SERVICE)?.getCharacteristic(Proto.RING_CHAR)
                        if (status != BluetoothGatt.GATT_SUCCESS || ch == null) {
                            finish("NOSERVICE")
                            return
                        }
                        if (!write(g, ch, build(mtu - 3))) finish("WRITEFAIL")
                    }

                    override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            finish("WRITEFAIL")
                            return
                        }
                        val r = g.getService(Proto.SERVICE)?.getCharacteristic(Proto.RESULT_CHAR)
                        if (r == null || !g.readCharacteristic(r)) finish("READFAIL")
                    }

                    // Android 13+
                    override fun onCharacteristicRead(
                        g: BluetoothGatt,
                        ch: BluetoothGattCharacteristic,
                        value: ByteArray,
                        status: Int,
                    ) = gotResult(value, status)

                    // Android 12 and older
                    @Deprecated("Deprecated in Java")
                    @Suppress("DEPRECATION")
                    override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) =
                        gotResult(ch.value, status)

                    private fun gotResult(value: ByteArray?, status: Int) {
                        finish(if (status == BluetoothGatt.GATT_SUCCESS && value != null) String(value, Charsets.UTF_8) else "READFAIL")
                    }
                }

                gatt = try {
                    device.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
                } catch (e: Exception) {
                    null
                }
                if (gatt == null) finish("NOCONNECT")
            }
        } ?: "TIMEOUT"
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (e: Exception) {
        }
        return result
    }

    /** Reads a nearby phone's full id and name, to add it as a trusted phone without internet. */
    suspend fun identify(ctx: Context, device: BluetoothDevice): TrustedPhone? {
        if (!Perms.hasBluetoothScan(ctx) || !Perms.bluetoothOn(ctx)) return null
        var gatt: BluetoothGatt? = null
        val text = withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine<String?> { cont ->
                val done = AtomicBoolean(false)
                fun finish(v: String?) {
                    if (done.compareAndSet(false, true) && cont.isActive) cont.resume(v)
                }

                val cb = object : BluetoothGattCallback() {
                    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            g.discoverServices()
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                            finish(null)
                        }
                    }

                    override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                        val ch = g.getService(Proto.SERVICE)?.getCharacteristic(Proto.ID_CHAR)
                        if (status != BluetoothGatt.GATT_SUCCESS || ch == null || !g.readCharacteristic(ch)) finish(null)
                    }

                    override fun onCharacteristicRead(
                        g: BluetoothGatt,
                        ch: BluetoothGattCharacteristic,
                        value: ByteArray,
                        status: Int,
                    ) = got(value, status)

                    @Deprecated("Deprecated in Java")
                    @Suppress("DEPRECATION")
                    override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) =
                        got(ch.value, status)

                    private fun got(value: ByteArray?, status: Int) {
                        finish(if (status == BluetoothGatt.GATT_SUCCESS && value != null) String(value, Charsets.UTF_8) else null)
                    }
                }

                gatt = try {
                    device.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
                } catch (e: Exception) {
                    null
                }
                if (gatt == null) finish(null)
            }
        }
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (e: Exception) {
        }
        val parts = text?.split('|', limit = 2) ?: return null
        val id = parts[0]
        if (id.length != 32 || !id.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return TrustedPhone(id, parts.getOrNull(1)?.ifBlank { null } ?: "Phone")
    }

    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(ch, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ch.value = value
            g.writeCharacteristic(ch)
        }
}
