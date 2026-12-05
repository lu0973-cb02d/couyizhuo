package com.kc.board.net

import com.kc.board.shared.table.TableAction
import com.kc.board.shared.table.TableGame
import com.kc.board.shared.table.TableSession
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.random.Random

/**
 * An independently instantiated client for the shipped authority and wire format.
 * Every request and update passes through a connected TCP socket pair on loopback.
 * Android discovery, lifecycle, Bluetooth hardware and Compose input are separate.
 */
private class Peer(private val client: Socket, private val server: Socket, val identity: RoomIdentity) : RoomLink, Closeable {
    private val inbound = DataInputStream(client.getInputStream())
    private val atServer = DataInputStream(server.getInputStream())
    private var waiting = 0
    var roster = RoomState()
    var match = 0
    var token = ""
    var table: TableSession? = null
    var errors = mutableListOf<String>()
    var wasClosed = false
    var offeredSpectating = false
    val steps = mutableListOf<Update.Step>()
    var challenge: Update.Challenge? = null
    var description: Update.Description? = null

    override fun send(bytes: ByteArray) {
        server.getOutputStream().write(framed(bytes))
        waiting++
    }

    fun submit(request: Request): Request {
        client.getOutputStream().write(framed(RoomWire.encode(request)))
        return checkNotNull(RoomWire.request(readPacket(atServer)))
    }

    fun introduction(name: String, watching: Boolean, previousToken: String = ""): Request.Join {
        val proof = checkNotNull(challenge)
        val signature = identity.sign("1234", proof.instance, proof.nonce, previousToken)
        return submit(Request.Join("1234", name, previousToken, watching, instance = proof.instance,
            publicKey = identity.publicKey, signature = signature)) as Request.Join
    }

    fun drain() {
        repeat(waiting) {
            when (val update = checkNotNull(RoomWire.update(readPacket(inbound)))) {
                is Update.Roster -> {
                    if (match != update.match || update.state.phase == RoomPhase.LOBBY) table = null
                    roster = update.state
                    match = update.match
                    token = update.token
                }
                is Update.Snapshot -> {
                    check(update.match == match)
                    table = checkNotNull(TableSession.decode(update.encoded))
                }
                is Update.Step -> {
                    val board = checkNotNull(table)
                    check(update.match == match && update.revision == board.revision + 1)
                    check(board.apply(update.action, update.seat))
                    steps += update
                }
                is Update.Error -> errors += update.reason
                is Update.Challenge -> challenge = update
                is Update.Description -> description = update
                is Update.Closed -> wasClosed = true
                is Update.Avatar -> check(Avatars.valid(update.data) && Avatars.key(update.data) == update.key)
                Update.SeatFull -> offeredSpectating = true
                // Board rooms send the shared score sheet after each finished game but never private deal views.
                is Update.Scores -> check(com.kc.board.shared.score.ScoreBook.decode(update.encoded) != null)
                is Update.Deal -> error("board room sent a deal view")
            }
        }
        waiting = 0
    }

    override fun close() {
        client.close()
        server.close()
    }

    private fun readPacket(input: DataInputStream): ByteArray {
        val size = input.readInt()
        check(size in 4..RoomWire.MAX_FRAME)
        return ByteArray(size).also { input.readFully(it) }
    }
}

private class Desk(game: TableGame, slots: Int, watching: Boolean = false, hostName: String = "房主") : Closeable {
    var clock = 300_000L
    var face = 6
    var host = RoomState()
    val peers = mutableListOf<Peer>()
    private val identities = mutableMapOf<String, RoomIdentity>()
    val room = RoomAuthority("1234", game, slots, hostName, watching = watching,
        now = { clock }, die = { face }, instance = "0135789abcdef0", onHost = { host = it })

    init { room.refresh() }

    fun connectSocket(token: String = ""): Peer {
        val loopback = InetAddress.getLoopbackAddress()
        val participant = ServerSocket(0, 8, loopback).use { listener ->
            val client = Socket(loopback, listener.localPort).apply { tcpNoDelay = true; soTimeout = 3_000 }
            val server = listener.accept().apply { tcpNoDelay = true; soTimeout = 3_000 }
            Peer(client, server, identities[token] ?: RoomIdentity.create())
        }
        peers += participant
        room.issueChallenge(participant)
        flush()
        return participant
    }

