package board.audit

import com.kc.board.shared.games.chess.*
import com.kc.board.shared.games.gomoku.*
import com.kc.board.shared.games.ludo.*
import kotlin.random.Random

private class Audit {
    val failures = mutableListOf<String>()

    fun check(name: String, run: () -> String) {
        try {
            println("PASS  $name  " + run())
        } catch (failure: Exception) {
            failures.add(name)
            println("FAIL  $name  " + failure.toString())
        }
    }
}

private fun parseFen(boardText: String): ChessState {
    val pieces = mutableMapOf<ChessPosition, ChessPiece>()
    val boardRows = boardText.split('/')
    require(boardRows.size == 10)
    for ((row, symbols) in boardRows.withIndex()) {
        var file = 0
        for (symbol in symbols) {
            if (symbol.isDigit()) {
                file += symbol.digitToInt()
                continue
            }
            val type = when (symbol.lowercaseChar()) {
                'k' -> ChessPieceType.KING
                'a' -> ChessPieceType.ADVISOR
                'e' -> ChessPieceType.ELEPHANT
                'h' -> ChessPieceType.HORSE
                'r' -> ChessPieceType.CHARIOT
                'c' -> ChessPieceType.CANNON
                'p' -> ChessPieceType.SOLDIER
                else -> error("Unexpected FEN piece")
            }
            val side = if (symbol.isUpperCase()) ChessSide.RED else ChessSide.BLACK
            pieces[ChessPosition(file++, row)] = ChessPiece(side, type)
        }
        require(file == 9)
    }
    return ChessState.fromPieces(ChessSide.RED, pieces)
}

private fun nodes(engine: ChineseChessEngine, board: ChessState, depth: Int): Long {
    val legal = engine.legalMoves(board)
    if (depth == 1) return legal.size.toLong()
    return legal.sumOf { nodes(engine, board.apply(it), depth - 1) }
}

// Cross-engine enumerations published by Nguyen Hong Pham on 2026-01-11.
// https://talkchess.com/viewtopic.php?t=85880
private fun chessPerft(): String {
    val positions = listOf(
        ChessState.initial() to listOf(44L, 1920L, 79666L),
        parseFen("r1ea1a3/4kh3/2h1e4/pHp1p1p1p/4c4/6P2/P1P2R2P/1CcC5/9/2EAKAE2") to listOf(38L, 1128L, 43929L),
        parseFen("1ceak4/9/h2a5/2p1p3p/5cp2/2h2H3/6PCP/3AE4/2C6/3A1K1H1") to listOf(7L, 281L, 8620L)
    )
    val engine = ChineseChessEngine()
    for ((board, reference) in positions) {
        val actual = (1..3).map { nodes(engine, board, it) }
        check(actual == reference) { "Expected $reference, got $actual" }
    }
    return "three published positions at depths 1–3"
}

/** Independent oracle scans each length-five window instead of following the last move. */
private fun hasFive(board: IntArray, size: Int, marker: Int): Boolean {
    val directions = listOf(0 to 1, 1 to 0, 1 to 1, 1 to -1)
    for (r in 0 until size) for (c in 0 until size) {
        if (board[r * size + c] != marker) continue
        for ((dr, dc) in directions) {
            if (r + 4 * dr !in 0 until size || c + 4 * dc !in 0 until size) continue
            if ((1..4).all { board[(r + it * dr) * size + c + it * dc] == marker }) return true
        }
    }
    return false
}

private fun gomokuGames(): String {
    val random = Random(0x2c618)
    var transitions = 0
    repeat(80) { index ->
        val size = listOf(5, 9, 15, 19)[index % 4]
        val first = GomokuStone.entries[index % 2]
        val game = GomokuGame(size, first)
        val shuffled = (0 until size * size).shuffled(random)
        val flat = IntArray(size * size)
        for ((ply, cell) in shuffled.withIndex()) {
            val point = GomokuPoint(cell / size, cell % size)
            val actor = if (ply % 2 == 0) first else first.opponent
            check(game.place(point, actor.opponent) is GomokuMoveResult.Rejected)
            check(game.place(point, actor, expectedSequence = ply + 2L) is GomokuMoveResult.Rejected)
            check(game.place(point, actor, expectedSequence = ply + 1L) is GomokuMoveResult.Accepted)
            val marker = if (actor == GomokuStone.BLACK) 1 else 2
            flat[cell] = marker
            check(game.boardSnapshot() == flat.toList())
            val won = hasFive(flat, size, marker)
            check((game.winner == actor) == won)
            check(game.isFinished == (won || ply + 1 == flat.size))
            if (ply % 7 == 0) {
                check(game.undo())
                check(game.stoneAt(point) == null && game.turn == actor)
                check(game.place(point, actor, expectedSequence = ply + 1L) is GomokuMoveResult.Accepted)
            }
            transitions++
            if (game.isFinished) break
        }
    }
    return "80 seeded games / $transitions positions checked against an independent oracle"
}

