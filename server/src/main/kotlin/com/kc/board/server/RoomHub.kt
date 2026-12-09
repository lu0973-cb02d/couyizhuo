package com.kc.board.server

import com.kc.board.net.ComputerPace
import com.kc.board.net.Request
import com.kc.board.net.RoomAuthority
import com.kc.board.net.RoomLink
import com.kc.board.net.RoomWire
import com.kc.board.net.Update
import com.kc.board.shared.deal.DealGames
import com.kc.board.shared.table.TableGame
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.security.SecureRandom
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.random.asKotlinRandom

private val log = LoggerFactory.getLogger("rooms")

@Serializable data class CreateRoomReq(
    val game: String = "",
    val seats: Int = 0,
    val rules: String? = null,
    val fill: Boolean = false,
    val pace: String? = null,
    /** A configured AI model for the computer-filled seats; its decisions count against the creator's daily limit. */
    val ai: String? = null,
)

@Serializable data class RoomDto(
    val code: String,
    val instance: String,
    val game: String,
    val seats: Int,
    val rules: String,
    val fill: Boolean,
    val pace: String,
    val members: Int,
    val createdBy: String,
)

@Serializable data class RoomStatsDto(val rooms: Int, val links: Int, val list: List<RoomDto>)

/**
 * Hosts rooms on the server. Each room runs the phone's own [RoomAuthority] with a host that has left
 * ("detached"), so the first player who joins moderates, exactly like a nearby room whose host walked
 * away. Every authority call happens on one thread, as on the phone.
 *
 * WebSocket sessions carry the room code in [ClientSession.attachment] (set from `/ws?room=CODE`)
 * and then speak the same binary protocol as a nearby guest: Challenge, signed Join, requests.
 */
