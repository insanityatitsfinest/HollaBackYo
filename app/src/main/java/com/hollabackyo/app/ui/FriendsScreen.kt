package com.hollabackyo.app.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.hollabackyo.app.Friend
import com.hollabackyo.app.FriendRequest
import com.hollabackyo.app.Friends
import com.hollabackyo.app.Inbox
import com.hollabackyo.app.MsgStyle
import com.hollabackyo.app.Relay
import com.hollabackyo.app.UiNav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val APP_LINK = "https://github.com/insanityatitsfinest/HollaBackYo/releases/latest"

@Composable
fun FriendsScreen(bottomBar: @Composable () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by Friends.state.collectAsState()
    val messages by Inbox.messages.collectAsState()
    val lastRead by Inbox.lastRead.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    var accepting by remember { mutableStateOf<FriendRequest?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }

    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    LaunchedEffect(resumed, refreshKey) {
        while (resumed) {
            refreshing = true
            withContext(Dispatchers.IO) {
                Friends.refresh(ctx)
                Inbox.fetch(ctx)
            }
            refreshing = false
            delay(30_000)
        }
    }

    val anyoneCanRingMe = state.friends.any { it.iAllowRing }

    Scaffold(
        topBar = {
            ScreenHeader("Friends", "Message or ring friends, anywhere") {
                if (refreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                } else {
                    FilledTonalIconButton(onClick = { refreshKey++ }) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
                }
            }
        },
        bottomBar = bottomBar,
    ) { pad ->
    LazyColumn(
        modifier = Modifier.padding(pad).fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { CodeCard(state.code) }
        item { PillButton("Add a friend", onClick = { showAdd = true }) }

        if (state.requestsIn.isNotEmpty()) {
            item { SectionTitle("Friend requests") { CountBubble(state.requestsIn.size) } }
            items(state.requestsIn, key = { "in-" + it.id }) { r ->
                SoftCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(r.nick)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.nick, style = MaterialTheme.typography.titleMedium)
                            Text("wants to be friends", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { accepting = r }, modifier = Modifier.weight(1f)) { Text("Accept…") }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        try {
                                            Relay.friendRespond(ctx, r.id, accept = false, mutual = false, ring = false)
                                        } catch (e: Exception) {
                                        }
                                        Friends.refresh(ctx)
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("Decline") }
                    }
                }
            }
        }

        if (state.requestsOut.isNotEmpty()) {
            item { SectionTitle("Waiting for them") }
            items(state.requestsOut, key = { "out-" + it.id }) { r ->
                SoftCard(padding = 12.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(r.nick, size = 36)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.nick, style = MaterialTheme.typography.bodyLarge)
                            Text("Request sent", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    try {
                                        Relay.friendCancel(ctx, r.id)
                                    } catch (e: Exception) {
                                    }
                                    Friends.refresh(ctx)
                                }
                            }
                        }) { Text("Cancel") }
                    }
                }
            }
        }

        if (anyoneCanRingMe) {
            item { SoftCard { AnywherePauseControl() } }
        }

        item { SectionTitle("Your friends") { if (state.friends.isNotEmpty()) Text("${state.friends.size}", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        if (state.friends.isEmpty()) {
            item {
                SoftCard {
                    Text("No friends yet", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Share your code, or tap Add a friend and type theirs. Friends can send each other " +
                            "fun messages, and you choose who may ring your phone loudly.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        items(state.friends, key = { "f-" + it.id }) { f ->
            val last = remember(messages, f.id) { messages.lastOrNull { it.peerId == f.id } }
            val unread = remember(messages, lastRead, f.id) { Inbox.unread(f.id) }
            FriendCard(f, last?.let { (if (it.outgoing) "You: " else "") + it.text.ifBlank { "🔔 " + MsgStyle.label(it.style) } }, unread) {
                UiNav.openFriend.value = f.id
            }
        }
    }
    }

    if (showAdd) AddFriendDialog(onDismiss = { showAdd = false })
    accepting?.let { r -> AcceptSheet(r, onDone = { accepting = null }) }
}

@Composable
private fun CodeCard(code: String?) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    HeroCard {
        val on = MaterialTheme.colorScheme.onPrimaryContainer
        Text("Your friend code", color = on.copy(alpha = 0.8f), style = MaterialTheme.typography.labelLarge)
        Text(
            code ?: "Getting your code…",
            color = on,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Black,
            fontSize = if (code != null) 34.sp else 20.sp,
            letterSpacing = if (code != null) 3.sp else 0.sp,
        )
        Text(
            "Send it to friends so they can add you. Works anywhere in the world.",
            color = on.copy(alpha = 0.8f),
            style = MaterialTheme.typography.bodySmall,
        )
        if (code != null) {
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val outline = ButtonDefaults.outlinedButtonColors(contentColor = on)
                val border = BorderStroke(1.dp, on.copy(alpha = 0.6f))
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    },
                    colors = outline,
                    border = border,
                ) { Text(if (copied) "Copied!" else "Copy") }
                OutlinedButton(
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(
                                Intent.EXTRA_TEXT,
                                "Add me on Holla Back Yo! My friend code is $code\nGet the app: $APP_LINK",
                            )
                        ctx.startActivity(Intent.createChooser(send, "Share your friend code"))
                    },
                    colors = outline,
                    border = border,
                ) { Text("Share") }
            }
        }
    }
}