    fun join(name: String, watch: Boolean = false, token: String = ""): Peer {
        val participant = connectSocket(token)
        room.connect(participant, participant.introduction(name, watch, token))
        flush()
        if (participant.token.isNotEmpty()) identities[participant.token] = participant.identity
        return participant
    }

    fun send(peer: Peer?, request: Request) {
        room.handle(peer, peer?.submit(request) ?: request)
        flush()
    }

    fun start() { room.start(); flush() }
    fun flush() = peers.forEach(Peer::drain)
    fun tick(elapsed: Long) { clock += elapsed; room.tick(); flush() }

    fun drop(peer: Peer) {
        room.disconnect(peer)
        peer.close()
        peers.remove(peer)
        flush()
    }

    fun play(peer: Peer?, action: TableAction?, revision: Int = checkNotNull(host.table).revision,
             match: Int = peers.first().match) = send(peer, Request.Play(match, revision, action))

    fun agreed(revision: Int, participants: List<Peer> = peers) {
        val authoritative = checkNotNull(host.table)
        check(authoritative.revision == revision) { "expected revision $revision, host has ${authoritative.revision}" }
        for (participant in participants) check(participant.table?.encode() == authoritative.encode())
    }

    override fun close() = peers.forEach(Peer::close)
}

private fun movesAndRematch() = Desk(TableGame.GOMOKU, 2, watching = true).use { desk ->
    val dark = desk.join("甲")
    val light = desk.join("乙")
    val audience = desk.join("丙", watch = true)
    check(dark.roster.mySeat == 0 && light.roster.mySeat == 1 && audience.roster.mySeat == -1)
    check(desk.host.mySeat == -1 && desk.host.spectatorCount == 2)
    desk.send(dark, Request.Ready(true))
    desk.start()
    check(desk.host.table == null)
    desk.send(light, Request.Ready(true))
    desk.start()
    desk.agreed(0)
    desk.play(dark, TableAction.Place(7, 7))
    desk.agreed(1)
    desk.play(audience, TableAction.Resign)
    desk.play(dark, TableAction.Place(4, 5))
    desk.play(light, TableAction.Place(4, 4), revision = 0)
    desk.play(light, TableAction.Place(7, 7))
    desk.agreed(1)
    desk.play(light, TableAction.Place(7, 6))
    desk.agreed(2)
    desk.room.returnToLobby(); desk.flush()
    desk.agreed(2)
    desk.play(light, TableAction.Resign)
    desk.agreed(3)
    check(desk.host.table!!.winnerSeat == 0)
    check(audience.table!!.finished)
    val oldMatch = light.match
    desk.room.returnToLobby(); desk.flush()
    check(desk.host.phase == RoomPhase.LOBBY && !desk.host.canStart)
    desk.send(dark, Request.Ready(true)); desk.send(light, Request.Ready(true)); desk.start()
    check(light.match != oldMatch)
    desk.play(dark, TableAction.Place(1, 2), match = oldMatch)
    desk.agreed(0)
}

private fun rejoinAndTakeover() = Desk(TableGame.GOMOKU, 2).use { desk ->
    val player = desk.join("乙")
    val audience = desk.join("丙", watch = true)
    desk.send(null, Request.Ready(true)); desk.send(player, Request.Ready(true)); desk.start()
    desk.play(null, TableAction.Place(7, 7))
    val originalToken = player.token
    desk.drop(player)
    desk.tick(29_999)
    check(desk.host.paused && desk.host.members.none { it.replaceable })
    desk.send(audience, Request.TakeOver(1))
    check(audience.roster.mySeat == -1)
    val restored = desk.join("乙", token = originalToken)
    check(restored.roster.mySeat == 1 && !desk.host.paused)
    desk.agreed(1)
    desk.play(restored, TableAction.Place(5, 4)); desk.agreed(2)
    desk.drop(restored)
    desk.tick(30_000)
    check(desk.host.paused && desk.host.members.single { it.seat == 1 }.replaceable)
    check(!desk.host.canEndInterrupted) { "an online spectator still has a chance to continue" }
    desk.send(audience, Request.TakeOver(1))
    check(audience.roster.mySeat == 1 && !desk.host.paused)
    desk.play(null, TableAction.Place(8, 7))
    desk.play(audience, TableAction.Place(6, 4))
    val spectator = desk.join("乙", token = originalToken)
    check(spectator.roster.mySeat == -1)
    desk.agreed(4)
}

