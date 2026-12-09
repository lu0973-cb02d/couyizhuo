package com.kc.board.shared.table

import com.kc.board.shared.games.chess.ChessPieceType
import com.kc.board.shared.games.chess.ChessSide
import com.kc.board.shared.games.chess.ChessState

/*
 * A self-contained fast Xiangqi searcher used by [XiangqiComputer].
 *
 * It keeps its own mailbox board (make/unmake, incremental 2 x 32-bit Zobrist and material+table
 * score) and never changes the rules in ChineseChess.kt. Only Int arithmetic is used in the hot
 * path, because Long is emulated (slow) in Kotlin/JS. Effort is limited by a deterministic node
 * budget, never by the wall clock.
 *
 * Piece codes: red 1..7, black 9..15 (type ordinal + 1, + 8 for black); 0 is empty.
 * Squares: y * 9 + x, red moves towards decreasing y (same as the rules engine).
 */
internal object XqTables {
    const val KING = 1
    const val ADVISOR = 2
    const val ELEPHANT = 3
    const val HORSE = 4
    const val ROOK = 5
    const val CANNON = 6
    const val PAWN = 7

    val xOf = IntArray(90) { it % 9 }
    val yOf = IntArray(90) { it / 9 }

    // Two independent 32-bit Zobrist keys (index = piece code * 90 + square).
    val zob1 = IntArray(16 * 90)
    val zob2 = IntArray(16 * 90)
    var zobSide1 = 0
    var zobSide2 = 0

    // Neighbour tables. Palace/river rules depend on the side, so those are indexed side * 90 + sq.
    val kingT = arrayOfNulls<IntArray>(180)
    val advisorT = arrayOfNulls<IntArray>(180)
    val elephantT = arrayOfNulls<IntArray>(180) // pairs: target, eye
    val soldierT = arrayOfNulls<IntArray>(180)
    val horseT = arrayOfNulls<IntArray>(90) // pairs: target, leg
    val horseAtt = arrayOfNulls<IntArray>(90) // pairs: horse square, leg: a horse there attacks this square
    val soldierAtt = arrayOfNulls<IntArray>(180) // [side*90+target]: squares from which a pawn of side attacks target
    val rays = arrayOfNulls<IntArray>(4 * 90) // 0:+x 1:-x 2:+y 3:-y

    /** Piece value (red positive, black negative) per [code * 90 + square]; kings carry table only. */
    val pv = IntArray(16 * 90)

    private val material = intArrayOf(0, 0, 200, 200, 400, 900, 450, 90)

    private fun inPalace(side: Int, x: Int, y: Int) = x in 3..5 && (if (side == 0) y in 7..9 else y in 0..2)
    private fun ownHalf(side: Int, y: Int) = if (side == 0) y >= 5 else y <= 4
    private fun crossed(side: Int, y: Int) = if (side == 0) y <= 4 else y >= 5

