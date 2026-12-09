package com.kc.board.net

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kc.board.shared.profile.PlayerNickname
import com.kc.board.shared.table.TableAction
import com.kc.board.shared.table.TableGame
import com.kc.board.shared.table.TableSession
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.random.asKotlinRandom
import com.kc.board.shared.score.ScoreBook
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.asSharedFlow

/** Process-scoped nearby room. Opening rule pages or rotating the display preserves the connection. */
class RoomController internal constructor(context: Context) {
    private val context: Context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val aiScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    private val preferences = context.getSharedPreferences("kboard-room-resume", Context.MODE_PRIVATE)
    private val random = SecureRandom()
    private var generation = 0
    private var transport: RoomTransport? = null
    private var authority: RoomAuthority? = null
    private var hostLink: RoomLink? = null
    private var nonce: String? = null
    private var joinSent = false
    private var timeoutSequence = 0
    private var requestingDescription = false
    private var preferDiscovery = false
    private var match = 0
    private var syncing = false
    private var replayGeneration = 0
    private var replaying = false
    private var latestSnapshot: Update.Snapshot? = null
    private val pendingSteps = java.util.ArrayDeque<Update.Step>()
    private var waitingForDiscovery = false
    private var retryUntil = 0L
    private val portraits = mutableMapOf<String, String>()
    private val incoming = mutableMapOf<RoomLink, Rate>()
    private data class Detached(val host: RoomAuthority, val adapter: RoomTransport, val rates: MutableMap<RoomLink, Rate>)
    private val detached = mutableMapOf<Int, Detached>()
    private class Rate(var start: Long, var count: Int = 0)
    private data class Ticket(val room: NearbyRoom, val name: String, val spectator: Boolean,
        val avatar: String, val identity: RoomIdentity, val token: String = "", val endpoint: LanEndpoint? = null)

    private var ticket: Ticket? = loadTicket()
    var lanEndpoints by mutableStateOf(emptyList<LanEndpoint>())
        private set
    var directOffer by mutableStateOf<NearbyRoom?>(null)
        private set
    private val localSignals = MutableSharedFlow<RoomSignal>(extraBufferCapacity = 16)
    internal val signals = localSignals.asSharedFlow()
    var state by mutableStateOf(ticket?.let {
        RoomState(phase = RoomPhase.DISCONNECTED, transport = it.room.transport, roomCode = it.room.id, instance = it.room.instance,
            paused = true, message = RESTORED_HINT)
    } ?: RoomState())
        private set

    fun discover(transport: NearbyTransport) {
        if (transport == NearbyTransport.INTERNET) return
        if (state.phase == RoomPhase.DISCOVERING && state.transport == transport) return
        if (state.phase in setOf(RoomPhase.PLAYING, RoomPhase.LOBBY)) return
        resetTransport()
        clearTicket(); retryUntil = 0L
        state = RoomState(phase = RoomPhase.DISCOVERING, transport = transport)
        install(transport)
        safely { this.transport?.discover() }
    }

