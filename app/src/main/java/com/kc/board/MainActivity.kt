package com.kc.board

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.kc.board.ui.KBoardApp
import com.kc.board.ui.RoomInviteInbox

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) RoomInviteInbox.receive(intent)
        setContent { KBoardApp() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        RoomInviteInbox.receive(intent)
    }
}
