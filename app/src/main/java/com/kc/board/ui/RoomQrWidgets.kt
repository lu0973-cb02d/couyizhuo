package com.kc.board.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.zxing.RGBLuminanceSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RoomQrCode(code: String, modifier: Modifier = Modifier) {
    val invite = remember(code) { RoomQrCodec.invitation(code) } ?: return
    RoomInviteQrCode(invite, modifier)
}

@Composable
internal fun RoomInviteQrCode(invite: RoomInvite, modifier: Modifier = Modifier) {
    val matrix = remember(invite) { RoomQrCodec.grid(invite) }
    Canvas(modifier.size(150.dp).clip(RoundedCornerShape(10.dp)).background(Color.White)
        .semantics { contentDescription = "房间 " + invite.code + " 的邀请二维码" }) {
        val unit = (size.minDimension / matrix.width).toInt()
        if (unit == 0) return@Canvas
        val left = ((size.width - matrix.width * unit) / 2).toInt()
        val top = ((size.height - matrix.height * unit) / 2).toInt()
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) if (matrix.get(x, y))
            drawRect(Color(0xFF102824), Offset((left + x * unit).toFloat(), (top + y * unit).toFloat()), Size(unit.toFloat(), unit.toFloat()))
    }
}

@Composable
fun ScanRoomCodeButton(onCode: (String) -> Unit) = ScanRoomInvitationButton { onCode(it.code) }

@Composable
internal fun ScanRoomInvitationButton(onInvite: (RoomInvite) -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val sound = LocalStudioAudio.current
    val scope = rememberCoroutineScope()
    val latestInvite by rememberUpdatedState(onInvite)
    var open by rememberSaveable { mutableStateOf(false) }
    var live by rememberSaveable { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf("") }
    var denied by rememberSaveable { mutableStateOf(false) }
    var liveInvalidReported by rememberSaveable { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var epoch by rememberSaveable { mutableIntStateOf(0) }
    var pickerEpoch by rememberSaveable { mutableIntStateOf(-1) }
    fun accept(value: RoomInvite) {
        if (!open) return
        live = false
        open = false
        sound.play(StudioCue.SCAN_OK)
        if (studioPrefs(context).getBoolean("haptics", true)) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        latestInvite(value)
    }
    fun invalid(hint: String) {
        if (!open) return
        message = hint
        sound.play(StudioCue.SCAN_INVALID)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted; live = granted
        message = if (granted) "" else "相机权限未开启。也可以从相册选择二维码。"
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val requested = pickerEpoch
        if (uri != null && open && requested == epoch) scope.launch {
            reading = true
            val code = withContext(Dispatchers.IO) {
                runCatching {
                    val bitmap = loadChosenImage(context, uri, 1100) ?: return@runCatching null
                    try {
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        RoomQrCodec.readInvitation(RGBLuminanceSource(bitmap.width, bitmap.height, pixels))
                    } finally {
                        bitmap.recycle()
                    }
                }.getOrNull()
            }
            if (!open || requested != epoch) return@launch
            reading = false
            if (code != null) accept(code) else invalid("未识别到凑一桌房间码，请选择包含完整二维码的图片。")
        }
    }
    OutlinedButton(onClick = {
        epoch++
        open = true
        live = false
        reading = false
        message = ""
        denied = false
        liveInvalidReported = false
    }) { Text("扫码加入") }
    if (open) AlertDialog(
        onDismissRequest = { open = false; live = false },
        title = { Text("扫描房间码") },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (live && context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    LiveRoomScanner(Modifier.fillMaxWidth().height(210.dp).clip(RoundedCornerShape(12.dp)),
                        onCode = { if (open) accept(it) },
                        onInvalid = {
                            if (!liveInvalidReported) {
                                liveInvalidReported = true
                                invalid("这不是凑一桌的棋桌邀请，请扫描房间中的二维码。")
                            }
                        },
                        onError = { live = false; message = "相机暂时不可用，可以从相册选取二维码。" })
                    Text("将房间二维码放入取景框。", style = MaterialTheme.typography.bodySmall)
                } else {
                    Button(onClick = {
                        denied = false
                        message = ""
                        liveInvalidReported = false
                        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) live = true
                        else permission.launch(Manifest.permission.CAMERA)
                    }, enabled = !reading) { Text("打开相机") }
                }
                OutlinedButton(onClick = {
                    live = false; pickerEpoch = epoch
                    try { picker.launch(arrayOf("image/*")) }
                    catch (_: android.content.ActivityNotFoundException) { message = "没有可用的图片选择器。" }
                }, enabled = !reading) { Text(if (reading) "正在识别…" else "从相册识别") }
                if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodyMedium)
                if (denied) TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))) }
                }) { Text("系统权限设置") }
            }
        },
        confirmButton = { TextButton(onClick = { live = false; open = false }) { Text("返回") } }
    )
}
