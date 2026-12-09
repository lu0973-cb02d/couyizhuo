package com.kc.board.net

import com.kc.board.shared.table.TableGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeLink : FlushingLink {
    val sent = mutableListOf<Update>()
    var closed = false
    var gracefulClose = false
    /** Index in [sent] at the time closeAfterFlush was requested, to prove the message was queued first. */
    var sentAtClose = -1
    override fun send(bytes: ByteArray) { if (!closed) sent += checkNotNull(RoomWire.update(bytes)) }
    override fun close() { closed = true }
    override fun closeAfterFlush() { gracefulClose = true; sentAtClose = sent.size }
    fun last() = sent.lastOrNull()
    fun rosters() = sent.filterIsInstance<Update.Roster>()
    fun errors() = sent.filterIsInstance<Update.Error>().map { it.reason }
    val terminated get() = gracefulClose || closed
}

class RoomHardeningTest {
    private val instance = "0135789abcdef0"
    private var clock = 1_000_000L
    private var host = RoomState()
    private fun room(watching: Boolean = false) = RoomAuthority("1234", TableGame.GOMOKU, 2, "房主", watching = watching,
        now = { clock }, instance = instance, onHost = { host = it }).also { it.refresh() }

    private class Guest(val link: FakeLink = FakeLink(), val identity: RoomIdentity = RoomIdentity.create())

    private fun open(room: RoomAuthority): Guest = Guest().also { room.issueChallenge(it.link) }

    private fun join(room: RoomAuthority, g: Guest, watching: Boolean, name: String = "小明", instanceId: String = instance) {
        val challenge = g.link.sent.filterIsInstance<Update.Challenge>().last()
        val sig = g.identity.sign("1234", challenge.instance, challenge.nonce, "")
        room.connect(g.link, Request.Join("1234", name, "", watching, "p0", instanceId, g.identity.publicKey, sig))
    }

    private fun member(room: RoomAuthority, watching: Boolean = false, name: String = "小明") =
        open(room).also { join(room, it, watching, name) }

    // ---- 1. unauthenticated link occupation ----

    @Test fun rejectedJoinClosesLinkAfterClosedIsQueued() {
        val r = room(); val g = open(r)
        join(r, g, false, instanceId = "ffffffffffffff")
        assertTrue(g.link.last() is Update.Closed)
        assertTrue("rejected link must be dropped by the host", g.link.gracefulClose)
        assertEquals("Closed must be queued before the flush-close request", g.link.sent.size, g.link.sentAtClose)
        assertFalse("must not hard-close before the message is flushed", g.link.closed)
    }

    @Test fun badSignatureIsRejectedAndClosed() {
        val r = room(); val g = open(r)
        val challenge = g.link.sent.filterIsInstance<Update.Challenge>().last()
        val other = RoomIdentity.create()
        val sig = other.sign("1234", challenge.instance, challenge.nonce, "")
        r.connect(g.link, Request.Join("1234", "小明", "", false, "p0", instance, g.identity.publicKey, sig))
        assertTrue(g.link.last() is Update.Closed)
        assertTrue(g.link.gracefulClose)
    }

    @Test fun staleChallengeIsClosedByTickAfterTtl() {
        assertEquals(45_000L, RoomAuthority.CHALLENGE_TTL)
        val r = room(); val g = open(r)
        clock += RoomAuthority.CHALLENGE_TTL - 1_000; r.tick()
        assertFalse(g.link.terminated)
        clock += 1_500; r.tick()
        assertTrue(g.link.last() is Update.Closed)
        assertTrue(g.link.gracefulClose)
    }

    @Test fun lateJoinAfterTtlIsRejected() {
        val r = room(); val g = open(r)
        clock += RoomAuthority.CHALLENGE_TTL + 1
        join(r, g, false)
        assertTrue(g.link.last() is Update.Closed)
        assertTrue(g.link.gracefulClose)
        assertTrue(host.members.none { it.name == "小明" })
    }

    @Test fun authenticatedMemberLinkIsNotClosedByTick() {
        val r = room(); val g = member(r)
        clock += 60_000; r.tick()
        assertFalse(g.link.terminated)
        assertTrue(r.connected(g.link))
    }

    // ---- 2. SeatFull attempts ----

    @Test fun seatFullThenSpectatorStillWorks() {
        val r = room(); member(r) // fills the second seat (host holds seat 0)
        val g = open(r)
        join(r, g, false)
        assertTrue(g.link.last() is Update.SeatFull)
        assertFalse(g.link.terminated)
        join(r, g, true) // client's "watch instead" resend on the same link
        assertTrue(r.connected(g.link))
        assertTrue(g.link.rosters().isNotEmpty())
        assertFalse(g.link.terminated)
    }