    internal fun host(transport: NearbyTransport, game: TableGame, seats: Int = 2, name: String = "房主",
        spectator: Boolean = false, avatar: String = "p0", rules: String = "", fillComputers: Boolean = false,
        pace: ComputerPace = ComputerPace.STANDARD, brain: com.kc.board.online.AiBrain = com.kc.board.online.AiBrain.BUILT_IN) {
        if (state.phase == RoomPhase.LOBBY || state.phase == RoomPhase.PLAYING || transport == NearbyTransport.INTERNET) return
        val slots = seats.coerceIn(maxOf(2, game.seatRange.first), game.seatRange.last)
        val roomRules = if (game.isDeal) rules.takeIf { com.kc.board.shared.deal.DealGames.validRules(game, it) }
            ?: com.kc.board.shared.deal.DealGames.defaultRules(game) else ""
        resetTransport(); clearTicket(); retryUntil = 0L
        state = RoomState(transport = transport)
        val code = random.nextInt(10000).toString().padStart(4, '0')
        val nonce = ByteArray(7).also(random::nextBytes).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        install(transport)
        val id = generation
        val host = RoomAuthority(code, game, slots, name, spectator, avatar,
            now = SystemClock::elapsedRealtime, die = { random.nextInt(6) + 1 }, instance = nonce,
            rules = roomRules, fillComputers = game.isDeal && fillComputers, pace = pace, random = random.asKotlinRandom(),
            post = { delay, block -> main.postDelayed({ if (generation == id) block() }, delay) },
            // This phone asks the model for the computer-filled seats (its own config, or its account's server quota).
            aiBrain = if (brain.builtIn || game !in com.kc.board.online.AiOpponents.supported || !fillComputers) null else { _, view, answer ->
                aiScope.launch {
                    val asked = com.kc.board.online.AiOpponents.decide(this@RoomController.context, brain, game, view)
                    answer((asked as? com.kc.board.online.AiAnswer.Move)?.move)
                }
            }) {
            if (generation == id) {
                state = it.copy(transport = transport)
                if (it.canStart && autoStarts(it)) main.postDelayed({
                    if (id == generation && state.canStart) authority?.start()
                }, 900)
            }
        }
        host.onLocalSignal = { if (generation == id) localSignals.tryEmit(it) }
        authority = host
        host.refresh()
        safely { this.transport?.host(code, game, nonce) }
        tick(id)
    }

    fun join(room: NearbyRoom, name: String = PlayerNickname.DEFAULT, spectator: Boolean = false, avatar: String = "p0") {
        if (state.phase == RoomPhase.LOBBY || state.phase == RoomPhase.PLAYING) return
        val current = state.nearby.firstOrNull { it.id == room.id && it.transport == room.transport }
        if (state.phase != RoomPhase.DISCOVERING || state.transport != room.transport || current == null) {
            state = state.copy(message = "请重新搜索附近房间"); return
        }
        if (room.ambiguous || current.ambiguous) { state = state.copy(message = "发现多个同码房间，请一位房主重新开桌"); return }
        if (room.instance.isEmpty() || room.instance != current.instance) { state = state.copy(message = "原棋桌已变化，请重新选择"); return }
        beginJoin(current, name, spectator, avatar, null)
    }

    fun joinDirect(endpoint: LanEndpoint, code: String = "", instance: String = "", name: String = PlayerNickname.DEFAULT,
                   spectator: Boolean = false, avatar: String = "p0") {
        if (state.phase == RoomPhase.LOBBY || state.phase == RoomPhase.PLAYING ||
            code.isNotEmpty() && !code.matches(Regex("[0-9]{4}")) ||
            instance.isNotEmpty() && (code.isEmpty() || !instance.matches(Regex("[a-f0-9]{14}")))) return
        resetTransport(); clearTicket()
        install(NearbyTransport.LAN)
        beginJoin(NearbyRoom(code, "", NearbyTransport.LAN, instance), name, spectator, avatar, endpoint)
    }

    /** Joins a room the KBoard server hosts; [code] and [instance] come from the server's room lookup. */
    fun joinInternet(code: String, instance: String, name: String = PlayerNickname.DEFAULT, spectator: Boolean = false,
                     avatar: String = "p0", title: String = "") {
        if (state.phase == RoomPhase.LOBBY || state.phase == RoomPhase.PLAYING ||
            !code.matches(Regex("[0-9]{4}")) || !instance.matches(Regex("[a-f0-9]{14}"))) return
        resetTransport(); clearTicket()
        install(NearbyTransport.INTERNET)
        beginJoin(NearbyRoom(code, title, NearbyTransport.INTERNET, instance), name, spectator, avatar, null)
    }