    init {
        var seed = 0x2545F491
        fun next(): Int {
            // xorshift32
            seed = seed xor (seed shl 13); seed = seed xor (seed ushr 17); seed = seed xor (seed shl 5)
            return seed
        }
        for (i in zob1.indices) { zob1[i] = next(); zob2[i] = next() }
        zobSide1 = next(); zobSide2 = next()

        val orth = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
        val diag = arrayOf(intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1))
        val horseSteps = arrayOf(
            intArrayOf(1, 2), intArrayOf(1, -2), intArrayOf(-1, 2), intArrayOf(-1, -2),
            intArrayOf(2, 1), intArrayOf(2, -1), intArrayOf(-2, 1), intArrayOf(-2, -1)
        )
        val horseLists = Array(90) { ArrayList<Int>() }
        for (sq in 0 until 90) {
            val x = sq % 9
            val y = sq / 9
            for (d in 0 until 4) {
                val ray = ArrayList<Int>()
                var cx = x + orth[d][0]
                var cy = y + orth[d][1]
                while (cx in 0..8 && cy in 0..9) { ray += cy * 9 + cx; cx += orth[d][0]; cy += orth[d][1] }
                rays[d * 90 + sq] = ray.toIntArray()
            }
            val h = ArrayList<Int>()
            for (s in horseSteps) {
                val tx = x + s[0]
                val ty = y + s[1]
                if (tx !in 0..8 || ty !in 0..9) continue
                val lx = x + if (kotlin.math.abs(s[0]) == 2) s[0] / 2 else 0
                val ly = y + if (kotlin.math.abs(s[1]) == 2) s[1] / 2 else 0
                h += ty * 9 + tx; h += ly * 9 + lx
                horseLists[ty * 9 + tx] += sq; horseLists[ty * 9 + tx] += ly * 9 + lx
            }
            horseT[sq] = h.toIntArray()
            for (side in 0..1) {
                val k = ArrayList<Int>()
                val a = ArrayList<Int>()
                val e = ArrayList<Int>()
                val p = ArrayList<Int>()
                for (o in orth) if (inPalace(side, x + o[0], y + o[1]) && inPalace(side, x, y)) k += (y + o[1]) * 9 + x + o[0]
                for (o in diag) if (inPalace(side, x + o[0], y + o[1]) && inPalace(side, x, y)) a += (y + o[1]) * 9 + x + o[0]
                for (o in diag) {
                    val tx = x + 2 * o[0]
                    val ty = y + 2 * o[1]
                    if (tx in 0..8 && ty in 0..9 && ownHalf(side, ty)) { e += ty * 9 + tx; e += (y + o[1]) * 9 + x + o[0] }
                }
                val dir = if (side == 0) -1 else 1
                if (y + dir in 0..9) p += (y + dir) * 9 + x
                if (crossed(side, y)) {
                    if (x > 0) p += y * 9 + x - 1
                    if (x < 8) p += y * 9 + x + 1
                }
                kingT[side * 90 + sq] = k.toIntArray()
                advisorT[side * 90 + sq] = a.toIntArray()
                elephantT[side * 90 + sq] = e.toIntArray()
                soldierT[side * 90 + sq] = p.toIntArray()
            }
        }
        for (sq in 0 until 90) horseAtt[sq] = horseLists[sq].toIntArray()
        val soldLists = Array(180) { ArrayList<Int>() }
        for (side in 0..1) for (sq in 0 until 90) for (t in soldierT[side * 90 + sq]!!) soldLists[side * 90 + t] += sq
        for (i in 0 until 180) soldierAtt[i] = soldLists[i].toIntArray()

