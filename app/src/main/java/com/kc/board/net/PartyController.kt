package com.kc.board.net

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kc.board.online.AccountStore
import com.kc.board.online.OnlineApi
import com.kc.board.online.OnlineException
import com.kc.board.shared.party.LedgerMode
import com.kc.board.shared.party.LedgerOp
import com.kc.board.shared.party.PartyLedger
import com.kc.board.shared.party.PartyTable
import com.kc.board.shared.party.PartyView
import com.kc.board.shared.table.TableGame
import com.kc.board.ui.PartyBooks
import com.kc.board.ui.PartyMeta
import com.kc.board.ui.profilePrefs
import com.kc.board.ui.readPlayerName
import com.kc.board.ui.studioPrefs
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.SecureRandom

/** How a shared party ledger is reached. */
enum class PartyLink { INTERNET, LAN, BLE }

enum class PartyPhase { IDLE, DISCOVERING, CONNECTING, CONNECTED, DISCONNECTED }

/** A nearby ledger seen while searching. */
data class PartyNearby(val code: String, val title: String, val link: PartyLink, val instance: String)

data class PartyState(
    val phase: PartyPhase = PartyPhase.IDLE,
    val link: PartyLink = PartyLink.INTERNET,
    /** Four-digit code others type to join. */
    val code: String = "",
    /** Nearby ledgers: identifies the host's table so a reused code is not confused with it. */
    val instance: String = "",
    /** The latest ledger from the host (server or host phone); null until the first one arrives. */
    val view: PartyView? = null,
    /** This phone holds the ledger for a nearby table (it ends when this phone leaves). */
    val hosting: Boolean = false,
    /** Nearby ledgers found while [phase] is DISCOVERING. */
    val nearby: List<PartyNearby> = emptyList(),
    /** Latest notice or refusal, for a snackbar/line of text. */
    val message: String = "",
    /** Portraits by player id ("p0".."p7" or a small photo), as far as the host has sent them. */
    val faces: Map<Int, String> = emptyMap(),
)

/**
 * Process-scoped shared party ledger ("联机账本"): internet ledgers live on the KBoard server, nearby
 * ones on the phone that opened them (Wi-Fi / hotspot or Bluetooth). Either way every phone only sends
 * requests and shows [PartyState.view]; see [com.kc.board.shared.party.PartyTable] for the rules.
 *
 * Everything here runs on the main thread (the transports post their events there).
 */
class PartyController internal constructor(context: Context) {
    private val context: Context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val scope = MainScope()
    private val random = SecureRandom()

    var state by mutableStateOf(PartyState())
        private set

    /** Bumped whenever the transport is replaced, so late events from an old one are ignored. */
    private var generation = 0
    private var transport: RoomTransport? = null

    // Guest side.
    private var hostLink: RoomLink? = null
    /** Nearby ledger to find again after a dropped connection. */
    private var target: PartyNearby? = null
    private var waitingForDiscovery = false

    // Host side (nearby ledgers this phone serves).
    private var table: PartyTable? = null
    /** Connected phones and the member each said it is (null until its `hello`). */
    private val guests = LinkedHashMap<RoomLink, Long?>()
    private var book: PartyMeta? = null
    private var broadcastQueued = false
    /** Host: each member's portrait as they sent it (or, for this phone, as saved in settings). */
    private val memberFaces = HashMap<Long, String>()
    private val faceAt = HashMap<Long, Long>()
    /** Guest: our portrait went out on this connection (only after the host showed it understands them). */
    private var sentFace = false

    /** This install's identity at nearby tables (not a secret: friends at one table, not strangers). */
    private val memberId: Long by lazy {
        val prefs = studioPrefs(context)
        prefs.getLong(MEMBER_KEY, 0L).takeIf { it > 0 } ?: run {
            var id: Long
            do { id = random.nextLong() and Long.MAX_VALUE } while (id == 0L)
            prefs.edit().putLong(MEMBER_KEY, id).apply()
            id
        }
    }

    // ---- Internet ----------------------------------------------------------------------------