    private fun beginJoin(room: NearbyRoom, name: String, spectator: Boolean, avatar: String, endpoint: LanEndpoint?) {
        val identity = runCatching { RoomIdentity.create() }.getOrNull()
        if (identity == null) { state = state.copy(message = "本机无法生成棋桌身份，请重试"); return }
        val choice = Ticket(room, PlayerNickname.saved(name), spectator, avatar.takeIf(Avatars::valid) ?: "p0", identity,
            endpoint = endpoint)
        ticket = choice; retryUntil = 0L
        state = RoomState(phase = RoomPhase.JOINING, roomCode = room.id, instance = room.instance, transport = room.transport)
        joinTimeout(generation)
        safely {
            if (endpoint == null) transport?.connect(room.id, room.instance)
            else (transport as LanTransport).connectDirect(endpoint)
        }
    }

    fun confirmDirectRoom() {
        val offer = directOffer ?: return
        val choice = ticket ?: return
        if (state.phase != RoomPhase.JOINING || choice.room != offer || joinSent) return
        directOffer = null
        sendJoin(choice)
        joinTimeout(generation)
    }

    fun joinAsSpectator() {
        if (!state.spectatorOffer || !joinSent) return
        val choice = ticket?.copy(spectator = true) ?: return
        ticket = choice; state = state.copy(spectatorOffer = false, message = "正在以观众身份加入")
        sendJoin(choice)
        joinTimeout(generation)
    }
    /** Drops a leftover notice (e.g. "房主已关闭房间") before the user starts something new. */
    fun clearMessage() {
        if (state.phase == RoomPhase.IDLE && state.message.isNotEmpty()) state = state.copy(message = "")
    }

    fun cancelJoin() {
        val kind = state.transport
        val fromAddress = ticket?.endpoint != null
        leave()
        if (!fromAddress && kind != NearbyTransport.INTERNET) discover(kind)
    }

    fun updateProfile(name: String, avatar: String) {
        if (state.phase != RoomPhase.LOBBY && state.phase != RoomPhase.PLAYING) return
        val validAvatar = avatar.takeIf(Avatars::valid) ?: "p0"
        val clean = PlayerNickname.saved(name)
        ticket?.let {
            if (it.name == clean && it.avatar == validAvatar) return
            ticket = it.copy(name = clean, avatar = validAvatar)
            saveTicket(checkNotNull(ticket))
        }
        request(Request.Profile(clean, validAvatar))
    }

    fun reconnect() {
        if (state.phase != RoomPhase.DISCONNECTED) return
        val choice = ticket ?: return
        if (retryUntil == 0L) retryUntil = SystemClock.elapsedRealtime() + 30_000
        resetTransport()
        state = state.copy(phase = RoomPhase.JOINING, transport = choice.room.transport, paused = true,
            message = "正在寻找原房间", nearby = emptyList())
        install(choice.room.transport)
        joinTimeout(generation)
        if (choice.room.transport == NearbyTransport.INTERNET) {
            // The server keeps the room; go straight back to it.
            waitingForDiscovery = false
            safely { transport?.connect(choice.room.id, choice.room.instance) }
            return
        }
        val endpoint = choice.endpoint
        waitingForDiscovery = endpoint == null || preferDiscovery
        safely {
            if (waitingForDiscovery || endpoint == null) transport?.discover()
            else (transport as LanTransport).connectDirect(endpoint)
        }
    }

    fun setReady(ready: Boolean) = request(Request.Ready(ready))
    fun requestSeat() = request(Request.Claim)
    fun standUp() = request(Request.Watch)
    fun askSwap(seat: Int) = request(Request.Swap(seat))
    fun answerSwap(accept: Boolean) = request(Request.Answer(accept))
    fun startGame() = request(Request.Start)
    fun backToLobby() = request(Request.NextRound)
    fun replaceDisconnected(seat: Int) = request(Request.Assign(seat))
    fun takeOver(seat: Int) = request(Request.TakeOver(seat))
    fun endInterrupted() = request(Request.EndInterrupted)
    fun submit(action: TableAction) {
        if (action is TableAction.Roll) { roll(); return }
        play(action)
    }
    fun roll() = play(null)

