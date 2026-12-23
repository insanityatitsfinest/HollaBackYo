package com.hollabackyo.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.hollabackyo.app.BleRinger
import com.hollabackyo.app.BleScanner
import com.hollabackyo.app.Guard
import com.hollabackyo.app.HollaService
import com.hollabackyo.app.Outcome
import com.hollabackyo.app.Perms
import com.hollabackyo.app.Prefs
import com.hollabackyo.app.Proto
import com.hollabackyo.app.Push
import com.hollabackyo.app.Relay
import com.hollabackyo.app.Trust
import com.hollabackyo.app.TrustedPhone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date
import kotlin.coroutines.resume

/** One phone in the list: seen over Bluetooth, through the relay, or both. */
data class NearPhone(
    val key: String,
    val relayId: String?,
    val nick: String,
    val open: Boolean,
    val locked: Boolean,
    val ble: BleScanner.Seen?,
    val relayDistance: String?,
    val relaySeenMin: Int? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NearbyScreen(onSettings: () -> Unit, bottomBar: @Composable () -> Unit = {}) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val scanner = remember { BleScanner(ctx.applicationContext) }
    val bleSeen by scanner.seen.collectAsState()
    val service by HollaService.status.collectAsState()
    val tick = UiTick.tick.intValue

    var resumed by remember { mutableStateOf(false) }
    var bleNote by remember { mutableStateOf<String?>(null) }
    var relayPhones by remember { mutableStateOf<List<Relay.Near>>(emptyList()) }
    var relayNote by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<NearPhone?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var trustedBy by remember { mutableStateOf(prefs.trustedBy) }
    var trustedTarget by remember { mutableStateOf<TrustedPhone?>(null) }

    // Scan only while the app is on screen.
    LifecycleResumeEffect(tick, refreshKey) {
        resumed = true
        bleNote = scanner.start()
        onPauseOrDispose {
            resumed = false
            scanner.stop()
        }
    }
    LaunchedEffect(resumed) {
        while (resumed) {
            scanner.prune()
            delay(3_000)
        }
    }
    LaunchedEffect(resumed, refreshKey) {
        while (resumed) {
            val (list, note) = withContext(Dispatchers.IO) { loadRelay(ctx) }
            relayPhones = list
            relayNote = note
            trustedBy = withContext(Dispatchers.IO) { Trust.refreshTrustedBy(ctx) }
            delay(20_000)
        }
    }

    val phones = remember(bleSeen, relayPhones) { merge(bleSeen, relayPhones) }

    Scaffold(
        topBar = {
            ScreenHeader("Holla Back Yo!", "Ring a lost phone, even on silent") {
                FilledTonalIconButton(onClick = { refreshKey++ }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                }
            }
        },
        bottomBar = bottomBar,
    ) { pad ->
        LazyColumn(
            modifier = Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { ThisPhoneCard(prefs, service, tick, onSettings) }
            if (trustedBy.isNotEmpty()) {
                item {
                    SectionHeader(
                        "Can ring from anywhere",
                        "These people trust you: ring their phone with no PIN, at any distance.",
                    )
                }
                items(trustedBy, key = { "trusted-" + it.id }) { t ->
                    val pausedMs = t.pausedUntil * 1000
                    PillRow(
                        title = t.nick,
                        detail = when {
                            t.pausedUntil == -1L -> "Paused for now"
                            pausedMs > System.currentTimeMillis() ->
                                "Paused until " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(pausedMs))
                            else -> "Trusts you"
                        },
                        leading = {
                            Avatar(
                                t.nick,
                                MaterialTheme.colorScheme.tertiaryContainer,
                                MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        },
                        trailing = { Button(onClick = { trustedTarget = t }) { Text("Ring") } },
                    )
                }
            }
            item {
                SectionHeader("Phones nearby", "Tap your phone and type its PIN to make it ring.")
                bleNote?.let { Note(it) }
                relayNote?.let { Note(it) }
            }
            if (phones.isEmpty()) {
                item {
                    Surface(
                        shape = PillShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text("Looking for phones with Holla Back Yo!…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            items(phones, key = { it.key }) { p ->
                PhoneRow(p) { selected = p }
            }
        }
    }

    selected?.let { phone -> RingDialog(phone) { selected = null } }
    trustedTarget?.let { t -> TrustedRingDialog(t) { trustedTarget = null } }
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThisPhoneCard(prefs: Prefs, service: HollaService.Status, tick: Int, onSettings: () -> Unit) {
    val locked = remember(tick, service) { prefs.isLocked }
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
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(
                    prefs.nickname,
                    MaterialTheme.colorScheme.primary,
                    MaterialTheme.colorScheme.onPrimary,
                    size = 56,
                )
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("This phone", style = MaterialTheme.typography.labelLarge)
                    Text(prefs.nickname, style = MaterialTheme.typography.headlineSmall)
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusPill("Bluetooth", bluetoothLine(prefs, service), btHealth)
                StatusPill("Relay", relayLine(prefs, service), relayHealth)
            }
            if (prefs.bluetoothAlways && !service.running) {
                Text(
                    "The Bluetooth service isn't running yet. Open Settings and allow what's missing.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = onSettings) { Text("Open Settings") }
            }
            if (prefs.trusted.isNotEmpty()) {
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        AnywherePauseControl()
                    }
                }
            }
            if (locked) {
                val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(prefs.lockedUntil))
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
                    Text(
                        "Ringing is locked until $time after too many wrong PINs. Unlock it in Settings.",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PhoneRow(p: NearPhone, onClick: () -> Unit) {
    PillRow(
        title = p.nick,
        detail = reachText(p),
        leading = { Avatar(p.nick) },
        onClick = onClick,
        trailing = {
            when {
                p.locked -> Tag("Locked", MaterialTheme.colorScheme.errorContainer)
                p.open -> Tag("No PIN needed", MaterialTheme.colorScheme.tertiaryContainer)
                else -> Tag("PIN", MaterialTheme.colorScheme.secondaryContainer)
            }
        },
    )
}

private fun reachText(p: NearPhone): String {
    val parts = mutableListOf<String>()
    p.ble?.let { parts += "Bluetooth, " + closeness(it.rssi) }
    p.relayDistance?.let { parts += "Relay, $it" + seenText(p.relaySeenMin) }
    return parts.joinToString(" · ")
}

/** Phones report rarely to save battery, so say how old the relay's info is. */
private fun seenText(min: Int?): String = when {
    min == null || min < 30 -> ""
    min < 120 -> ", seen $min min ago"
    min < 48 * 60 -> ", seen ${min / 60} h ago"
    else -> ", seen ${min / 1440} days ago"
}

private fun closeness(rssi: Int) = when {
    rssi >= -60 -> "right here"
    rssi >= -75 -> "very close"
    rssi >= -88 -> "nearby"
    else -> "edge of range"
}

private fun merge(ble: Map<String, BleScanner.Seen>, relay: List<Relay.Near>): List<NearPhone> {
    val out = LinkedHashMap<String, NearPhone>()
    ble.values.sortedByDescending { it.rssi }.forEach { s ->
        out[s.shortId] = NearPhone(s.shortId, null, s.nick, s.open, s.locked, s, null)
    }
    relay.forEach { r ->
        val key = r.id.take(16)
        val existing = out[key]
        out[key] = existing?.copy(relayId = r.id, relayDistance = r.distance, relaySeenMin = r.seenMin)
            ?: NearPhone(key, r.id, r.nick, r.open, r.locked, null, r.distance, r.seenMin)
    }
    return out.values.toList()
}

private suspend fun loadRelay(ctx: Context): Pair<List<Relay.Near>, String?> {
    if (!Perms.hasLocation(ctx)) {
        return emptyList<Relay.Near>() to "Allow location to also find phones beyond Bluetooth range."
    }
    try {
        currentLocation(ctx)?.let { Relay.presence(ctx, it.latitude, it.longitude) }
    } catch (e: Exception) {
        // Still try the list: the service may have reported a location recently.
    }
    return try {
        Relay.nearby(ctx) to null
    } catch (e: Exception) {
        emptyList<Relay.Near>() to "Relay: " + Relay.friendly(e)
    }
}

@SuppressLint("MissingPermission")
private suspend fun currentLocation(ctx: Context): Location? = withTimeoutOrNull(10_000) {
    suspendCancellableCoroutine<Location?> { cont ->
        try {
            val fused = LocationServices.getFusedLocationProviderClient(ctx)
            fused.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null)
                .addOnSuccessListener { loc -> if (cont.isActive) cont.resume(loc) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        } catch (e: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }
}

/** Bluetooth first if it's in range; the relay if Bluetooth can't get through. */
private suspend fun ringPhone(ctx: Context, phone: NearPhone, mode: Guard.Mode, pin: String): String {
    val prefs = Prefs(ctx)
    val sentPin = if (mode == Guard.Mode.PIN) pin else ""
    var bleCode: String? = null
    phone.ble?.let { seen ->
        bleCode = BleRinger.ring(ctx, seen.device) { maxLen ->
            Proto.ringPayload(mode, prefs.shortId, sentPin, prefs.nickname, maxLen)
        }
    }
    val viaBle = bleCode
    if (viaBle != null && !Outcome.isTransportFailure(viaBle)) return viaBle
    val relayId = phone.relayId ?: return viaBle ?: Outcome.BAD
    return withContext(Dispatchers.IO) {
        try {
            Relay.ring(ctx, relayId, mode, sentPin)
        } catch (e: Exception) {
            viaBle ?: ("ERR:" + Relay.friendly(e))
        }
    }
}

@Composable
private fun RingDialog(phone: NearPhone, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val prefs = remember { Prefs(ctx) }
    var trusted by remember { mutableStateOf(Trust.isTrusted(prefs, phone.relayId ?: phone.key)) }
    var confirmTrust by remember { mutableStateOf(false) }
    var trustNote by remember { mutableStateOf<String?>(null) }

    fun addTrusted() {
        busy = true
        trustNote = null
        scope.launch {
            val who = phone.relayId?.let { TrustedPhone(it, phone.nick) }
                ?: phone.ble?.let { BleRinger.identify(ctx, it.device) }?.copy(nick = phone.nick)
            if (who == null) {
                trustNote = "Couldn't get that phone's ID. Move closer and try again, or turn on location on both phones."
            } else {
                Trust.add(ctx, who)
                trusted = true
                trustNote = "${phone.nick} can now ring your phone from anywhere."
            }
            confirmTrust = false
            busy = false
        }
    }

    fun go(mode: Guard.Mode) {
        busy = true
        result = null
        scope.launch {
            val code = ringPhone(ctx, phone, mode, pin)
            result = code
            busy = false
            if (code == Outcome.OK) pin = ""
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(phone.nick) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(reachText(phone), style = MaterialTheme.typography.bodySmall)
                if (phone.locked) {
                    Text(
                        "This phone is locked after too many wrong PINs.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                PinField(pin, { pin = it }, "This phone's PIN")
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Ringing…")
                    }
                }
                result?.let { code ->
                    Text(
                        Outcome.describe(code),
                        color = if (code == Outcome.OK) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (phone.open && !phone.locked) {
                    FilledTonalButton(onClick = { go(Guard.Mode.OPEN) }, enabled = !busy) { Text("Ring without a PIN") }
                }
                HorizontalDivider()
                if (confirmTrust) {
                    Text(
                        "${phone.nick} will be able to ring your phone from anywhere, with no PIN. " +
                            "You can remove them anytime in Settings.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { confirmTrust = false }, enabled = !busy) { Text("Cancel") }
                        Button(onClick = { addTrusted() }, enabled = !busy) { Text("Trust them") }
                    }
                } else if (trusted) {
                    Text(
                        "You trust this phone: it can ring yours from anywhere.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    OutlinedButton(onClick = { confirmTrust = true }, enabled = !busy) {
                        Text("Let this phone ring mine from anywhere")
                    }
                }
                trustNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            }
        },
        confirmButton = {
            Button(onClick = { go(Guard.Mode.PIN) }, enabled = !busy && Guard.validPin(pin)) { Text("Ring") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Close") }
        },
    )
}

/** Ring a phone whose owner trusts you: through the relay, no PIN, any distance. */
@Composable
private fun TrustedRingDialog(phone: TrustedPhone, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(phone.nick) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Rings through the relay, even on silent. Both phones need internet.", style = MaterialTheme.typography.bodySmall)
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Waking their phone…")
                    }
                }
                result?.let { code ->
                    Text(
                        Outcome.describe(code),
                        color = if (code == Outcome.OK) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    busy = true
                    result = null
                    scope.launch {
                        result = withContext(Dispatchers.IO) {
                            try {
                                Relay.ring(ctx, phone.id, Guard.Mode.TRUSTED, "")
                            } catch (e: Exception) {
                                "ERR:" + Relay.friendly(e)
                            }
                        }
                        busy = false
                    }
                },
                enabled = !busy,
            ) { Text("Ring") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Close") }
        },
    )
}
