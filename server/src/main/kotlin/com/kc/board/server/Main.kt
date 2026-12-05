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
  kboard-server [--config <server.conf>] reset-password <用户名>     交互式重置某用户密码并吊销其全部登录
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
        "reset-password" -> resetPassword(settings, argv.getOrNull(1) ?: fail("缺少用户名\n$USAGE"))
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
    val db = Database(settings.dbPath)
    val deps = ServerDeps(settings, db, gateway = RoutingGateway(RoomHub(), PartyHub(db)))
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

private fun resetPassword(settings: Settings, username: String) {
    val console = System.console()
    fun ask(prompt: String): String =
        if (console != null) String(console.readPassword(prompt) ?: fail("已取消"))
        else {
            System.err.print(prompt)
            readlnOrNull() ?: fail("已取消")
        }
    val db = Database(settings.dbPath)
    db.use {
        val user = db.findUserByName(username.trim()) ?: fail("用户不存在: $username")
        val p1 = ask("新密码（8-64 位）: ")
        val p2 = ask("再输入一次: ")
        if (p1 != p2) fail("两次输入不一致")
        try {
            Validation.password(p1)
        } catch (e: ApiException) {
            fail(e.message)
        }
        db.resetPassword(user.id, PasswordHasher().hash(p1))
        println("已重置 ${user.username} 的密码，并使其所有已登录设备失效。")
    }
}
