package com.kc.board.net

import com.kc.board.shared.table.TableGame
import com.kc.board.shared.score.ScoreBook
import com.kc.board.shared.table.TableSession

/** One-time local UI notifications. Lines on the existing room wire keep their original text. */
internal enum class RoomSignal { SWAP_ACCEPTED, SWAP_REJECTED, CLOSED, CONNECTION_FAILED }
internal const val SWAP_ACCEPTED_TEXT = "换席成功，准备好后可以开局"
internal const val SWAP_DECLINED_SUFFIX = " 拒绝了换席申请"
internal fun swapSignal(message: String): RoomSignal? = when {
    message == SWAP_ACCEPTED_TEXT -> RoomSignal.SWAP_ACCEPTED
    message.endsWith(SWAP_DECLINED_SUFFIX) -> RoomSignal.SWAP_REJECTED
    else -> null
}

/** How a room is reached. INTERNET rooms are hosted by the KBoard server (see InternetTransport). */
enum class NearbyTransport { LAN, BLE, INTERNET }
enum class RoomPhase { IDLE, DISCOVERING, JOINING, LOBBY, PLAYING, DISCONNECTED }

enum class BleSignal(val bars: Int, val description: String) {
    WEAK(1, "蓝牙信号弱"), FAIR(2, "蓝牙信号一般"), GOOD(3, "蓝牙信号较好"), STRONG(4, "蓝牙信号强");

    companion object {
        fun fromRssi(dbm: Int): BleSignal? = when (dbm) {
            in -127..-86 -> WEAK
            in -85..-71 -> FAIR
            in -70..-56 -> GOOD
            in -55..126 -> STRONG
            else -> null
        }
    }
}

data class NearbyRoom(val id: String, val title: String, val transport: NearbyTransport,
    val instance: String = "", val ambiguous: Boolean = false, val signal: BleSignal? = null,
    /** A shared party ledger (聚会记分), not a game room. */
    val party: Boolean = false)

data class SeatInfo(
    val seat: Int, val name: String, val connected: Boolean, val ready: Boolean,
    val replaceable: Boolean = false, val avatar: String = "p0", val queued: Boolean = false,
    val remainingGraceSeconds: Int = 0
)

data class RoomState(
    val phase: RoomPhase = RoomPhase.IDLE,
    val transport: NearbyTransport = NearbyTransport.LAN,
    val nearby: List<NearbyRoom> = emptyList(),
    val spectatorOffer: Boolean = false,
    val roomCode: String = "",
    val instance: String = "",
    val game: TableGame = TableGame.GOMOKU,
    val seats: Int = 2,
    val members: List<SeatInfo> = emptyList(),
    val spectatorCount: Int = 0,
    val watchers: List<SeatInfo> = emptyList(),
    val mySeat: Int = -1,
    val isHost: Boolean = false,
    val table: TableSession? = null,
    val revision: Int = 0,
    val matchId: Int = 0,
    val message: String = "",
    val canStart: Boolean = false,
    val paused: Boolean = false,
    val waitingCount: Int = 0,
    val canTakeSeat: Boolean = false,
    val swapFrom: String? = null,
    val canEndInterrupted: Boolean = false,
    val endedEarly: Boolean = false,
    /** Deal games: the room rules chosen by the host (game-specific encoding). */
    val rules: String = "",
    /** Deal games: seats played by the host's computer (empty seats filled, or stand-ins for absent players). */
    val computers: Set<Int> = emptySet(),
    val fillComputers: Boolean = false,
    /** Deal games: this member's current view and its revision. */
    val deal: String? = null,
    val dealRevision: Int = 0,
    val scores: ScoreBook? = null,
)

internal interface RoomLink {
    fun send(bytes: ByteArray)
    fun close()
}

/** A link that can finish writing its queued messages before closing (so a terminal Closed reaches the peer). */
internal interface FlushingLink : RoomLink {
    fun closeAfterFlush()
}

internal fun RoomLink.closeGracefully() { if (this is FlushingLink) closeAfterFlush() else close() }

internal interface NearbyEvents {
    fun found(room: NearbyRoom)
    fun lost(code: String)
    fun opened(link: RoomLink)
    fun received(link: RoomLink, frame: ByteArray)
    fun closed(link: RoomLink)
    fun failure(message: String)
}

internal interface RoomTransport {
    fun discover()
    /** [party]: announce a shared party ledger instead of a [game] room (old versions ignore it). */
    fun host(code: String, game: TableGame, instance: String, party: Boolean = false)
    fun connect(code: String, instance: String)
    fun close()
}

/** Party ledgers on the air: LAN service letter and BLE "game" byte no [TableGame] uses. */
internal object PartyMarker {
    const val LAN = 'P'
    const val BLE: Byte = 100
    const val TITLE = "聚会记分"
}

internal fun TableGame.roomTitle(): String = when (this) {
    TableGame.GOMOKU -> "五子棋"
    TableGame.XIANGQI -> "中国象棋"
    TableGame.LUDO -> "飞行棋"
    TableGame.BLACKJACK -> "21点"
    TableGame.ZHAJINHUA -> "炸金花"
    TableGame.DOUDIZHU -> "斗地主"
    TableGame.HOLDEM -> "德州扑克"
}