        val pst = pieceSquareTables()
        for (t in 1..7) for (sq in 0 until 90) {
            val mirror = (9 - sq / 9) * 9 + sq % 9
            pv[t * 90 + sq] = material[t] + pst[t][sq]
            pv[(8 + t) * 90 + sq] = -(material[t] + pst[t][mirror])
        }
    }

    /** Tables from red's point of view: row 0 is the far (black) back rank, row 9 is red's back rank. */
    private fun pieceSquareTables(): Array<IntArray> {
        val none = IntArray(90)
        val king = rows(
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, -14, -12, -14, 0, 0, 0,
            0, 0, 0, -4, -2, -4, 0, 0, 0,
            0, 0, 0, 2, 4, 2, 0, 0, 0
        )
        val advisor = rows(
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 6, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0
        )
        val elephant = rows(
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 2, 0, 0, 0, 2, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 4, 0, 0, 0, 4, 0, 0
        )
        val horse = rows(
            -8, -4, 0, 2, -2, 2, 0, -4, -8,
            -4, 4, 6, 8, 6, 8, 6, 4, -4,
            0, 6, 10, 14, 12, 14, 10, 6, 0,
            2, 8, 12, 16, 16, 16, 12, 8, 2,
            2, 8, 14, 18, 18, 18, 14, 8, 2,
            0, 6, 12, 16, 16, 16, 12, 6, 0,
            -2, 4, 8, 12, 12, 12, 8, 4, -2,
            -4, 0, 4, 8, 8, 8, 4, 0, -4,
            -8, -2, 2, 4, 2, 4, 2, -2, -8,
            -12, -8, -4, 0, -4, 0, -4, -8, -12
        )
        val rook = rows(
            4, 8, 6, 12, 10, 12, 6, 8, 4,
            6, 10, 10, 14, 14, 14, 10, 10, 6,
            6, 8, 8, 14, 14, 14, 8, 8, 6,
            6, 10, 10, 14, 14, 14, 10, 10, 6,
            4, 8, 8, 12, 12, 12, 8, 8, 4,
            2, 6, 6, 10, 10, 10, 6, 6, 2,
            0, 4, 4, 8, 8, 8, 4, 4, 0,
            0, 4, 4, 6, 6, 6, 4, 4, 0,
            0, 4, 4, 6, 6, 6, 4, 4, 0,
            -4, 2, 0, 6, 6, 6, 0, 2, -4
        )
        val cannon = rows(
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 2, 2, 4, 4, 4, 2, 2, 0,
            0, 2, 2, 6, 6, 6, 2, 2, 0,
            0, 2, 2, 4, 4, 4, 2, 2, 0,
            2, 2, 4, 6, 8, 6, 4, 2, 2,
            2, 2, 4, 6, 8, 6, 4, 2, 2,
            2, 2, 4, 4, 6, 4, 4, 2, 2,
            4, 4, 2, 4, 8, 4, 2, 4, 4,
            0, 2, 2, 2, 4, 2, 2, 2, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0
        )
        val pawn = rows(
            0, 6, 12, 18, 20, 18, 12, 6, 0,
            40, 55, 65, 75, 80, 75, 65, 55, 40,
            40, 50, 60, 70, 70, 70, 60, 50, 40,
            35, 45, 55, 60, 60, 60, 55, 45, 35,
            30, 35, 40, 45, 45, 45, 40, 35, 30,
            0, 0, 6, 0, 8, 0, 6, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0
        )
        return arrayOf(none, king, advisor, elephant, horse, rook, cannon, pawn)
    }

    private fun rows(vararg v: Int): IntArray { check(v.size == 90); return v }
}

internal class XqConfig(
    val maxDepth: Int,
    /** Deterministic node limit. Iterations deeper than 2 plies stop as soon as it is exceeded. */
    val budget: Int,
    /** Root moves within this many points of the best may be picked at random (0 = best only). */
    val margin: Int,
    val ttBits: Int,
    /** Null-move pruning, late move reductions and futility pruning. */
    val pruning: Boolean
)

internal class XqSearcher(state: ChessState, private val cfg: XqConfig) {
    private class Abort : Exception()

    private val board = IntArray(90)
    private var side = 0
    private var key1 = 0
    private var key2 = 0
    private var score = 0 // red minus black, material + tables
    private val cnt = IntArray(16)
    private val kingSq = intArrayOf(-1, -1)

    private val keyHist1 = IntArray(MAX_PLY + 4)
    private val keyHist2 = IntArray(MAX_PLY + 4)
    private val moveBuf = Array(MAX_PLY + 4) { IntArray(MAX_MOVES) }
    private val scoreBuf = Array(MAX_PLY + 4) { IntArray(MAX_MOVES) }
    private val killers = IntArray((MAX_PLY + 4) * 2)
    private val history = IntArray(16 * 90)

    private val ttMask = (1 shl cfg.ttBits) - 1
    private val ttKey = IntArray(1 shl cfg.ttBits)
    private val ttData = IntArray(1 shl cfg.ttBits)
    private val ttScore = IntArray(1 shl cfg.ttBits)

    var nodes = 0
        private set
    var reachedDepth = 0
        private set
    private var enforce = false
    private var genN = 0

