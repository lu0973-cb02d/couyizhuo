package com.kc.board.server

import io.ktor.http.HttpStatusCode

/** Error carried to the client as `{"error": code, "message": 中文说明}`. */
class ApiException(val status: HttpStatusCode, val code: String, override val message: String) : RuntimeException(message)

fun badRequest(code: String, message: String) = ApiException(HttpStatusCode.BadRequest, code, message)

object Validation {
    const val MAX_AVATAR = 63
    fun nickname(raw: String): String {
        val n = raw.trim()
        val len = n.codePointCount(0, n.length)
        if (len < 1 || len > 20 || n.any { it.isISOControl() }) throw badRequest("invalid_nickname", "昵称需为 1-20 个字符，不能包含控制字符")
        return n
    }

    /** The same small-JPEG check the rooms apply (shared [com.kc.board.net.Avatars]), photos only. */
    fun photo(v: String): String {
        if (!v.startsWith('j') || !com.kc.board.net.Avatars.valid(v)) throw badRequest("invalid_photo", "头像图片无效，请重新选择")
        return v
    }

    fun avatar(v: Int): Int {
        if (v < 0 || v > MAX_AVATAR) throw badRequest("invalid_avatar", "头像编号需在 0-$MAX_AVATAR 之间")
        return v
    }
}
