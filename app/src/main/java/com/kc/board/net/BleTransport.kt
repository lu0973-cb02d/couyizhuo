@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION", "MissingPermission")

package com.kc.board.net

import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import com.kc.board.shared.table.TableGame
import java.util.ArrayDeque
import java.util.UUID

/** GATT traffic uses writes with response upstream and confirmed-by-stack sequential notifications downstream. */
internal class BleTransport(private val context: Context, private val events: NearbyEvents) : RoomTransport {
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter get() = manager?.adapter
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private var scanning = false
    private var advertising = false
    private var server: BluetoothGattServer? = null
    private var client: BluetoothGatt? = null
    private var serverTx: BluetoothGattCharacteristic? = null
    private var clientRx: BluetoothGattCharacteristic? = null
    private var clientPeer: BlePeer? = null
    private var discoveringServices = false
    private var announcement: ByteArray? = null
    private var notifying: BlePeer? = null
    private val clients = linkedMapOf<String, BlePeer>()
    private val directory = RoomDirectory<BluetoothDevice>(events)
    private val expiry = object : Runnable {
        override fun run() {
            if (closed || !scanning) return
            val old = android.os.SystemClock.elapsedRealtime() - 15_000
            directory.expire(old)
            main.postDelayed(this, 5000)
        }
    }

    private fun onMain(block: () -> Unit) { main.post { if (!closed) block() } }

    override fun discover() {
        if (scanning) return
        val scanner = adapter?.bluetoothLeScanner ?: return events.failure("请先打开蓝牙")
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(listOf(filter), settings, scan)
        scanning = true; main.postDelayed(expiry, 5000)
    }