    /** Deal games: submit a move against the view currently shown. */
    fun act(move: String) {
        if (state.phase != RoomPhase.PLAYING || state.deal == null || state.mySeat < 0) return
        request(Request.Act(matchId(), state.dealRevision, move))
    }
    fun adjustScore(seat: Int, delta: Int, note: String) = request(Request.Adjust(seat, delta, note.take(40)))
    fun resetScores() = request(Request.ResetScores)

    /** With computer fill-in the host chooses when to deal; a full table of ready players still starts by itself. */
    private fun autoStarts(room: RoomState) = !room.fillComputers || room.members.size == room.seats

    private fun play(action: TableAction?) {
        if (state.phase != RoomPhase.PLAYING || state.paused || state.endedEarly || state.table?.finished != false ||
            state.mySeat < 0 || syncing) return
        request(Request.Play(matchId(), state.revision, action))
    }
    private fun matchId() = authority?.matchId ?: match

    private fun request(command: Request) {
        val owner = authority
        if (owner != null) owner.handle(null, command)
        else if (state.phase == RoomPhase.LOBBY || state.phase == RoomPhase.PLAYING) {
            hostLink?.send(RoomWire.encode(command))
        }
    }

    /** A departing moderator can pass the controls on while this device keeps serving the peers. */
    fun leaveAndKeepRoom() {
        val owner = authority
        val adapter = transport
        if (owner == null || adapter == null || !owner.hasRemoteMember) { leave(); return }
        val id = generation
        detached[id] = Detached(owner, adapter, incoming.toMutableMap())
        transport = null; authority = null
        resetTransport()
        owner.detachHost()
        clearTicket(); retryUntil = 0L; state = RoomState()
        tickDetached(id)
    }
    /** Another player sits at the table and is connected: dissolving mid-game would take their game away. */
    private fun othersSeated() = state.members.any { it.connected && it.seat >= 0 && it.seat != state.mySeat }

    fun dissolve() {
        if (!state.isHost) return
        val own = authority
        if (own != null && own.inPlay && othersSeated()) { state = state.copy(message = RoomAuthority.IN_PLAY_DISSOLVE); return }
        if (authority != null) {
            localSignals.tryEmit(RoomSignal.CLOSED)
            leave()
        } else {
            dissolving = true
            request(Request.Dissolve)
        }
    }
    /** Set while this host's own dissolve request is in flight, so the server's goodbye reads right. */
    private var dissolving = false
    private fun tickDetached(id: Int) {
        main.postDelayed({
            val room = detached[id] ?: return@postDelayed
            if (room.host.canStopDetached) {
                detached.remove(id)
                room.adapter.close()
            } else {
                room.host.tick()
                tickDetached(id)
            }
        }, 1000)
    }

    fun leave() {
        authority?.close()
        // A brief flush lets the remote distinguish voluntary departure from radio loss.
        if (authority == null) hostLink?.send(RoomWire.encode(Request.Leave))
        resetTransport(afterFlush = true); retryUntil = 0L; clearTicket(); dissolving = false
        state = RoomState()
    }
    fun close() {
        leave()
        detached.values.forEach { it.host.close(); it.adapter.close() }; detached.clear()
    }

