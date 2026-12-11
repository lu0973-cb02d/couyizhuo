package com.kc.board.shared.table

import com.kc.board.shared.games.gomoku.*
import com.kc.board.shared.games.ludo.*
import kotlin.random.Random
import kotlin.test.*

class TableSessionTest {
    @Test fun canonicalActionsRoundTripAndMalformedInputsAreRejected() {
        val moves = listOf(TableAction.Place(0,14), TableAction.Move(0,9,8,0), TableAction.Roll(6),
            TableAction.Fly(3), TableAction.Resign)
        for (move in moves) assertEquals(move, TableAction.decode(move.encode()))
        for (input in listOf("", "P0,1", "p00,1", "p15,1", "p-1,0", "m0,9,8,10", "d0", "d7", "f4", "r ", "p0", "d１"))
            assertNull(TableAction.decode(input), input)
    }

    @Test fun snapshotRejectsAnyCorruptOrUnauthorizedSuffix() {
        val base = TableSession(TableGame.GOMOKU)
        assertEquals(base.encode(), assertNotNull(TableSession.decode(base.encode())).encode())
        for (bad in listOf("", "KB1|GOMOKU|2", "KB2|LUDO|5", "KB2|XIANGQI|3", "KB2|LUDO|٢",
            base.encode()+"|1:p2,3", base.encode()+"|0:p2,3|1:p2,3", base.encode()+"|0:r|1:r", base.encode()+"|"))
            assertNull(TableSession.decode(bad), bad)
        assertFalse(base.apply(TableAction.Roll(3)))
        assertFalse(base.apply(TableAction.Place(-1,0)))
        assertFalse(base.apply(TableAction.Place(1,0), 1))
        assertEquals(0, base.revision)
        assertNull(base.lastActorSeat)
    }

    @Test fun offTurnResignationSurvivesReplayAndUndoForTwoSeatGames() {
        for (game in listOf(TableGame.GOMOKU, TableGame.XIANGQI)) {
            val session = TableSession(game)
            assertTrue(session.apply(TableAction.Resign, 1))
            assertTrue(session.finished)
            assertEquals(0, session.winnerSeat)
            val restored = assertNotNull(TableSession.decode(session.encode()))
            assertEquals(0, restored.winnerSeat)
            assertEquals(1, restored.lastActorSeat)
            assertEquals(setOf(1), restored.resignedSeats)
            if (game == TableGame.GOMOKU) assertEquals(GomokuStatus.RESIGNED, restored.gomoku!!.status)
            assertFalse(restored.apply(TableAction.Resign, 0))
            assertTrue(restored.undo())
            assertFalse(restored.finished)
            assertEquals(0, restored.turnSeat)
            assertNull(restored.lastActorSeat)
        }
    }

    @Test fun resigningPlanesLeaveTheTrackAndTheirSeatsAreSkipped() {
        val session = TableSession(TableGame.LUDO, 4)
        assertTrue(session.apply(TableAction.Roll(6)))
        assertTrue(session.apply(TableAction.Fly(0)))
        assertTrue(session.apply(TableAction.Roll(4)))
        assertTrue(session.apply(TableAction.Resign, 0))
        assertEquals(1,session.turnSeat)
        assertTrue(session.ludo!!.players[0].pieces.all { it.isInAirport })
        assertEquals(LudoTurnPhase.NEED_ROLL, session.ludo!!.phase)
        assertTrue(session.apply(TableAction.Resign, 2))
        assertEquals(2, session.lastActorSeat)
        assertTrue(session.apply(TableAction.Roll(1)))
        assertEquals(3, session.turnSeat)
        assertFalse(session.apply(TableAction.Resign, 2))
        assertEquals(1, session.lastActorSeat)
        assertTrue(session.apply(TableAction.Resign, 3))
        val restored = assertNotNull(TableSession.decode(session.encode()))
        assertTrue(restored.finished)
        assertEquals(1, restored.winnerSeat)
        assertEquals(session.ludo, restored.ludo)
        assertTrue(restored.undo())
        assertEquals(3, restored.turnSeat)
        assertFalse(restored.finished)
    }