    /** Internet: asks the server for a new ledger and joins it. Needs a signed-in account. */
    fun createOnline(title: String, mode: LedgerMode, chips: Int) {
        if (busy()) return
        if (AccountStore.token(context).isNullOrEmpty()) { state = state.copy(message = "请先加入服务器（设置 › 联机服务器）"); return }
        reset()
        state = PartyState(phase = PartyPhase.CONNECTING, link = PartyLink.INTERNET, message = "正在创建联机账本…")
        val id = generation
        scope.launch {
            try {
                val body = JSONObject().put("title", title).put("mode", mode.name).put("chips", chips)
                val code = OnlineApi.call(context, "POST", "/parties", body).optString("code")
                if (id != generation) return@launch
                if (!code.matches(CODE)) { state = PartyState(message = "服务器返回的账本信息无效"); return@launch }
                connectOnline(code)
            } catch (e: OnlineException) {
                if (id == generation) state = PartyState(message = e.message ?: "无法创建联机账本")
            }
        }
    }

    /** Internet: joins the ledger with this code. */
    fun joinOnline(code: String) {
        if (busy()) return
        if (!code.matches(CODE)) { state = state.copy(message = "请输入 4 位账本码"); return }
        if (AccountStore.token(context).isNullOrEmpty()) { state = state.copy(message = "请先加入服务器（设置 › 联机服务器）"); return }
        reset()
        state = PartyState(phase = PartyPhase.CONNECTING, link = PartyLink.INTERNET, code = code, message = "正在查找账本…")
        val id = generation
        scope.launch {
            try {
                OnlineApi.call(context, "GET", "/parties/$code")
                if (id == generation) connectOnline(code)
            } catch (e: OnlineException) {
                if (id != generation) return@launch
                state = PartyState(message = if (e.status == 404) "没有这个账本，请核对账本码" else e.message ?: "无法加入联机账本")
            }
        }
    }

    private fun connectOnline(code: String) {
        reset()
        install(PartyLink.INTERNET)
        state = PartyState(phase = PartyPhase.CONNECTING, link = PartyLink.INTERNET, code = code, message = "正在连接服务器…")
        safely { transport?.connect(code, "") }
        armConnectTimeout()
    }

    // ---- Nearby ------------------------------------------------------------------------------

    /** Nearby: this phone opens the ledger and serves it over [link] (LAN or BLE). */
    fun hostNearby(link: PartyLink, title: String, mode: LedgerMode, chips: Int) {
        if (link == PartyLink.INTERNET || busy()) return
        val created = PartyTable.create(title, memberId, readPlayerName(context), mode, chips)
            ?: run { state = state.copy(message = "无法用当前昵称开账本，请在设置里修改昵称"); return }
        reset()
        val code = (random.nextInt(9000) + 1000).toString()
        val instance = ByteArray(7).also(random::nextBytes).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        table = created
        book = PartyMeta(PartyBooks.newId(), created.title, System.currentTimeMillis())
        install(link)
        state = PartyState(phase = PartyPhase.CONNECTED, link = link, code = code, instance = instance, hosting = true,
            message = if (link == PartyLink.LAN) "已开账本，朋友连同一 Wi-Fi / 热点即可加入" else "已开账本，朋友打开蓝牙即可加入")
        safely { transport?.host(code, TableGame.GOMOKU, instance, party = true) }
        memberFaces[memberId] = ownFace()
        persistHosted()
        refreshOwnView()
    }

    /** Nearby: starts looking for ledgers over [link]; results appear in [PartyState.nearby]. */
    fun discover(link: PartyLink) {
        if (link == PartyLink.INTERNET) return
        if (state.phase == PartyPhase.DISCOVERING && state.link == link) return
        if (busy()) return
        reset()
        install(link)
        state = PartyState(phase = PartyPhase.DISCOVERING, link = link)
        safely { transport?.discover() }
    }

    /** Stops a search started by [discover]; does nothing while connected. */
    fun stopSearch() {
        if (state.phase != PartyPhase.DISCOVERING) return
        reset()
        state = PartyState(link = state.link)
    }

    /** Nearby: joins a ledger found by [discover]. */
    fun joinNearby(table: PartyNearby) {
        if (table.link == PartyLink.INTERNET || state.phase != PartyPhase.DISCOVERING || state.link != table.link) return
        target = table
        state = state.copy(phase = PartyPhase.CONNECTING, code = table.code, instance = table.instance, nearby = emptyList(),
            message = "正在连接账本…")
        safely { transport?.connect(table.code, table.instance) }
        armConnectTimeout()
    }

    // ---- At the table ------------------------------------------------------------------------

