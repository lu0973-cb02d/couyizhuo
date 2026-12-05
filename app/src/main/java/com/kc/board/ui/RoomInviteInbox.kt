package com.kc.board.ui

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A platform link is shown for review before any connection or change to the current room. */
internal object RoomInviteInbox {
    var pending by mutableStateOf<RoomInvite?>(null)
        private set

    fun receive(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val text = intent.dataString ?: return
        if (!text.startsWith("kboard://room/")) return
        RoomQrCodec.invitation(text)?.let { pending = it }
    }

    fun consume(invite: RoomInvite) {
        if (pending == invite) pending = null
    }
}
