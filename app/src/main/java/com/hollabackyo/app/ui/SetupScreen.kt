package com.hollabackyo.app.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hollabackyo.app.Guard
import com.hollabackyo.app.HollaService
import com.hollabackyo.app.Prefs

@Composable
fun SetupScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    var step by rememberSaveable { mutableStateOf(0) }
    var nick by rememberSaveable { mutableStateOf("") }
    var allowOpen by rememberSaveable { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }

    Scaffold(topBar = { ScreenHeader("Holla Back Yo!", "Step ${step + 1} of 2") }) { pad ->
        Column(
            modifier = Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            StepDots(current = step, count = 2)
            if (step == 0) {
                Text("Set up this phone", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Lost it? On any phone with Holla Back Yo!, pick this phone from the nearby list " +
                        "and type your PIN. It rings at full volume, even on silent.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                PillTextField(
                    value = nick,
                    onValueChange = { nick = it.take(24) },
                    label = "Name nearby people will see",
                    placeholder = "Sam's Pixel",
                )
                PinField(pin, { pin = it }, "PIN (${Guard.PIN_MIN} to ${Guard.PIN_MAX} digits)")
                PinField(confirm, { confirm = it }, "Type the PIN again")
                Text(
                    "After ${Guard.MAX_TRIES} wrong PINs, nobody can ring this phone for 30 minutes. " +
                        "Use 6 digits or more if you can.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SwitchRow(
                    "Let anyone nearby ring it without the PIN",
                    "Handy if a stranger finds it. You can change this later.",
                    allowOpen,
                ) { allowOpen = it }

                val problem = when {
                    nick.isBlank() -> "Give this phone a name."
                    !Guard.validPin(pin) -> "PIN must be ${Guard.PIN_MIN} to ${Guard.PIN_MAX} digits."
                    pin != confirm -> "The two PINs don't match."
                    else -> null
                }
                if (problem != null && (pin.isNotEmpty() || confirm.isNotEmpty())) {
                    Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = {
                        prefs.nickname = nick
                        Guard.setPin(prefs, pin)
                        prefs.openMode = allowOpen
                        pin = ""
                        confirm = ""
                        step = 1
                    },
                    enabled = problem == null,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) { Text("Next") }
            } else {
                Text("Allow what it needs", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Nearby devices and Run in the background are the important ones. " +
                        "Location adds the relay, for when phones are out of Bluetooth range.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { PermissionsPanel() }
                }
                Button(
                    onClick = {
                        prefs.setupDone = true
                        HollaService.start(ctx)
                        onDone()
                    },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) { Text("Done") }
                OutlinedButton(onClick = { step = 0 }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Back") }
            }
        }
    }
}

/** Pill-shaped step indicator: the current step is a long filled pill, the others short dots. */
@Composable
private fun StepDots(current: Int, count: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(count) { i ->
            val on = i == current
            val w by animateDpAsState(if (on) 28.dp else 8.dp, label = "stepDot")
            Box(
                Modifier
                    .height(8.dp)
                    .width(w)
                    .clip(PillShape)
                    .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
            )
        }
    }
}
