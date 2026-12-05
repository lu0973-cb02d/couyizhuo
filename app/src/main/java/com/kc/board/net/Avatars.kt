package com.kc.board.net

import java.security.MessageDigest

/** Accept small JPEG portraits only. Check dimensions before sending them to an image decoder. */
internal object Avatars {
    const val MAX_TEXT = 10925
    private const val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val hex = "0123456789abcdef"

    fun valid(value: String): Boolean {
        if (value.length == 2 && value[0] == 'p' && value[1] in '0'..'7') return true
        if (!value.startsWith('j') || value.length !in 9..MAX_TEXT || (value.length - 1) % 4 != 0) return false
        val base = value.substring(1)
        val padding = when { base.endsWith("==") -> 2; base.endsWith("=") -> 1; else -> 0 }
        val length = base.length * 3 / 4 - padding
        if (length !in 8..8192) return false
        val jpg = ByteArray(length)
        var written = 0
        for (i in base.indices step 4) {
            var bits = 0
            for (j in 0..3) {
                val pos = i + j
                val digit = if (pos >= base.length - padding && base[pos] == '=') 0 else alphabet.indexOf(base[pos])
                if (digit < 0) return false
                bits = bits * 64 + digit
            }
            for (shift in listOf(16, 8, 0)) if (written < length) jpg[written++] = (bits shr shift).toByte()
        }
        fun u(i: Int) = jpg[i].toInt() and 255
        fun u16(i: Int) = u(i) * 256 + u(i + 1)
        if (u16(0) != 0xffd8 || u16(length - 2) != 0xffd9) return false
        // One small frame header, then a scan must follow; a header alone is not a picture.
        var framed = false
        var at = 2
        while (at + 3 < length && u(at) == 255) {
            while (at < length && u(at) == 255) at++
            if (at + 2 >= length) return false
            val marker = u(at++)
            val size = u16(at)
            if (size < 2 || at + size > length) return false
            if (marker in setOf(0xc0, 0xc1, 0xc2)) {
                if (framed || size < 8 || u16(at + 3) !in 1..64 || u16(at + 5) !in 1..64) return false
                framed = true
            }
            if (marker == 0xda) return framed && at + size < length - 2
            if (marker == 0xd9) return false
            at += size
        }
        return false
    }

    fun key(value: String): String {
        if (!value.startsWith('j')) return value
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII))
        return buildString(65) {
            append('h')
            for (b in digest) { val valueByte = b.toInt() and 255; append(hex[valueByte ushr 4]); append(hex[valueByte and 15]) }
        }
    }
}
