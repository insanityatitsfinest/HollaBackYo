package com.hollabackyo.app.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.hollabackyo.app.Guard
import com.hollabackyo.app.HollaService
import com.hollabackyo.app.Perms
import com.hollabackyo.app.Prefs
import com.hollabackyo.app.UiNav
import com.hollabackyo.app.Inbox
import com.hollabackyo.app.Friends
import com.hollabackyo.app.Push
import com.hollabackyo.app.Trust
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/** Bumped when the app comes back to the front, so permission rows re-check themselves. */
object UiTick {
    val tick = mutableIntStateOf(0)
    fun bump() {
        tick.intValue++
    }
}

private enum class Screen { Setup, Nearby, Friends, Settings }

@Composable
fun AppRoot() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    var screen by rememberSaveable { mutableStateOf(if (prefs.setupDone) Screen.Nearby else Screen.Setup) }
    val requestedTab by UiNav.tab.collectAsState()
    val openFriend by UiNav.openFriend.collectAsState()
    val friends by Friends.state.collectAsState()
    val messages by Inbox.messages.collectAsState()
    val lastRead by Inbox.lastRead.collectAsState()

    // Notifications can ask for the Friends tab.
    LaunchedEffect(requestedTab) {
        if (requestedTab != null && screen != Screen.Setup) {
            screen = when (requestedTab) {
                1 -> Screen.Friends
                2 -> Screen.Settings
                else -> Screen.Nearby
            }
            UiNav.tab.value = null
        }
    }
    val friendsBadge = remember(friends, messages, lastRead) { friends.requestsIn.size + Inbox.totalUnread() }

    val chatWith = openFriend
    if (chatWith != null && screen != Screen.Setup) {
        BackHandler { UiNav.openFriend.value = null }
        FriendScreen(chatWith, onBack = { UiNav.openFriend.value = null })
        return
    }

    val navBar: @Composable () -> Unit = {
        PillNavBar(
            selected = when (screen) {
                Screen.Friends -> NavTab.Friends
                Screen.Settings -> NavTab.Settings
                else -> NavTab.Nearby
            },
            onSelect = { tab ->
                screen = when (tab) {
                    NavTab.Friends -> Screen.Friends
                    NavTab.Settings -> Screen.Settings
                    NavTab.Nearby -> Screen.Nearby
                }
            },
            badges = mapOf(NavTab.Friends to friendsBadge),
        )
    }
    when (screen) {
        Screen.Setup -> SetupScreen(onDone = { screen = Screen.Nearby })
        Screen.Nearby -> NearbyScreen(onSettings = { screen = Screen.Settings }, bottomBar = navBar)
        Screen.Friends -> {
            BackHandler { screen = Screen.Nearby }
            FriendsScreen(bottomBar = navBar)
        }
        Screen.Settings -> {
            BackHandler { screen = Screen.Nearby }
            SettingsScreen(bottomBar = navBar)
        }
    }
}

fun bluetoothLine(prefs: Prefs, s: HollaService.Status): String = when {
    !prefs.bluetoothAlways -> "Off (battery saver)"
    s.running -> s.bluetooth
    else -> "Not running"
}

fun relayLine(prefs: Prefs, s: HollaService.Status): String = when {
    Push.configured -> if (prefs.fcmToken != null) "Wakes by push" else "Setting up push…"
    else -> s.relay ?: "Off"
}

@Composable
fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
fun PinField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    PillTextField(
        value = value,
        onValueChange = { v -> onChange(v.filter { it.isDigit() }.take(Guard.PIN_MAX)) },
        label = label,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = modifier,
    )
}

@Composable
fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun Tag(text: String, color: Color = MaterialTheme.colorScheme.secondaryContainer) {
    Surface(shape = PillShape, color = color) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun PermissionRow(title: String, detail: String, granted: Boolean, optional: Boolean = false, onAllow: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title + if (optional) " (optional)" else "",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        if (granted) {
            Surface(shape = PillShape, color = MaterialTheme.colorScheme.tertiaryContainer) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 10.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
                ) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "Allowed",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        } else {
            FilledTonalButton(onClick = onAllow) { Text("Allow") }
        }
    }
}

private data class PermState(
    val bluetooth: Boolean,
    val bluetoothOn: Boolean,
    val location: Boolean,
    val backgroundLocation: Boolean,
    val notifications: Boolean,
    val dnd: Boolean,
    val battery: Boolean,
    val fullScreen: Boolean,
)