class RoomHub(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxRooms: Int = 30,
    private val maxRoomsPerUser: Int = 3,
    /** A room nobody joined, or that everybody left, is closed after this long. */
    private val emptyGraceMs: Long = 10 * 60_000L,
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "kb-rooms").apply { isDaemon = true }
    },
    /** AI-model opponents for filled seats; null offers none. */
    private val ai: AiService? = null,
) : Gateway, AutoCloseable {
    private val aiScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private class Hosted(
        val authority: RoomAuthority,
        val createdBy: Long,
        val createdByName: String,
        val created: Long,
        val pace: ComputerPace,
    ) {
        val links = LinkedHashSet<SessionLink>()
        var emptySince: Long = created
    }

    /** Adapts one WebSocket session to the authority's link. */
    private class SessionLink(val session: ClientSession, val room: Hosted) : RoomLink {
        override fun send(bytes: ByteArray) = session.send(bytes)
        override fun close() = session.close("")
    }

    private val random = SecureRandom()
    private val rooms = HashMap<String, Hosted>()

    init {
        executor.scheduleWithFixedDelay({ guarded("tick") { tick() } }, 1, 1, TimeUnit.SECONDS)
    }

    private fun <T> onRoomThread(block: () -> T): T = try {
        executor.submit(Callable { block() }).get(5, TimeUnit.SECONDS)
    } catch (e: java.util.concurrent.ExecutionException) {
        throw e.cause ?: e
    }

    private inline fun guarded(what: String, block: () -> Unit) {
        try { block() } catch (e: Throwable) { log.error("room {} failed", what, e) }
    }

    // ---- HTTP side -------------------------------------------------------------------------

    fun create(user: UserRow, req: CreateRoomReq): RoomDto {
        val game = TableGame.entries.find { it.name.equals(req.game, ignoreCase = true) }
            ?: throw badRequest("bad_game", "不支持的玩法")
        val seats = req.seats
        if (seats !in 2..9 || seats !in game.seatRange) throw badRequest("bad_seats", "座位数不符合该玩法")
        val rules = if (game.isDeal) req.rules?.takeIf { it.isNotEmpty() } ?: DealGames.defaultRules(game) else ""
        if (game.isDeal && !DealGames.validRules(game, rules)) throw badRequest("bad_rules", "房间规则无效")
        val pace = req.pace?.let { p -> ComputerPace.entries.find { it.name.equals(p, ignoreCase = true) } }
            ?: ComputerPace.STANDARD
        val model = req.ai?.takeIf { it.isNotBlank() }?.let { id ->
            if (!game.isDeal || !req.fill || game !in AiService.GAMES) throw badRequest("bad_ai", "这个房间不能用 AI 补位")
            ai?.model(id) ?: throw badRequest("bad_ai", "服务器没有这个 AI 模型")
        }
        return onRoomThread {
            if (rooms.size >= maxRooms) throw ApiException(io.ktor.http.HttpStatusCode.ServiceUnavailable, "rooms_full", "服务器房间已满，请稍后再试")
            if (rooms.values.count { it.createdBy == user.id } >= maxRoomsPerUser)
                throw ApiException(io.ktor.http.HttpStatusCode.TooManyRequests, "too_many_rooms", "你开的房间太多了，请先关闭不用的房间")
            var code: String
            do { code = (random.nextInt(9000) + 1000).toString() } while (code in rooms)
            val instance = ByteArray(7).also(random::nextBytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            val kRandom = random.asKotlinRandom()
            lateinit var hosted: Hosted
            val authority = RoomAuthority(
                code, game, seats, "服务器", watching = true,
                now = clock, die = { kRandom.nextInt(1, 7) }, instance = instance,
                rules = rules, fillComputers = game.isDeal && req.fill, pace = pace, random = kRandom,
                post = { delay, block -> executor.schedule({ guarded("post") { if (rooms[hosted.authority.code] === hosted) block() } }, delay, TimeUnit.MILLISECONDS) },
                aiBrain = if (model == null || ai == null) null else { _, view, answer ->
                    aiScope.launch {
                        val r = try { ai.move(user.id, AiMoveReq(model.id, game.name, view)) } catch (e: Exception) { null }
                        answer(r?.move)
                    }
                },
                onHost = {},
            )
            authority.detachHost()
            hosted = Hosted(authority, user.id, user.nickname, clock(), pace)
            rooms[code] = hosted
            log.info("room {} created by user {}: {} seats={} fill={} ai={}", code, user.id, game, seats, req.fill, model?.id ?: "-")
            hosted.toDto()
        }
    }

    fun find(code: String): RoomDto? = onRoomThread { rooms[code]?.toDto() }

    fun stats(): RoomStatsDto = onRoomThread {
        RoomStatsDto(rooms.size, rooms.values.sumOf { it.links.size }, rooms.values.map { it.toDto() })
    }

    /** Admin: closes a room as if its moderator dissolved it. */
    fun dissolve(code: String): Boolean = onRoomThread {
        val room = rooms[code] ?: return@onRoomThread false
        room.authority.close(); remove(code, room); true
    }

    private fun Hosted.toDto() = RoomDto(
        authority.code, authority.instance, authority.game.name, authority.slots, authority.rules,
        authority.fillComputers, pace.name, links.count { authority.connected(it) }, createdByName,
    )

    // ---- WebSocket side --------------------------------------------------------------------

    override fun open(session: ClientSession) {
        val code = session.attachment as? String
        executor.execute {
            guarded("open") {
                val room = code?.let { rooms[it] }
                if (room == null) {
                    session.send(RoomWire.encode(Update.Closed("房间不存在或已结束")))
                    session.close("房间不存在")
                    return@guarded
                }
                val link = SessionLink(session, room)
                session.attachment = link
                room.links.add(link)
                room.authority.issueChallenge(link)
            }
        }
    }

    override fun binary(session: ClientSession, bytes: ByteArray) {
        executor.execute {
            guarded("binary") {
                val link = session.attachment as? SessionLink ?: return@guarded
                val room = link.room
                if (rooms[room.authority.code] !== room) return@guarded
                val authority = room.authority
                val request = RoomWire.request(bytes)
                if (request == null) { session.close("数据格式不兼容，请更新弈叙"); return@guarded }
                if (authority.connected(link)) when (request) {
                    is Request.Join -> session.close("重复加入")
                    // The account nickname is the player's name on the server; only the avatar is theirs to change here.
                    is Request.Profile -> authority.handle(link, request.copy(name = session.nickname))
                    else -> authority.handle(link, request)
                } else when (request) {
                    is Request.Join -> authority.connect(link, request.copy(name = session.nickname))
                    Request.Identify -> authority.identify(link)
                    else -> session.close("请先加入房间")
                }
                if (authority.terminated) remove(authority.code, room)
            }
        }
    }

    override fun close(session: ClientSession) {
        executor.execute {
            guarded("close") {
                val link = session.attachment as? SessionLink ?: return@guarded
                link.room.links.remove(link)
                link.room.authority.disconnect(link)
            }
        }
    }

    private fun tick() {
        val now = clock()
        for ((code, room) in rooms.entries.toList()) {
            val authority = room.authority
            if (!authority.terminated) authority.tick()
            val anyone = room.links.any { authority.connected(it) }
            if (anyone) room.emptySince = now
            val idle = !anyone && now - room.emptySince >= emptyGraceMs
            if (authority.terminated || (authority.canStopDetached && idle)) {
                if (!authority.terminated) authority.close()
                remove(code, room)
            }
        }
    }

    private fun remove(code: String, room: Hosted) {
        if (rooms[code] !== room) return
        rooms.remove(code)
        // Links still waiting for a challenge never became members; tell them too.
        val bytes = RoomWire.encode(Update.Closed("房间已关闭"))
        room.links.filterNot { room.authority.connected(it) }.forEach { it.send(bytes) }
        room.links.toList().forEach { it.session.close("房间已关闭") }
        room.links.clear()
        log.info("room {} closed", code)
    }

    override fun close() {
        aiScope.cancel()
        executor.shutdownNow()
    }
}
