package com.kc.board.server

import io.ktor.http.HttpStatusCode

/** Error carried to the client as `{"error": code, "message": 中文说明}`. */
class ApiException(val status: HttpStatusCode, val code: String, override val message: String) : RuntimeException(message)

fun badRequest(code: String, message: String) = ApiException(HttpStatusCode.BadRequest, code, message)

object Validation {
    const val MAX_AVATAR = 63
    private val USERNAME = Regex("^[\\p{IsHan}A-Za-z0-9_]{2,20}$")
    private val EMAIL = Regex("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9\\-]+(\\.[A-Za-z0-9\\-]+)+$")

    fun username(raw: String): String {
        val u = raw.trim()
        if (!USERNAME.matches(u)) throw badRequest("invalid_username", "用户名需为 2-20 个字符，只能包含中文、字母、数字和下划线")
        return u
    }

    fun password(raw: String): String {
        val n = raw.codePointCount(0, raw.length)
        if (n < 8 || n > 64) throw badRequest("invalid_password", "密码长度需为 8-64 位")
        return raw
    }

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

    /** Returns null for an empty string (meaning "no email"). */
    fun email(raw: String): String? {
        val e = raw.trim()
        if (e.isEmpty()) return null
        if (e.length > 254 || !EMAIL.matches(e)) throw badRequest("invalid_email", "邮箱格式不正确")
        return e
    }
}