    @Test fun flyingGamesSaveOnTheClassicRouteAndOldSavesKeepTheirs() {
        val session = TableSession(TableGame.LUDO, 2)
        assertTrue(session.apply(TableAction.Roll(6)))
        assertTrue(session.apply(TableAction.Fly(0)))
        assertTrue(session.encode().startsWith("KB3|LUDO|2|"))
        assertEquals(0, session.ludo!!.players[0].pieces[0].progress)
        assertNull(session.ludo!!.rules.trackIndex(LudoColor.RED, 0))
        val restored = assertNotNull(TableSession.decode(session.encode()))
        assertEquals(session.ludo, restored.ludo)
        // A game saved before the change replays on the route it was played on, and stays "KB2".
        val old = assertNotNull(TableSession.decode("KB2|LUDO|2|0:d6|0:f0"))
        assertTrue(old.legacyLudo)
        assertFalse(old.ludo!!.rules.classicRoute)
        assertEquals(0, old.ludo!!.rules.trackIndex(LudoColor.RED, old.ludo!!.players[0].pieces[0].progress))
        assertEquals("KB2|LUDO|2|0:d6|0:f0", old.encode())
        assertNull(TableSession.decode("KB3|GOMOKU|2"))
        assertTrue(TableSession(TableGame.GOMOKU).encode().startsWith("KB2|"))
    }

    @Test fun seedReplaysWholeFlyingGamesWithDeterministicDice() {
        var transitions = 0
        for (players in 2..4) for (seed in 0 until 8) {
            val random = Random(players * 100 + seed)
            val session = TableSession(TableGame.LUDO,players)
            val engine = LudoEngine()
            while (!session.finished && session.revision < 5000) {
                val state = session.ludo!!
                val action = if (state.phase == LudoTurnPhase.NEED_ROLL) TableAction.Roll(random.nextInt(1,7))
                    else TableAction.Fly(engine.legalMoves(state).random(random))
                assertTrue(session.apply(action))
            }
            assertTrue(session.finished)
            val replay = assertNotNull(TableSession.decode(session.encode()))
            assertEquals(session.winnerSeat, replay.winnerSeat)
            assertEquals(session.ludo, replay.ludo)
            assertEquals(session.encode(), replay.encode())
            transitions += session.revision
        }
        assertTrue(transitions > 5000)
    }

    @Test fun sameJournalReproducesChessDrawAndThenBranchesAfterUndo() {
        val session = TableSession(TableGame.XIANGQI)
        repeat(2) {
            listOf(TableAction.Move(1,9,2,7), TableAction.Move(1,0,2,2),
                TableAction.Move(2,7,1,9), TableAction.Move(2,2,1,0)).forEach { assertTrue(session.apply(it)) }
        }
        val replay = assertNotNull(TableSession.decode(session.encode()))
        assertTrue(replay.finished)
        assertNull(replay.winnerSeat)
        assertTrue(replay.undo())
        assertTrue(replay.apply(TableAction.Move(0,3,0,4)))
        assertFalse(replay.finished)
        assertNotEquals(session.encode(),replay.encode())
    }

    @Test fun allAiLevelsTakeAWinBeforeBlockingAndCoverTheUniqueLongLineGap() {
        val line = listOf(0,1,2,4,5)
        fun game(defender: Boolean): GomokuGame {
            val board = GomokuGame(firstStone = if (defender) GomokuStone.WHITE else GomokuStone.BLACK)
            line.forEachIndexed { i, col ->
                board.place(GomokuPoint(0,col))
                board.place(GomokuPoint(10+i%3,2*i))
            }
            if (defender) board.place(GomokuPoint(14,14))
            return board
        }
        for (difficulty in 0..2) for (defender in listOf(false,true)) {
            val board = game(defender)
            assertEquals(GomokuPoint(0,3),GomokuAi(GomokuStone.BLACK, difficulty=difficulty).chooseMove(board))
            assertEquals(board.boardSnapshot(),board.copy().boardSnapshot())
        }
    }
}