    private fun install(kind: NearbyTransport) {
        val id = generation
        val callbacks = object : NearbyEvents {
            override fun found(room: NearbyRoom) {
                if (id != generation || room.party) return
                if (waitingForDiscovery && ticket?.room?.id == room.id) {
                    if (room.ambiguous || room.instance != ticket?.room?.instance) {
                        onDisconnect("找到同码的其他棋桌，正在等待原房间", true)
                        return
                    }
                    waitingForDiscovery = false
                    safely { transport?.connect(room.id, room.instance) }
                } else if (state.phase == RoomPhase.DISCOVERING) {
                    val rooms = state.nearby.toMutableList()
                    val index = rooms.binarySearchBy(room.id) { it.id }
                    if (index >= 0) rooms[index] = room else rooms.add(-index - 1, room)
                    state = state.copy(nearby = rooms)
                }
            }
            override fun lost(code: String) {
                if (id == generation && state.phase == RoomPhase.DISCOVERING) state = state.copy(nearby = state.nearby.filterNot { it.id == code })
            }
            override fun opened(link: RoomLink) {
                val background = detached[id]
                val owner = if (id == generation) authority else background?.host
                if (id != generation && owner == null) { link.close(); return }
                if (owner != null) {
                    (background?.rates ?: incoming)[link] = Rate(SystemClock.elapsedRealtime())
                    owner.issueChallenge(link)
                    main.postDelayed({
                        if ((id == generation || id in detached) && !owner.connected(link)) link.close()
                    }, RoomAuthority.CHALLENGE_TTL)
                } else {
                    val choice = ticket
                    if (choice == null || hostLink != null || state.phase != RoomPhase.JOINING) { link.close(); return }
                    hostLink = link; syncing = true
                }
            }
            override fun received(link: RoomLink, frame: ByteArray) {
                val background = detached[id]
                if (id != generation && background == null) return
                val owner = if (id == generation) authority else background?.host
                if (owner != null) {
                    val rate = (background?.rates ?: incoming)[link] ?: return
                    val now = SystemClock.elapsedRealtime()
                    if (now - rate.start >= 1000) { rate.start = now; rate.count = 0 }
                    if (++rate.count > 64) { link.close(); return }
                    val command = RoomWire.request(frame)
                    if (command == null) { link.close(); return }
                    if (owner.connected(link)) {
                        if (command is Request.Join) link.close() else owner.handle(link, command)
                    } else if (command is Request.Join) owner.connect(link, command)
                    else if (command == Request.Identify && kind == NearbyTransport.LAN) owner.identify(link)
                    else link.close()
                } else if (hostLink === link) {
                    val update = RoomWire.update(frame)
                    if (update == null) onDisconnect("对方房间版本或数据不兼容", false)
                    else accept(update)
                }
            }
            override fun closed(link: RoomLink) {
                val background = detached[id]
                if (id != generation && background == null) return
                (background?.rates ?: incoming).remove(link)
                val owner = if (id == generation) authority else background?.host
                if (owner != null) owner.disconnect(link)
                else if (hostLink === link || state.phase == RoomPhase.JOINING) {
                    val reason = if (state.phase == RoomPhase.JOINING && ticket?.endpoint != null && !joinSent)
                        "此地址未完成棋桌验证，请核对端口并确认双方使用兼容的弈叙版本。"
                    else "与房主的连接已中断"
                    onDisconnect(reason, true)
                }
            }
            override fun failure(message: String) {
                if (id == generation) onDisconnect(message, ticket?.token?.isNotEmpty() == true)
                else detached.remove(id)?.let { it.host.close(); it.adapter.close() }
            }
        }
        transport = when (kind) {
            NearbyTransport.LAN -> LanTransport(context, callbacks, { values ->
                if (id == generation) {
                    lanEndpoints = values
                    val current = ticket
                    if (authority == null && current != null && values.isNotEmpty()) ticket = current.copy(endpoint = values.first())
                }
            }, { notice -> if (id == generation) state = state.copy(message = notice) })
            NearbyTransport.BLE -> BleTransport(context, callbacks)
            NearbyTransport.INTERNET -> InternetTransport(context, callbacks, "room") { com.kc.board.online.AccountStore.token(context) }
        }
    }

