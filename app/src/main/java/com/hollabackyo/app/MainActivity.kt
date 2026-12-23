package com.hollabackyo.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.hollabackyo.app.ui.AppRoot
import com.hollabackyo.app.ui.HollaTheme
import com.hollabackyo.app.ui.UiTick

class MainActivity : ComponentActivity() {
    companion object {
        /** Open the chat with this friend id. */
        const val EXTRA_OPEN_FRIEND = "openFriend"
        /** Open the Friends tab (new friend request). */
        const val EXTRA_OPEN_FRIENDS = "openFriends"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Notifications.ensureChannels(this)
        Friends.load(this)
        Inbox.load(this)
        handle(intent)
        setContent {
            HollaTheme {
                AppRoot()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent?.getStringExtra(EXTRA_OPEN_FRIEND)?.let { UiNav.openFriend.value = it }
        if (intent?.getBooleanExtra(EXTRA_OPEN_FRIENDS, false) == true) {
            UiNav.openFriend.value = null
            UiNav.tab.value = 1
        }
    }

    override fun onResume() {
        super.onResume()
        // Permissions may have changed in system settings: redraw and (re)start the service.
        UiTick.bump()
        HollaService.start(this)
        if (Prefs(this).setupDone) {
            Push.refreshToken(this)
            Presence.setup(this)
            Presence.reportAsync(this)
            val app = applicationContext
            Thread {
                Friends.refresh(app)
                Inbox.fetch(app)
            }.start()
        }
    }
}
