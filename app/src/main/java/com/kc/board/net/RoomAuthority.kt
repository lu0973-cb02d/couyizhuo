package com.kc.board.net

import com.kc.board.shared.deal.DealGames
import com.kc.board.shared.deal.DealSession
import com.kc.board.shared.deal.computerName
import com.kc.board.shared.profile.PlayerNickname
import com.kc.board.shared.score.ScoreBook
import com.kc.board.shared.score.boardResultDeltas
import com.kc.board.shared.table.TableAction
import com.kc.board.shared.table.TableGame
import com.kc.board.shared.table.TableSession
import java.util.UUID
import kotlin.random.Random

/** Single-threaded room authority shared by the LAN and GATT adapters. */
internal class RoomAuthority(
    val code: String, val game: TableGame, val slots: Int, name: String,
    watching: Boolean = false, avatar: String = "p0",
    private val now: () -> Long = System::currentTimeMillis,
    private val die: () -> Int = { Random.nextInt(1, 7) },
    val instance: String = "",
    /** Deal games: the host's room rules (see [DealGames]). */
    val rules: String = "",
    /** Deal games: empty seats are played by the host's computer instead of waiting for players. */
    val fillComputers: Boolean = false,
    /** Deal games: how long computer players (and stand-ins for dropped players) think before each move. */
    val pace: ComputerPace = ComputerPace.STANDARD,
    /** Shuffles deal-game decks and drives computer choices; rooms pass a secure source. */
    private val random: Random = Random.Default,
    /** Runs [block] on the authority's thread after a delay (computer moves, action timers). */
    private val post: (Long, () -> Unit) -> Unit = { _, _ -> },
    /**
     * Deal games: an AI model for the computer-filled seats (not for stand-ins of dropped players). Given the seat
     * and its encoded view, it answers once, on any thread, with a move or null; null or a move that no longer
     * fits leaves the step to the built-in computer. Null (the default) means the built-in computer throughout.
     */
    private val aiBrain: ((seat: Int, view: String, answer: (String?) -> Unit) -> Unit)? = null,
    private val onHost: (RoomState) -> Unit
) {
    private class Member(
        val token: String, var name: String, var avatar: String, var seat: Int, var link: RoomLink?,
        var connected: Boolean = true, var ready: Boolean = false, var offlineSince: Long = 0L
    ) {
        var avatarKey = Avatars.key(avatar)
        val sentAvatars = mutableSetOf<String>()
        var replaced = false
        var publicKey: String = ""
        var avatarAt = Long.MIN_VALUE / 2
        /** An avatar received inside [AVATAR_INTERVAL]; held back so no other broadcast can leak it early. */
        var pendingAvatar: String? = null
    }

    private val host = Member("", PlayerNickname.saved(name), avatar.takeIf(Avatars::valid) ?: "p0",
        if (watching) -1 else 0, null)
    var onLocalSignal: (RoomSignal) -> Unit = {}
    private val members = mutableListOf(host)
    private var moderator: Member? = host
    var terminated = false
        private set
    val canStopDetached get() = terminated || (!host.connected && members.none { it.connected } &&
        members.none { it !== host && it.seat >= 0 && now() - it.offlineSince < GRACE })
    val hasRemoteMember get() = members.any { it !== host && it.connected }
    private class Challenge(val nonce: String, val created: Long) { var joins = 0 }
    private val challenges = mutableMapOf<RoomLink, Challenge>()
    private val secrets = java.security.SecureRandom()
    private val queue = mutableListOf<Member>()
    private val swaps = mutableMapOf<Member, Pair<Member, Long>>()
    private var match = 0
    val matchId: Int get() = match
    private var table: TableSession? = null
    /** Deal games: the hidden-information table, held only here. */
    private var deal: DealSession? = null
    /** Seats the computer plays this sitting (filled at start; a vacated or long-offline seat joins them). */
    private var computers = emptySet<Int>()
    private var dealChangedAt = 0L
    private var computerPlanned = -1
    /** Score sheet for the room's lifetime, across sittings. */
    private val scores = ScoreBook(List(slots) { "${it + 1} 号位" })
    private val inMatch get() = table != null || deal != null
    /**
     * A board game has ended (or was called off) and its players may ask for another straight from the board:
     * Ready then means 再来一局, and once every seat agrees the moderator starts the next match on the same seats,
     * without the trip back to the waiting room (which stays for changing seats or rules).
     */
    private val rematchOpen get() = deal == null && table.let { it != null && (it.finished || endedEarly) }
    private var endedEarly = false
    private var lastTimeState: Pair<List<Int>, List<String>> = emptyList<Int>() to emptyList()
    private var hostMessage = ""
    init {
        require(slots in 2..9 && slots in game.seatRange)
        require(code.matches(Regex("[0-9]{4}")))
        require(!game.isDeal || DealGames.validRules(game, rules))
    }

    fun refresh() = publish()

    fun issueChallenge(link: RoomLink) {
        if (terminated || challenges.size >= MAX_MEMBERS + 2 || connected(link)) { link.close(); return }
        val nonce = RoomIdentity.challenge(secrets)
        challenges[link] = Challenge(nonce, now())
        link.send(RoomWire.encode(Update.Challenge(instance, nonce)))
    }

    fun identify(link: RoomLink) {
        if (!terminated && challenges.containsKey(link)) link.send(RoomWire.encode(Update.Description(code, instance, game)))
    }

    fun connect(link: RoomLink, join: Request.Join) {
        fun reject(message: String) {
            challenges.remove(link)
            link.send(RoomWire.encode(Update.Closed(message)))
            // Do not rely on the peer: drop the link once the terminal response has been written.
            link.closeGracefully()
        }
        if (terminated) return reject("该房间已关闭")
        if (join.instance != instance) return reject("该房间已更换，请获取新的邀请")
        if (join.code != code || members.any { it.link === link }) return reject("房间码不匹配")
        if (!Avatars.valid(join.avatar)) return reject("头像格式无效，请选择预设头像")
        val existing = join.token.takeIf(String::isNotEmpty)?.let { token -> members.find { it !== host && it.token == token } }
        if (join.token.isNotEmpty() && existing == null) return reject("原席位凭据已失效，请重新加入")
        val challenge = challenges[link]
        // Each unauthenticated link gets a few attempts; a full table must not allow endless signature checks.
        if (challenge != null && ++challenge.joins > MAX_JOIN_ATTEMPTS) return reject("尝试次数过多，请重新连接")
        val authentic = challenge != null && now() - challenge.created in 0L..CHALLENGE_TTL &&
            (existing == null || existing.publicKey == join.publicKey) && RoomIdentity.verify(code, instance, challenge.nonce, join)
        if (!authentic) return reject("身份验证失败，请重新连接")
        if (existing?.connected == true) {
            challenges.remove(link)
            link.send(RoomWire.encode(Update.Error("原连接仍在释放，请稍后重连")))
            link.closeGracefully()
            return
        }
        val member = if (existing != null) {
            val old = existing.link
            existing.link = link
            old?.close()
            existing.connected = true; existing.offlineSince = 0L
            existing.sentAvatars.clear()
            existing
        } else {
            if (members.size >= MAX_MEMBERS) return reject("房间已满")
            val seat = if (!inMatch && !join.watching) vacant() else -1
            if (!join.watching && seat < 0) { link.send(RoomWire.encode(Update.SeatFull)); return }
            Member(UUID.randomUUID().toString(), PlayerNickname.saved(join.name), join.avatar, seat, link).also { it.publicKey = join.publicKey; members.add(it) }
        }
        challenges.remove(link)
        electModerator()
        publish()
        table?.let { send(member, Update.Snapshot(match, it.encode())) }
        sendDeal(member)
        send(member, Update.Scores(scores.encode()))
    }

    fun connected(link: RoomLink): Boolean = members.any { it.link === link && it.connected }

    fun handle(link: RoomLink?, request: Request) {
        if (terminated) return
        val member = if (link == null) host else members.find { it.link === link && it.connected } ?: return
        when (request) {
            is Request.Join, Request.Identify -> return
            Request.Start -> { if (member === moderator) startBy(member); return }
            Request.NextRound -> { if (member === moderator) returnToLobbyBy(member); return }
            // Bringing in a substitute for a player who dropped keeps the game going, so any seated player may.
            is Request.Assign -> { if (member === moderator || member.seat >= 0) replaceBy(member, request.seat); return }
            Request.Dissolve -> {
                if (member !== moderator) return
                // Alone (or only with computers) nobody's game is affected.
                if (inPlay && members.any { it !== member && it.connected && it.seat >= 0 }) return fail(member, IN_PLAY_DISSOLVE)
                close(); return
            }
            is Request.Act -> return act(member, request)
            is Request.Adjust -> {
                if (member !== moderator) return fail(member, "只有房主可以调整分数")
                if (inPlay) return fail(member, "对局进行中不能调整，请等本局（本手）结束")
                adjust(member, request); return
            }
            Request.ResetScores -> {
                if (member !== moderator) return fail(member, "只有房主可以清零")
                if (inPlay) return fail(member, "对局进行中不能清零，请等本局（本手）结束")
                if (deal != null && DealGames.usesChips(game)) return fail(member, "牌局进行中不能清零，请先结束牌局")
                scores.reset(member.name, wallClock()); broadcastScores(); return
            }
            is Request.Profile -> {
                val newName = PlayerNickname.saved(request.name)
                if (!Avatars.valid(request.avatar)) return fail(member, "头像无效，请选择其他图片")
                // Nicknames apply at once (a roster costs no more than a Ready toggle). Avatars are what
                // amplify: each new image is fanned out to every member, so a member changes it at most
                // once per AVATAR_INTERVAL. A later avatar is held back and applied by tick(); the last
                // choice is never lost.
                val avatarChanged = request.avatar != member.avatar
                val holdAvatar = avatarChanged && now() - member.avatarAt < AVATAR_INTERVAL
                member.pendingAvatar = if (holdAvatar) request.avatar else null
                if (newName == member.name && (!avatarChanged || holdAvatar)) return
                member.name = newName
                if (avatarChanged && !holdAvatar) applyAvatar(member, request.avatar)
            }
            is Request.Ready -> {
                if (inMatch && !rematchOpen || member.seat < 0) return fail(member, "仅大厅内的玩家可以准备")
                member.ready = request.value
            }
            Request.Claim -> {
                if (member.seat >= 0 || member in queue) return
                queue += member
                if (!inMatch) promote()
            }
            Request.Watch -> {
                if (inMatch && member.seat >= 0) return fail(member, "本局结束后可以让座")
                queue.remove(member); cancelSwaps(member)
                member.seat = -1; member.ready = false
                promote()
            }
            is Request.Swap -> {
                if (inMatch || request.seat !in 0 until slots) return
                val other = members.find { it.seat == request.seat && it.connected } ?: return
                if (other === member) return
                if (other in swaps) return fail(member, "对方正在处理换席请求")
                cancelSwaps(member)
                swaps[other] = member to now()
            }
            is Request.Answer -> {
                if (inMatch) return
                val other = swaps.remove(member)?.first ?: return
                if (!request.accept && other.connected) fail(other, member.name + SWAP_DECLINED_SUFFIX)
                if (request.accept && other.connected) {
                    val old = member.seat; member.seat = other.seat; other.seat = old
                    member.ready = false; other.ready = false
                    queue.remove(member); queue.remove(other)
                    cancelSwaps(member); cancelSwaps(other)
                    fail(other, SWAP_ACCEPTED_TEXT)
                }
            }
            is Request.Play -> return play(member, request)
            Request.Sync -> {
                sendRoster(member)
                table?.let { send(member, Update.Snapshot(match, it.encode())) }
                sendDeal(member)
                send(member, Update.Scores(scores.encode()))
                return
            }
            Request.EndInterrupted -> {
                if (!mayEnd(member)) return fail(member, "暂时不能结束中断的对局")
                endedEarly = true
            }
            is Request.TakeOver -> {
                if (deal != null && member.seat < 0 && request.seat in computers && members.none { it.seat == request.seat }) {
                    queue.remove(member); member.seat = request.seat; member.ready = false
                    computers = computers - request.seat
                    publish(); broadcastDeal(); return
                }
                if (!inMatch || endedEarly || table?.finished == true || member.seat >= 0) return
                val old = members.find { it.seat == request.seat && replaceable(it) } ?: return
                transfer(old, member)
                if (deal != null) { publish(); broadcastDeal(); return }
            }
            Request.Leave -> {
                if (member === host) return
                if (deal != null && member.seat >= 0) {
                    // A player leaving a sitting hands the seat to the computer; the sitting continues.
                    computers = computers + member.seat
                    member.link = null
                    members.remove(member); queue.remove(member); cancelSwaps(member)
                    electModerator(); publish(); planComputers(); return
                }
                if (table != null && member.seat >= 0 && table?.finished == false && !endedEarly) {
                    // An exit from the room is a departure, not a game resignation.
                    member.offlineSince = now() - GRACE
                    member.link = null; member.connected = false; member.ready = false
                    cancelSwaps(member); electModerator(); publish(); return
                }
                member.link = null
                members.remove(member); queue.remove(member); cancelSwaps(member)
                electModerator()
                if (!inMatch) promote()
            }
        }
        publish()
    }

    private fun play(member: Member, request: Request.Play) {
        val active = table ?: return fail(member, "对局尚未开始")
        if (member.seat < 0 || paused() || endedEarly || active.finished) return fail(member, "当前无法走棋")
        if (request.match != match || request.revision != active.revision) {
            handle(member.link, Request.Sync)
            return fail(member, "局面已更新，请重新选择")
        }
        // A player requests a roll with no supplied value. Only this authority draws the die.
        if (request.action is TableAction.Roll) return fail(member, "骰点由房主产生")
        val action = request.action ?: run {
            if (game != TableGame.LUDO || member.seat != active.turnSeat) return fail(member, "当前无法掷骰")
            TableAction.Roll(die())
        }
        if (!active.apply(action, member.seat)) return fail(member, "这一步不符合规则")
        val step = RoomWire.encode(Update.Step(match, active.revision, member.seat, action))
        members.forEach { it.link?.send(step) }
        hostMessage = ""
        if (active.finished) {
            renameScores()
            val outcome = active.winnerSeat?.let { "${scores.names[it]} 胜" } ?: "和棋"
            scores.record(boardResultDeltas(game, slots, active.winnerSeat), "第 $match 局：$outcome", wallClock())
            broadcastScores()
        }
        onHost(view(host))
    }

    private fun act(member: Member, request: Request.Act) {
        val active = deal ?: return fail(member, "牌局尚未开始")
        if (member.seat < 0) return fail(member, "观战时不能操作")
        if (request.match != match || request.revision != active.revision) {
            sendDeal(member)
            return fail(member, "牌面已更新，请重新选择")
        }
        if (!active.act(member.seat, request.move)) return fail(member, "这一步不符合规则")
        hostMessage = ""
        dealChanged()
    }

    /** After every accepted deal change: settle scores, fan out per-seat views, schedule computers. */
    private fun dealChanged() {
        val active = deal ?: return
        dealChangedAt = now()
        active.takeSettlement()?.let { result ->
            renameScores()
            scores.record(result.deltas, result.summary, wallClock()); broadcastScores()
        }
        val seatedByComputer = (0 until slots).filter { seat -> seat in computers || members.none { it.seat == seat } }
        val topUps = DealGames.topUpComputers(game, rules, active, seatedByComputer)
        if (topUps.isNotEmpty()) {
            renameScores()
            for ((seat, delta) in topUps) scores.adjust(seat, delta, "电脑补充筹码", "自动", wallClock())
            broadcastScores()
        }
        broadcastDeal()
        onHost(view(host))
        planComputers()
    }

    private fun computerDriven(seat: Int): Boolean = seat in computers || members.none { it.seat == seat } ||
        members.any { it.seat == seat && !it.connected && now() - it.offlineSince >= STAND_IN_DELAY }

    /**
     * A game or a hand is being played. The moderator then has no say over it: no dissolving, adjusting or
     * resetting until the game ends or the hand is settled (a player who leaves cannot stop it either).
     */
    val inPlay: Boolean get() = deal?.let { !it.betweenHands } ?: table.let { it != null && !it.finished && !endedEarly }

    /** A model is thinking for a computer seat; its answer re-plans whatever changed meanwhile. */
    private var aiPending = false

    private fun planComputers() {
        val active = deal ?: return
        val due = active.waiting().filter(::computerDriven)
        if (due.isEmpty() || computerPlanned == active.revision) return
        computerPlanned = active.revision
        val revision = active.revision
        val sitting = match
        // Choose now and wait a pace that suits the move, so a raise looks considered and a ready-up is quick.
        val seat = due.min()
        val brain = aiBrain
        if (brain != null && seat in computers) {
            if (aiPending) return
            aiPending = true
            brain(seat, active.view(seat)) { asked ->
                post(0) {
                    aiPending = false
                    val current = deal
                    if (terminated) return@post
                    if (current == null || sitting != match) { planComputers(); return@post }
                    computerPlanned = -1
                    if (!computerDriven(seat)) { planComputers(); return@post }
                    // Others may have acted meanwhile (bets are placed together); an answer that is still legal stands.
                    if (asked != null && current.act(seat, asked)) { dealChanged(); return@post }
                    // The table moved on and the answer no longer fits: ask about the new state.
                    if (current.revision != revision) { planComputers(); return@post }
                    val fallback = current.computerMove(seat, COMPUTER_LEVEL, random)
                    if (fallback != null && current.act(seat, fallback)) dealChanged() else planComputers()
                }
            }
            return
        }
        val move = active.computerMove(seat, COMPUTER_LEVEL, random) ?: return
        post(pace.delayFor(game, move, random)) {
            val current = deal
            if (terminated || current == null || sitting != match || current.revision != revision) return@post
            computerPlanned = -1
            if (computerDriven(seat) && current.act(seat, move)) dealChanged()
        }
    }

    private fun adjust(by: Member, request: Request.Adjust) {
        if (request.seat !in 0 until slots || request.delta == 0) return fail(by, "调整无效")
        val note = request.note.ifBlank { if (DealGames.usesChips(game)) "补充筹码" else "手动调整" }
        val active = deal
        if (active != null && DealGames.usesChips(game) && !active.adjustBalance(request.seat, request.delta))
            return fail(by, "筹码不能调成负数")
        renameScores()
        if (!scores.adjust(request.seat, request.delta, note, by.name, wallClock())) return fail(by, "调整无效")
        broadcastScores()
        if (active != null) dealChanged() else onHost(view(host))
    }

    private fun renameScores() {
        for (seat in 0 until slots) {
            val name = members.find { it.seat == seat }?.name ?: if (seat in computers) computerName(seat) else continue
            scores.rename(seat, name)
        }
    }

    private fun broadcastScores() {
        val bytes = RoomWire.encode(Update.Scores(scores.encode()))
        members.filter { it !== host }.forEach { it.link?.send(bytes) }
        onHost(view(host))
    }

    private fun sendDeal(member: Member) {
        val active = deal ?: return
        if (member === host) return
        send(member, Update.Deal(match, active.revision, active.view(if (member.seat >= 0) member.seat else DealSession.PUBLIC)))
    }

    private fun broadcastDeal() { members.forEach(::sendDeal) }

    fun start() = startBy(host)

    private fun startBy(by: Member) {
        if (inMatch && !rematchOpen) return
        if (!canStart()) return fail(by, if (game.isDeal && fillComputers) "请等待在座玩家准备" else "请等待所有席位准备")
        if (match == Int.MAX_VALUE) return
        if (game.isDeal) {
            val created = DealGames.create(game, rules, slots, random) ?: return fail(by, "房间规则无效")
            match++; deal = created; endedEarly = false; hostMessage = ""
            members.forEach { it.ready = false }
            computers = (0 until slots).filter { seat -> members.none { it.seat == seat } }.toSet()
            queue.removeAll { !it.connected }; swaps.clear()
            renameScores()
            publish(); dealChanged()
            return
        }
        match++; table = TableSession(game, slots); endedEarly = false; hostMessage = ""
        // Ready is spent on this start; after the match it means 再来一局 again, asked afresh.
        members.forEach { it.ready = false }
        queue.removeAll { !it.connected }; swaps.clear()
        publish()
        val initial = Update.Snapshot(match, checkNotNull(table).encode())
        members.forEach { send(it, initial) }
    }

    fun returnToLobby() = returnToLobbyBy(host)

    private fun returnToLobbyBy(by: Member) {
        val sitting = deal
        if (sitting != null) {
            if (!sitting.betweenHands) return fail(by, "请等这一手打完再结束牌局")
        } else if (table == null || (table?.finished == false && !endedEarly)) return fail(by, "请先完成本局")
        table = null; deal = null; computers = emptySet(); endedEarly = false
        members.filter { !it.connected }.forEach { queue.remove(it) }
        members.removeAll { !it.connected && it !== host }
        if (!host.connected) host.seat = -1
        members.forEach { it.ready = false; it.replaced = false }
        promote()
        publish()
    }

    fun replace(seat: Int) = replaceBy(host, seat)

    private fun replaceBy(by: Member, seat: Int) {
        if (!inMatch || endedEarly || table?.finished == true) return
        val old = members.find { it.seat == seat && replaceable(it) } ?: return
        val next = replacementCandidate() ?: return fail(by, "请等待观战者申请上场")
        transfer(old, next)
        publish()
        broadcastDeal()
    }

    private fun transfer(old: Member, next: Member) {
        queue.remove(next)
        val seat = old.seat
        old.seat = -1; old.ready = false; old.replaced = true
        next.seat = seat; next.ready = false
    }

    fun disconnect(link: RoomLink) {
        challenges.remove(link)
        val member = members.find { it.link === link } ?: return
        member.link = null; member.connected = false; member.offlineSince = now(); member.ready = false
        queue.remove(member); cancelSwaps(member)
        electModerator()
        // Disconnected watchers have no reserved playing seat. Keep their token briefly for replay.
        publish()
    }

    fun tick() {
        val stale = challenges.filterValues { now() - it.created > CHALLENGE_TTL }.keys
        stale.forEach { challenges.remove(it) }
        stale.forEach { link ->
            link.send(RoomWire.encode(Update.Closed("身份验证超时，请重新连接")))
            link.closeGracefully()
        }
        val profileDue = members.filter { it.pendingAvatar != null && now() - it.avatarAt >= AVATAR_INTERVAL }
        profileDue.forEach { m -> m.pendingAvatar?.let { applyAvatar(m, it) }; m.pendingAvatar = null }
        val cutoff = now() - GRACE
        val swapCutoff = now() - 120_000L
        val expired = members.filter { it !== host && !it.connected && it.offlineSince <= cutoff &&
            (!inMatch || (it.seat < 0 && !it.replaced)) }
        members.removeAll(expired.toSet())
        val oldSwaps = swaps.size
        swaps.entries.removeAll { it.value.second <= swapCutoff }
        if (expired.isNotEmpty() && !inMatch) promote()
        deal?.let { active ->
            planComputers()
            val seconds = DealGames.actionSeconds(game, rules)
            if (seconds > 0 && now() - dealChangedAt >= seconds * 1000L) {
                // One move at a time, settling after each, so a hand finished by the timer is never skipped.
                for (seat in active.waiting().filterNot(::computerDriven)) {
                    if (seat !in active.waiting()) continue
                    active.timeoutMove(seat)?.let { if (active.act(seat, it)) dealChanged() }
                }
            }
        }
        val key = members.filter(::replaceable).map { it.seat } to queue.map { it.token }
        if (key != lastTimeState || expired.isNotEmpty() || oldSwaps != swaps.size || profileDue.isNotEmpty()) {
            lastTimeState = key; publish()
        }
    }

    fun detachHost() {
        if (!host.connected) return
        host.connected = false; host.ready = false; host.offlineSince = now() - GRACE
        if (!inMatch) host.seat = -1
        queue.remove(host); cancelSwaps(host)
        electModerator()
        if (!inMatch) promote()
        publish()
    }

    private fun electModerator() {
        val current = moderator
        // Without its host (server rooms), a watcher keeps moderation only until someone sits down:
        // only seated players can start, so a friend who came to watch must not hold the room up.
        if (current != null && current !== host && !host.connected && current.seat < 0 && current in members &&
            members.any { it.connected && it.seat >= 0 }) moderator = null
        if (moderator?.let { it in members && it.connected } == true) return
        moderator = members.firstOrNull { it.connected && it.seat >= 0 } ?: members.firstOrNull { it.connected }
    }

    fun close() {
        if (terminated) return
        terminated = true
        val bytes = RoomWire.encode(Update.Closed("房主已关闭房间"))
        members.forEach { it.link?.send(bytes) }
    }

    private fun canStart(): Boolean {
        if (inMatch && !rematchOpen) return false
        if (game.isDeal && fillComputers) {
            val seated = members.filter { it.seat >= 0 }
            return seated.isNotEmpty() && seated.all { it.connected && it.ready }
        }
        return (0 until slots).all { seat -> members.any { it.seat == seat && it.connected && it.ready } }
    }
    private fun paused() = table?.finished == false && !endedEarly && members.any { it.seat >= 0 && !it.connected && it.seat !in table!!.resignedSeats }
    private fun replaceable(member: Member) = member.seat >= 0 && member.seat !in table?.resignedSeats.orEmpty() && !member.connected && now() - member.offlineSince >= GRACE
    private fun replacementCandidate() = queue.firstOrNull { it.connected && it.seat < 0 }
    private fun mayEnd(member: Member) = (member === moderator || member.seat >= 0) && paused() &&
        members.any(::replaceable) && members.none { it.connected && it.seat < 0 }
    private fun vacant() = (0 until slots).firstOrNull { seat -> members.none { it.seat == seat } } ?: -1
    private fun promote() {
        while (queue.isNotEmpty()) {
            val seat = vacant()
            if (seat < 0) return
            val next = queue.removeAt(0)
            if (next.connected && next.seat < 0) { next.seat = seat; next.ready = false }
        }
    }
    private fun cancelSwaps(member: Member) {
        swaps.remove(member); swaps.entries.removeAll { it.value.first === member }
    }

    private fun view(me: Member) = RoomState(
        phase = if (inMatch) RoomPhase.PLAYING else RoomPhase.LOBBY,
        roomCode = code, instance = instance, matchId = match, game = game, seats = slots, mySeat = me.seat, isHost = me === moderator,
        table = table, revision = table?.revision ?: 0, message = if (me === host) hostMessage else "",
        members = members.filter { it.seat >= 0 }.sortedBy { it.seat }.map {
            SeatInfo(it.seat, it.name, it.connected, it.ready, replaceable(it), if (me === host) it.avatar else it.avatarKey,
                remainingGraceSeconds = if (it.connected) 0 else ((GRACE - (now() - it.offlineSince) + 999) / 1000).toInt().coerceIn(0, 30))
        }, watchers = members.filter { it.connected && it.seat < 0 }.map {
            SeatInfo(-1, it.name, true, false, false, if (me === host) it.avatar else it.avatarKey, it in queue)
        }, spectatorCount = members.count { it.connected && it.seat < 0 }, canStart = me === moderator && canStart(),
        paused = paused(), waitingCount = queue.size, canTakeSeat = me.seat < 0 && me !in queue,
        swapFrom = swaps[me]?.first?.name, canEndInterrupted = mayEnd(me), endedEarly = endedEarly,
        rules = rules, computers = computers + if (deal != null) (0 until slots).filter(::computerDriven) else emptyList(),
        fillComputers = fillComputers,
        deal = if (me === host) deal?.view(if (me.seat >= 0) me.seat else DealSession.PUBLIC) else null,
        dealRevision = deal?.revision ?: 0,
        scores = if (me === host) scores.copy() else null,
    )

    private fun applyAvatar(member: Member, avatar: String) {
        member.avatar = avatar; member.avatarKey = Avatars.key(avatar)
        member.avatarAt = now()
    }

    private fun publish() {
        // Seats change in many places (joins, claims, promotions); settle who moderates before telling anyone.
        electModerator()
        onHost(view(host))
        members.filter { it !== host && it.connected }.forEach(::sendRoster)
    }

    private fun sendRoster(member: Member) {
        val visible = members.filter { it.seat >= 0 || it.connected }
        member.sentAvatars.retainAll(visible.map { it.avatarKey }.toSet())
        for (player in visible) {
            if (player.avatarKey.startsWith('h') && member.sentAvatars.add(player.avatarKey)) {
                send(member, Update.Avatar(player.avatarKey, player.avatar))
            }
        }
        if (member === host) onHost(view(host))
        else send(member, Update.Roster(match, member.token, view(member)))
    }
    private fun send(member: Member, update: Update) { member.link?.send(RoomWire.encode(update)) }
    private fun fail(member: Member, reason: String) {
        if (member === host) {
            hostMessage = reason
            swapSignal(reason)?.let(onLocalSignal)
            onHost(view(host))
        } else send(member, Update.Error(reason))
    }

    companion object {
        const val IN_PLAY_DISSOLVE = "对局进行中不能解散房间，请等本局（本手）结束"
        const val GRACE = 30_000L
        const val MAX_MEMBERS = 12
        /** Unauthenticated links (and their challenges) live this long; the controller timer shares it.
         *  45 s leaves room for a BLE Join with an 11 KB avatar at the 23-byte default MTU. */
        const val CHALLENGE_TTL = 45_000L
        const val MAX_JOIN_ATTEMPTS = 3
        const val AVATAR_INTERVAL = 3_000L
        /** An offline deal-game player is stood in for by the computer after this long. */
        const val STAND_IN_DELAY = 8_000L
        const val COMPUTER_LEVEL = 1
    }

    private fun wallClock() = System.currentTimeMillis()
}