@Composable
private fun FriendCard(f: Friend, preview: String?, unread: Int, onClick: () -> Unit) {
    SoftCard(onClick = onClick, padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(f.nick, size = 50)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.nick, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(8.dp))
                    RelationChip(f)
                }
                Text(
                    preview ?: relationDetail(f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (f.canRing) {
                Icon(
                    Icons.Default.Notifications,
                    contentDescription = "Can ring",
                    tint = if (f.theyPaused) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            CountBubble(unread)
        }
    }
}

@Composable
fun RelationChip(f: Friend) {
    val (label, color) = when {
        f.mutual -> "Mutual" to MaterialTheme.colorScheme.tertiary
        f.theyAllowMsg -> "You → them" to MaterialTheme.colorScheme.primary
        else -> "Them → you" to MaterialTheme.colorScheme.secondary
    }
    Box(
        modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.18f)).padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

fun relationDetail(f: Friend): String = when {
    f.mutual -> "You can message each other"
    f.theyAllowMsg -> "You can message them; they can't message you"
    f.iAllowMsg || f.iAllowRing -> "They can message you; you can't message them"
    else -> "Friend"
}

@Composable
private fun AddFriendDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    val clean = code.uppercase().filter { it.isLetterOrDigit() }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Add a friend") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Type the friend code they sent you. They'll get a request and choose what you can do.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { v -> code = v.uppercase().filter { it.isLetterOrDigit() || it == '-' || it == ' ' }.take(10) },
                    label = { Text("Friend code") },
                    placeholder = { Text("ABCD-2345") },
                    singleLine = true,
                    enabled = !done,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace, letterSpacing = 2.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                note?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            if (done) {
                Button(onClick = onDismiss) { Text("Done") }
            } else {
                Button(
                    enabled = !busy && clean.length == 8,
                    onClick = {
                        busy = true
                        note = null
                        scope.launch {
                            val r = withContext(Dispatchers.IO) {
                                try {
                                    Relay.friendRequest(ctx, clean)
                                } catch (e: Exception) {
                                    null
                                }
                            }
                            busy = false
                            val nick = r?.optString("nick")?.takeIf { it.isNotBlank() } ?: "them"
                            when {
                                r == null -> note = "Couldn't reach the relay. Check your internet and try again."
                                r.optBoolean("ok") -> {
                                    done = true
                                    note = "Request sent to $nick! They'll get a notification."
                                    withContext(Dispatchers.IO) { Friends.refresh(ctx) }
                                }
                                r.optString("error") == "SELF" -> note = "That's your own code."
                                r.optString("error") == "ALREADY" -> note = "You can already message $nick."
                                else -> note = "Nobody has that code. Check it and try again."
                            }
                        }
                    },
                ) { Text(if (busy) "Sending…" else "Send request") }
            }
        },
        dismissButton = {
            if (!done) TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AcceptSheet(r: FriendRequest, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var mutual by remember { mutableStateOf(true) }
    var allowRing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = { if (!busy) onDone() }, sheetState = sheet) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(r.nick, size = 56)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(r.nick, style = MaterialTheme.typography.headlineSmall)
                    Text("wants to be friends", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ChoiceCard(
                selected = !mutual,
                title = "Just receive from ${r.nick}",
                detail = "${r.nick} can send you messages. You can't message them.",
            ) { mutual = false }
            ChoiceCard(
                selected = mutual,
                title = "Both ways",
                detail = "You can message each other.",
            ) { mutual = true }
            SwitchRow(
                "Let ${r.nick} ring my phone loudly",
                "Rings through silent, even from far away. You can pause it anytime, or change it later.",
                allowRing,
            ) { allowRing = it }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            PillButton(
                if (busy) "Accepting…" else "Accept",
                enabled = !busy,
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            try {
                                Relay.friendRespond(ctx, r.id, accept = true, mutual = mutual, ring = allowRing)
                                Friends.refresh(ctx)
                                true
                            } catch (e: Exception) {
                                false
                            }
                        }
                        busy = false
                        if (ok) onDone() else error = "Couldn't reach the relay. Try again."
                    }
                },
            )
        }
    }
}

@Composable
private fun ChoiceCard(selected: Boolean, title: String, detail: String, onClick: () -> Unit) {
    val border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(20.dp),
        border = border,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(14.dp)) {
            RadioButton(selected = selected, onClick = onClick)
            Spacer(Modifier.width(8.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