    private fun sendJoin(choice: Ticket) {
        val challenge = nonce ?: return
        val signature = runCatching { choice.identity.sign(choice.room.id, choice.room.instance, challenge, choice.token) }.getOrNull()
        if (signature == null) { onDisconnect("无法验证本机的房间身份", false); return }
        joinSent = true
        hostLink?.send(RoomWire.encode(Request.Join(choice.room.id, choice.name, choice.token, choice.spectator,
            choice.avatar, choice.room.instance, choice.identity.publicKey, signature)))
    }
    private fun accept(update: Update) {
        when (update) {
            is Update.Challenge -> {
                val choice = ticket ?: return
                if (state.phase != RoomPhase.JOINING || nonce != null || !update.instance.matches(Regex("[a-f0-9]{14}")) ||
                    choice.room.instance.isNotEmpty() && update.instance != choice.room.instance ||
                    !update.nonce.matches(Regex("[a-f0-9]{48}"))) {
                    onDisconnect("房间身份验证失败", false); return
                }
                nonce = update.nonce
                if (choice.room.instance.isEmpty() && choice.endpoint != null && choice.token.isEmpty()) {
                    requestingDescription = true
                    ticket = choice.copy(room = choice.room.copy(instance = update.instance))
                    hostLink?.send(RoomWire.encode(Request.Identify))
                } else sendJoin(choice)
            }
            is Update.Description -> {
                val choice = ticket ?: return
                if (!requestingDescription || joinSent || choice.room.instance != update.instance ||
                    choice.room.id.isNotEmpty() && choice.room.id != update.code) {
                    onDisconnect("地址对应的房间与邀请不符，请向房主核对。", false); return
                }
                requestingDescription = false
                val room = choice.room.copy(id = update.code, title = update.game.roomTitle())
                ticket = choice.copy(room = room)
                state = state.copy(roomCode = room.id, instance = room.instance, game = update.game)
                directOffer = room
            }
            Update.SeatFull -> if (joinSent) state = state.copy(spectatorOffer = true, message = "棋手席已满，可以选择观战")

            is Update.Avatar -> {
                if (update.key.startsWith('h') && Avatars.valid(update.data) && Avatars.key(update.data) == update.key) {
                    if (portraits.size >= 64 && update.key !in portraits) portraits.remove(portraits.keys.first())
                    portraits[update.key] = update.data
                }
            }
            is Update.Roster -> {
                val choice = ticket ?: return
                val roster = update.state
                if (!joinSent || roster.roomCode != choice.room.id || roster.instance != choice.room.instance || runCatching { UUID.fromString(update.token) }.isFailure) {
                    onDisconnect("房间身份校验失败", false); return
                }
                if (choice.token.isNotEmpty() && choice.token != update.token) { onDisconnect("重连凭据无效", false); return }
                if (choice.token.isEmpty()) { ticket = choice.copy(token = update.token); saveTicket(checkNotNull(ticket)) }
                val changed = match != update.match || state.phase == RoomPhase.JOINING
                val oldTable = state.table.takeIf { !changed && roster.phase == RoomPhase.PLAYING }
                val oldDeal = state.deal.takeIf { !changed && roster.phase == RoomPhase.PLAYING }
                if (changed || roster.phase != RoomPhase.PLAYING) {
                    clearReplay(); syncing = roster.phase == RoomPhase.PLAYING && !roster.game.isDeal
                }
                val message = if (changed) "" else state.message
                state = roster.copy(transport = choice.room.transport, table = oldTable, revision = oldTable?.revision ?: 0,
                    members = roster.members.map(::withPortrait), watchers = roster.watchers.map(::withPortrait),
                    message = message, paused = roster.paused, deal = oldDeal, dealRevision = if (oldDeal != null) state.dealRevision else 0,
                    scores = state.scores)
                retryUntil = 0L; preferDiscovery = false; match = update.match
                if (roster.isHost && roster.canStart && autoStarts(roster)) {
                    val current = generation
                    main.postDelayed({ if (generation == current && state.canStart) startGame() }, 900)
                }
            }
            is Update.Snapshot -> {
                if (update.match != match || state.phase != RoomPhase.PLAYING) return
                syncing = true; pendingSteps.clear(); latestSnapshot = update
                if (!replaying) replayLatest()
            }
            is Update.Step -> {
                if (update.match != match || state.phase != RoomPhase.PLAYING) return
                if (syncing) {
                    if (pendingSteps.size >= 256) { pendingSteps.clear(); hostLink?.send(RoomWire.encode(Request.Sync)) }
                    else pendingSteps.addLast(update)
                } else acceptStep(update)
            }
            is Update.Deal -> {
                if (update.match != match || state.phase != RoomPhase.PLAYING || !state.game.isDeal) return
                if (state.deal != null && update.revision < state.dealRevision) return
                state = state.copy(deal = update.view, dealRevision = update.revision, message = "")
            }
            is Update.Scores -> {
                val book = ScoreBook.decode(update.encoded) ?: return
                if (book.seats != state.seats && state.seats > 0) return
                state = state.copy(scores = book)
            }
            is Update.Error -> {
                swapSignal(update.reason)?.let { localSignals.tryEmit(it) }
                state = state.copy(message = update.reason)
            }
            is Update.Closed -> {
                if (state.phase == RoomPhase.LOBBY || state.phase == RoomPhase.PLAYING || state.phase == RoomPhase.DISCONNECTED)
                    localSignals.tryEmit(RoomSignal.CLOSED)
                else if (state.phase == RoomPhase.JOINING) localSignals.tryEmit(RoomSignal.CONNECTION_FAILED)
                val t = state.transport
                resetTransport(); clearTicket(); retryUntil = 0L
                state = RoomState(transport = t, message = if (dissolving) "棋桌已解散" else update.reason)
                dissolving = false
            }
        }
    }

