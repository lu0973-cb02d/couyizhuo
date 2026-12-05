package com.kc.board.online

import org.json.JSONObject

internal data class OnlineUser(val id: Long, val username: String, val nickname: String, val avatar: Int, val email: String?,
                               /** The account's photo portrait ("j" + Base64 JPEG), if any; servers before 1.3.2 never send one. */
                               val photo: String? = null)

/** [status] 0 means the request never got an answer (network or TLS); [message] is shown to the player as is. */
internal class OnlineException(val code: String, message: String, val status: Int = 0) : Exception(message)

/**
 * A self-hosted server (see server/deploy). Internet play is optional: with no server the app never goes
 * online, and nearby play, same-table play and the computer players work as before.
 *
 * [pin] is the Base64 SHA-256 of the certificate's SubjectPublicKeyInfo, as install.sh prints it. With a pin
 * only that key is trusted (for self-signed certificates); without one the system's CA store decides.
 */
internal data class ServerAddress(val host: String, val port: Int, val pin: String?) {
    val label: String get() = "$host:$port"

    companion object {
        const val DEFAULT_PORT = 8443
        private val LABEL = "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
        private val HOST = Regex("^$LABEL(?:\\.$LABEL)*$")
        /** 32 bytes in Base64: 43 characters, the last one carrying 2 zero bits, then one '='. */
        private val PIN = Regex("^[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]=$")

        /** "https://", a trailing "/" and spaces are forgiven; the port defaults to [DEFAULT_PORT]. */
        private fun split(raw: String): Pair<String, String?>? {
            val s = raw.trim().removePrefix("https://").removePrefix("wss://").trimEnd('/')
            if (s.isEmpty() || s.count { it == ':' } > 1) return null
            val host = s.substringBefore(':')
            return host to (if (':' in s) s.substringAfter(':') else null)
        }

        fun addressError(raw: String): String? {
            if (raw.isBlank()) return "请填写服务器地址"
            val (host, port) = split(raw) ?: return "格式应为 域名:端口，例如 kboard.example.com:8443"
            if (host.length > 253 || !HOST.matches(host)) return "域名或 IP 格式不正确"
            if (port != null && (port.toIntOrNull() ?: 0) !in 1..65535) return "端口应为 1-65535"
            return null
        }

        /** Blank means no pin. "sha256/" (the OkHttp spelling) and spaces are dropped. */
        fun normalizePin(raw: String): String? =
            raw.filterNot { it.isWhitespace() }.removePrefix("sha256/").takeIf { it.isNotEmpty() }

        fun pinError(raw: String): String? {
            val pin = normalizePin(raw) ?: return null
            return if (PIN.matches(pin)) null else "指纹应为 44 个字符的 Base64（install.sh 结束时会打印）"
        }

        /** Null unless both fields are valid. */
        fun parse(address: String, pin: String = ""): ServerAddress? {
            if (addressError(address) != null || pinError(pin) != null) return null
            val (host, port) = split(address)!!
            return ServerAddress(host.lowercase(), port?.toInt() ?: DEFAULT_PORT, normalizePin(pin))
        }
    }
}

/** Pure helpers, free of Android types so they can be unit tested on the JVM. */
internal object OnlineParsing {
    const val MSG_NETWORK = "无法连接服务器，请检查网络和服务器地址"
    const val MSG_TLS = "服务器证书校验失败，请核对证书指纹，或确认服务器证书有效"
    const val MSG_NO_SERVER = "还没有设置联机服务器，可在「设置 › 联机服务器」填写自己部署的服务器"
    const val MSG_EXPIRED = "登录已过期，请重新登录"

    fun user(id: Long, username: String, nickname: String, avatar: Int, email: String?, photo: String? = null): OnlineUser =
        OnlineUser(id, username, nickname.ifEmpty { username }, avatar, email?.trim()?.takeIf { it.isNotEmpty() },
            photo?.takeIf { it.startsWith('j') })

    /** The portrait an account stands for, in the app's own form ("p0".."p7" or a photo). */
    fun accountFace(user: OnlineUser): String = user.photo ?: "p" + (if (user.avatar in 0..7) user.avatar else 0)