    init {
        for (i in 0 until 90) {
            val p = state.board[i] ?: continue
            val code = p.type.ordinal + 1 + if (p.side == ChessSide.RED) 0 else 8
            board[i] = code
            cnt[code]++
            key1 = key1 xor XqTables.zob1[code * 90 + i]
            key2 = key2 xor XqTables.zob2[code * 90 + i]
            score += XqTables.pv[code * 90 + i]
            if (p.type == ChessPieceType.KING) kingSq[if (p.side == ChessSide.RED) 0 else 1] = i
        }
        side = if (state.sideToMove == ChessSide.RED) 0 else 1
        if (side == 1) { key1 = key1 xor XqTables.zobSide1; key2 = key2 xor XqTables.zobSide2 }
    }

    val rootKey: Int get() = key1

    // ---- move encoding: from | to << 7 | captured << 14 | piece << 18 ----

    private fun encode(from: Int, to: Int, cap: Int, pc: Int) = from or (to shl 7) or (cap shl 14) or (pc shl 18)

    fun encodeRoot(from: Int, to: Int): Int = encode(from, to, board[to], board[from])

    private fun make(m: Int) {
        val from = m and 127
        val to = (m shr 7) and 127
        val cap = (m shr 14) and 15
        val pc = m shr 18
        val t = XqTables
        board[from] = 0
        board[to] = pc
        key1 = key1 xor t.zob1[pc * 90 + from] xor t.zob1[pc * 90 + to] xor t.zobSide1
        key2 = key2 xor t.zob2[pc * 90 + from] xor t.zob2[pc * 90 + to] xor t.zobSide2
        score += t.pv[pc * 90 + to] - t.pv[pc * 90 + from]
        if (cap != 0) {
            key1 = key1 xor t.zob1[cap * 90 + to]
            key2 = key2 xor t.zob2[cap * 90 + to]
            score -= t.pv[cap * 90 + to]
            cnt[cap]--
        }
        if ((pc and 7) == XqTables.KING) kingSq[side] = to
        side = side xor 1
    }

    private fun unmake(m: Int) {
        val from = m and 127
        val to = (m shr 7) and 127
        val cap = (m shr 14) and 15
        val pc = m shr 18
        val t = XqTables
        side = side xor 1
        board[from] = pc
        board[to] = cap
        key1 = key1 xor t.zob1[pc * 90 + from] xor t.zob1[pc * 90 + to] xor t.zobSide1
        key2 = key2 xor t.zob2[pc * 90 + from] xor t.zob2[pc * 90 + to] xor t.zobSide2
        score -= t.pv[pc * 90 + to] - t.pv[pc * 90 + from]
        if (cap != 0) {
            key1 = key1 xor t.zob1[cap * 90 + to]
            key2 = key2 xor t.zob2[cap * 90 + to]
            score += t.pv[cap * 90 + to]
            cnt[cap]++
        }
        if ((pc and 7) == XqTables.KING) kingSq[side] = from
    }

    private fun makeNull() {
        key1 = key1 xor XqTables.zobSide1; key2 = key2 xor XqTables.zobSide2; side = side xor 1
    }

    // ---- attack detection ----

    /** True if [s]'s general is attacked (including the flying-general face-off). Missing king counts as check. */
    private fun inCheck(s: Int): Boolean {
        val k = kingSq[s]
        if (k < 0) return true
        val them = s xor 1
        val off = them * 8
        val rays = XqTables.rays
        for (d in 0 until 4) {
            val ray = rays[d * 90 + k]!!
            var screen = false
            var i = 0
            while (i < ray.size) {
                val p = board[ray[i]]
                i++
                if (p == 0) continue
                if (!screen) {
                    if (p == off + XqTables.ROOK) return true
                    if (p == off + XqTables.KING && d >= 2) return true
                    screen = true
                } else {
                    if (p == off + XqTables.CANNON) return true
                    break
                }
            }
        }
        val ha = XqTables.horseAtt[k]!!
        var i = 0
        while (i < ha.size) {
            if (board[ha[i]] == off + XqTables.HORSE && board[ha[i + 1]] == 0) return true
            i += 2
        }
        val sa = XqTables.soldierAtt[them * 90 + k]!!
        for (sq in sa) if (board[sq] == off + XqTables.PAWN) return true
        return false
    }

