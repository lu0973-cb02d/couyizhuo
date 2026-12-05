package com.kc.board.server

import com.kc.board.shared.party.LedgerMode
import com.kc.board.shared.party.PartyTable
import com.kc.board.shared.party.PartyLedger
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

private val log = LoggerFactory.getLogger("parties")

@Serializable data class CreatePartyReq(val title: String = "", val mode: String = "CHIPS", val chips: Int = 1000)

@Serializable data class PartyDto(
    val code: String,
    val title: String,
    val mode: String,
    val chips: Int,
    val players: Int,
    val online: Int,
    val createdBy: String,
)

/**
 * Online party ledgers ("聚会记分" shared by a table of friends). The server keeps the one true
 * [PartyLedger]; phones send operations and receive the whole ledger back after every change.
 *
 * Wire format (UTF-8 inside binary WebSocket frames, `/ws?party=CODE`):
 * - phone → server: `op\n<LedgerOp.encode()>` or `undo`
 * - server → phone: `state\n<revision>\n<my player id or -1>\n<1 if I created it>\n<bound ids>\n<online ids>\n<1 if I may undo>\n<title>\n<ledger>`
 *   (id lists comma separated), or `err\n<message>`, or `closed\n<message>`.
 *
 * Who may do what (friends, but no accidents): bets, top-ups, transfers and renames act on your own
 * player or on a player nobody signed in as (someone without a phone); collecting, voiding and recording
 * rounds is open to everyone; removing a player is for its owner or the creator; undo only takes back
 * your own latest step (the creator may take back anyone's).
 */
