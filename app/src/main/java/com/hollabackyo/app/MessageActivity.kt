package com.hollabackyo.app

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hollabackyo.app.ui.Avatar
import com.hollabackyo.app.ui.PillShape
import com.hollabackyo.app.ui.HollaTheme
import java.text.DateFormat
import java.util.Date

/** A friend's message, big and full screen. Shows over the lock screen; no sound. */
class MessageActivity : ComponentActivity() {
    companion object {
        const val EXTRA_MSG_ID = "msgId"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        Inbox.load(this)
        Friends.load(this)
        show(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(intent)
    }

    private fun show(intent: Intent?) {
        val msg = intent?.getStringExtra(EXTRA_MSG_ID)?.let { Inbox.find(it) }
        if (msg == null) {
            finish()
            return
        }
        Notifications.cancelMessage(this, msg)
        Inbox.markRead(this, msg.peerId)
        val canReply = Friends.find(msg.peerId)?.canMessage == true

        setContent {
            HollaTheme {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primaryContainer)) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(28.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Avatar(msg.peerNick, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary, size = 88)
                        Spacer(Modifier.height(14.dp))
                        Text(msg.peerNick, color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.headlineSmall)
                        Text(
                            DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(msg.at)),
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Spacer(Modifier.height(28.dp))
                        Text(
                            msg.text,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            fontSize = if (msg.text.length < 60) 36.sp else 24.sp,
                            lineHeight = if (msg.text.length < 60) 44.sp else 32.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(48.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                            if (canReply) {
                                Button(
                                    onClick = {
                                        startActivity(
                                            Intent(this@MessageActivity, MainActivity::class.java)
                                                .putExtra(MainActivity.EXTRA_OPEN_FRIEND, msg.peerId)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                                        )
                                        finish()
                                    },
                                    shape = PillShape,
                                    modifier = Modifier.weight(1f).height(56.dp),
                                ) { Text("Reply", fontWeight = FontWeight.Bold) }
                            }
                            OutlinedButton(
                                onClick = { finish() },
                                shape = PillShape,
                                border = BorderStroke(2.dp, MaterialTheme.colorScheme.onPrimaryContainer),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                                modifier = Modifier.weight(1f).height(56.dp),
                            ) { Text("Close", fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
        }
    }
}