    // ---- move generation (pseudo-legal; kings are never captured, like the rules engine) ----

    private fun gen(out: IntArray, capsOnly: Boolean): Int {
        genN = 0
        val s = side
        val t = XqTables
        for (from in 0 until 90) {
            val pc = board[from]
            if (pc == 0 || (pc shr 3) != s) continue
            when (pc and 7) {
                XqTables.KING -> for (to in t.kingT[s * 90 + from]!!) step(out, from, to, pc, capsOnly)
                XqTables.ADVISOR -> for (to in t.advisorT[s * 90 + from]!!) step(out, from, to, pc, capsOnly)
                XqTables.ELEPHANT -> {
                    val e = t.elephantT[s * 90 + from]!!
                    var i = 0
                    while (i < e.size) { if (board[e[i + 1]] == 0) step(out, from, e[i], pc, capsOnly); i += 2 }
                }
                XqTables.HORSE -> {
                    val h = t.horseT[from]!!
                    var i = 0
                    while (i < h.size) { if (board[h[i + 1]] == 0) step(out, from, h[i], pc, capsOnly); i += 2 }
                }
                XqTables.PAWN -> for (to in t.soldierT[s * 90 + from]!!) step(out, from, to, pc, capsOnly)
                XqTables.ROOK -> for (d in 0 until 4) {
                    val ray = t.rays[d * 90 + from]!!
                    var i = 0
                    while (i < ray.size) {
                        val to = ray[i]
                        i++
                        val target = board[to]
                        if (target == 0) {
                            if (!capsOnly) out[genN++] = encode(from, to, 0, pc)
                        } else {
                            if ((target shr 3) != s && (target and 7) != XqTables.KING) out[genN++] = encode(from, to, target, pc)
                            break
                        }
                    }
                }
                else -> for (d in 0 until 4) { // cannon
                    val ray = t.rays[d * 90 + from]!!
                    var i = 0
                    var screen = false
                    while (i < ray.size) {
                        val to = ray[i]
                        i++
                        val target = board[to]
                        if (!screen) {
                            if (target == 0) { if (!capsOnly) out[genN++] = encode(from, to, 0, pc) } else screen = true
                        } else if (target != 0) {
                            if ((target shr 3) != s && (target and 7) != XqTables.KING) out[genN++] = encode(from, to, target, pc)
                            break
                        }
                    }
                }
            }
        }
        return genN
    }

    private fun step(out: IntArray, from: Int, to: Int, pc: Int, capsOnly: Boolean) {
        val target = board[to]
        if (target == 0) {
            if (!capsOnly) out[genN++] = encode(from, to, 0, pc)
        } else if ((target shr 3) != (pc shr 3) && (target and 7) != XqTables.KING) {
            out[genN++] = encode(from, to, target, pc)
        }
    }

    /** All legal moves of the side to move, for tests (as encoded moves). */
    fun legalMovesForTest(): IntArray {
        val buf = IntArray(MAX_MOVES)
        val n = gen(buf, false)
        val result = ArrayList<Int>()
        for (i in 0 until n) {
            val mover = side
            make(buf[i])
            if (!inCheck(mover)) result += buf[i]
            unmake(buf[i])
        }
        return result.toIntArray()
    }

    // ---- evaluation (relative to the side to move) ----

    private fun evaluate(): Int {
        val c = cnt
        if (c[4] + c[5] + c[6] + c[7] + c[12] + c[13] + c[14] + c[15] == 0) return 0
        val redPower = c[5] * 3 + c[4] * 2 + c[6] * 2
        val blackPower = c[13] * 3 + c[12] * 2 + c[14] * 2
        // Advisors and elephants are worth more while the enemy still has attackers.
        val s = score + (c[2] + c[3]) * blackPower * 3 / 2 - (c[10] + c[11]) * redPower * 3 / 2
        return (if (side == 0) s else -s) + TEMPO
    }

