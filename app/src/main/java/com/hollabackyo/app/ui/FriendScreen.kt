package com.hollabackyo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hollabackyo.app.Friend
import com.hollabackyo.app.Friends
import com.hollabackyo.app.Inbox
import com.hollabackyo.app.Msg
import com.hollabackyo.app.MsgStyle
import com.hollabackyo.app.Outcome
import com.hollabackyo.app.Relay
import com.hollabackyo.app.Trust
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
fun FriendScreen(friendId: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val state by Friends.state.collectAsState()
    val all by Inbox.messages.collectAsState()
    val friend = state.friends.firstOrNull { it.id == friendId }
    val msgs = remember(all, friendId) { all.filter { it.peerId == friendId } }
    var showSettings by remember { mutableStateOf(false) }

    LaunchedEffect(friendId, msgs.size) { Inbox.markRead(ctx, friendId) }
    LaunchedEffect(friendId) { withContext(Dispatchers.IO) { Friends.refresh(ctx) } }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            val name = friend?.nick ?: msgs.lastOrNull()?.peerNick ?: "Friend"
            Avatar(name, size = 40)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Text(
                    friend?.let { relationDetail(it) } ?: "Not friends anymore",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (friend != null) {
                IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, contentDescription = "Friend settings") }
            }
        }

        if (friend != null && friend.canRing && friend.theyPaused) {
            val until = if (friend.theyPausedUntil > 0) " until " + time(friend.theyPausedUntil * 1000) else ""
            Text(
                "${friend.nick} paused rings$until. Messages still get through.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(msgs.asReversed(), key = { it.msgId }) { m -> Bubble(m) }
            if (msgs.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Avatar(friend?.nick ?: "Friend", size = 72)
                        Spacer(Modifier.size(12.dp))
                        Text("Say holla!", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Pick how it shows up on their phone: a loud ring, full screen, full screen with a buzz, or a normal notification.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        when {
            friend == null -> Footer("You're no longer friends with this person.")
            friend.canMessage -> Composer(friend)
            else -> Footer("${friend.nick} can message you, but hasn't allowed you to message them.")
        }
    }

    if (showSettings && friend != null) {
        FriendSettingsSheet(friend, onDismiss = { showSettings = false }, onRemoved = {
            showSettings = false
            onBack()
        })
    }
}

private fun time(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

@Composable
private fun Footer(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(20.dp),
    )
}

@Composable
private fun Bubble(m: Msg) {
    val out = m.outgoing
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (out) Arrangement.End else Arrangement.Start) {
        Column(horizontalAlignment = if (out) Alignment.End else Alignment.Start, modifier = Modifier.widthIn(max = 300.dp)) {
            val shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = if (out) 20.dp else 6.dp,
                bottomEnd = if (out) 6.dp else 20.dp,
            )
            val bg = Modifier.background(if (out) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
            Box(Modifier.clip(shape).then(bg).padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    m.text.ifBlank { "🔔 Ring" },
                    color = if (out) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            val status = if (out) {
                when {
                    m.status == "SENT" -> " · Sent"
                    m.status == "HELD" -> " · Waiting for their phone"
                    m.status == Outcome.OK -> " · Rang"
                    m.status.isNotBlank() -> " · Not delivered"
                    else -> ""
                }
            } else {
                ""
            }
            Text(
                "${styleEmoji(m.style)} ${MsgStyle.label(m.style)} · ${time(m.at)}$status",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

private fun styleEmoji(style: String) = when (style) {
    MsgStyle.RING -> "🔔"
    MsgStyle.FULL -> "🖼️"
    MsgStyle.FULL_VIBE -> "📳"
    else -> "💬"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Composer(friend: Friend) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val styles = buildList {
        if (friend.canRing) add(MsgStyle.RING)
        add(MsgStyle.FULL)
        add(MsgStyle.FULL_VIBE)
        add(MsgStyle.NOTIFY)
    }
    var style by rememberSaveable(friend.id) { mutableStateOf(MsgStyle.FULL) }
    if (style !in styles) style = MsgStyle.FULL
    var text by rememberSaveable(friend.id) { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                styles.forEach { s ->
                    FilterChip(
                        selected = style == s,
                        onClick = { style = s },
                        label = { Text("${styleEmoji(s)} ${MsgStyle.label(s)}") },
                    )
                }
            }
            if (style == MsgStyle.RING) {
                Text(
                    "Rings loudly through silent, with your message on screen.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(280) },
                    placeholder = { Text(if (style == MsgStyle.RING) "Add a message (optional)" else "Say something fun…") },
                    shape = PillShape,
                    maxLines = 4,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                FilledIconButton(
                    onClick = {
                        sending = true
                        note = null
                        val toSend = text.trim()
                        val chosen = style
                        scope.launch {
                            val code = withContext(Dispatchers.IO) { Inbox.send(ctx, friend, chosen, toSend) }
                            sending = false
                            if (code == "SENT" || code == "HELD" || code == Outcome.OK) {
                                text = ""
                                if (code == "HELD") note = Outcome.describe(code)
                            } else {
                                note = Outcome.describe(code)
                            }
                        }
                    },
                    enabled = !sending && (text.isNotBlank() || style == MsgStyle.RING),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primary),
                    modifier = Modifier.size(52.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FriendSettingsSheet(friend: Friend, onDismiss: () -> Unit, onRemoved: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var allowMsg by remember(friend.id) { mutableStateOf(friend.iAllowMsg) }
    var allowRing by remember(friend.id) { mutableStateOf(friend.iAllowRing) }
    var confirmRemove by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun save(msg: Boolean, ring: Boolean) {
        allowMsg = msg
        allowRing = ring
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    Relay.friendSet(ctx, friend.id, ring = ring, msg = msg)
                    Friends.refresh(ctx)
                    true
                } catch (e: Exception) {
                    false
                }
            }
            error = if (ok) null else "Couldn't save. Check your internet."
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(friend.nick, size = 52)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(friend.nick, style = MaterialTheme.typography.headlineSmall)
                    RelationChip(friend)
                }
            }
            Text("What ${friend.nick} can do to your phone", style = MaterialTheme.typography.titleMedium)
            SwitchRow("Send me messages", "Full screen, buzz or notification, whichever they pick.", allowMsg) { save(it, allowRing) }
            SwitchRow("Ring me loudly", "Rings through silent from anywhere. Pausing rings stops this for a while.", allowRing) { save(allowMsg, it) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            HorizontalDivider()
            Text("What you can do to theirs", style = MaterialTheme.typography.titleMedium)
            Text(
                (if (friend.canMessage) "✓ Send them messages" else "✗ Send them messages") + "\n" +
                    (if (friend.canRing) "✓ Ring them loudly" else "✗ Ring them loudly") +
                    "\n${friend.nick} decides these on their phone.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            OutlinedButton(
                onClick = { confirmRemove = true },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Remove friend") }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${friend.nick}?") },
            text = { Text("Neither of you will be able to message or ring the other, and this chat is deleted from your phone.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRemove = false
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { Trust.removeFriendBlocking(ctx, friend.id) }
                            if (ok) onRemoved() else error = "Couldn't remove. Check your internet."
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}
