package com.kc.board.server

import io.ktor.server.netty.Netty
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.sslConnector
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import kotlin.system.exitProcess

private const val USAGE = """用法:
  kboard-server [--config <server.conf>] [--plain] [--port <端口>]   启动服务
  kboard-server [--config <server.conf>] members                     列出所有成员（昵称、加入时间、最近活跃）
  kboard-server [--config <server.conf>] remove-member <昵称>        把某人移出服务器，他的身份立即失效（昵称不分大小写；
                                                                     遇到同名的老成员可用 #<编号>，编号见 members）
  kboard-server --help

  --plain   开发模式：不用 TLS，只监听 127.0.0.1（默认端口 8080，可用 --port 改）
配置文件查找顺序: --config > 环境变量 KBOARD_CONF > ./server.conf（不存在则全用默认值与环境变量）。"""

fun main(args: Array<String>) {
    // Messages are Chinese; do not depend on the server locale.
    System.setOut(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8"))
    System.setErr(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.err), true, "UTF-8"))
    val argv = args.toMutableList()
    fun flag(name: String) = argv.remove(name)
    fun option(name: String): String? {
        val i = argv.indexOf(name)
        if (i < 0) return null
        val v = argv.getOrNull(i + 1) ?: fail("$name 需要一个参数")
        argv.removeAt(i + 1)
        argv.removeAt(i)
        return v
    }
    if (flag("--help") || flag("-h")) {
        println(USAGE)
        return
    }
    val confPath = option("--config") ?: System.getenv("KBOARD_CONF") ?: "server.conf"
    val plain = flag("--plain")
    val portOverride = option("--port")?.let { it.toIntOrNull() ?: fail("--port 必须是整数") }

    val settings = try {
        val f = File(confPath)
        Settings.load(if (f.isFile) f else null)
    } catch (e: IllegalArgumentException) {
        fail(e.message ?: "配置错误")
    }
    applyLogLevel(settings.logLevel)

    when (argv.firstOrNull()) {
        "members" -> listMembers(settings)
        "remove-member" -> removeMember(settings, argv.getOrNull(1) ?: fail("缺少昵称\n$USAGE"))
        null -> run(settings, plain, portOverride)
        else -> fail("未知参数: ${argv.first()}\n$USAGE")
    }
}

private fun fail(message: String): Nothing {
    System.err.println(message)
    exitProcess(2)
}

private fun applyLogLevel(level: String) {
    try {
        val root = org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as ch.qos.logback.classic.Logger
        root.level = ch.qos.logback.classic.Level.toLevel(level, ch.qos.logback.classic.Level.INFO)
    } catch (_: Throwable) {
        // Not running on logback; keep defaults.
    }
}

private fun run(settings: Settings, plain: Boolean, portOverride: Int?) {
    val log = org.slf4j.LoggerFactory.getLogger("main")
    try {
        settings.requireInviteCode()
    } catch (e: IllegalArgumentException) {
        fail(e.message ?: "邀请码未设置")
    }
    val db = Database(settings.dbPath)
    val ai = AiService(settings.ai, store = aiStore(settings, db))
    val deps = ServerDeps(settings, db, gateway = RoutingGateway(RoomHub(ai = ai), PartyHub(db)), ai = ai)
    if (ai.enabled) log.info("AI opponents: {}", ai.models.joinToString { it.id })
    if (settings.ai.admins.isNotEmpty()) log.info("AI model administrators: {}", settings.ai.admins.size)
    val port = portOverride ?: if (plain && settings.port == Settings().port) 8080 else settings.port
    val server = if (plain) {
        log.warn("PLAIN mode: no TLS, listening on 127.0.0.1:{} (development only)", port)
        embeddedServer(Netty, configure = { connector { host = "127.0.0.1"; this.port = port } }) { kboardModule(deps) }
    } else {
        if (settings.keystorePassword.isEmpty()) fail("未配置 tls.keystore_password（或环境变量 KBOARD_TLS_KEYSTORE_PASSWORD）")
        val ks = KeyStore.getInstance("PKCS12")
        try {
            FileInputStream(settings.keystorePath).use { ks.load(it, settings.keystorePassword.toCharArray()) }
        } catch (e: Exception) {
            fail("无法读取证书库 ${settings.keystorePath}: ${e.message}")
        }
        log.info("HTTPS/WSS listening on {}:{}", settings.bind, port)
        embeddedServer(Netty, configure = {
            sslConnector(
                keyStore = ks,
                keyAlias = settings.keyAlias,
                keyStorePassword = { settings.keystorePassword.toCharArray() },
                privateKeyPassword = { settings.keyPassword.toCharArray() },
            ) {
                host = settings.bind
                this.port = port
            }
            if (settings.adminPort != 0 && settings.adminPort != port) {
                // Optional maintenance port (admin.port): same certificate and app, reachable when the main port is not.
                sslConnector(
                    keyStore = ks,
                    keyAlias = settings.keyAlias,
                    keyStorePassword = { settings.keystorePassword.toCharArray() },
                    privateKeyPassword = { settings.keyPassword.toCharArray() },
                ) {
                    host = settings.bind
                    this.port = settings.adminPort
                }
                log.info("maintenance port {}", settings.adminPort)
            }
        }) { kboardModule(deps) }
    }
    Runtime.getRuntime().addShutdownHook(Thread {
        server.stop(1000, 3000)
        db.close()
    })
    server.start(wait = true)
}

private fun formatTime(ms: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneId.systemDefault())
        .format(java.time.Instant.ofEpochMilli(ms))

private fun listMembers(settings: Settings) {
    Database(settings.dbPath).use { db ->
        val members = db.listMembers()
        if (members.isEmpty()) println("还没有成员。")
        else {
            println("编号	昵称	加入时间	最近活跃")
            members.forEach { println("${it.id}	${it.nickname}	${formatTime(it.createdAt)}	${formatTime(it.lastActive)}") }
            println("共 ${members.size} 人。")
        }
    }
}

private fun removeMember(settings: Settings, who: String) {
    Database(settings.dbPath).use { db ->
        val id = if (who.startsWith("#")) {
            who.drop(1).toLongOrNull()?.takeIf { n -> db.listMembers().any { it.id == n } } ?: fail("没有这个编号: $who")
        } else {
            val found = db.findMembersByNickname(who)
            when {
                found.isEmpty() -> fail("没有叫 \"$who\" 的成员（用 members 查看）")
                found.size > 1 -> fail("有 ${found.size} 个同名成员，请改用编号：" + found.joinToString("、") { "#${it.id}" })
                else -> found.single().id
            }
        }
        val m = db.listMembers().first { it.id == id }
        if (!db.removeMember(id)) fail("移除失败")
        println("已移除 ${m.nickname}（编号 ${m.id}），他的身份立即失效。正在连着的连接会在下次重连时被拒绝。")
    }
}

/** Models administrators (`ai.admins`) add; saved ones keep working if the list is emptied later. */
internal fun aiStore(settings: Settings, db: Database): AiModelStore {
    val file = settings.ai.secretFile.takeIf { it.isNotEmpty() }?.let(::File)
        ?: File(File(settings.dbPath).absoluteFile.parentFile, "ai-secret.key")
    return DbAiModelStore(db, AiKeyCipher.fromFile(file))
}