    /**
     * The /me fields that make the account hold [local]: a preset number (null = leave it) and the photo
     * ("" removes it). Null when [local] is not a portrait we know.
     */
    fun faceUpdate(local: String): Pair<Int?, String>? = when {
        local.length == 2 && local[0] == 'p' && local[1] in '0'..'7' -> (local[1] - '0') to ""
        local.startsWith('j') && local.length > 1 -> null to local
        else -> null
    }

    enum class FaceAction { NONE, ADOPT, UPLOAD }

    /**
     * How this phone's portrait [local] and the account's [remote] are reconciled. [synced] is the
     * portrait both last agreed on: if this phone still shows it, the account changed elsewhere and
     * this phone follows; otherwise this phone changed it and the account follows. No marker (just
     * registered) also uploads.
     */
    fun faceAction(local: String, remote: String, synced: String?): FaceAction = when {
        local == remote -> FaceAction.NONE
        synced == local -> FaceAction.ADOPT
        else -> FaceAction.UPLOAD
    }

    fun user(json: JSONObject): OnlineUser = user(
        json.getLong("id"),
        json.getString("username"),
        json.optString("nickname", ""),
        json.optInt("avatar", 0),
        if (json.isNull("email")) null else json.optString("email"),
        if (json.isNull("photo")) null else json.optString("photo", "").ifEmpty { null },
    )

    /** Maps a non-2xx response to an exception; [errorCode]/[errorMessage] come from the body when it was JSON. */
    fun failure(status: Int, errorCode: String?, errorMessage: String?, authed: Boolean = true): OnlineException {
        // A 401 on a signed-in call means the session ended; on login it is the server's own message (wrong password).
        if (status == 401 && (authed || errorMessage.isNullOrBlank())) return OnlineException("unauthorized", MSG_EXPIRED, 401)
        val message = errorMessage?.takeIf { it.isNotBlank() } ?: when {
            status >= 500 -> "服务器出错了，请稍后再试"
            status == 429 -> "操作太频繁，请稍后再试"
            else -> "请求失败（$status）"
        }
        return OnlineException(errorCode?.takeIf { it.isNotBlank() } ?: "http_$status", message, status)
    }

    fun isTlsFailure(e: Throwable): Boolean {
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth++ < 8) {
            if (t is javax.net.ssl.SSLHandshakeException || t is javax.net.ssl.SSLPeerUnverifiedException ||
                t is java.security.cert.CertificateException
            ) return true
            t = t.cause
        }
        return false
    }
}

/** Client-side mirror of server Validation.kt. Each function returns an error message or null when fine. */
internal object AccountValidation {
    // `sc=Han` works in both java.util.regex (unit tests) and Android ICU; `IsHan` crashes on Android.
    private val USERNAME = Regex("^[\\p{sc=Han}A-Za-z0-9_]{2,20}$")
    private val EMAIL = Regex("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9\\-]+(\\.[A-Za-z0-9\\-]+)+$")

    fun username(raw: String): String? =
        if (USERNAME.matches(raw.trim())) null else "用户名需为 2-20 个字符，只能包含中文、字母、数字和下划线"

    fun password(raw: String): String? {
        val n = raw.codePointCount(0, raw.length)
        return if (n < 8 || n > 64) "密码长度需为 8-64 位" else null
    }

    fun confirm(password: String, confirm: String): String? = if (password == confirm) null else "两次输入的密码不一致"

    fun nickname(raw: String): String? {
        val n = raw.trim()
        val len = n.codePointCount(0, n.length)
        return if (len < 1 || len > 20 || n.any { it.isISOControl() }) "昵称需为 1-20 个字符，不能包含控制字符" else null
    }

    /** Blank is fine (no email). */
    fun email(raw: String): String? {
        val e = raw.trim()
        if (e.isEmpty()) return null
        return if (e.length > 254 || !EMAIL.matches(e)) "邮箱格式不正确" else null
    }

    fun code(raw: String): String? = if (raw.trim().length == 6 && raw.trim().all { it in '0'..'9' }) null else "请输入 6 位数字验证码"

    /** Dev server like `10.0.2.2:8080`; blank clears it. */
    fun devServer(raw: String): String? =
        if (raw.isBlank() || Regex("^[A-Za-z0-9.\\-]+(:\\d{1,5})?$").matches(raw.trim())) null else "格式应为 主机:端口，例如 10.0.2.2:8080"
}
