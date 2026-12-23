package com.hollabackyo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hollabackyo.app.BuildConfig
import com.hollabackyo.app.Guard
import com.hollabackyo.app.HollaService
import com.hollabackyo.app.Prefs
import com.hollabackyo.app.Push
import com.hollabackyo.app.Ringer
import com.hollabackyo.app.Trust
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(bottomBar: @Composable () -> Unit = {}) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val service by HollaService.status.collectAsState()
    val tick = UiTick.tick.intValue
    var changes by remember { mutableIntStateOf(0) }

    var nick by remember { mutableStateOf(prefs.nickname) }
    var allowOpen by remember { mutableStateOf(prefs.openMode) }
    var visible by remember { mutableStateOf(prefs.visibleOnRelay) }
    var bluetoothAlways by remember { mutableStateOf(prefs.bluetoothAlways) }
    var trusted by remember(tick) { mutableStateOf(prefs.trusted) }
    val trustedBy = remember(tick) { prefs.trustedBy }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var pinMessage by remember { mutableStateOf<String?>(null) }
    var relayUrl by remember { mutableStateOf(prefs.relayUrl) }
    val locked = remember(tick, changes, service) { prefs.isLocked }

    Scaffold(
        topBar = { ScreenHeader("Settings", "How this phone can be found and rung") },
        bottomBar = bottomBar,
    ) { pad ->
        Column(
            modifier = Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            SectionCard("This phone") {
                PillTextField(
                    value = nick,
                    onValueChange = { nick = it.take(24) },
                    label = "Name nearby people see",
                )
                FilledTonalButton(
                    onClick = {
                        prefs.nickname = nick
                        HollaService.refresh(ctx)
                        if (prefs.trusted.isNotEmpty()) Trust.syncAsync(ctx)
                    },
                    enabled = nick.isNotBlank() && nick.trim() != prefs.nickname,
                ) { Text("Save name") }
                SwitchRow(
                    "Ring without a PIN",
                    "Anyone nearby with the app can ring this phone (at most 4 times per 10 minutes).",
                    allowOpen,
                ) {
                    allowOpen = it
                    prefs.openMode = it
                    HollaService.refresh(ctx)
                }
                SwitchRow(
                    "Show in the relay list",
                    "Lets people farther than Bluetooth range see this phone. Turn off to be findable over Bluetooth only.",
                    visible,
                ) {
                    visible = it
                    prefs.visibleOnRelay = it
                    HollaService.refresh(ctx)
                }
            }

            SectionCard("Battery") {
                SwitchRow(
                    "Findable over Bluetooth all the time",
                    "Lets phones right next to you ring this one with no internet. The Bluetooth chip does the " +
                        "broadcasting, so it uses very little battery. Turn off for the lowest battery: then this " +
                        "phone can only be rung through the relay, which needs internet on both phones.",
                    bluetoothAlways,
                ) {
                    bluetoothAlways = it
                    prefs.bluetoothAlways = it
                    if (it) HollaService.start(ctx) else HollaService.stop(ctx)
                }
                Text(
                    if (Push.configured) {
                        "Rings through the relay wake this phone with a push, like Wake-on-LAN. Nothing runs on a timer."
                    } else {
                        "Push wake-up isn't set up in this build yet, so the relay uses an always-open connection for now."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionCard("Trusted people") {
                Text(
                    "People you trust can ring this phone from anywhere, with no PIN, even while it's locked " +
                        "after wrong PINs. To add someone, tap their phone in the nearby list and choose " +
                        "\"Let this phone ring mine from anywhere\".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (trusted.isEmpty()) {
                    Text("Nobody yet.", style = MaterialTheme.typography.bodyMedium)
                } else {
                    AnywherePauseControl()
                    Text(
                        "Tip: add the \"Anywhere rings\" tile to Quick Settings (swipe down, tap the pencil) " +
                            "to pause with one tap. It pauses for the length you last picked.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    trusted.forEach { t ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(PillShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        ) {
                            Avatar(
                                t.nick,
                                MaterialTheme.colorScheme.tertiaryContainer,
                                MaterialTheme.colorScheme.onTertiaryContainer,
                                size = 36,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(t.nick, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                Trust.remove(ctx, t.id)
                                trusted = prefs.trusted
                            }) { Text("Remove") }
                        }
                    }
                }
                if (trustedBy.isNotEmpty()) {
                    Text("You can ring from anywhere", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        trustedBy.forEach { Tag(it.nick, MaterialTheme.colorScheme.tertiaryContainer) }
                    }
                }
            }

            SectionCard("Change PIN") {
                PinField(newPin, { newPin = it; pinMessage = null }, "New PIN (${Guard.PIN_MIN} to ${Guard.PIN_MAX} digits)")
                PinField(confirmPin, { confirmPin = it; pinMessage = null }, "Type it again")
                pinMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                FilledTonalButton(
                    onClick = {
                        Guard.setPin(prefs, newPin)
                        newPin = ""
                        confirmPin = ""
                        pinMessage = "PIN changed."
                    },
                    enabled = Guard.validPin(newPin) && newPin == confirmPin,
                ) { Text("Save PIN") }
            }

            SectionCard("Wrong-PIN lock") {
                if (locked) {
                    val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(prefs.lockedUntil))
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.errorContainer) {
                        Text(
                            "Someone entered the wrong PIN ${Guard.MAX_TRIES} times, so nobody can ring this phone until $time.",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                    Button(onClick = {
                        Guard.clearLock(ctx)
                        changes++
                    }) { Text("Unlock now") }
                } else {
                    Text(
                        "Not locked. After ${Guard.MAX_TRIES} wrong PINs from anyone, ringing locks for 30 minutes.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            SectionCard("Test it") {
                Text(
                    "Put this phone on silent, then tap Test. It should ring loudly for 5 seconds.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { Ringer.start(ctx, "Test ring", "from this phone", 5_000) }) { Text("Test ring") }
                    OutlinedButton(onClick = { Ringer.stop(ctx) }) { Text("Stop") }
                }
            }

            SectionCard("Permissions") { PermissionsPanel() }

            SectionCard("Status") {
                val btHealth = when {
                    !prefs.bluetoothAlways -> Health.Neutral
                    service.running -> Health.Good
                    else -> Health.Bad
                }
                val relayHealth = when {
                    Push.configured -> if (prefs.fcmToken != null) Health.Good else Health.Neutral
                    service.relay != null -> Health.Good
                    else -> Health.Neutral
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusPill("Bluetooth", bluetoothLine(prefs, service), btHealth, MaterialTheme.colorScheme.surfaceContainerHigh)
                    StatusPill("Relay", relayLine(prefs, service), relayHealth, MaterialTheme.colorScheme.surfaceContainerHigh)
                }
            }

            SectionCard("Relay server") {
                PillTextField(
                    value = relayUrl,
                    onValueChange = { relayUrl = it.trim() },
                    label = "Address",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            prefs.relayUrl = relayUrl
                            HollaService.relayChanged(ctx)
                        },
                        enabled = relayUrl.startsWith("https://") || relayUrl.startsWith("http://"),
                    ) { Text("Save") }
                    OutlinedButton(onClick = {
                        prefs.relayUrl = ""
                        relayUrl = prefs.relayUrl
                        HollaService.relayChanged(ctx)
                    }) { Text("Reset") }
                }
            }

            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                Tag("Holla Back Yo! ${BuildConfig.VERSION_NAME}", MaterialTheme.colorScheme.surfaceContainerHigh)
            }
        }
    }
}