/** Everything the app needs, each with an Allow button. Used in setup and settings. */
@Composable
fun PermissionsPanel() {
    val ctx = LocalContext.current
    val tick = UiTick.tick.intValue
    val s = remember(tick) {
        PermState(
            bluetooth = Perms.hasAllBluetooth(ctx),
            bluetoothOn = Perms.bluetoothOn(ctx),
            location = Perms.hasLocation(ctx),
            backgroundLocation = Perms.hasBackgroundLocation(ctx),
            notifications = Perms.hasNotifications(ctx),
            dnd = Perms.hasDndAccess(ctx),
            battery = Perms.batteryUnrestricted(ctx),
            fullScreen = Perms.hasFullScreen(ctx),
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        UiTick.bump()
        HollaService.start(ctx)
    }

    Column {
        PermissionRow(
            "Nearby devices",
            "Lets phones find each other and ring over Bluetooth.",
            s.bluetooth,
        ) { launcher.launch(Perms.bluetoothPermissions()) }
        if (s.bluetooth && !s.bluetoothOn) {
            PermissionRow("Turn on Bluetooth", "Bluetooth is off, so phones right next to you can't reach this one.", false) {
                Perms.openBluetoothSettings(ctx)
            }
        }
        PermissionRow(
            "Location",
            "For the relay, so phones beyond Bluetooth range can find each other. Only a rough location (about 100 m) is sent, and only after moving. It never runs GPS in the background.",
            s.location,
        ) { launcher.launch(Perms.locationPermissions()) }
        if (Build.VERSION.SDK_INT >= 29 && s.location) {
            PermissionRow(
                "Location all the time",
                "Keeps this phone's spot on the relay current without opening the app, using locations the phone already has. Pick \"Allow all the time\".",
                s.backgroundLocation,
                optional = true,
            ) { launcher.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            PermissionRow("Notifications", "Shows the Stop button when this phone rings.", s.notifications) {
                launcher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            }
        }
        PermissionRow(
            "Run in the background",
            "Lets the Bluetooth service keep running. The app still sleeps; this just stops Android from shutting it down.",
            s.battery,
        ) { Perms.requestBatteryExemption(ctx) }
        PermissionRow(
            "Ring through Do Not Disturb",
            "Silent and vibrate are already covered. This also lets it ring when Do Not Disturb is on.",
            s.dnd,
            optional = true,
        ) { Perms.openDndSettings(ctx) }
        if (Build.VERSION.SDK_INT >= 34) {
            PermissionRow(
                "Full-screen ring alert",
                "Shows a big Stop button over the lock screen while ringing.",
                s.fullScreen,
                optional = true,
            ) { Perms.openFullScreenSettings(ctx) }
        }
        TextButton(onClick = { Perms.openAppSettings(ctx) }) {
            Text("A button does nothing? Open app settings")
        }
    }
}

private fun shortTime(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

private fun durationText(ms: Long): String {
    val m = (ms / 60_000L).toInt().coerceAtLeast(1)
    val h = m / 60
    val r = m % 60
    return when {
        h == 0 -> "$m min"
        r == 0 -> "$h h"
        else -> "$h h $r min"
    }
}

/** Next time the clock shows [hour]:[minute] (today, or tomorrow if that's already past). */
private fun nextTime(hour: Int, minute: Int): Long {
    val c = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    if (c.timeInMillis <= System.currentTimeMillis()) c.add(Calendar.DAY_OF_YEAR, 1)
    return c.timeInMillis
}

private const val MAX_PAUSE_MS = 24 * 60 * 60_000L

/**
 * "Rings from anywhere" on/off. Turning it off is always a temporary pause: pick 15 min to 4 h,
 * or a custom time it turns back on. While paused you can add 30 min or change the end time.
 */
@Composable
fun AnywherePauseControl() {
    val ctx = LocalContext.current
    val tick = UiTick.tick.intValue
    val prefs = remember { Prefs(ctx) }
    var until by remember(tick) { mutableLongStateOf(prefs.trustPausedUntil) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var picking by remember { mutableStateOf(false) }

    // Flip back to "On" by itself when the pause ends.
    LaunchedEffect(until) {
        now = System.currentTimeMillis()
        while (until > now) {
            delay(15_000)
            now = System.currentTimeMillis()
        }
    }
    val paused = until > now

    Column {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Rings from anywhere", style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (paused) {
                        "Paused until ${shortTime(until)}. Turns back on by itself."
                    } else {
                        "On: people you trust can ring this phone."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (paused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = !paused,
                onCheckedChange = { on ->
                    if (on) {
                        Trust.resume(ctx)
                        until = 0L
                    } else {
                        picking = true
                    }
                },
            )
        }
        if (paused) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                FilledTonalButton(onClick = {
                    val t = minOf(until + 30 * 60_000L, System.currentTimeMillis() + MAX_PAUSE_MS)
                    Trust.pause(ctx, t)
                    until = t
                }) { Text("+30 min") }
                OutlinedButton(onClick = { picking = true }) { Text("Change") }
            }
        }
    }

    if (picking) {
        PauseDialog(
            onPick = { t ->
                Trust.pause(ctx, t)
                until = t
                picking = false
            },
            onDismiss = { picking = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PauseDialog(onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var custom by remember { mutableStateOf(false) }
    val start = remember { Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1) } }
    val timeState = rememberTimePickerState(
        initialHour = start.get(Calendar.HOUR_OF_DAY),
        initialMinute = start.get(Calendar.MINUTE) / 5 * 5,
        is24Hour = android.text.format.DateFormat.is24HourFormat(ctx),
    )
    val presets = listOf(15 to "15 minutes", 30 to "30 minutes", 60 to "1 hour", 120 to "2 hours", 240 to "4 hours")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pause rings from anywhere") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "People you trust can't ring this phone until it turns back on by itself. " +
                        "Your own PIN still works if you lose it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!custom) {
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        presets.forEach { (minutes, label) ->
                            FilledTonalButton(onClick = { onPick(System.currentTimeMillis() + minutes * 60_000L) }) {
                                Text(label)
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(onClick = { custom = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Custom: pick when it turns back on")
                    }
                } else {
                    Text("Turn back on at", style = MaterialTheme.typography.bodyMedium)
                    TimeInput(state = timeState)
                    val end = nextTime(timeState.hour, timeState.minute)
                    Text(
                        "Paused for ${durationText(end - System.currentTimeMillis())}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            if (custom) {
                Button(onClick = { onPick(nextTime(timeState.hour, timeState.minute)) }) { Text("Pause") }
            }
        },
        dismissButton = {
            TextButton(onClick = { if (custom) custom = false else onDismiss() }) {
                Text(if (custom) "Back" else "Cancel")
            }
        },
    )
}
