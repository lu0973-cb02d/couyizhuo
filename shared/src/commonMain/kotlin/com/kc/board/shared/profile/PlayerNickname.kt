package com.kc.board.shared.profile

object PlayerNickname {
    const val DEFAULT = "棋友"
    // Keep the existing profile limit in UTF-16 units. A valid result fits in the v1 room field (96 UTF-8 bytes).
    private const val MAX_UNITS = 24

    fun input(value: String): String = buildString {
        var index = 0
        while (index < value.length && length < MAX_UNITS) {
            val char = value[index++]
            if (char.isHighSurrogate()) {
                val next = value.getOrNull(index)
                if (next == null || !next.isLowSurrogate()) continue
                if (length + 2 > MAX_UNITS) break
                append(char)
                append(next)
                index++
            } else if (!char.isLowSurrogate() && !char.isISOControl()) {
                append(char)
            }
        }
    }

    fun saved(value: String?): String = input(value.orEmpty()).trim().ifEmpty { DEFAULT }
}