    /**
     * Sends [op]. Returns false without sending when it cannot apply to the current ledger (for instance
     * a bet above the balance), so a sheet can stay open; the host may still refuse it (see message).
     */
    fun send(op: LedgerOp): Boolean {
        val now = System.currentTimeMillis()
        table?.let { own ->
            if (!state.hosting) return false
            val error = own.act(memberId, op, now)
            if (error != null) { state = state.copy(message = error); return false }
            changed()
            return true
        }
        val link = hostLink
        val current = ledger
        if (link == null || current == null || state.phase != PartyPhase.CONNECTED) {
            state = state.copy(message = "还没连上账本，请稍候"); return false
        }
        val trial = PartyLedger.decode(current.encode()) ?: return false
        if (!trial.apply(op, now)) return false
        link.send(bytes("op\n" + op.encode()))
        return true
    }

    fun undo() {
        table?.let { own ->
            val error = own.undo(memberId)
            if (error != null) state = state.copy(message = error) else changed()
            return
        }
        val link = hostLink ?: return
        if (state.phase == PartyPhase.CONNECTED) link.send(bytes("undo"))
    }

    /** Tries the same ledger again after a dropped connection. */
    fun reconnect() {
        if (state.phase != PartyPhase.DISCONNECTED || state.hosting || state.code.isEmpty()) return
        if (state.link == PartyLink.INTERNET) {
            val keep = state.view
            connectOnline(state.code)
            state = state.copy(view = keep)
            return
        }
        val wanted = target ?: return
        val keep = state.view
        reset()
        install(wanted.link)
        target = wanted
        waitingForDiscovery = true
        state = PartyState(phase = PartyPhase.CONNECTING, link = wanted.link, code = wanted.code, instance = wanted.instance,
            view = keep, message = "正在寻找原账本…")
        safely { transport?.discover() }
        val id = generation
        main.postDelayed({
            if (id == generation && waitingForDiscovery) {
                reset(keepTarget = true)
                state = state.copy(phase = PartyPhase.DISCONNECTED, message = "附近没有找到原账本，请确认房主还开着凑一桌")
            }
        }, 20_000)
    }

    /** Leaves the ledger. For a nearby host this ends it for everyone. */
    fun leave() {
        if (table != null) {
            persistHosted()
            val closed = bytes(PartyTable.closed("房主已结束账本"))
            guests.keys.toList().forEach { it.send(closed); it.closeGracefully() }
            guests.clear()
            val link = state.link
            // Give the goodbye a moment to leave before the transport closes the sockets.
            val old = transport
            transport = null
            generation++
            main.postDelayed({ old?.close() }, 600)
            clearAll()
            state = PartyState(link = link, message = "账本已结束，账目已保存在本机")
            return
        }
        val link = state.link
        reset()
        state = PartyState(link = link)
    }

    /** Copies the current ledger into this phone's own books (single-device scorekeeper). */
    fun saveLocalCopy(): Boolean {
        if (table != null) { persistHosted(); return book != null }
        val view = state.view ?: return false
        val copy = PartyLedger.decode(view.ledger.encode()) ?: return false
        return runCatching {
            PartyBooks.save(studioPrefs(context), PartyMeta(PartyBooks.newId(), view.title, System.currentTimeMillis()), copy)
        }.isSuccess
    }

    /** For the UI: the ledger to show, even while reconnecting. */
    val ledger: PartyLedger? get() = state.view?.ledger

    // ---- Transport events --------------------------------------------------------------------