    @Test fun repeatedJoinsOnOneLinkAreLimited() {
        val r = room(); member(r)
        val g = open(r)
        repeat(RoomAuthority.MAX_JOIN_ATTEMPTS) { join(r, g, false) }
        assertEquals(RoomAuthority.MAX_JOIN_ATTEMPTS, g.link.sent.count { it is Update.SeatFull })
        assertFalse(g.link.terminated)
        join(r, g, false)
        assertEquals("no further SeatFull once the budget is spent", RoomAuthority.MAX_JOIN_ATTEMPTS, g.link.sent.count { it is Update.SeatFull })
        assertTrue(g.link.last() is Update.Closed)
        assertTrue(g.link.gracefulClose)
        join(r, g, true)
        assertFalse("a closed-out link cannot join afterwards", r.connected(g.link))
    }

    // ---- 4. avatar fan-out throttle (nicknames apply at once) ----

    private fun profile(r: RoomAuthority, g: Guest, name: String, avatar: String = "p1") =
        r.handle(g.link, Request.Profile(name, avatar))

    /** The avatar the watcher currently sees for the first guest's seat. */
    private fun seenAvatar(watcher: Guest) =
        watcher.link.rosters().last().state.members.single { it.seat == 1 }.avatar

    @Test fun avatarBroadcastIsRateLimitedAndLastChoiceWins() {
        val r = room(); val g = member(r, false, "小明"); val watcher = member(r, true, "观众")
        val before = watcher.link.rosters().size
        profile(r, g, "小明", "p1")
        assertEquals(before + 1, watcher.link.rosters().size)
        clock += 500; profile(r, g, "小明", "p2")
        clock += 500; profile(r, g, "小明", "p3")
        assertEquals("avatar changes inside the window are not broadcast", before + 1, watcher.link.rosters().size)
        clock += 1_000; r.tick()
        assertEquals("not yet due", before + 1, watcher.link.rosters().size)
        clock += 1_100; r.tick()
        assertEquals(before + 2, watcher.link.rosters().size)
        assertEquals("p3", seenAvatar(watcher))
        clock += 5_000; r.tick()
        assertEquals("no repeat once flushed", before + 2, watcher.link.rosters().size)
    }

    @Test fun heldBackAvatarDoesNotLeakThroughOtherBroadcasts() {
        val r = room(); val g = member(r, false, "小明"); val watcher = member(r, true, "观众")
        profile(r, g, "小明", "p1")
        clock += 500; profile(r, g, "小明", "p2")
        // A Ready toggle publishes a roster; it must still carry the last broadcast avatar.
        r.handle(g.link, Request.Ready(true))
        assertEquals("p1", seenAvatar(watcher))
        clock += RoomAuthority.AVATAR_INTERVAL; r.tick()
        assertEquals("p2", seenAvatar(watcher))
    }

    @Test fun nicknamesStillApplyImmediatelyInsideTheAvatarWindow() {
        val r = room(); val g = member(r, false, "小明"); val watcher = member(r, true, "观众")
        profile(r, g, "小红", "p1")
        clock += 200; profile(r, g, "小刚", "p2")
        val seat = watcher.link.rosters().last().state.members.single { it.seat == 1 }
        assertEquals("小刚", seat.name)
        assertEquals("the avatar is still held back", "p1", seat.avatar)
    }

    @Test fun avatarLimitIsPerMember() {
        val r = room(); val a = member(r, false, "甲"); val b = member(r, true, "乙"); val w = member(r, true, "观众")
        val before = w.link.rosters().size
        profile(r, a, "甲", "p1"); profile(r, b, "乙", "p2")
        assertEquals(before + 2, w.link.rosters().size)
    }

    // ---- 5. failure notices go to the actual operator ----

    private fun readyRoom(): Triple<RoomAuthority, Guest, Guest> {
        val r = room(watching = true)
        val a = member(r, false, "甲"); val b = member(r, false, "乙")
        r.detachHost() // the host steps away, so the first seated guest becomes the remote moderator
        return Triple(r, a, b)
    }

    @Test fun remoteModeratorStartFailureGoesToModerator() {
        val (r, a, _) = readyRoom()
        r.handle(a.link, Request.Start)
        assertTrue(a.link.errors().contains("请等待所有席位准备"))
        assertEquals("", host.message)
    }

    @Test fun remoteModeratorNextRoundFailureGoesToModerator() {
        val (r, a, _) = readyRoom()
        r.handle(a.link, Request.NextRound)
        assertTrue(a.link.errors().contains("请先完成本局"))
        assertEquals("", host.message)
    }

    @Test fun remoteModeratorAssignFailureGoesToModerator() {
        val (r, a, b) = readyRoom()
        r.handle(a.link, Request.Ready(true)); r.handle(b.link, Request.Ready(true))
        r.handle(a.link, Request.Start)
        assertEquals(1, r.matchId)
        r.disconnect(b.link)
        clock += RoomAuthority.GRACE + 1; r.tick()
        r.handle(a.link, Request.Assign(1))
        assertTrue(a.link.errors().contains("请等待观战者申请上场"))
        assertEquals("", host.message)
    }

    @Test fun hostOwnFailuresStayOnHost() {
        val r = room()
        r.start()
        assertEquals("请等待所有席位准备", host.message)
        r.returnToLobby()
        assertEquals("请先完成本局", host.message)
    }

