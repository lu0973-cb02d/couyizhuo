package com.kc.board.net

import com.kc.board.shared.profile.PlayerNickname
import com.kc.board.shared.table.TableAction
import com.kc.board.shared.table.TableGame
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

internal sealed interface Request {
    data class Join(val code: String, val name: String, val token: String, val watching: Boolean, val avatar: String = "p0", val instance: String = "", val publicKey: String = "", val signature: String = "") : Request
    data class Ready(val value: Boolean) : Request
    data object Claim : Request
    data object Watch : Request
    data class Swap(val seat: Int) : Request
    data class Answer(val accept: Boolean) : Request
    data class Play(val match: Int, val revision: Int, val action: TableAction?) : Request
    data object Sync : Request
    data object EndInterrupted : Request
    data class Profile(val name: String, val avatar: String) : Request
    data class TakeOver(val seat: Int) : Request
    data object Start : Request
    data object NextRound : Request
    data object Dissolve : Request
    data class Assign(val seat: Int) : Request
    data object Leave : Request
    data object Identify : Request
    /** A deal-game move (see each game's move encoding). */
    data class Act(val match: Int, val revision: Int, val move: String) : Request
    /** Moderator-only manual score change, logged with [note]. */
    data class Adjust(val seat: Int, val delta: Int, val note: String) : Request
    data object ResetScores : Request
}

internal sealed interface Update {
    data class Roster(val match: Int, val token: String, val state: RoomState) : Update
    data class Snapshot(val match: Int, val encoded: String) : Update
    data class Step(val match: Int, val revision: Int, val seat: Int, val action: TableAction) : Update
    data class Challenge(val instance: String, val nonce: String) : Update
    data object SeatFull : Update
    data class Avatar(val key: String, val data: String) : Update
    data class Error(val reason: String) : Update
    data class Closed(val reason: String) : Update
    data class Description(val code: String, val instance: String, val game: TableGame) : Update
    /** The deal-game view for the receiving member only. */
    data class Deal(val match: Int, val revision: Int, val view: String) : Update
    data class Scores(val encoded: String) : Update
}

internal object RoomWire {
    const val MAX_FRAME = 512 * 1024
    /** 2: deal games, seats up to 9, computer seats, room rules and score sheets (1.2.0). */
    const val VERSION = 3
    const val MAX_MOVE = 64
    const val MAX_RULES = 512
    const val MAX_NOTE = 120
    const val MAX_SCORES = 96 * 1024
    private const val HEADER = 0x4b42

    fun encode(packet: Request): ByteArray = write {
        when (packet) {
            is Request.Join -> {
                writeByte(1); string(packet.code, 12); string(packet.name, 96); string(packet.token, 64)
                writeBoolean(packet.watching); string(packet.avatar, Avatars.MAX_TEXT); string(packet.instance, 14); string(packet.publicKey, 256); string(packet.signature, 160)
            }
            is Request.Ready -> { writeByte(2); writeBoolean(packet.value) }
            Request.Claim -> writeByte(3)
            Request.Watch -> writeByte(4)
            is Request.Swap -> { writeByte(5); writeByte(packet.seat) }
            is Request.Answer -> { writeByte(6); writeBoolean(packet.accept) }
            is Request.Play -> {
                writeByte(7); writeInt(packet.match); writeInt(packet.revision)
                string(packet.action?.encode().orEmpty(), 128)
            }
            Request.Sync -> writeByte(8)
            Request.EndInterrupted -> writeByte(9)
            is Request.Profile -> { writeByte(12); string(packet.name, 96); string(packet.avatar, Avatars.MAX_TEXT) }
            Request.Start -> writeByte(13)
            Request.NextRound -> writeByte(14)
            Request.Dissolve -> writeByte(15)
            is Request.Assign -> { writeByte(16); writeByte(packet.seat) }
            Request.Leave -> writeByte(10)
            Request.Identify -> writeByte(17)
            is Request.TakeOver -> { writeByte(11); writeByte(packet.seat) }
            is Request.Act -> { writeByte(18); writeInt(packet.match); writeInt(packet.revision); string(packet.move, MAX_MOVE) }
            is Request.Adjust -> { writeByte(19); writeByte(packet.seat); writeInt(packet.delta); string(packet.note, MAX_NOTE) }
            Request.ResetScores -> writeByte(20)
        }
    }

