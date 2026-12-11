package com.kc.board.shared.deal

/**
 * Who plays one computer seat of a local card table: the built-in computer at [level] (0 入门, 1 标准, 2 进阶),
 * or an AI model ([modelId] non-empty). A model seat keeps a level: the built-in computer plays at it whenever
 * the model cannot answer.
 */
data class ComputerSeat(val level: Int = 1, val modelId: String = "", val modelName: String = "") {
    val usesModel: Boolean get() = modelId.isNotEmpty()

    /** "入门"/"标准"/"进阶" or "AI · name". */
    val label: String get() = if (usesModel) "AI · $modelName" else ComputerLineup.LEVELS[level]
}

/** The computer seats of a local card table, seat 1 first (seat 0 is the player). */
object ComputerLineup {
    val LEVELS = listOf("入门", "标准", "进阶")

    fun encode(seats: List<ComputerSeat>): String = DealText.Writer().int(seats.size).also { w ->
        seats.forEach { w.int(it.level).text(it.modelId).text(it.modelName) }
    }.toString()

    fun decode(text: String?): List<ComputerSeat>? = runCatching {
        val r = DealText.Reader(requireNotNull(text))
        List(r.int(0..9)) { ComputerSeat(r.int(0..2), r.text(), r.text()) }.also { r.end() }
    }.getOrNull()

    /**
     * The lineup saved before seats could be chosen one by one: one level for every computer, and an AI model
     * on the first [modelSeats] of them.
     */
    fun legacy(computers: Int, level: Int, modelId: String, modelName: String, modelSeats: Int): List<ComputerSeat> =
        List(computers) { i ->
            if (modelId.isNotEmpty() && i < modelSeats.coerceAtLeast(1)) ComputerSeat(level, modelId, modelName) else ComputerSeat(level)
        }

    /** [seats] cut or padded to [computers] seats; new seats copy the last one, or play 标准 when there is none. */
    fun fit(seats: List<ComputerSeat>, computers: Int): List<ComputerSeat> =
        List(computers.coerceAtLeast(0)) { i -> seats.getOrNull(i) ?: seats.lastOrNull() ?: ComputerSeat() }

    /** Seats whose model is no longer offered go back to the built-in computer at their own level. */
    fun available(seats: List<ComputerSeat>, modelIds: Set<String>): List<ComputerSeat> =
        seats.map { if (it.usesModel && it.modelId !in modelIds) ComputerSeat(it.level) else it }

    /** The table's mode line: the one choice when every seat agrees, otherwise how many of each kind. */
    fun summary(seats: List<ComputerSeat>): String {
        if (seats.isEmpty()) return "人机"
        val labels = seats.map { it.label }
        if (labels.distinct().size == 1) return "人机 · " + labels.first().replace("AI · ", "AI ")
        val models = seats.count { it.usesModel }
        return when (models) {
            0 -> "人机 · 混合难度"
            seats.size -> "人机 · ${seats.size} 个 AI"
            else -> "人机 · $models 个 AI + ${seats.size - models} 个电脑"
        }
    }

    /**
     * Display names for the computer seats: a model seat is "AI · name", numbered by seat when the same model
     * sits twice; a built-in seat keeps [computerName].
     */
    fun names(seats: List<ComputerSeat>, computerName: (Int) -> String): List<String> {
        val repeated = seats.filter { it.usesModel }.groupingBy { it.modelId }.eachCount()
        return seats.mapIndexed { i, s ->
            if (!s.usesModel) computerName(i)
            else "AI · ${s.modelName}" + if ((repeated[s.modelId] ?: 0) > 1) " ${i + 1}" else ""
        }
    }
}
