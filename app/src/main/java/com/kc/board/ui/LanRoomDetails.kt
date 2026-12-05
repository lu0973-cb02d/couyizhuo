package com.kc.board.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.kc.board.net.LanEndpoint
import com.kc.board.net.NearbyTransport
import com.kc.board.net.RoomState

@Composable
internal fun OutgoingRoomAddress(endpoint: LanEndpoint, multiple: Boolean, copied: Boolean, onCopy: () -> Unit, onNext: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RoomDetail("Wi-Fi / 热点直连地址")
        Text(endpoint.address, fontFamily = FontFamily.Monospace)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onCopy) { Text(if (copied) "已复制地址" else "复制直连地址") }
            if (multiple) TextButton(onClick = onNext) { Text("切换网络地址") }
        }
    }
}

@Composable
internal fun RoomDiagnostics(state: RoomState, transport: NearbyTransport, hasAddress: Boolean, copy: (String) -> Boolean) {
    val context = LocalContext.current
    val version = remember(context) {
        @Suppress("DEPRECATION")
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }
    var copied by remember(state.phase, transport) { mutableStateOf(false) }
    TextButton(onClick = {
        val summary = listOf("凑一桌 " + version, "Android API " + Build.VERSION.SDK_INT,
            "传输 " + transport.name, "状态 " + state.phase.name, "直连地址 " + if (hasAddress) "就绪" else "未获取",
            "棋手 " + state.members.count { it.connected }, "观众 " + state.spectatorCount,
            "已同步步数 " + state.revision)
        copied = copy(summary.joinToString("\n"))
    }) { Text(if (copied) "已复制诊断信息" else "复制诊断信息") }
}