    fun request(bytes: ByteArray): Request? = read(bytes) {
        when (readUnsignedByte()) {
            1 -> Request.Join(string(12), string(96), string(64), readBoolean(), string(Avatars.MAX_TEXT), string(14), string(256), string(160))
            2 -> Request.Ready(readBoolean())
            3 -> Request.Claim
            4 -> Request.Watch
            5 -> Request.Swap(readByte().toInt())
            6 -> Request.Answer(readBoolean())
            7 -> {
                val match = readInt()
                val revision = readInt()
                val encoded = string(128)
                Request.Play(match, revision, if (encoded.isEmpty()) null else requireNotNull(TableAction.decode(encoded)))
            }
            8 -> Request.Sync
            9 -> Request.EndInterrupted
            10 -> Request.Leave
            11 -> Request.TakeOver(readByte().toInt())
            12 -> Request.Profile(string(96), string(Avatars.MAX_TEXT))
            13 -> Request.Start
            14 -> Request.NextRound
            15 -> Request.Dissolve
            16 -> Request.Assign(readByte().toInt())
            17 -> Request.Identify
            18 -> Request.Act(readInt(), readInt(), string(MAX_MOVE).also { require(it.isNotEmpty()) })
            19 -> Request.Adjust(readByte().toInt(), readInt(), string(MAX_NOTE))
            20 -> Request.ResetScores
            else -> error("未知命令")
        }
    }

    fun encode(packet: Update): ByteArray = write {
        when (packet) {
            is Update.Roster -> with(packet.state) {
                writeByte(20); writeInt(packet.match); string(packet.token, 64); string(roomCode, 12); string(instance, 14)
                writeByte(game.ordinal); writeByte(seats); writeByte(mySeat)
                writeBoolean(phase == RoomPhase.PLAYING); writeBoolean(paused); writeBoolean(endedEarly); writeBoolean(isHost)
                writeBoolean(canStart); writeBoolean(canTakeSeat); writeBoolean(canEndInterrupted)
                writeByte(spectatorCount); writeByte(waitingCount); string(swapFrom.orEmpty(), 96)
                writeByte(watchers.size)
                for (watcher in watchers) { string(watcher.name, 96); string(watcher.avatar, 80); writeBoolean(watcher.queued) }
                writeByte(members.size)
                for (member in members) {
                    writeByte(member.seat); string(member.name, 96); writeBoolean(member.connected)
                    writeBoolean(member.ready); writeBoolean(member.replaceable); string(member.avatar, 80); writeByte(member.remainingGraceSeconds)
                }
                string(rules, MAX_RULES); writeShort(computers.fold(0) { m, s -> m or (1 shl s) }); writeBoolean(fillComputers)
            }
            is Update.Snapshot -> { writeByte(21); writeInt(packet.match); string(packet.encoded, MAX_FRAME - 16) }
            is Update.Step -> {
                writeByte(22); writeInt(packet.match); writeInt(packet.revision); writeByte(packet.seat)
                string(packet.action.encode(), 128)
            }
            Update.SeatFull -> writeByte(26)
            is Update.Challenge -> { writeByte(27); string(packet.instance, 14); string(packet.nonce, 48) }
            is Update.Description -> { writeByte(28); string(packet.code, 4); string(packet.instance, 14); writeByte(packet.game.ordinal) }
            is Update.Avatar -> { writeByte(25); string(packet.key, 80); string(packet.data, Avatars.MAX_TEXT) }
            is Update.Error -> { writeByte(23); string(packet.reason, 400) }
            is Update.Closed -> { writeByte(24); string(packet.reason, 400) }
            is Update.Deal -> { writeByte(29); writeInt(packet.match); writeInt(packet.revision); string(packet.view, MAX_FRAME - 16) }
            is Update.Scores -> { writeByte(30); string(packet.encoded, MAX_SCORES) }
        }
    }

