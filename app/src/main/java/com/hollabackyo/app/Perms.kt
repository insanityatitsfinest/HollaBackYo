package com.hollabackyo.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Permission checks and shortcuts into the right system settings pages. */
object Perms {
    private fun granted(ctx: Context, p: String) =
        ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    /** Android 12+: "Nearby devices". Older: Bluetooth needs no runtime permission to advertise. */
    fun bluetoothPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    /** Can this phone be found and rung over Bluetooth? */
    fun hasBluetoothServer(ctx: Context) =
        Build.VERSION.SDK_INT < 31 ||
            (granted(ctx, Manifest.permission.BLUETOOTH_ADVERTISE) && granted(ctx, Manifest.permission.BLUETOOTH_CONNECT))

    /** Can this phone look for and ring others over Bluetooth? */
    fun hasBluetoothScan(ctx: Context) =
        if (Build.VERSION.SDK_INT >= 31) {
            granted(ctx, Manifest.permission.BLUETOOTH_SCAN) && granted(ctx, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasAllBluetooth(ctx: Context) = hasBluetoothServer(ctx) && hasBluetoothScan(ctx)

    fun bluetoothOn(ctx: Context): Boolean = try {
        ctx.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
    } catch (e: Exception) {
        false
    }

    fun locationPermissions() = arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    )

    fun hasLocation(ctx: Context) =
        granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ||
            granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)

    /** "Allow all the time". Keeps the relay fallback working after a reboot. */
    fun hasBackgroundLocation(ctx: Context) =
        Build.VERSION.SDK_INT < 29 || granted(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    fun hasNotifications(ctx: Context) =
        Build.VERSION.SDK_INT < 33 || granted(ctx, Manifest.permission.POST_NOTIFICATIONS)

    /** Lets the ring lift Do Not Disturb for a moment. */
    fun hasDndAccess(ctx: Context): Boolean =
        ctx.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true

    /** Android 14+: lets the ring screen pop up over the lock screen. */
    fun hasFullScreen(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 34 ||
            ctx.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true

    fun batteryUnrestricted(ctx: Context): Boolean =
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .isIgnoringBatteryOptimizations(ctx.packageName)

    fun openAppSettings(ctx: Context): Boolean = launch(
        ctx,
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)),
    )

    fun openDndSettings(ctx: Context): Boolean =
        launch(ctx, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) || openAppSettings(ctx)

    fun openFullScreenSettings(ctx: Context): Boolean =
        (Build.VERSION.SDK_INT >= 34 &&
            launch(ctx, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${ctx.packageName}")))) ||
            openAppSettings(ctx)

    fun openBluetoothSettings(ctx: Context): Boolean =
        launch(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))

    @SuppressLint("BatteryLife")
    fun requestBatteryExemption(ctx: Context) {
        val asked = launch(
            ctx,
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")),
        )
        if (!asked) launch(ctx, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    fun launch(ctx: Context, intent: Intent): Boolean = try {
        if (ctx !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
        true
    } catch (e: Exception) {
        false
    }
}
