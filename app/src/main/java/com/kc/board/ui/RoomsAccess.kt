package com.kc.board.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.kc.board.net.NearbyTransport

internal enum class RoomOperation { SEARCH, FIND_CODE, HOST, JOIN, RECONNECT }
private enum class AccessStage { CHECK, PERMISSION, OPEN_ENABLE, OPEN_SETTINGS, DENIED, LOCATION, DISABLED, UNAVAILABLE }

@Composable
internal fun RoomAccess(
    transport: NearbyTransport,
    operation: RoomOperation,
    onReady: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val latestReady by rememberUpdatedState(onReady)
    val latestCancel by rememberUpdatedState(onCancel)
    var stage by rememberSaveable(transport, operation) { mutableStateOf(AccessStage.CHECK) }
    val isHost = operation == RoomOperation.HOST
    val required = when {
        transport != NearbyTransport.BLE -> emptyList()
        Build.VERSION.SDK_INT >= 31 -> listOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            if (isHost) Manifest.permission.BLUETOOTH_ADVERTISE else Manifest.permission.BLUETOOTH_SCAN,
        )
        isHost -> emptyList()
        else -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        stage = if (required.all { p -> context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED }) {
            AccessStage.CHECK
        } else {
            AccessStage.DENIED
        }
    }
    val enableRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        stage = if (bluetoothReady(context)) AccessStage.CHECK else AccessStage.DISABLED
    }
    val settingsRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        stage = when {
            required.any { p -> context.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED } -> AccessStage.DENIED
            !bluetoothReady(context) -> AccessStage.DISABLED
            !isHost && Build.VERSION.SDK_INT < 31 && !locationReady(context) -> AccessStage.LOCATION
            else -> AccessStage.CHECK
        }
    }

    LaunchedEffect(operation, transport, stage) {
        if (stage != AccessStage.CHECK) return@LaunchedEffect
        if (transport != NearbyTransport.BLE) {
            latestReady()
            return@LaunchedEffect
        }
        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter
        if (adapter == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            stage = AccessStage.UNAVAILABLE
            return@LaunchedEffect
        }
        val missing = required.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            stage = AccessStage.PERMISSION
            permissionRequest.launch(missing.toTypedArray())
            return@LaunchedEffect
        }
        if (!bluetoothReady(context)) {
            stage = AccessStage.OPEN_ENABLE
            runCatching { enableRequest.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                .onFailure { stage = AccessStage.DISABLED }
            return@LaunchedEffect
        }
        if (!isHost && Build.VERSION.SDK_INT < 31 && !locationReady(context)) {
            stage = AccessStage.LOCATION
            return@LaunchedEffect
        }
        if (isHost && runCatching { adapter.bluetoothLeAdvertiser }.getOrNull() == null) {
            stage = AccessStage.UNAVAILABLE
            return@LaunchedEffect
        }
        latestReady()
    }

    if (stage !in listOf(AccessStage.DENIED, AccessStage.DISABLED, AccessStage.LOCATION, AccessStage.UNAVAILABLE)) return
    val title = when (stage) {
        AccessStage.DENIED -> "允许附近设备访问"
        AccessStage.DISABLED -> "打开蓝牙"
        AccessStage.LOCATION -> "打开系统定位"
        else -> if (isHost) "这台设备无法开启蓝牙棋桌" else "这台设备无法使用低功耗蓝牙"
    }
    val detail = when (stage) {
        AccessStage.DENIED -> if (Build.VERSION.SDK_INT >= 31) {
            "在应用权限中允许「附近的设备」，再继续连接棋桌。"
        } else {
            "此 Android 版本需要定位权限来发现附近的蓝牙棋桌。"
        }
        AccessStage.DISABLED -> "打开系统蓝牙，就可以继续连接附近的棋友。"
        AccessStage.LOCATION -> "此 Android 版本在系统定位开启时才会返回附近的蓝牙设备。"
        else -> if (isHost) "可以改用 Wi-Fi / 热点开房，或让另一台设备开启蓝牙棋桌。" else "两台设备连接同一 Wi-Fi 或热点后，可以使用 Wi-Fi / 热点联机。"
    }
    AlertDialog(
        onDismissRequest = { latestCancel() },
        title = { Text(title) },
        text = { Text(detail) },
        confirmButton = {
            if (stage == AccessStage.UNAVAILABLE) {
                TextButton(onClick = { latestCancel() }) { Text("返回") }
            } else {
                TextButton(onClick = {
                    val intent = when (stage) {
                        AccessStage.DENIED -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        AccessStage.LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                        else -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                    }
                    val previous = stage
                    stage = AccessStage.OPEN_SETTINGS
                    runCatching { settingsRequest.launch(intent) }.onFailure { stage = previous }
                }) { Text("打开设置") }
            }
        },
        dismissButton = if (stage == AccessStage.UNAVAILABLE) null else {
            { TextButton(onClick = { latestCancel() }) { Text("取消") } }
        },
    )
}

private fun bluetoothReady(context: Context): Boolean =
    runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)

private fun locationReady(context: Context): Boolean = runCatching {
    val manager = context.getSystemService(LocationManager::class.java) ?: return@runCatching false
    if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled
    else manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) || manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
}.getOrDefault(false)