    // ---- transposition table ----

    private fun ttStore(depth: Int, flag: Int, value: Int, move: Int, ply: Int) {
        val idx = key1 and ttMask
        val adj = if (value > MATE_BOUND) value + ply else if (value < -MATE_BOUND) value - ply else value
        ttKey[idx] = key2
        ttData[idx] = (move and 0x3FFF) or (depth.coerceIn(0, 127) shl 14) or (flag shl 21)
        ttScore[idx] = adj
    }

    // ---- ordering ----

    private fun scoreMoves(moves: IntArray, scores: IntArray, n: Int, ply: Int, ttMove: Int) {
        val k1 = killers[ply * 2]
        val k2 = killers[ply * 2 + 1]
        for (i in 0 until n) {
            val m = moves[i]
            val cap = (m shr 14) and 15
            scores[i] = when {
                (m and 0x3FFF) == ttMove && ttMove != 0 -> 2_000_000
                cap != 0 -> 1_000_000 + VICTIM[cap and 7] * 100 - ATTACKER[(m shr 18) and 7]
                m == k1 -> 900_000
                m == k2 -> 800_000
                else -> minOf(history[(m shr 18) * 90 + ((m shr 7) and 127)], 700_000)
            }
        }
    }

    private fun pickBest(moves: IntArray, scores: IntArray, from: Int, n: Int): Int {
        var best = from
        for (j in from + 1 until n) if (scores[j] > scores[best]) best = j
        if (best != from) {
            val m = moves[best]; moves[best] = moves[from]; moves[from] = m
            val s = scores[best]; scores[best] = scores[from]; scores[from] = s
        }
        return moves[from]
    }

    private fun countNode() {
        nodes++
        if (enforce && nodes > cfg.budget) throw Abort()
    }

    // ---- quiescence ----

    private fun quiesce(alphaIn: Int, beta: Int, ply: Int, check: Boolean, qd: Int): Int {
        countNode()
        if (ply >= MAX_PLY) return evaluate()
        var alpha = alphaIn
        var best: Int
        val evasions = check && qd < Q_CHECK_LIMIT
        if (check && !evasions) return evaluate()
        var stand = -LIMIT
        if (!check) {
            stand = evaluate()
            if (stand >= beta) return stand
            if (stand > alpha) alpha = stand
            best = stand
        } else best = -MATE + ply
        val moves = moveBuf[ply]
        val scores = scoreBuf[ply]
        val n = gen(moves, !evasions)
        scoreMoves(moves, scores, n, ply, 0)
        var legal = 0
        for (i in 0 until n) {
            val m = pickBest(moves, scores, i, n)
            val cap = (m shr 14) and 15
            if (!check && stand + VALUE[cap and 7] + DELTA <= alpha) continue
            val mover = side
            make(m)
            if (inCheck(mover)) { unmake(m); continue }
            legal++
            val gives = inCheck(side)
            val v = -quiesce(-beta, -alpha, ply + 1, gives, qd + 1)
            unmake(m)
            if (v > best) {
                best = v
                if (v > alpha) { alpha = v; if (v >= beta) break }
            }
        }
        if (check && legal == 0) return -MATE + ply
        return best
    }

    // ---- main search ----