    private fun clearReplay() {
        replayGeneration++; replaying = false; syncing = false; latestSnapshot = null; pendingSteps.clear()
    }
    private fun replayLatest() {
        val snapshot = latestSnapshot ?: return
        latestSnapshot = null
        replaying = true
        val epoch = replayGeneration
        fun commit(table: TableSession?) {
            if (epoch != replayGeneration || snapshot.match != match || state.phase != RoomPhase.PLAYING) return
            replaying = false
            // A newer snapshot supersedes the journal that was decoding.
            if (latestSnapshot != null) { replayLatest(); return }
            if (table == null || table.game != state.game || table.playerCount != state.seats) {
                onDisconnect("棋局同步数据无效", false); return
            }
            syncing = false; state = state.copy(table = table, revision = table.revision)
            while (pendingSteps.isNotEmpty() && !syncing) acceptStep(pendingSteps.removeFirst())
        }
        if (snapshot.encoded.length < 128) commit(TableSession.decode(snapshot.encoded))
        else replays.execute {
            val result = runCatching { TableSession.decode(snapshot.encoded) }.getOrNull()
            main.post { commit(result) }
        }
    }
    private fun acceptStep(update: Update.Step) {
        val table = state.table
        if (table != null && update.revision <= table.revision) return
        if (table == null || update.revision != table.revision + 1 || !table.apply(update.action, update.seat)) {
            syncing = true; pendingSteps.clear()
            hostLink?.send(RoomWire.encode(Request.Sync)); return
        }
        state = state.copy(table = table, revision = table.revision, message = "")
    }
    private fun withPortrait(member: SeatInfo) = member.copy(avatar = if (member.avatar.startsWith('h')) portraits[member.avatar] ?: "p0" else member.avatar)

