package com.kc.board.server

import java.io.File
import java.util.Properties

/** Attempts per IP at joining / importing an identity (right or wrong): [joinBurst] at once, then [joinPerHour] per hour. */
data class RateSettings(
    val joinBurst: Int = 10,
    val joinPerHour: Double = 10.0,
)

data class WsSettings(
    val maxFrameBytes: Long = 64 * 1024,
    val pingSeconds: Long = 20,
    val idleSeconds: Long = 60,
    val msgBurst: Int = 60,
    val msgPerSecond: Double = 30.0,
    val maxConnections: Int = 100,
    val maxPerUser: Int = 3,
)

data class Settings(
    val bind: String = "0.0.0.0",
    val port: Int = 8443,
    val keystorePath: String = "conf/keystore.p12",
    val keystorePassword: String = "",
    val keyAlias: String = "kboard",
    val keyPassword: String = "",
    val dbPath: String = "data/kboard.db",
    val logLevel: String = "INFO",
    val rate: RateSettings = RateSettings(),
    val ws: WsSettings = WsSettings(),
    /** The invite code players join with (`join.invite_code`). Required: see [requireInviteCode]. */
    val inviteCode: String = "",
    /** Extra TLS port for maintenance (0 = off). Admin endpoints need [adminTokenSha256] on every port. */
    val adminPort: Int = 0,
    /** Hex SHA-256 of the maintenance token; blank disables `/admin`. The token itself never lives on the server. */
    val adminTokenSha256: String = "",
) {
    /** The server refuses to start without an invite code: otherwise anybody could walk in. */
    fun requireInviteCode() {
        require(inviteCode.isNotBlank()) { "未设置邀请码：请在 server.conf 里配置 join.invite_code（或环境变量 KBOARD_JOIN_INVITE_CODE），没有邀请码不会启动" }
        // The placeholder of server.conf.example is public: a server left on it would let anybody in.
        require(!inviteCode.trim().equals(PLACEHOLDER_INVITE, ignoreCase = true)) { "邀请码还是示例里的 $PLACEHOLDER_INVITE：请改成你自己的（重新运行 install.sh 会自动生成）" }
        require(inviteCode.trim().length >= MIN_INVITE_LENGTH) { "邀请码太短：join.invite_code 至少 $MIN_INVITE_LENGTH 个字符（install.sh 会生成 12 位）" }
    }

    companion object {
        const val MIN_INVITE_LENGTH = 8
        const val PLACEHOLDER_INVITE = "CHANGE_ME"

        /**
         * Reads a properties file (optional) and lets environment variables override it.
         * Key `tls.keystore_password` maps to env `KBOARD_TLS_KEYSTORE_PASSWORD`.
         */
        fun load(file: File?, env: Map<String, String> = System.getenv()): Settings {
            val props = Properties()
            if (file != null) {
                require(file.isFile) { "配置文件不存在: ${file.path}" }
                file.inputStream().use { props.load(it.reader(Charsets.UTF_8)) }
            }
            return from({ key -> env["KBOARD_" + key.uppercase().replace('.', '_')] ?: props.getProperty(key) })
        }

        fun from(lookup: (String) -> String?): Settings {
            fun str(key: String): String? = lookup(key)?.trim()?.takeIf { it.isNotEmpty() }
            fun int(key: String, def: Int): Int = str(key)?.let {
                it.toIntOrNull() ?: throw IllegalArgumentException("配置项 $key 必须是整数: $it")
            } ?: def
            fun long(key: String, def: Long): Long = int(key, def.toInt()).toLong()
            fun dbl(key: String, def: Double): Double = str(key)?.let {
                it.toDoubleOrNull() ?: throw IllegalArgumentException("配置项 $key 必须是数字: $it")
            } ?: def

            val d = Settings()
            val ksPass = str("tls.keystore_password") ?: ""
            val port = int("port", d.port)
            require(port in 1..65535) { "port 超出范围" }
            return Settings(
                bind = str("bind") ?: d.bind,
                port = port,
                keystorePath = str("tls.keystore") ?: d.keystorePath,
                keystorePassword = ksPass,
                keyAlias = str("tls.key_alias") ?: d.keyAlias,
                keyPassword = str("tls.key_password") ?: ksPass,
                dbPath = str("db.path") ?: d.dbPath,
                logLevel = (str("log.level") ?: d.logLevel).uppercase(),
                rate = RateSettings(
                    joinBurst = int("rate.join_burst", d.rate.joinBurst),
                    joinPerHour = dbl("rate.join_per_hour", d.rate.joinPerHour),
                ),
                ws = WsSettings(
                    maxFrameBytes = long("ws.max_frame_bytes", d.ws.maxFrameBytes),
                    pingSeconds = long("ws.ping_seconds", d.ws.pingSeconds),
                    idleSeconds = long("ws.idle_seconds", d.ws.idleSeconds),
                    msgBurst = int("ws.msg_burst", d.ws.msgBurst),
                    msgPerSecond = dbl("ws.msg_per_second", d.ws.msgPerSecond),
                    maxConnections = int("ws.max_connections", d.ws.maxConnections),
                    maxPerUser = int("ws.max_per_user", d.ws.maxPerUser),
                ),
                inviteCode = str("join.invite_code") ?: "",
                adminPort = int("admin.port", d.adminPort).also { require(it == 0 || it in 1..65535) { "admin.port 无效" } },
                adminTokenSha256 = (str("admin.token_sha256") ?: "").lowercase().also {
                    require(it.isEmpty() || it.matches(Regex("[0-9a-f]{64}"))) { "admin.token_sha256 必须是 64 位十六进制" }
                },
            )
        }
    }
}