private fun whiteFirstCopy(): String {
    val game = GomokuGame(firstStone = GomokuStone.WHITE)
    check(game.copy().turn == GomokuStone.WHITE) { "new white-first table loses its first player when copied" }
    check(game.place(GomokuPoint(3, 6)) is GomokuMoveResult.Accepted)
    val copy = game.copy()
    check(copy.turn == game.turn && copy.boardSnapshot() == game.boardSnapshot())
    check(copy.undo() && game.moveCount == 1)
    return "empty and occupied copies"
}

private fun mandatoryDefense(): String {
    val game = GomokuGame()
    val black = listOf(0, 1, 2, 4, 5).map { GomokuPoint(0, it) }
    val white = listOf(GomokuPoint(10, 7), GomokuPoint(10, 8), GomokuPoint(10, 9), GomokuPoint(14, 14))
    for (index in black.indices) {
        check(game.place(black[index]) is GomokuMoveResult.Accepted)
        if (index < white.size) check(game.place(white[index]) is GomokuMoveResult.Accepted)
    }
    val picked = GomokuAi(GomokuStone.WHITE).chooseMove(game)
    check(picked == GomokuPoint(0, 3)) { "AI picked $picked with a unique immediate losing threat at (0,3)" }
    return "unique six-in-a-row gap"
}

private fun ludoSpecialColours(): String {
    val engine = LudoEngine()
    val rules = engine.rules
    val players = LudoColor.entries.map { LudoPlayer(it.name, it) }
    val start = engine.newGame(players)
    val affected = mutableMapOf<Int, MutableSet<LudoColor>>()
    for ((seat, player) in players.withIndex()) {
        for (progress in 0 until rules.trackLength - 1) {
            val team = start.players[seat]
            val pieces = team.pieces.toMutableList().apply { this[0] = this[0].copy(progress = progress) }
            val teams = start.players.toMutableList().apply { this[seat] = team.copy(pieces = pieces) }
            val board = start.copy(players = teams, currentPlayerIndex = seat, phase = LudoTurnPhase.NEED_MOVE, lastRoll = 1)
            val moved = engine.move(board, 0) as LudoMoveResult.Accepted
            for (event in moved.state.eventLog) {
                val source = when (event) {
                    is LudoEvent.SameColourJump -> event.fromTrack
                    is LudoEvent.ShortcutFlight -> event.fromTrack
                    else -> continue
                }
                affected.getOrPut(source) { mutableSetOf() }.add(player.color)
            }
        }
    }
    check(affected.isNotEmpty())
    check(affected.all { it.value.size == 1 }) { "special squares shared by multiple colours: ${affected.filterValues { it.size > 1 }}" }
    return "${affected.size} special squares checked for all four colours"
}

private fun ludoGames(): String {
    val random = Random(0x22c1)
    var transitions = 0
    val engine = LudoEngine()
    repeat(45) { seed ->
        val players = LudoColor.entries.take(2 + seed % 3).map { LudoPlayer(it.name, it) }
        var board = engine.newGame(players)
        var steps = 0
        while (board.phase != LudoTurnPhase.GAME_OVER && steps++ < 12000) {
            val before = board
            board = when (board.phase) {
                LudoTurnPhase.NEED_ROLL -> {
                    check(engine.roll(board, 0) is LudoRollResult.Rejected)
                    check(engine.move(board, 0) is LudoMoveResult.Rejected)
                    (engine.roll(board, random.nextInt(1, 7)) as LudoRollResult.Rolled).state
                }
                LudoTurnPhase.NEED_MOVE -> {
                    val legal = engine.legalMoves(board)
                    check(legal.isNotEmpty() && legal.distinct().size == legal.size)
                    check(engine.roll(board, 3) is LudoRollResult.Rejected)
                    (engine.move(board, legal.random(random)) as LudoMoveResult.Accepted).state
                }
                LudoTurnPhase.GAME_OVER -> error("Already finished")
            }
            check(board.currentPlayerIndex in players.indices)
            for ((seat, team) in board.players.withIndex()) {
                check(team.pieces.map { it.id } == (0..3).toList())
                for ((index, piece) in team.pieces.withIndex()) {
                    check(piece.isInAirport || piece.isFinished || piece.progress in 0 until board.rules.finishProgress)
                    check(!before.players[seat].pieces[index].isFinished || piece.isFinished) { "finished plane left home" }
                }
            }
            transitions++
        }
        check(board.phase == LudoTurnPhase.GAME_OVER) { "seed $seed did not terminate" }
        val winner = checkNotNull(board.winnerIndex)
        check(board.players[winner].allFinished)
        check(engine.move(board, 0) is LudoMoveResult.Rejected && engine.roll(board, 6) is LudoRollResult.Rejected)
    }
    return "45 complete seeded 2–4 player games / $transitions accepted transitions"
}

fun main() {
    val audit = Audit()
    audit.check("Xiangqi legal moves", ::chessPerft)
    audit.check("Gomoku independent winner, turn and undo", ::gomokuGames)
    audit.check("Gomoku first player survives copies", ::whiteFirstCopy)
    audit.check("Gomoku AI mandatory defense", ::mandatoryDefense)
    audit.check("Flying chess colour-exclusive shortcuts and jumps", ::ludoSpecialColours)
    audit.check("Flying chess turn progress and termination", ::ludoGames)
    check(audit.failures.isEmpty()) { "Failed: ${audit.failures.joinToString()}" }
}