    // ---- 再来一局: a finished board game restarts once every seat agrees, without the waiting room ----

    private fun finishedRoom(): Triple<RoomAuthority, Guest, Guest> {
        val (r, a, b) = readyRoom()
        r.handle(a.link, Request.Ready(true)); r.handle(b.link, Request.Ready(true))
        r.handle(a.link, Request.Start)
        assertEquals(1, r.matchId)
        r.handle(b.link, Request.Play(1, 0, com.kc.board.shared.table.TableAction.Resign))
        return Triple(r, a, b)
    }

    @Test fun readyIsRefusedWhileTheGameIsStillOn() {
        val (r, a, b) = readyRoom()
        r.handle(a.link, Request.Ready(true)); r.handle(b.link, Request.Ready(true))
        r.handle(a.link, Request.Start)
        r.handle(b.link, Request.Ready(true))
        assertTrue(b.link.errors().contains("仅大厅内的玩家可以准备"))
        assertFalse(a.link.rosters().last().state.members.first { it.seat == 1 }.ready)
    }

    @Test fun startingSpendsEveryonesReady() {
        val (_, a, _) = finishedRoom()
        assertTrue(a.link.rosters().last().state.members.none { it.ready })
        assertFalse(a.link.rosters().last().state.canStart)
    }

    @Test fun rematchStartsOnceBothPlayersAgree() {
        val (r, a, b) = finishedRoom()
        r.handle(b.link, Request.Ready(true))
        assertFalse(a.link.rosters().last().state.canStart)
        assertTrue(a.link.rosters().last().state.members.first { it.seat == 1 }.ready)
        r.handle(a.link, Request.Ready(true))
        assertTrue(a.link.rosters().last().state.canStart)
        r.handle(a.link, Request.Start)
        assertEquals(2, r.matchId)
        val fresh = a.link.sent.filterIsInstance<Update.Snapshot>().last()
        assertEquals(2, fresh.match)
        assertEquals(listOf(0, 1), a.link.rosters().last().state.members.map { it.seat }.sorted())
        assertTrue(a.link.rosters().last().state.members.none { it.ready })
    }

    @Test fun rematchCanBeWithdrawnAndWaitsForAnAbsentPlayer() {
        val (r, a, b) = finishedRoom()
        r.handle(a.link, Request.Ready(true)); r.handle(a.link, Request.Ready(false))
        r.handle(b.link, Request.Ready(true))
        assertFalse(a.link.rosters().last().state.canStart)
        r.handle(a.link, Request.Ready(true))
        r.disconnect(b.link)
        assertFalse(a.link.rosters().last().state.canStart)
        r.handle(a.link, Request.Start)
        assertEquals(1, r.matchId)
    }

    @Test fun spectatorsCannotAskForARematch() {
        val (r, _, _) = finishedRoom()
        val w = member(r, watching = true, name = "看客")
        r.handle(w.link, Request.Ready(true))
        assertTrue(w.link.errors().contains("仅大厅内的玩家可以准备"))
    }

    // ---- the moderator has no say over a game in progress ----

    private fun playingRoom(): Triple<RoomAuthority, Guest, Guest> {
        val (r, a, b) = readyRoom()
        r.handle(a.link, Request.Ready(true)); r.handle(b.link, Request.Ready(true))
        r.handle(a.link, Request.Start)
        assertTrue(r.inPlay)
        return Triple(r, a, b)
    }

    @Test fun moderatorCannotDissolveOrChangeScoresMidGame() {
        val (r, a, _) = playingRoom()
        r.handle(a.link, Request.Dissolve)
        assertFalse(r.terminated)
        assertTrue(a.link.errors().contains(RoomAuthority.IN_PLAY_DISSOLVE))
        r.handle(a.link, Request.Adjust(1, 5, "奖励"))
        r.handle(a.link, Request.ResetScores)
        assertTrue(a.link.errors().any { it.startsWith("对局进行中不能调整") })
        assertTrue(a.link.errors().any { it.startsWith("对局进行中不能清零") })
    }

    @Test fun moderatorRegainsThemOnceTheGameIsOver() {
        val (r, a, b) = playingRoom()
        r.handle(b.link, Request.Play(1, 0, com.kc.board.shared.table.TableAction.Resign))
        assertFalse(r.inPlay)
        r.handle(a.link, Request.Adjust(1, 5, "奖励"))
        assertTrue(a.link.errors().none { it.startsWith("对局进行中") })
        r.handle(a.link, Request.Dissolve)
        assertTrue(r.terminated)
    }

    @Test fun clientsTellAGameInPlay() {
        val game = com.kc.board.shared.table.TableSession(TableGame.GOMOKU, 2)
        assertTrue(RoomState(table = game).inPlay())
        assertFalse(RoomState(table = game, endedEarly = true).inPlay())
        assertFalse(RoomState().inPlay())
        game.apply(com.kc.board.shared.table.TableAction.Resign, 0)
        assertFalse(RoomState(table = game).inPlay())
    }
}
