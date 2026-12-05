@file:Suppress("DEPRECATION", "MissingPermission")

package com.kc.board.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.kc.board.shared.table.TableGame
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

internal class LanTransport @JvmOverloads constructor(
    private val context: Context, private val events: NearbyEvents,
    private val endpoints: (List<LanEndpoint>) -> Unit = {},
    private val warning: (String) -> Unit = {},
) : RoomTransport {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicast: WifiManager.MulticastLock? = null
    private val main = Handler(Looper.getMainLooper())
    private var closing = false
    @Volatile private var server: ServerSocket? = null
    private val links = java.util.Collections.newSetFromMap(ConcurrentHashMap<SocketLink, Boolean>())
    private val directory = RoomDirectory<NsdServiceInfo>(events)
    private var discovery: NsdManager.DiscoveryListener? = null
    private var registration: NsdManager.RegistrationListener? = null

    private fun post(block: () -> Unit) { main.post { if (!closing) block() } }
    private fun multicast() {
        if (multicast == null) multicast = runCatching {
            wifi?.createMulticastLock("kboard-discovery")?.apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
    }
    override fun host(code: String, game: TableGame, instance: String, party: Boolean) {
        multicast()
        thread(isDaemon = true, name = "kb-lan-accept") {
            val socket = runCatching { ServerSocket(0) }.getOrElse {
                post { events.failure("未能监听 Wi-Fi / 热点端口，请检查网络连接") }; return@thread
            }
            val nearbyAddresses = localEndpoints(socket.localPort)
            main.post {
                if (closing) socket.close()
                else {
                    server = socket
                    endpoints(nearbyAddresses)
                    runCatching { announce(code, if (party) PartyMarker.LAN else game.name.first(), instance, socket.localPort) }
                        .onFailure { warning("Wi-Fi / 热点发现暂不可用，可通过邀请中的地址直连。") }
                }
            }
            try {
                while (!socket.isClosed) {
                    val peer = socket.accept()
                    if (links.size >= RoomAuthority.MAX_MEMBERS + 2) peer.close()
                    else runCatching { attach(peer, true) }.onFailure { runCatching { peer.close() } }
                }
            } catch (_: Exception) {
                if (!socket.isClosed) post { events.failure("Wi-Fi / 热点连接已中断") }
            }
        }
    }

    private fun localEndpoints(port: Int): List<LanEndpoint> {
        val candidates = linkedSetOf<InetAddress>()
        runCatching {
            val networks = context.getSystemService(ConnectivityManager::class.java)
            for (network in networks.allNetworks) {
                val flags = networks.getNetworkCapabilities(network) ?: continue
                if (flags.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || flags.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                    networks.getLinkProperties(network)?.linkAddresses?.forEach { candidates.add(it.address) }
            }
        }
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList()?.filter { iface ->
                iface.isUp && !iface.isLoopback && isLanInterfaceName(iface.name)
            }?.forEach { candidates.addAll(it.inetAddresses.toList()) }
        }
        return candidates.filterNot { it.isLoopbackAddress || it.isAnyLocalAddress || it.isMulticastAddress }
            .sortedBy { when { it is Inet4Address -> 0; !it.isLinkLocalAddress -> 1; else -> 2 } }
            .mapNotNull { it.hostAddress?.substringBefore('%')?.let { host -> LanEndpoint.from(host, port) } }.distinct().take(8)
    }

    private fun announce(code: String, letter: Char, instance: String, listenPort: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = "KB2-$code-$letter-$instance"
            serviceType = TYPE
            port = listenPort
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(service: NsdServiceInfo) = Unit
            override fun onServiceUnregistered(service: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(service: NsdServiceInfo, err: Int) {
                post { warning("Wi-Fi / 热点发现暂不可用（$err），可通过邀请中的地址直连。") }
            }
            override fun onUnregistrationFailed(service: NsdServiceInfo, err: Int) = Unit
        }
        registration = listener
        checkNotNull(nsd).registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    override fun discover() {
        if (discovery != null) return
        val manager = nsd ?: return events.failure("系统无法搜索附近房间，可以输入地址直连。")
        multicast()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, err: Int) {
                post { events.failure("未能搜索房间（$err），请连接同一 Wi-Fi") }
            }
            override fun onStopDiscoveryFailed(type: String, err: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                val m = NAME.find(info.serviceName) ?: return
                val code = m.groupValues[1]
                val party = m.groupValues[2] == PartyMarker.LAN.toString()
                val game = TableGame.entries.firstOrNull { it.name.first().toString() == m.groupValues[2] }
                if (game == null && !party) return
                val title = game?.roomTitle() ?: PartyMarker.TITLE
                post {
                    directory.seen(info.serviceName, NearbyRoom(code, title, NearbyTransport.LAN, m.groupValues[3], party = party), info)
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                post { directory.lost(info.serviceName) }
            }
        }
        discovery = listener
        manager.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    override fun connect(code: String, instance: String) {
        val info = directory.endpoint(code, instance) ?: return events.failure("房间已变化或房间码冲突，请重新搜索")
        val manager = nsd ?: return events.failure("系统无法解析附近房间，可以输入地址直连。")
        manager.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, err: Int) {
                post { events.failure("未能解析房间地址（$err），请重试") }
            }
            override fun onServiceResolved(target: NsdServiceInfo) {
                post {
                    stopDiscovery()
                    val addresses = if (Build.VERSION.SDK_INT >= 34) target.hostAddresses else listOfNotNull(target.host)
                    if (target.port !in 1..65535 || addresses.isEmpty()) return@post events.failure("房间地址不可用")
                    dial(target.port) { addresses.distinct().take(4) }
                }
            }
        })
    }

    fun connectDirect(endpoint: LanEndpoint) {
        stopDiscovery()
        dial(endpoint.port) {
            val address = InetAddress.getByName(endpoint.host)
            if (address !is java.net.Inet6Address || !address.isLinkLocalAddress || address.scopeId != 0) listOf(address)
            else NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }
                .mapNotNull { iface -> runCatching { java.net.Inet6Address.getByAddress(null, address.address, iface) }.getOrNull() }.take(4)
        }
    }

    private fun dial(port: Int, addresses: () -> List<InetAddress>) {
        thread(isDaemon = true, name = "kb-lan-connect") {
            for (address in runCatching(addresses).getOrDefault(emptyList())) {
                val socket = Socket()
                try {
                    socket.connect(InetSocketAddress(address, port), 4000)
                    val endpoint = address.hostAddress?.let { LanEndpoint.from(it, port) }
                    if (endpoint != null) post { endpoints(listOf(endpoint)) }
                    attach(socket, false)
                    return@thread
                } catch (_: Exception) { runCatching { socket.close() } }
            }
            post { events.failure("无法连接到房主，请核对地址和端口，并确认双方的网络允许设备互通。") }
        }
    }

    private fun attach(socket: Socket, hosting: Boolean) {
        socket.tcpNoDelay = true
        socket.keepAlive = true
        socket.soTimeout = 18_000
        val link = SocketLink(socket, if (hosting) 16 * 1024 else RoomWire.MAX_FRAME, hosting)
        links += link
        main.post {
            if (closing) link.close()
            else { events.opened(link); link.start() }
        }
    }

    private inner class SocketLink(val socket: Socket, val incomingLimit: Int, hosting: Boolean) : FlushingLink {
        val alive = AtomicBoolean(true)
        @Volatile private var draining = false
        private val guard = if (hosting) InboundGuard.forHost() else InboundGuard.forClient()
        val pending = ArrayBlockingQueue<ByteArray>(128)
        val queuedBytes = AtomicInteger()
        private var writer: Thread? = null
        fun start() {
            writer = thread(isDaemon = true, name = "kb-lan-write") {
                try {
                    val out = DataOutputStream(socket.getOutputStream().buffered())
                    while (alive.get()) {
                        val bytes = pending.poll(4000, TimeUnit.MILLISECONDS)
                        if (bytes == null) { out.writeInt(0); out.flush(); continue }
                        if (bytes === CLOSE_AFTER_FLUSH) {
                            // Everything queued before this marker is on the wire; half-close, then drop the socket.
                            runCatching { socket.shutdownOutput() }
                            main.postDelayed({ close() }, 500)
                            return@thread
                        }
                        queuedBytes.addAndGet(-bytes.size)
                        out.writeInt(bytes.size); out.write(bytes); out.flush()
                    }
                } catch (_: Exception) { close() }
            }
            thread(isDaemon = true, name = "kb-lan-read") {
                try {
                    val input = DataInputStream(socket.getInputStream().buffered())
                    while (alive.get() && !draining) {
                        val size = input.readInt()
                        require(guard.rate())
                        if (size == 0) continue
                        require(size in 4..incomingLimit)
                        val data = ByteArray(size).also(input::readFully)
                        require(guard.reserve())
                        post { guard.release(); if (!draining) events.received(this, data) }
                    }
                } catch (_: Exception) { close() }
            }
        }
        override fun send(bytes: ByteArray) {
            if (!alive.get() || draining) return
            if (queuedBytes.addAndGet(bytes.size) > 1024 * 1024 || !pending.offer(bytes)) close()
        }
        override fun closeAfterFlush() {
            if (!alive.get() || draining) return
            draining = true
            // The writer closes after the marker; the timer covers a writer stuck on a stalled socket.
            if (!pending.offer(CLOSE_AFTER_FLUSH)) { close(); return }
            main.postDelayed({ close() }, 3000)
        }
        override fun close() {
            if (!alive.compareAndSet(true, false)) return
            runCatching { socket.close() }; writer?.interrupt(); links.remove(this)
            post { events.closed(this) }
        }
    }

    private fun stopDiscovery() {
        val listener = discovery ?: return
        discovery = null
        runCatching { nsd?.stopServiceDiscovery(listener) }
        if (server == null) {
            runCatching { multicast?.release() }; multicast = null
        }
    }
    override fun close() {
        if (closing) return
        closing = true
        stopDiscovery()
        registration?.let { runCatching { nsd?.unregisterService(it) } }; registration = null
        runCatching { server?.close() }; server = null
        // toArray() is the only snapshot that is safe while reader threads remove their own links;
        // Kotlin's toList() reads size first and can then call next() on an emptied iterator.
        links.toTypedArray().forEach { it.close() }
        runCatching { multicast?.release() }; multicast = null
    }

    companion object {
        private val CLOSE_AFTER_FLUSH = ByteArray(0)
        private const val TYPE = "_kboard._tcp."
        private val NAME = Regex("^KB2-([0-9]{4})-([A-Z])-([a-f0-9]{14})(?: |\\(|$)")
    }
}