    fun update(bytes: ByteArray): Update? = read(bytes) {
        when (readUnsignedByte()) {
            20 -> {
                val match = readInt()
                val token = string(64)
                val code = string(12)
                val instance = string(14)
                val game = TableGame.entries[readUnsignedByte()]
                val slots = readUnsignedByte().also { require(it in 2..9 && it in game.seatRange) }
                val me = readByte().toInt().also { require(it in -1 until slots) }
                val phase = if (readBoolean()) RoomPhase.PLAYING else RoomPhase.LOBBY
                val paused = readBoolean(); val ended = readBoolean(); val moderator = readBoolean(); val start = readBoolean()
                val claim = readBoolean(); val end = readBoolean()
                val watching = readUnsignedByte(); val waiting = readUnsignedByte()
                val swap = string(96).takeIf { it.isNotEmpty() }?.let(PlayerNickname::saved)
                val watchers = List(readUnsignedByte().also { require(it <= RoomAuthority.MAX_MEMBERS) }) {
                    SeatInfo(-1, PlayerNickname.saved(string(96)), true, false, avatar = string(80), queued = readBoolean())
                }
                require(watching == watchers.size)
                val members = List(readUnsignedByte().also { require(it <= slots) }) {
                    SeatInfo(readByte().toInt().also { require(it in 0 until slots) }, PlayerNickname.saved(string(96)),
                        readBoolean(), readBoolean(), readBoolean(), string(80), remainingGraceSeconds = readUnsignedByte().coerceAtMost(30))
                }
                require(members.map { it.seat }.distinct().size == members.size)
                val rules = string(MAX_RULES)
                val mask = readUnsignedShort().also { require(it shr slots == 0) }
                val fill = readBoolean()
                Update.Roster(match, token, RoomState(phase = phase, matchId = match, roomCode = code, instance = instance, game = game, seats = slots,
                    members = members, watchers = watchers, spectatorCount = watching, mySeat = me, isHost = moderator, paused = paused, canStart = start,
                    waitingCount = waiting, canTakeSeat = claim, swapFrom = swap,
                    canEndInterrupted = end, endedEarly = ended, rules = rules,
                    computers = (0 until slots).filter { mask and (1 shl it) != 0 }.toSet(), fillComputers = fill))
            }
            21 -> Update.Snapshot(readInt(), string(MAX_FRAME - 16))
            22 -> Update.Step(readInt(), readInt(), readByte().toInt(), requireNotNull(TableAction.decode(string(128))))
            27 -> Update.Challenge(string(14), string(48))
            28 -> Update.Description(string(4).also { require(it.matches(Regex("[0-9]{4}"))) },
                string(14).also { require(it.matches(Regex("[a-f0-9]{14}"))) }, TableGame.entries[readUnsignedByte()])
            26 -> Update.SeatFull
            25 -> Update.Avatar(string(80), string(Avatars.MAX_TEXT))
            23 -> Update.Error(string(400))
            24 -> Update.Closed(string(400))
            29 -> Update.Deal(readInt(), readInt(), string(MAX_FRAME - 16))
            30 -> Update.Scores(string(MAX_SCORES))
            else -> error("未知消息")
        }
    }

    private inline fun write(block: DataOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { it.writeShort(HEADER); it.writeByte(VERSION); it.block() }
        return bytes.toByteArray()
    }

    private inline fun <T> read(bytes: ByteArray, block: DataInputStream.() -> T): T? {
        if (bytes.size !in 4..MAX_FRAME) return null
        return runCatching {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            require(input.readUnsignedShort() == HEADER && input.readUnsignedByte() == VERSION)
            input.block().also { require(input.available() == 0) }
        }.getOrNull()
    }

    private fun DataOutputStream.string(s: String, max: Int) {
        val data = s.toByteArray(Charsets.UTF_8)
        require(data.size <= max)
        writeInt(data.size); write(data)
    }

    private fun DataInputStream.string(max: Int): String {
        val size = readInt()
        require(size in 0..max && size <= available())
        return ByteArray(size).also(::readFully).toString(Charsets.UTF_8)
    }
}

/** Reassembles a stream of length-prefixed payloads across arbitrary ATT packet boundaries. */
internal class FrameReader(private val frame: (ByteArray) -> Unit, private val limit: Int = RoomWire.MAX_FRAME) {
    private val header = ByteBuffer.allocate(4)
    private var payload: ByteArray? = null
    private var offset = 0

    fun append(bytes: ByteArray) {
        var at = 0
        while (at < bytes.size) {
            if (payload == null) {
                val n = minOf(header.remaining(), bytes.size - at)
                header.put(bytes, at, n); at += n
                if (!header.hasRemaining()) {
                    val size = header.getInt(0)
                    require(size in 4..limit)
                    payload = ByteArray(size); header.clear(); offset = 0
                }
            } else {
                val target = checkNotNull(payload)
                val n = minOf(target.size - offset, bytes.size - at)
                bytes.copyInto(target, offset, at, at + n); at += n; offset += n
                if (offset == target.size) {
                    payload = null; frame(target)
                }
            }
        }
    }
}

internal fun framed(bytes: ByteArray): ByteArray =
    ByteBuffer.allocate(bytes.size + 4).putInt(bytes.size).put(bytes).array()