private fun confirmedSeats() = Desk(TableGame.GOMOKU, 2).use { desk ->
    val player = desk.join("乙")
    val waiting = desk.join("丙")
    check(waiting.offeredSpectating && waiting.token.isEmpty() && desk.host.spectatorCount == 0)
    desk.room.connect(waiting, waiting.introduction("丙", true))
    desk.flush()
    check(waiting.roster.mySeat == -1 && desk.host.spectatorCount == 1)
    desk.send(waiting, Request.Swap(1))
    check(player.roster.swapFrom == "丙")
    desk.send(player, Request.Answer(false))
    check(waiting.roster.mySeat == -1 && waiting.errors.any { "拒绝" in it })
    desk.send(waiting, Request.Swap(1))
    desk.tick(119_999)
    check(player.roster.swapFrom == "丙")
    desk.tick(1)
    check(player.roster.swapFrom == null)
    desk.send(waiting, Request.Swap(1))
    desk.send(player, Request.Answer(true))
    check(player.roster.mySeat == -1 && waiting.roster.mySeat == 1 && !desk.host.canStart)
}

private fun voluntaryLeave() = Desk(TableGame.XIANGQI, 2).use { desk ->
    val player = desk.join("乙")
    desk.send(null, Request.Ready(true)); desk.send(player, Request.Ready(true)); desk.start()
    desk.play(null, TableAction.Move(0, 6, 0, 5))
    desk.play(player, TableAction.Move(0, 3, 0, 4))
    desk.agreed(2)
    desk.send(player, Request.Leave)
    check(desk.host.paused && desk.host.canEndInterrupted) { "voluntary exit unnecessarily imposes a 30 s wait" }
    desk.send(null, Request.EndInterrupted)
    check(desk.host.endedEarly && desk.host.table?.winnerSeat == null)
    desk.room.returnToLobby(); desk.flush()
    check(desk.host.phase == RoomPhase.LOBBY)
}

private fun hostDeparture() = Desk(TableGame.GOMOKU, 2, watching = true).use { desk ->
    val first = desk.join("甲")
    val second = desk.join("乙")
    val watcher = desk.join("丙", watch = true)
    desk.room.detachHost(); desk.flush()
    check(first.roster.isHost && !second.roster.isHost && !watcher.roster.isHost)
    desk.send(first, Request.Ready(true)); desk.send(second, Request.Ready(true))
    desk.send(watcher, Request.Start)
    check(first.table == null)
    desk.send(first, Request.Start); desk.agreed(0)
    desk.send(watcher, Request.Dissolve)
    check(!first.wasClosed && !second.wasClosed)
    desk.play(first, TableAction.Place(7, 7)); desk.play(second, TableAction.Resign)
    desk.agreed(2)
    desk.send(first, Request.NextRound)
    check(watcher.roster.phase == RoomPhase.LOBBY)
    desk.send(first, Request.Leave)
    check(second.roster.isHost)
    desk.send(second, Request.Leave)
    check(watcher.roster.isHost && !watcher.wasClosed)
    desk.send(watcher, Request.Dissolve)
    check(watcher.wasClosed)
}