    private fun install(link: PartyLink) {
        val id = generation
        val events = object : NearbyEvents {
            override fun found(room: NearbyRoom) {
                if (id != generation || !room.party) return
                val wanted = target
                if (waitingForDiscovery && wanted != null && room.id == wanted.code) {
                    if (room.ambiguous || room.instance != wanted.instance) return
                    waitingForDiscovery = false
                    safely { transport?.connect(room.id, room.instance) }
                    armConnectTimeout()
                    return
                }
                if (state.phase != PartyPhase.DISCOVERING) return
                val others = state.nearby.filterNot { it.code == room.id }
                state = state.copy(nearby = if (room.ambiguous || room.instance.isEmpty()) others
                    else (others + PartyNearby(room.id, room.title, link, room.instance)).sortedBy { it.code })
            }

            override fun lost(code: String) {
                if (id == generation && state.phase == PartyPhase.DISCOVERING) state = state.copy(nearby = state.nearby.filterNot { it.code == code })
            }

            override fun opened(link: RoomLink) {
                if (id != generation) { link.close(); return }
                if (table != null) {
                    if (guests.size >= PartyLedger.MAX_PLAYERS + 4) { link.close(); return }
                    guests[link] = null
                    // A phone that never says who it is does not keep a slot.
                    main.postDelayed({ if (id == generation && guests.containsKey(link) && guests[link] == null) link.close() }, 10_000)
                    return
                }
                if (hostLink != null || state.phase != PartyPhase.CONNECTING) { link.close(); return }
                hostLink = link
                sentFace = false
                // Nearby hosts seat us by this; the server knows the account and only needs a first message.
                link.send(bytes("hello\n$memberId\n${readPlayerName(context)}"))
            }

            override fun received(link: RoomLink, frame: ByteArray) {
                if (id != generation) return
                val text = frame.toString(Charsets.UTF_8)
                if (table != null) hostReceived(link, text) else if (link === hostLink) guestReceived(text)
            }

            override fun closed(link: RoomLink) {
                if (id != generation) return
                if (table != null) {
                    if (guests.remove(link) != null) scheduleBroadcast()
                    return
                }
                if (link !== hostLink) return
                hostLink = null
                if (state.phase == PartyPhase.CONNECTED || state.phase == PartyPhase.CONNECTING)
                    state = state.copy(phase = PartyPhase.DISCONNECTED, message = "连接已断开，可以重新连接")
            }

            override fun failure(message: String) {
                if (id != generation) return
                state = when {
                    table != null -> state.copy(message = message)
                    state.phase == PartyPhase.CONNECTING && !waitingForDiscovery -> state.copy(phase = PartyPhase.DISCONNECTED, message = message)
                    else -> state.copy(message = message)
                }
            }
        }
        transport = when (link) {
            PartyLink.LAN -> LanTransport(context, events)
            PartyLink.BLE -> BleTransport(context, events)
            PartyLink.INTERNET -> InternetTransport(context, events, "party") { AccountStore.token(context) }
        }
    }

    private fun guestReceived(text: String) {
        val kind = text.substringBefore('\n')
        val rest = text.substringAfter('\n', "")
        when (kind) {
            "state" -> {
                val view = PartyView.parse(text) ?: return
                // Messages arrive in order; an older revision can only come from a stale duplicate.
                val known = state.view
                if (known != null && state.phase == PartyPhase.CONNECTED && view.revision < known.revision) return
                val first = state.phase != PartyPhase.CONNECTED
                state = state.copy(phase = PartyPhase.CONNECTED, view = view, message = if (first) "" else state.message)
            }
            "err" -> state = state.copy(message = rest.take(120))
            "face" -> {
                val (player, face) = PartyTable.parseFace(text) ?: return
                if (!Avatars.valid(face)) return
                state = state.copy(faces = state.faces + (player to face))
                if (!sentFace && state.link != PartyLink.INTERNET) {
                    sentFace = true
                    hostLink?.send(bytes("face\n" + ownFace()))
                }
            }
            "closed" -> {
                val saved = state.view != null && saveLocalCopy()
                reset()
                state = PartyState(link = state.link, view = state.view,
                    message = rest.take(80).ifEmpty { "账本已结束" } + if (saved) "，最终账目已存到本机" else "")
            }
        }
    }

    private fun hostReceived(link: RoomLink, text: String) {
        val own = table ?: return
        if (!guests.containsKey(link)) return
        val now = System.currentTimeMillis()
        val member = guests[link]
        if (member == null) {
            val hello = text.split('\n', limit = 3)
            val claimed = hello.getOrNull(1)?.toLongOrNull()
            if (hello.size != 3 || hello[0] != "hello" || claimed == null || claimed <= 0 || claimed == memberId) {
                link.send(bytes(PartyTable.closed("请把凑一桌更新到最新版本后再加入")))
                guests.remove(link); link.closeGracefully()
                return
            }
            // The same phone reconnecting replaces its old, possibly half-dead link.
            guests.entries.filter { it.value == claimed }.map { it.key }.forEach { guests.remove(it); it.close() }
            guests[link] = claimed
            val before = own.revision
            own.join(claimed, hello[2].take(40), now)?.let { link.send(bytes(PartyTable.error(it))) }
            if (own.revision != before) changed() else scheduleBroadcast()
            for ((player, who) in own.bindings) memberFaces[who]?.let { link.send(bytes(PartyTable.face(player, it))) }
            return
        }
        if (text.startsWith("hello\n")) return
        if (text.startsWith("face\n")) {
            val face = text.removePrefix("face\n")
            if (!acceptFace(memberFaces[member], faceAt[member], face, now) { Avatars.valid(it) }) return
            faceAt[member] = now
            memberFaces[member] = face
            val player = own.playerOf(member) ?: return
            // Everyone, the sender included: a guest's own card shows the portrait this echo carries.
            for ((other, who) in guests.toList()) if (who != null) other.send(bytes(PartyTable.face(player, face)))
            refreshOwnView()
            return
        }
        val error = own.request(member, text, now)
        if (error != null) link.send(bytes(PartyTable.error(error))) else changed()
    }

