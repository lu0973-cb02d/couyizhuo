package com.kc.board.ui

import com.kc.board.shared.games.chess.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XiangqiNotationTest {
    private fun session(vararg moves: String): String =
        "KB2|XIANGQI|2|" +
            moves.mapIndexed { i, m -> "${i % 2}:m$m" }.joinToString("|")

    @Test
    fun cannonSlidesToCentre() =
        assertEquals(listOf("炮二平五"), xiangqiNotation(session("7,7,4,7")))

    @Test
    fun blackFilesCountInArabicFromBlacksRight() =
        assertEquals(listOf("炮二平五", "馬8进7"), xiangqiNotation(session("7,7,4,7", "7,0,6,2")))

    @Test
    fun chariotSoldierAdvisorElephant() {
        val notes =
            xiangqiNotation(
                session(
                    "8,9,8,8", "0,0,0,1",
                    "2,6,2,5", "8,3,8,4",
                    "5,9,4,8", "1,0,2,2",
                    "6,9,4,7",
                )
            )
        assertEquals(listOf("車一进一", "車1进1", "兵七进一", "卒9进1", "仕四进五", "馬2进3", "相三进五"), notes)
    }

    @Test
    fun retreatAndLateralMoves() {
        val notes = xiangqiNotation(session("7,7,4,7", "7,0,6,2", "4,7,4,8", "6,2,7,0"))
        assertEquals(listOf("炮二平五", "馬8进7", "炮五退一", "馬7退8"), notes)
    }

    @Test
    fun redCannonAdvanceCapturesWithStepCount() =
        assertEquals("炮二进七", xiangqiNotation(session("7,7,7,0")).single())

    @Test
    fun twoRedPiecesOnOneFileUseFrontAndRear() {
        val setup = arrayOf("1,7,4,7", "7,0,6,2", "7,7,7,8", "6,2,7,0", "7,8,4,8", "7,0,6,2")
        val front = xiangqiNotation(session(*setup, "4,7,3,7"))
        assertEquals("炮八平五", front[0])
        assertEquals("炮二退一", front[2])
        assertEquals("炮二平五", front[4])
        assertEquals("前炮平六", front[6])
        val rear = xiangqiNotation(session(*setup, "4,8,3,8"))
        assertEquals("后炮平六", rear[6])
    }

    @Test
    fun twoBlackPiecesOnOneFileUseFrontAndRear() {
        val setup =
            arrayOf(
                "1,9,2,7", "1,2,4,2",
                "2,7,1,9", "7,2,7,1",
                "1,9,2,7", "7,1,4,1",
                "2,7,1,9",
            )
        val notes = xiangqiNotation(session(*setup, "4,2,3,2"))
        assertEquals("砲2平5", notes[1])
        assertEquals("砲8退1", notes[3])
        assertEquals("砲8平5", notes[5])
        assertEquals("前砲平4", notes[7])
    }

    @Test
    fun illegalOrForeignInputYieldsNothingMore() {
        assertEquals(emptyList<String>(), xiangqiNotation("KB2|GOMOKU|2|0:p7,7"))
        assertEquals(listOf("炮二平五"), xiangqiNotation(session("7,7,4,7") + "|1:m0,0,5,5|0:r"))
    }

    @Test
    fun capturedByIsEmptyAtTheStart() {
        val taken = capturedBy(ChessState.initial())
        assertTrue(taken.getValue(ChessSide.RED).isEmpty())
        assertTrue(taken.getValue(ChessSide.BLACK).isEmpty())
    }

    @Test
    fun capturedByCountsACapture() {
        val engine = ChineseChessEngine()
        var state = ChessState.initial()
        for ((a, b, c, d) in listOf(listOf(7, 7, 7, 0))) {
            state = state.apply(engine.findMove(state, ChessPosition(a, b), ChessPosition(c, d))!!)
        }
        val taken = capturedBy(state)
        assertEquals(listOf(ChessPiece(ChessSide.BLACK, ChessPieceType.HORSE)), taken.getValue(ChessSide.RED))
        assertTrue(taken.getValue(ChessSide.BLACK).isEmpty())
    }

    @Test
    fun capturedByOrdersByMaterialValue() {
        val state =
            ChessState.fromPieces(
                ChessSide.RED,
                mapOf(
                    ChessPosition(4, 9) to ChessPiece(ChessSide.RED, ChessPieceType.KING),
                    ChessPosition(4, 0) to ChessPiece(ChessSide.BLACK, ChessPieceType.KING),
                    ChessPosition(0, 9) to ChessPiece(ChessSide.RED, ChessPieceType.CHARIOT),
                ),
            )
        val lostRed = capturedBy(state).getValue(ChessSide.BLACK)
        assertEquals(
            listOf(
                ChessPieceType.CHARIOT, ChessPieceType.CANNON, ChessPieceType.CANNON,
                ChessPieceType.HORSE, ChessPieceType.HORSE, ChessPieceType.ADVISOR,
                ChessPieceType.ADVISOR, ChessPieceType.ELEPHANT, ChessPieceType.ELEPHANT,
            ) + List(5) { ChessPieceType.SOLDIER },
            lostRed.map { it.type },
        )
        assertEquals(14, lostRed.size)
        assertEquals(15, capturedBy(state).getValue(ChessSide.RED).size - 0)
    }
}