    private val scan = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            val data = result.scanRecord?.getServiceData(ParcelUuid(SERVICE)) ?: return
            if (data.size != 13 || data[0].toInt() != RoomWire.VERSION) return
            val party = data[1] == PartyMarker.BLE
            val game = TableGame.entries.getOrNull(data[1].toInt())
            if (game == null && !party) return
            val code = String(data, 2, 4, Charsets.US_ASCII)
            if (code.any { it !in '0'..'9' }) return
            onMain {
                if (!scanning) return@onMain
                val instance = data.copyOfRange(6, 13).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
                val room = NearbyRoom(code, game?.roomTitle() ?: PartyMarker.TITLE, NearbyTransport.BLE, instance,
                    signal = BleSignal.fromRssi(result.rssi), party = party)
                directory.seen(result.device.address, room, result.device, android.os.SystemClock.elapsedRealtime())
            }
        }
        override fun onScanFailed(err: Int) = onMain { events.failure("蓝牙搜索失败（$err），请检查权限和蓝牙开关") }
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false; main.removeCallbacks(expiry)
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scan) }
    }

    override fun host(code: String, game: TableGame, instance: String, party: Boolean) {
        if (adapter?.isEnabled != true) return events.failure("请先打开蓝牙")
        if (adapter?.bluetoothLeAdvertiser == null) return events.failure("该设备无法发布蓝牙房间")
        announcement = byteArrayOf(RoomWire.VERSION.toByte(), if (party) PartyMarker.BLE else game.ordinal.toByte()) + code.toByteArray(Charsets.US_ASCII) +
            ByteArray(7) { instance.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val gatt = manager?.openGattServer(context, hostCallbacks) ?: return events.failure("无法打开蓝牙房间")
        server = gatt
        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(BluetoothGattCharacteristic(RX, BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE))
        val tx = BluetoothGattCharacteristic(TX, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        tx.addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        service.addCharacteristic(tx); serverTx = tx
        if (!gatt.addService(service)) events.failure("蓝牙服务注册失败")
    }

    private fun advertise() {
        val advertiser = adapter?.bluetoothLeAdvertiser ?: return events.failure("设备不支持蓝牙广播")
        val uuid = ParcelUuid(SERVICE)
        // Put the service UUID and its thirteen-byte room record in separate 31-byte legacy advertisements.
        val primary = AdvertiseData.Builder().addServiceUuid(uuid).build()
        val response = AdvertiseData.Builder().addServiceData(uuid, checkNotNull(announcement)).build()
        val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setConnectable(true).setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).build()
        advertiser.startAdvertising(settings, primary, response, advertisingCb)
        advertising = true
    }
    private val advertisingCb = object : AdvertiseCallback() {
        override fun onStartFailure(err: Int) = onMain { events.failure("蓝牙房间广播失败（$err）") }
    }

    private inner class BlePeer(val device: BluetoothDevice, val hostSide: Boolean) : FlushingLink {
        var active = true
        var subscribed = false
        var mtu = 23
        var writing = false
        private val timer = Runnable { if (active && writing) close() }
        private val queue = ArrayDeque<ByteArray>()
        private var offset = 0
        private var queued = 0
        private val early = ArrayDeque<ByteArray>()
        private var earlyBytes = 0
        var retries = 0
        private var inFlight = 0
        private var draining = false
        private val guard = if (hostSide) InboundGuard.forHost() else InboundGuard.forClient()
        private val input = FrameReader({ frame ->
            // Frames are delivered synchronously on the main thread here, so only the rate needs limiting.
            if (draining) return@FrameReader
            if (!guard.rate() || !guard.reserve()) close()
            else try { events.received(this, frame) } finally { guard.release() }
        }, if (hostSide) 16 * 1024 else RoomWire.MAX_FRAME)
        fun receive(bytes: ByteArray) {
            if (!active) return
            if (!subscribed) {
                if (!hostSide && earlyBytes + bytes.size <= 512) { early.addLast(bytes); earlyBytes += bytes.size } else close()
                return
            }
            try { input.append(bytes) } catch (_: IllegalArgumentException) { close() }
        }
        fun activate() {
            if (subscribed || !active) return
            subscribed = true; events.opened(this)
            while (early.isNotEmpty() && active) receive(early.removeFirst())
            earlyBytes = 0
        }
        fun hasData() = active && subscribed && queue.isNotEmpty()
        fun chunk(): ByteArray {
            val data = queue.first
            val end = minOf(data.size, offset + (mtu - 3).coerceIn(20, 512))
            inFlight = end - offset
            return data.copyOfRange(offset, end)
        }
        fun complete() {
            if (!active || queue.isEmpty()) return
            offset += inFlight
            if (offset == queue.first.size) { queued -= queue.removeFirst().size; offset = 0 }
            inFlight = 0; writing = false; retries = 0; main.removeCallbacks(timer)
            if (draining && queue.isEmpty()) close()
        }
        fun deadline() {
            main.removeCallbacks(timer)
            main.postDelayed(timer, 12_000)
        }
        override fun closeAfterFlush() {
            if (!active || draining) return
            if (queue.isEmpty()) { close(); return }
            draining = true
            main.postDelayed({ if (active) close() }, 3000)
        }
        override fun send(bytes: ByteArray) {
            if (draining) return
            if (!hasCapacity(bytes)) { if (active) close(); return }
            val data = framed(bytes); queued += data.size; queue.addLast(data)
            if (hostSide) pumpNotifications() else pumpWrite(this)
        }
        private fun hasCapacity(bytes: ByteArray) = active && queue.size < 128 && queued + bytes.size <= 1024 * 1024
        override fun close() {
            if (!active) return
            active = false; writing = false; main.removeCallbacks(timer); queue.clear()
            if (hostSide) {
                clients.remove(device.address)
                if (notifying === this) notifying = null
                runCatching { server?.cancelConnection(device) }
            } else {
                runCatching { client?.disconnect() }; runCatching { client?.close() }
                client = null; clientPeer = null
            }
            if (!closed) { events.closed(this); if (hostSide) pumpNotifications() }
        }
    }

    private var notifyCooldown = false
    private fun pumpNotifications() {
        if (notifying != null || notifyCooldown || closed) return
        // Move the selected device to the tail so an avatar transfer cannot monopolize the room.
        val peer = clients.values.firstOrNull { it.hasData() } ?: return
        val tx = serverTx ?: return
        val gatt = server ?: return
        clients.remove(peer.device.address); clients[peer.device.address] = peer
        val bytes = peer.chunk()
        notifying = peer; peer.writing = true
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 33) gatt.notifyCharacteristicChanged(peer.device, tx, false, bytes) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            else { tx.value = bytes; gatt.notifyCharacteristicChanged(peer.device, tx, false) }
        }.getOrDefault(false)
        if (ok) peer.deadline() else {
            notifying = null; peer.writing = false
            if (++peer.retries > 3) peer.close()
            else {
                notifyCooldown = true
                main.postDelayed({ notifyCooldown = false; pumpNotifications() }, 75L * peer.retries)
            }
        }
    }

    private val hostCallbacks = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) = onMain {
            if (status == BluetoothGatt.GATT_SUCCESS && service.uuid == SERVICE) {
                runCatching { advertise() }.onFailure { events.failure("未获蓝牙广播权限") }
            } else events.failure("注册蓝牙服务失败（$status）")
        }
        override fun onConnectionStateChange(d: BluetoothDevice, status: Int, state: Int) = onMain {
            if (state == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                if (d.address !in clients && clients.size < RoomAuthority.MAX_MEMBERS) {
                    val peer = BlePeer(d, true); clients[d.address] = peer
                    main.postDelayed({ if (peer.active && !peer.subscribed) peer.close() }, 20_000)
                } else if (d.address !in clients) server?.cancelConnection(d)
            } else if (state == BluetoothProfile.STATE_DISCONNECTED) clients[d.address]?.close()
        }
        override fun onMtuChanged(d: BluetoothDevice, mtu: Int) = onMain { clients[d.address]?.mtu = mtu }
        override fun onDescriptorReadRequest(d: BluetoothDevice, request: Int, offset: Int, desc: BluetoothGattDescriptor) = onMain {
            val ok = desc.uuid == CCCD && offset == 0
            val data = if (clients[d.address]?.subscribed == true) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            server?.sendResponse(d, request, if (ok) 0 else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, if (ok) data else null)
        }
        override fun onDescriptorWriteRequest(d: BluetoothDevice, request: Int, desc: BluetoothGattDescriptor,
            prepared: Boolean, response: Boolean, offset: Int, value: ByteArray) = onMain {
            val peer = clients[d.address]
            val ok = desc.uuid == CCCD && !prepared && offset == 0 && peer != null &&
                value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            if (response) server?.sendResponse(d, request, if (ok) 0 else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
            if (ok) peer.activate()
        }
        override fun onCharacteristicWriteRequest(d: BluetoothDevice, request: Int, ch: BluetoothGattCharacteristic,
            prepared: Boolean, response: Boolean, offset: Int, value: ByteArray) = onMain {
            val peer = clients[d.address]
            val ok = ch.uuid == RX && response && !prepared && offset == 0 && peer?.subscribed == true && value.size in 1..512
            if (response) server?.sendResponse(d, request, if (ok) 0 else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
            if (ok) peer.receive(value)
        }
        override fun onExecuteWrite(d: BluetoothDevice, request: Int, execute: Boolean) = onMain {
            server?.sendResponse(d, request, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
        }
        override fun onNotificationSent(d: BluetoothDevice, status: Int) = onMain {
            val peer = notifying?.takeIf { it.device.address == d.address } ?: return@onMain
            notifying = null
            if (status == BluetoothGatt.GATT_SUCCESS) peer.complete() else peer.close()
            pumpNotifications()
        }
    }

    override fun connect(code: String, instance: String) {
        val d = directory.endpoint(code, instance) ?: return events.failure("房间已变化或房间码冲突，请重新搜索")
        stopScan()
        clientPeer = BlePeer(d, false); discoveringServices = false
        client = d.connectGatt(context, false, clientCallbacks, BluetoothDevice.TRANSPORT_LE)
        if (client == null) events.failure("无法连接蓝牙房间")
    }

    private fun beginServiceDiscovery(g: BluetoothGatt) {
        if (closed || client !== g || discoveringServices) return
        discoveringServices = true
        if (!g.discoverServices()) events.failure("找不到蓝牙房间服务")
    }
    private fun pumpWrite(peer: BlePeer) {
        if (closed || peer.writing || !peer.hasData()) return
        val g = client ?: return
        val rx = clientRx ?: return
        val bytes = peer.chunk()
        peer.writing = true
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(rx, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            else {
                rx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; rx.value = bytes; g.writeCharacteristic(rx)
            }
        }.getOrDefault(false)
        if (ok) peer.deadline() else {
            if (++peer.retries > 3) peer.close()
            else main.postDelayed({ peer.writing = false; if (peer.active) pumpWrite(peer) }, 75L * peer.retries)
        }
    }

    private val clientCallbacks = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) = onMain {
            if (g !== client) return@onMain
            if (status != 0 || state == BluetoothProfile.STATE_DISCONNECTED) { clientPeer?.close(); return@onMain }
            if (state == BluetoothProfile.STATE_CONNECTED) {
                if (g.requestMtu(247)) main.postDelayed({ beginServiceDiscovery(g) }, 3500)
                else beginServiceDiscovery(g)
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = onMain {
            if (g !== client) return@onMain
            if (status == 0) clientPeer?.mtu = mtu
            beginServiceDiscovery(g)
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = onMain {
            if (g !== client) return@onMain
            val svc = g.getService(SERVICE)
            val tx = svc?.getCharacteristic(TX)
            clientRx = svc?.getCharacteristic(RX)
            val descriptor = tx?.getDescriptor(CCCD)
            if (status != 0 || tx == null || descriptor == null || clientRx == null || !g.setCharacteristicNotification(tx, true)) {
                events.failure("对方没有兼容的蓝牙棋房服务"); return@onMain
            }
            val ok = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            else { descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(descriptor) }
            if (!ok) events.failure("蓝牙房间订阅失败")
        }
        override fun onDescriptorWrite(g: BluetoothGatt, desc: BluetoothGattDescriptor, status: Int) = onMain {
            if (g !== client || desc.uuid != CCCD) return@onMain
            val peer = clientPeer ?: return@onMain
            if (status != 0) { events.failure("无法订阅房间状态"); return@onMain }
            peer.activate()
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            val bytes = ch.value?.clone() ?: return
            onMain { if (g === client && ch.uuid == TX) clientPeer?.receive(bytes) }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) = onMain {
            if (g === client && ch.uuid == TX) clientPeer?.receive(value)
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) = onMain {
            if (g !== client || ch.uuid != RX) return@onMain
            val peer = clientPeer ?: return@onMain
            if (status != 0) peer.close() else { peer.complete(); pumpWrite(peer) }
        }
    }

    override fun close() {
        if (closed) return
        closed = true; stopScan()
        if (advertising) runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertisingCb) }
        clients.values.toList().forEach { it.close() }; clientPeer?.close()
        runCatching { server?.close() }; server = null; serverTx = null
    }

    private companion object {
        val SERVICE = UUID.fromString("643cc498-b612-4cd5-8465-2a759621a1f0")
        val RX = UUID.fromString("643cc499-b612-4cd5-8465-2a759621a1f0")
        val TX = UUID.fromString("643cc49a-b612-4cd5-8465-2a759621a1f0")
        val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