    // ---- Host bookkeeping --------------------------------------------------------------------

    private fun changed() {
        persistHosted()
        refreshOwnView()
        scheduleBroadcast()
    }

    private fun online(): Set<Long> = guests.values.filterNotNull().toSet() + memberId

    private fun refreshOwnView() {
        val own = table ?: return
        val faces = own.bindings.mapNotNull { (player, who) -> memberFaces[who]?.let { player to it } }.toMap()
        PartyView.parse(own.state(memberId, online()))?.let { state = state.copy(view = it, faces = faces) }
    }

    private fun ownFace(): String = profilePrefs(context).getString("avatar", "p0")?.takeIf(Avatars::valid) ?: "p0"

    /** Coalesces a burst of changes into one full-ledger message per phone (Bluetooth is slow). */
    private fun scheduleBroadcast() {
        if (broadcastQueued) return
        broadcastQueued = true
        val id = generation
        main.postDelayed({
            broadcastQueued = false
            if (id != generation) return@postDelayed
            val own = table ?: return@postDelayed
            val online = online()
            for ((link, member) in guests.toList()) if (member != null) link.send(bytes(own.state(member, online)))
            refreshOwnView()
        }, 80)
    }

    /** The host's ledger is kept as one of its own books, so nothing is lost if the app is closed. */
    private fun persistHosted() {
        val own = table ?: return
        val meta = book ?: return
        runCatching { PartyBooks.save(studioPrefs(context), meta, own.ledger) }
    }

    // ---- Plumbing ----------------------------------------------------------------------------

    private fun busy() = state.phase == PartyPhase.CONNECTED || (state.phase == PartyPhase.CONNECTING && hostLink != null)

    private fun armConnectTimeout() {
        val id = generation
        main.postDelayed({
            // CONNECTING means no ledger has arrived yet on this attempt.
            if (id == generation && state.phase == PartyPhase.CONNECTING && !waitingForDiscovery) {
                reset(keepTarget = true)
                state = state.copy(phase = PartyPhase.DISCONNECTED, message = "连接超时，请重试")
            }
        }, 20_000)
    }

    private fun reset(keepTarget: Boolean = false) {
        generation++
        val old = transport
        transport = null
        runCatching { old?.close() }
        if (!keepTarget) target = null
        clearAll()
    }

    private fun clearAll() {
        hostLink = null
        waitingForDiscovery = false
        table = null
        guests.clear()
        book = null
        broadcastQueued = false
        memberFaces.clear()
        faceAt.clear()
        sentFace = false
    }

    private inline fun safely(block: () -> Unit) {
        try { block() }
        catch (_: SecurityException) { fail("缺少附近设备权限，请在系统设置中允许后重试") }
        catch (_: Exception) { fail("通信设备不可用，请检查网络或蓝牙后重试") }
    }

    private fun fail(message: String) {
        val wasHosting = table != null
        reset(keepTarget = true)
        state = state.copy(phase = if (wasHosting) PartyPhase.IDLE else PartyPhase.DISCONNECTED, hosting = false, message = message)
    }

    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8)

    companion object {
        private const val MEMBER_KEY = "party.member"
        private val CODE = Regex("[0-9]{4}")

        @Volatile private var instance: PartyController? = null
        fun get(context: Context): PartyController = instance ?: synchronized(this) {
            instance ?: PartyController(context.applicationContext).also { instance = it }
        }
    }
}

/** Minimum gap between two portraits from the same member; a phone only sends one per connection. */
internal const val FACE_GAP_MS = 3_000L

/**
 * Whether the host takes a member's portrait: a real portrait, not the one already held, and not
 * hot on the heels of the previous one (each is ~11 KB and goes to every phone, BLE included).
 */
internal inline fun acceptFace(held: String?, lastAt: Long?, face: String, now: Long, valid: (String) -> Boolean): Boolean =
    face != held && (lastAt == null || now - lastAt >= FACE_GAP_MS) && valid(face)
