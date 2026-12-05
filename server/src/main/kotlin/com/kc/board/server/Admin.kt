package com.kc.board.server

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.io.File
import java.io.RandomAccessFile
import java.lang.management.ManagementFactory
import java.security.MessageDigest

private val log = LoggerFactory.getLogger("admin")

@Serializable data class AdminStatus(
    val version: String,
    val startedAt: Long,
    val uptimeSeconds: Long,
    val java: String,
    val os: String,
    val cpus: Int,
    val loadAverage: Double,
    val heapUsedMb: Long,
    val heapMaxMb: Long,
    val diskFreeMb: Long,
    val connections: Int,
    val users: Long,
    val rooms: RoomStatsDto?,
    val port: Int,
    val adminPort: Int,
    val mail: Boolean,
    val inviteOnly: Boolean,
)

/** Constant-time check of a presented maintenance token against the configured SHA-256. */
internal fun adminTokenMatches(configuredSha256: String, presented: String?): Boolean {
    if (configuredSha256.isEmpty() || presented.isNullOrEmpty() || presented.length > 256) return false
    val digest = MessageDigest.getInstance("SHA-256").digest(presented.toByteArray(Charsets.UTF_8))
    val expected = configuredSha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    return MessageDigest.isEqual(digest, expected)
}

/**
 * Maintenance endpoints for remote debugging: read-only status and log tail, and closing a stuck room.
 * Nothing here runs commands or touches accounts. Every request needs `X-Admin-Token`; failures are
 * rate limited per IP and logged.
 */
fun Route.adminRoutes(
    settings: Settings,
    db: Database,
    hub: RoomHub?,
    connections: Connections,
    limiter: RateLimiter,
    startedAt: Long,
) {
    suspend fun ApplicationCall.authorize() {
        val ip = request.origin.remoteAddress
        if (settings.adminTokenSha256.isEmpty()) throw ApiException(HttpStatusCode.NotFound, "not_found", "接口不存在")
        if (!limiter.tryAcquire("admin:$ip", 60, 1.0)) throw ApiException(HttpStatusCode.TooManyRequests, "rate_limited", "请求过于频繁")
        if (!adminTokenMatches(settings.adminTokenSha256, request.headers["X-Admin-Token"])) {
            log.warn("rejected admin request from {} to {}", ip, request.local.uri.substringBefore('?'))
            throw ApiException(HttpStatusCode.NotFound, "not_found", "接口不存在")
        }
    }

    route("/admin") {
        get("/status") {
            call.authorize()
            val rt = Runtime.getRuntime()
            val users = withContext(Dispatchers.IO) { db.countUsers() }
            val dataDir = File(settings.dbPath).absoluteFile.parentFile
            call.respond(
                AdminStatus(
                    version = AdminStatus::class.java.`package`?.implementationVersion ?: "dev",
                    startedAt = startedAt,
                    uptimeSeconds = (System.currentTimeMillis() - startedAt) / 1000,
                    java = System.getProperty("java.version") ?: "?",
                    os = "${System.getProperty("os.name")} ${System.getProperty("os.version")}",
                    cpus = rt.availableProcessors(),
                    loadAverage = ManagementFactory.getOperatingSystemMXBean().systemLoadAverage,
                    heapUsedMb = (rt.totalMemory() - rt.freeMemory()) / 1_048_576,
                    heapMaxMb = rt.maxMemory() / 1_048_576,
                    diskFreeMb = (dataDir?.usableSpace ?: 0L) / 1_048_576,
                    connections = connections.count(),
                    users = users,
                    rooms = hub?.stats(),
                    port = settings.port,
                    adminPort = settings.adminPort,
                    mail = settings.smtp != null,
                    inviteOnly = !settings.inviteCode.isNullOrBlank(),
                )
            )
        }
        get("/logs") {
            call.authorize()
            val lines = call.request.queryParameters["lines"]?.toIntOrNull()?.coerceIn(1, 2000) ?: 200
            val filter = call.request.queryParameters["grep"]?.take(100)
            val file = File(System.getProperty("kboard.log.dir") ?: "logs", "kboard-server.log")
            val text = withContext(Dispatchers.IO) { tail(file, lines, filter) }
            call.respondText(text, ContentType.Text.Plain)
        }
        post("/rooms/{code}/dissolve") {
            call.authorize()
            val code = call.parameters["code"].orEmpty()
            val done = hub != null && code.matches(Regex("[0-9]{4}")) && hub.dissolve(code)
            log.warn("admin dissolved room {}: {}", code, done)
            if (!done) throw ApiException(HttpStatusCode.NotFound, "no_room", "房间不存在或已结束")
            call.respond(OkResp(message = "房间已关闭"))
        }
    }
}

/** The last [lines] lines of [file] (optionally only those containing [filter]), reading at most 4 MB. */
internal fun tail(file: File, lines: Int, filter: String?): String {
    if (!file.isFile) return "(日志文件不存在: ${file.path})\n"
    RandomAccessFile(file, "r").use { raf ->
        val size = raf.length()
        val start = (size - 4L * 1024 * 1024).coerceAtLeast(0L)
        raf.seek(start)
        val bytes = ByteArray((size - start).toInt())
        raf.readFully(bytes)
        var all = bytes.toString(Charsets.UTF_8).split('\n')
        if (start > 0) all = all.drop(1)
        if (all.lastOrNull()?.isEmpty() == true) all = all.dropLast(1)
        if (!filter.isNullOrEmpty()) all = all.filter { it.contains(filter) }
        return all.takeLast(lines).joinToString("\n").trimEnd() + "\n"
    }
}