    private fun search(depthIn: Int, alphaIn: Int, beta: Int, ply: Int, check: Boolean, allowNull: Boolean): Int {
        countNode()
        keyHist1[ply] = key1
        keyHist2[ply] = key2
        if (ply >= MAX_PLY) return evaluate()
        var i = ply - 2
        val lowest = maxOf(0, ply - 40)
        while (i >= lowest) {
            if (keyHist1[i] == key1 && keyHist2[i] == key2) return 0
            i -= 2
        }
        var alpha = alphaIn
        var depth = depthIn
        if (check && ply < EXT_LIMIT) depth++
        if (depth <= 0) return quiesce(alpha, beta, ply, check, 0)
        val pvNode = beta - alpha > 1

        var ttMove = 0
        val idx = key1 and ttMask
        if (ttKey[idx] == key2) {
            val data = ttData[idx]
            ttMove = data and 0x3FFF
            if (((data shr 14) and 127) >= depth && !pvNode) {
                val raw = ttScore[idx]
                val v = if (raw > MATE_BOUND) raw - ply else if (raw < -MATE_BOUND) raw + ply else raw
                when (data shr 21) {
                    TT_EXACT -> return v
                    TT_LOWER -> if (v >= beta) return v
                    else -> if (v <= alpha) return v
                }
            }
        }

        val me = side
        var staticEval = -LIMIT
        if (cfg.pruning && !check && !pvNode) {
            // Null move: only while the side keeps real attackers, so zugzwang-like endings are safe.
            if (allowNull && depth >= 3 && cnt[me * 8 + XqTables.ROOK] + cnt[me * 8 + XqTables.CANNON] + cnt[me * 8 + XqTables.HORSE] >= 2) {
                staticEval = evaluate()
                if (staticEval >= beta) {
                    makeNull()
                    val r = if (depth >= 7) 3 else 2
                    val v = -search(depth - 1 - r, -beta, -beta + 1, ply + 1, false, false)
                    makeNull()
                    if (v >= beta) return if (v > MATE_BOUND) beta else v
                }
            }
            if (depth <= 2) { if (staticEval == -LIMIT) staticEval = evaluate() }
        }

        val moves = moveBuf[ply]
        val scores = scoreBuf[ply]
        val n = gen(moves, false)
        scoreMoves(moves, scores, n, ply, ttMove)

        var best = -LIMIT
        var bestMove = 0
        var legal = 0
        var flag = TT_UPPER
        for (j in 0 until n) {
            val m = pickBest(moves, scores, j, n)
            val quiet = ((m shr 14) and 15) == 0
            make(m)
            if (inCheck(me)) { unmake(m); continue }
            legal++
            val gives = inCheck(side)
            val newDepth = depth - 1
            if (cfg.pruning && quiet && !gives && !check && legal > 1 && depth <= 2 && alpha > -MATE_BOUND && staticEval != -LIMIT &&
                staticEval + (if (depth == 1) FUTILITY1 else FUTILITY2) <= alpha
            ) { unmake(m); continue }
            var v: Int
            if (legal == 1) {
                v = -search(newDepth, -beta, -alpha, ply + 1, gives, true)
            } else {
                var reduce = 0
                if (cfg.pruning && depth >= 3 && legal >= 5 && quiet && !gives && !check &&
                    m != killers[ply * 2] && m != killers[ply * 2 + 1]
                ) reduce = if (legal >= 12 && depth >= 5) 2 else 1
                v = -search(newDepth - reduce, -alpha - 1, -alpha, ply + 1, gives, true)
                if (v > alpha && reduce > 0) v = -search(newDepth, -alpha - 1, -alpha, ply + 1, gives, true)
                if (v > alpha && v < beta) v = -search(newDepth, -beta, -alpha, ply + 1, gives, true)
            }
            unmake(m)
            if (v > best) {
                best = v
                bestMove = m
                if (v > alpha) {
                    alpha = v
                    flag = TT_EXACT
                    if (v >= beta) {
                        flag = TT_LOWER
                        if (quiet) {
                            if (killers[ply * 2] != m) { killers[ply * 2 + 1] = killers[ply * 2]; killers[ply * 2] = m }
                            val h = (m shr 18) * 90 + ((m shr 7) and 127)
                            history[h] = minOf(history[h] + depth * depth, 700_000)
                        }
                        break
                    }
                }
            }
        }
        // Checkmate and stalemate are both losses in Xiangqi.
        if (legal == 0) return -MATE + ply
        ttStore(depth, flag, best, bestMove, ply)
        return best
    }