private fun ludoRoom() = Desk(TableGame.LUDO, 3).use { desk ->
    val other = desk.join("乙")
    val third = desk.join("丙")
    desk.send(null, Request.Ready(true)); desk.send(other, Request.Ready(true))
    desk.send(third, Request.Ready(true)); desk.start()
    desk.agreed(0)
    // Clients submit a roll intent; a supplied numeric face is rejected.
    desk.play(null, TableAction.Roll(1)); desk.play(other, null)
    desk.agreed(0)
    desk.face = 6
    desk.play(null, null); desk.agreed(1)
    check(other.steps.last().action == TableAction.Roll(6))
    desk.play(null, TableAction.Fly(0)); desk.agreed(2)
    desk.face = 3
    desk.play(null, null); desk.play(null, TableAction.Fly(0)); desk.agreed(4)
    desk.play(third, TableAction.Resign)
    check(desk.host.table?.finished == false)
    desk.agreed(5)
    desk.drop(third)
    check(!desk.host.paused) { "departing retired Ludo seat pauses active competitors" }
    desk.play(other, null)
    desk.agreed(6)
}

private fun reassembly() {
    val chunks = listOf(1, 2, 3, 7, 20, 182, 510, 4096)
    val random = Random(620)
    val one = List(6) { RoomWire.encode(Update.Snapshot(9, "a".repeat(listOf(9, 17, 122, 5001, 12000, 19)[it]))) }
    val two = List(5) { RoomWire.encode(Request.Join("1234", "棋友$it", "", true)) }
    val data = listOf(one, two).map { list -> list.flatMap { framed(it).asList() }.toByteArray() }
    val result = listOf(mutableListOf<ByteArray>(), mutableListOf<ByteArray>())
    val readers = result.map { target -> FrameReader({ target += it }) }
    val offsets = intArrayOf(0, 0)
    while (data.indices.any { offsets[it] < data[it].size }) for (index in data.indices) {
        val from = offsets[index]
        val until = minOf(data[index].size, from + chunks.random(random))
        readers[index].append(data[index].copyOfRange(from, until))
        offsets[index] = until
    }
    listOf(one, two).forEachIndexed { i, expected ->
        check(result[i].size == expected.size)
        check(expected.indices.all { expected[it].contentEquals(result[i][it]) })
    }
}

private fun directIdentification() = Desk(TableGame.GOMOKU, 2).use { desk ->
    val guest = desk.connectSocket()
    check(guest.challenge?.instance == "0135789abcdef0")
    check(guest.submit(Request.Identify) == Request.Identify)
    desk.room.identify(guest); desk.flush()
    check(guest.description == Update.Description("1234", "0135789abcdef0", TableGame.GOMOKU))
    check(guest.token.isEmpty() && !desk.room.connected(guest) && desk.host.members.size == 1)
    desk.room.connect(guest, guest.introduction("乙", false)); desk.flush()
    check(guest.roster.mySeat == 1 && desk.host.members.size == 2)
    desk.send(null, Request.Ready(true)); desk.send(guest, Request.Ready(true)); desk.start()
    desk.play(null, TableAction.Place(7, 7)); desk.play(guest, TableAction.Place(7, 8))
    desk.play(guest, TableAction.Resign); desk.agreed(3)
    check(guest.table?.encode() == "KB2|GOMOKU|2|0:p7,7|1:p7,8|1:r")
}

private fun profileNames() {
    val hostName = "棋".repeat(24)
    val guestName = "梅".repeat(22) + "🀄"
    Desk(TableGame.GOMOKU, 2, hostName = hostName).use { desk ->
        check(desk.host.members.single().name == hostName) { "The host lost part of its saved nickname" }
        val guest = desk.join(guestName)
        val watcher = desk.join("旧棋友", watch = true)
        val fullNames = listOf(hostName, guestName)
        for (state in listOf(desk.host, guest.roster, watcher.roster)) {
            check(state.members.map { it.name } == fullNames)
            check(state.watchers.single().name == "旧棋友")
        }
        val prefix = "云".repeat(23)
        desk.send(guest, Request.Profile(prefix + "🎲尾", "p1"))
        desk.send(watcher, Request.Profile("  棋\n友  ", "p0"))
        for (state in listOf(desk.host, guest.roster, watcher.roster)) {
            check(state.members.single { it.seat == 1 }.name == prefix) { "A nickname ended inside an emoji" }
            check(state.watchers.single().name == "棋友")
        }
        desk.send(guest, Request.Profile(" \t ", "p1"))
        check(guest.roster.members.single { it.seat == 1 }.name == "棋友")
        // A v1 peer may send a field longer than the local editor permits.
        val rawName = prefix + "🎲尾"
        val oldRoster = guest.roster.copy(
            members = guest.roster.members.map { it.copy(name = rawName) },
            watchers = guest.roster.watchers.map { it.copy(name = rawName) },
            swapFrom = rawName
        )
        val packet = RoomWire.encode(Update.Roster(guest.match, guest.token, oldRoster))
        val received = (RoomWire.update(packet) as Update.Roster).state
        check(received.members.all { it.name == prefix })
        check(received.watchers.single().name == prefix && received.swapFrom == prefix)
    }
}