    private fun joinTimeout(id: Int) {
        val attempt = ++timeoutSequence
        main.postDelayed({
            if (id == generation && attempt == timeoutSequence && state.phase == RoomPhase.JOINING && !state.spectatorOffer && directOffer == null) onDisconnect("寻找或连接房间超时，请确认对方已打开兼容的弈叙棋桌。", true)
        }, if (state.transport == NearbyTransport.BLE) 60_000 else 15_000)
    }
    private fun tick(id: Int) {
        main.postDelayed({ if (id == generation && authority != null) { authority?.tick(); tick(id) } }, 1000)
    }
    private fun onDisconnect(reason: String, retry: Boolean) {
        val choice = ticket
        val previous = state
        if (previous.phase == RoomPhase.JOINING && choice?.endpoint != null && choice.token.isNotEmpty()) preferDiscovery = !waitingForDiscovery
        resetTransport()
        if (choice == null || choice.token.isEmpty()) {
            if (previous.phase != RoomPhase.IDLE) localSignals.tryEmit(RoomSignal.CONNECTION_FAILED)
            clearTicket(); state = RoomState(transport = previous.transport, message = reason); return
        }
        state = previous.copy(phase = RoomPhase.DISCONNECTED, paused = true, message = reason)
        if (!retry) return
        val now = SystemClock.elapsedRealtime()
        if (retryUntil == 0L) retryUntil = now + 30_000
        val id = generation
        if (now < retryUntil) main.postDelayed({ if (id == generation && state.phase == RoomPhase.DISCONNECTED) reconnect() }, 1800)
        else retryUntil = 0L
    }
    private inline fun safely(block: () -> Unit) {
        try { block() } catch (_: SecurityException) { onDisconnect("缺少附近设备权限，请在系统设置中允许后重试", false) }
        catch (_: Exception) { onDisconnect("通信设备不可用，请检查连接后重试", false) }
    }
    private fun resetTransport(afterFlush: Boolean = false) {
        generation++; val old = transport
        transport = null; authority = null; hostLink = null; nonce = null
        directOffer = null; requestingDescription = false; joinSent = false; lanEndpoints = emptyList()
        clearReplay(); waitingForDiscovery = false; incoming.clear(); portraits.clear(); match = 0
        if (afterFlush && old != null) main.postDelayed({ old.close() }, 500)
        else old?.close()
    }

    private fun loadTicket(): Ticket? = runCatching {
        val code = preferences.getString("code", "").orEmpty()
        val token = preferences.getString("token", "").orEmpty()
        require(code.matches(Regex("[0-9]{4}"))); UUID.fromString(token)
        val kind = NearbyTransport.valueOf(preferences.getString("kind", "").orEmpty())
        val instance = preferences.getString("instance", "").orEmpty()
        require(instance.matches(Regex("[a-f0-9]{14}")))
        val publicKey = preferences.getString("sign-public", "").orEmpty().also { require(it.length in 64..256) }
        val privateKey = preferences.getString("sign-private", "").orEmpty().also { require(it.length in 64..1024) }
        Ticket(NearbyRoom(code, "", kind, instance), PlayerNickname.saved(preferences.getString("name", null)),
            preferences.getBoolean("watch", false), preferences.getString("avatar", "p0") ?: "p0", RoomIdentity(publicKey, privateKey), token,
            if (kind == NearbyTransport.LAN) preferences.getString("lan-endpoint", null)?.let(LanEndpoint::parse) else null)
    }.getOrNull()
    private fun saveTicket(value: Ticket) {
        preferences.edit().putString("code", value.room.id).putString("kind", value.room.transport.name).putString("instance", value.room.instance)
            .putString("lan-endpoint", value.endpoint?.address)
            .putString("sign-public", value.identity.publicKey).putString("sign-private", value.identity.privateKey)
            .putString("token", value.token).putString("name", value.name).putString("avatar", value.avatar)
            .putBoolean("watch", value.spectator).apply()
    }
    private fun clearTicket() { ticket = null; preferDiscovery = false; preferences.edit().clear().apply() }

    companion object {
        /** The note a remembered room starts with; the lobby card already says the same, so the page hides it there. */
        const val RESTORED_HINT = "上次的房间可尝试重连"
        private val replays = Executors.newFixedThreadPool(2) { job -> Thread(job, "kb-room-replay").apply { isDaemon = true } }
        @Volatile private var instance: RoomController? = null
        fun get(context: Context): RoomController = instance ?: synchronized(this) {
            instance ?: RoomController(context.applicationContext).also { instance = it }
        }
    }
}