    // ---- root ----

    /**
     * Searches [roots] (already legal, already verdict-filtered). [kinds] marks rule verdicts:
     * 0 normal, 2 repetition draw, 3 warned (see [XiangqiComputer]). Returns the encoded move.
     */
    fun searchRoot(roots: IntArray, kinds: IntArray, pick: (IntArray, IntArray, Int) -> Int): Int {
        val n = roots.size
        var order = roots.copyOf()
        var kindOf = kinds.copyOf()
        var bestMove = order[0]
        var finalMoves = IntArray(0)
        var finalScores = IntArray(0)
        keyHist1[0] = key1; keyHist2[0] = key2
        val margin = cfg.margin
        for (depth in 1..cfg.maxDepth) {
            enforce = depth > 2
            val scores = IntArray(n) { NO_SCORE }
            var bestScore = NO_SCORE
            var iterBest = order[0]
            try {
                for (i in 0 until n) {
                    val m = order[i]
                    val alpha = if (bestScore == NO_SCORE) -LIMIT else bestScore - margin
                    val penalty = if (kindOf[i] == 3) WARNING_PENALTY else 0
                    make(m)
                    val gives = inCheck(side)
                    val raw = when (kindOf[i]) {
                        2 -> -search(depth - 1, -LIMIT, LIMIT, 1, gives, true)
                        else -> -search(depth - 1, -LIMIT, -(alpha + penalty), 1, gives, true)
                    }
                    unmake(m)
                    val v = when (kindOf[i]) {
                        2 -> drawScore(raw)
                        else -> raw - penalty
                    }
                    if (v > alpha) {
                        scores[i] = v
                        if (bestScore == NO_SCORE || v > bestScore) { bestScore = v; iterBest = m }
                    }
                }
            } catch (_: Abort) {
                reachedDepth = depth - 1
                return if (bestScore != NO_SCORE) iterBest else pick(finalMoves, finalScores, bestMove)
            }
            bestMove = iterBest
            reachedDepth = depth
            // Sort by this iteration's scores for the next one (unscored moves keep their relative order).
            val idxs = (0 until n).sortedByDescending { scores[it] }
            order = IntArray(n) { order[idxs[it]] }
            kindOf = IntArray(n) { kindOf[idxs[it]] }
            val sorted = IntArray(n) { scores[idxs[it]] }
            val keep = sorted.count { it != NO_SCORE }
            finalMoves = order.copyOf(keep)
            finalScores = sorted.copyOf(keep)
            if (bestScore > MATE_BOUND || bestScore < -MATE_BOUND) break
        }
        return pick(finalMoves, finalScores, bestMove)
    }

    /** A draw is worth little when clearly ahead, and welcome when clearly behind. */
    private fun drawScore(searched: Int): Int = when {
        searched > 120 -> -100
        searched < -120 -> 0
        else -> -20
    }

    companion object {
        const val MAX_PLY = 80
        private const val MAX_MOVES = 160
        private const val MATE = 30000
        private const val MATE_BOUND = 29000
        const val LIMIT = 32000
        private const val NO_SCORE = -1_000_000
        private const val WARNING_PENALTY = 150
        private const val TEMPO = 6
        private const val DELTA = 160
        private const val EXT_LIMIT = 44
        private const val Q_CHECK_LIMIT = 6
        private const val FUTILITY1 = 220
        private const val FUTILITY2 = 420
        private const val TT_EXACT = 0
        private const val TT_LOWER = 1
        private const val TT_UPPER = 2
        // index: piece type 0..7 (0 unused)
        private val VICTIM = intArrayOf(0, 0, 2, 2, 4, 9, 5, 1)
        private val ATTACKER = intArrayOf(0, 10, 2, 2, 4, 9, 5, 1)
        private val VALUE = intArrayOf(0, 0, 200, 200, 400, 900, 450, 120)
    }
}