class PartyHub(
    private val db: Database,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxParties: Int = 60,
    private val maxPerUser: Int = 3,
    /** A ledger nobody touched for this long is deleted. */
    private val idleMs: Long = 24 * 3600_000L,
    private val cleaner: ScheduledExecutorService? = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "kb-parties").apply { isDaemon = true }
    },
) : Gateway, AutoCloseable {
    private class Party(val code: String, val table: PartyTable, val createdByName: String, val createdAt: Long, var updatedAt: Long) {
        val sessions = LinkedHashSet<ClientSession>()
        /** Account portraits by user id, read when that user connects ("" = none). */
        val faces = HashMap<Long, String>()
    }

    private val lock = Any()
    private val parties = HashMap<String, Party>()
    private val random = SecureRandom()

    init {
        for (row in db.loadParties()) {
            val table = PartyTable.restore(row.title, row.createdBy, row.ledger, row.members, row.actors)
            if (table == null) { log.warn("dropping unreadable party {}", row.code); db.deleteParty(row.code); continue }
            parties[row.code] = Party(row.code, table, "", row.createdAt, row.updatedAt)
        }
        cleaner?.scheduleWithFixedDelay({ runCatching { sweep() }.onFailure { log.warn("party sweep failed: {}", it.toString()) } },
            10, 10, TimeUnit.MINUTES)
    }

    // ---- HTTP side -------------------------------------------------------------------------

    fun create(user: UserRow, req: CreatePartyReq): PartyDto {
        val mode = when (req.mode.uppercase()) {
            "CHIPS" -> LedgerMode.CHIPS
            "POINTS" -> LedgerMode.POINTS
            else -> throw badRequest("bad_mode", "记分方式无效")
        }
        if (req.chips !in 1..PartyLedger.MAX_AMOUNT) throw badRequest("bad_chips", "初始筹码无效")
        val table = PartyTable.create(req.title, user.id, user.nickname, mode, req.chips)
            ?: throw badRequest("bad_name", "昵称无法用作玩家名")
        synchronized(lock) {
            if (parties.size >= maxParties) throw ApiException(HttpStatusCode.ServiceUnavailable, "parties_full", "服务器账本已满，请稍后再试")
            if (parties.values.count { it.table.createdBy == user.id } >= maxPerUser)
                throw ApiException(HttpStatusCode.TooManyRequests, "too_many_parties", "你开的账本太多了，请先结束不用的账本")
            var code: String
            do { code = (random.nextInt(9000) + 1000).toString() } while (code in parties)
            val now = clock()
            val party = Party(code, table, user.nickname, now, now)
            parties[code] = party
            persist(party)
            log.info("party {} created by user {} ({})", code, user.id, mode)
            return party.toDto()
        }
    }

    fun find(code: String): PartyDto? = synchronized(lock) { parties[code]?.toDto() }

    fun count(): Int = synchronized(lock) { parties.size }

    /** Creator only: ends the ledger for everyone. */
    fun end(user: UserRow, code: String): Boolean = synchronized(lock) {
        val party = parties[code] ?: return false
        if (party.table.createdBy != user.id) throw ApiException(HttpStatusCode.Forbidden, "not_creator", "只有开账本的人可以结束账本")
        remove(party, "账本已由创建者结束")
        true
    }

    private fun Party.toDto() = PartyDto(code, table.title, table.ledger.mode.name, table.ledger.initialChips, table.ledger.playerList.size,
        sessions.map { it.userId }.distinct().size, createdByName)

    // ---- WebSocket side --------------------------------------------------------------------

    override fun open(session: ClientSession) {
        synchronized(lock) {
            val party = (session.attachment as? String)?.let { parties[it] }
            if (party == null) {
                session.send(bytes(PartyTable.closed("账本不存在或已结束")))
                session.close("账本不存在")
                return
            }
            session.attachment = party
            party.sessions += session
            val before = party.table.revision
            party.table.join(session.userId, session.nickname, clock())?.let { session.send(bytes(PartyTable.error(it))) }
            if (party.table.revision != before) changed(party) else broadcast(party)
            sendFaces(party, session)
        }
    }

    /** The newcomer gets every known portrait; everyone else gets the newcomer's (it may have changed). */
    private fun sendFaces(party: Party, session: ClientSession) {
        party.faces.remove(session.userId)
        val bindings = party.table.bindings
        for ((player, user) in bindings) faceOf(party, user)?.let { session.send(bytes(PartyTable.face(player, it))) }
        val mine = party.table.playerOf(session.userId) ?: return
        val face = faceOf(party, session.userId) ?: return
        for (s in party.sessions) if (s !== session) s.send(bytes(PartyTable.face(mine, face)))
    }

    /** "" caches "no such account"; a failed lookup is not cached, so the next newcomer tries again. */
    private fun faceOf(party: Party, user: Long): String? {
        party.faces[user]?.let { return it.ifEmpty { null } }
        val row = try { db.findUserById(user) } catch (e: Exception) { return null }
        val face = row?.let(::portraitOf) ?: ""
        party.faces[user] = face
        return face.ifEmpty { null }
    }

    private fun portraitOf(u: UserRow): String = u.photo ?: "p" + (if (u.avatar in 0..7) u.avatar else 0)

    /** After a profile edit: every ledger [user] sits in shows the new portrait at once. */
    fun portraitChanged(user: UserRow) = synchronized(lock) {
        val face = portraitOf(user)
        for (party in parties.values) {
            if (party.faces[user.id] == face) continue
            val player = party.table.playerOf(user.id) ?: continue
            party.faces[user.id] = face
            for (s in party.sessions) s.send(bytes(PartyTable.face(player, face)))
        }
    }

    override fun binary(session: ClientSession, bytes: ByteArray) {
        synchronized(lock) {
            val party = session.attachment as? Party ?: return
            if (parties[party.code] !== party) return
            val text = bytes.toString(Charsets.UTF_8)
            if (text.startsWith("hello\n")) return
            val error = party.table.request(session.userId, text, clock())
            if (error != null) session.send(bytes(PartyTable.error(error))) else changed(party)
        }
    }

    override fun close(session: ClientSession) {
        synchronized(lock) {
            val party = session.attachment as? Party ?: return
            if (party.sessions.remove(session) && parties[party.code] === party) broadcast(party)
        }
    }

    private fun changed(party: Party) {
        party.updatedAt = clock()
        persist(party)
        broadcast(party)
    }

    private fun broadcast(party: Party) {
        val online = party.sessions.map { it.userId }.toSet()
        for (s in party.sessions) s.send(bytes(party.table.state(s.userId, online)))
    }

    private fun persist(party: Party) {
        runCatching {
            val t = party.table
            db.saveParty(PartyRow(party.code, t.title, t.createdBy, party.createdAt, party.updatedAt, t.ledger.encode(), t.membersText(), t.actorsText()))
        }.onFailure { log.error("could not save party {}: {}", party.code, it.toString()) }
    }

    private fun remove(party: Party, reason: String) {
        parties.remove(party.code)
        runCatching { db.deleteParty(party.code) }
        val closed = bytes(PartyTable.closed(reason))
        party.sessions.toList().forEach { it.send(closed); it.close(reason) }
        party.sessions.clear()
        log.info("party {} removed: {}", party.code, reason)
    }

    internal fun sweep() = synchronized(lock) {
        val cutoff = clock() - idleMs
        parties.values.filter { it.sessions.isEmpty() && it.updatedAt < cutoff }.forEach { remove(it, "账本长时间未使用，已清除") }
    }

    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8)

    override fun close() {
        cleaner?.shutdownNow()
    }
}

/** Sends `/ws?room=` to the room hub and `/ws?party=` to the party hub. */
class RoutingGateway(val rooms: RoomHub, val parties: PartyHub) : Gateway {
    private val routes = java.util.concurrent.ConcurrentHashMap<ClientSession, Gateway>()

    override fun open(session: ClientSession) {
        val target = session.attachment as? String
        val hub: Gateway = if (target != null && target.startsWith("party:")) {
            session.attachment = target.removePrefix("party:"); parties
        } else rooms
        routes[session] = hub
        hub.open(session)
    }

    override fun binary(session: ClientSession, bytes: ByteArray) { routes[session]?.binary(session, bytes) }

    override fun close(session: ClientSession) { routes.remove(session)?.close(session) }
}