private fun duplicateCodes() {
    val visible = mutableMapOf<String, NearbyRoom>()
    val events = object : NearbyEvents {
        override fun found(room: NearbyRoom) { visible[room.id] = room }
        override fun lost(code: String) { visible.remove(code) }
        override fun opened(link: RoomLink) = Unit
        override fun received(link: RoomLink, frame: ByteArray) = Unit
        override fun closed(link: RoomLink) = Unit
        override fun failure(message: String) = error(message)
    }
    val directory = RoomDirectory<String>(events)
    val first = NearbyRoom("1234", "五子棋", NearbyTransport.BLE, instance = "11111111111111")
    val second = first.copy(title = "飞行棋", instance = "22222222222222")
    directory.seen("a", first, "old", 100)
    directory.seen("b", first, "now", 101)
    check(visible.values.single() == first && directory.endpoint("1234", first.instance) == "now")
    directory.seen("c", second, "other", 102)
    check(visible.values.single().ambiguous)
    check(directory.endpoint("1234", first.instance) == null && directory.endpoint("1234", second.instance) == null)
    directory.expire(102)
    check(visible.values.single() == second && directory.endpoint("1234", first.instance) == null)
    check(directory.endpoint("1234", second.instance) == "other")
    directory.lost("c")
    check(visible.isEmpty())
}

private fun bleSignalDiscovery() {
    val thresholds = mapOf(
        -128 to null, -127 to BleSignal.WEAK, -86 to BleSignal.WEAK,
        -85 to BleSignal.FAIR, -71 to BleSignal.FAIR, -70 to BleSignal.GOOD, -56 to BleSignal.GOOD,
        -55 to BleSignal.STRONG, 0 to BleSignal.STRONG, 126 to BleSignal.STRONG, 127 to null
    )
    for ((dbm, expected) in thresholds) check(BleSignal.fromRssi(dbm) == expected) { "RSSI $dbm" }
    val room = NearbyRoom("0047", "五子棋", NearbyTransport.BLE, "11111111111111")
    val other = room.copy(instance = "22222222222222")
    check(room.signal == null && room.copy(transport = NearbyTransport.LAN).signal == null)

    val updates = mutableListOf<NearbyRoom>()
    val removed = mutableListOf<String>()
    val directory = RoomDirectory<String>(object : NearbyEvents {
        override fun found(room: NearbyRoom) { updates += room }
        override fun lost(code: String) { removed += code }
        override fun opened(link: RoomLink) = Unit
        override fun received(link: RoomLink, frame: ByteArray) = Unit
        override fun closed(link: RoomLink) = Unit
        override fun failure(message: String) = error(message)
    })
    fun scan(address: String, table: NearbyRoom, dbm: Int, time: Long) {
        directory.seen(address, table.copy(signal = BleSignal.fromRssi(dbm)), address, time)
    }
    scan("a", room, -85, 10)
    scan("a", room, -71, 20)
    directory.expire(15)
    check(updates.size == 1 && removed.isEmpty() && updates.single().signal == BleSignal.FAIR)
    scan("b", room, -55, 21)
    scan("a", room, -69, 22)
    check(updates.size == 2 && updates.last().signal == BleSignal.STRONG)
    check(directory.endpoint(room.id, room.instance) == "b")

    scan("c", other, -90, 23)
    scan("b", room, -75, 24)
    check(updates.size == 3 && updates.last().ambiguous && updates.last().signal == null)
    check(directory.endpoint(room.id, room.instance) == null && directory.endpoint(room.id, other.instance) == null)
    directory.lost("c")
    check(updates.last() == room.copy(signal = BleSignal.GOOD) && directory.endpoint(room.id, room.instance) == "a")
    directory.lost("a")
    check(updates.last() == room.copy(signal = BleSignal.FAIR) && directory.endpoint(room.id, room.instance) == "b")
    scan("b", room, 127, 25)
    check(updates.last() == room)
    scan("c", other, -60, 26)
    val beforeExpiry = updates.size
    directory.expire(30)
    check(updates.size == beforeExpiry && removed == listOf(room.id))
    check(directory.endpoint(room.id, other.instance) == null)
}

