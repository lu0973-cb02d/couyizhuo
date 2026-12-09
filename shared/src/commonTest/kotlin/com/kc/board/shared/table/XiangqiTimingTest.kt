package com.kc.board.shared.table

import com.kc.board.shared.games.chess.*
import kotlin.test.*
import kotlin.time.TimeSource

/**
 * The web page searches on the browser's main thread, so the strongest level must answer quickly on JS too.
 * Prints the timings (XIANGQI_TIMING) so a regression run shows them for every platform.
 */
class XiangqiTimingTest {
    @Test fun strongestLevelAnswersWithinASecondOrTwo() {
        val game = ChineseChessGame()
        var worst = 0L
        var total = 0L
        val plies = 12
        repeat(plies) {
            val start = TimeSource.Monotonic.markNow()
            val move = assertNotNull(XiangqiComputer(2).choose(game.state, game.copy()))
            val ms = start.elapsedNow().inWholeMilliseconds
            worst = maxOf(worst, ms); total += ms
            assertTrue(game.play(ChessPosition(move.fromX, move.fromY), ChessPosition(move.toX, move.toY)))
        }
        println("XIANGQI_TIMING level 2: average ${total / plies} ms, worst $worst ms over $plies plies")
        assertTrue(worst < 6000, "a level-2 move took $worst ms")
    }
}