/** Replay a finished player's journal through real loopback clients, including a late spectator. */
private fun replayPlayerMatch(file: File) {
    val encoded = file.readText().trim()
    val recorded = requireNotNull(TableSession.decode(encoded)) { "Invalid player journal: ${file.name}" }
    require(recorded.finished && recorded.encode() == encoded) { "Expected a completed, canonical journal" }
    val entries = encoded.split('|').drop(3)
    Desk(recorded.game, recorded.playerCount, watching = true).use { desk ->
        val seats = List(recorded.playerCount) { seat ->
            desk.join("棋手${seat + 1}").also { check(it.roster.mySeat == seat) }
        }
        seats.forEach { desk.send(it, Request.Ready(true)) }
        desk.start()
        desk.agreed(0)
        val joinAt = entries.size / 2
        for ((index, entry) in entries.withIndex()) {
            if (index == joinAt) {
                val spectator = desk.join("看棋", watch = true)
                check(spectator.roster.mySeat == -1)
                desk.agreed(index)
            }
            val player = seats[entry[0].digitToInt()]
            val action = requireNotNull(TableAction.decode(entry.substring(2)))
            // Feed the recorded value to the host's die. A player can only ask the host to roll.
            if (action is TableAction.Roll) {
                desk.face = action.value
                desk.play(player, null)
            } else {
                desk.play(player, action)
            }
            desk.agreed(index + 1)
            check(player.table?.lastAction == action)
        }
        for (table in listOf(desk.host.table) + desk.peers.map { it.table }) {
            check(table?.encode() == encoded && table.finished && table.winnerSeat == recorded.winnerSeat)
        }
        check(desk.peers.all { it.errors.isEmpty() })
        println("PASS ${file.name} game=${recorded.game} seats=${seats.size} actions=${entries.size}" +
            " lateSpectatorJoinedAt=$joinAt winnerSeat=${recorded.winnerSeat} allJournalsIdentical=true")
    }
}

fun main(args: Array<String>) {
    if (args.isNotEmpty()) {
        require(args[0] == "--player-records" && args.size > 1) { "Usage: --player-records FILE.kb2 ..." }
        args.drop(1).forEach { replayPlayerMatch(File(it)) }
        return
    }
    val checks = mapOf(
        "host watching / readiness / both players / resign / rematch" to ::movesAndRematch,
        "disconnect / return / spectator takeover / former seat" to ::rejoinAndTakeover,
        "full seat confirmation / refusal / 120 s timeout / accepted swap" to ::confirmedSeats,
        "Xiangqi / explicit room exit / interrupted result" to ::voluntaryLeave,
        "moderator migration / spectator-only lobby / explicit closure" to ::hostDeparture,
        "three-player Flying chess / authoritative die / retired participant" to ::ludoRoom,
        "two independent fragmented byte streams" to ::reassembly,
        "direct unicast without discovery, no seat during identification, signed white move and resignation" to ::directIdentification,
        "duplicate codes and changed discovery endpoints" to ::duplicateCodes,
        "BLE signal bands / same-band refresh / strongest address / collision and expiry" to ::bleSignalDiscovery,
        "profile nicknames round-trip across host, player and spectator" to ::profileNames
    )
    val failures = mutableListOf<String>()
    for ((name, check) in checks) {
        try {
            check()
            println("PASS  $name")
        } catch (failure: Exception) {
            failures += name
            println("FAIL  $name  $failure")
            failure.printStackTrace()
        }
    }
    check(failures.isEmpty()) { "Room checks failed: ${failures.joinToString()}" }
}
