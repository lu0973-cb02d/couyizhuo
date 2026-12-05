package com.kc.board.server

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.util.AttributeKey
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

val AuthKey = AttributeKey<AuthContext>("kboard.auth")

private val log = LoggerFactory.getLogger("api")
private const val MAX_BODY = 16 * 1024

val ApiJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable data class RegisterReq(
    val username: String = "",
    val password: String = "",
    val nickname: String? = null,
    val email: String? = null,
    val inviteCode: String? = null,
)

@Serializable data class LoginReq(val username: String = "", val password: String = "")

/** [photo]: null leaves it, "" removes it, otherwise the portrait the apps exchange ("j" + Base64 JPEG). */
@Serializable data class UpdateMeReq(val nickname: String? = null, val avatar: Int? = null, val email: String? = null,
                                     val photo: String? = null)

@Serializable data class ChangePasswordReq(val oldPassword: String = "", val newPassword: String = "")

@Serializable data class ForgotReq(val username: String = "")

@Serializable data class ResetReq(val username: String = "", val code: String = "", val newPassword: String = "")

@Serializable data class UserDto(
    val id: Long,
    val username: String,
    val nickname: String,
    val avatar: Int,
    val email: String?,
    val createdAt: Long,
    val photo: String? = null,
)

@Serializable data class AuthResp(val token: String, val expiresAt: Long, val user: UserDto)

@Serializable data class OkResp(val ok: Boolean = true, val message: String? = null)

@Serializable data class ErrorResp(val error: String, val message: String)

@Serializable data class HealthResp(val ok: Boolean = true, val apiVersion: Int = 1, val connections: Int = 0)

fun UserRow.toDto() = UserDto(id, username, nickname, avatar, email, createdAt, photo)

/** Everything the server needs, injected so tests can swap the clock, mailer and gateway. */
class ServerDeps(
    val settings: Settings,
    val db: Database,
    val gateway: Gateway,
    val hasher: PasswordHasher = PasswordHasher(),
    val mailer: Mailer? = settings.smtp?.let(::SmtpMailer),
    val clock: () -> Long = System::currentTimeMillis,
    val mailDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val startedAt: Long = System.currentTimeMillis(),
)

fun bearerToken(call: ApplicationCall): String? {
    val h = call.request.headers[HttpHeaders.Authorization] ?: return null
    if (!h.startsWith("Bearer ", ignoreCase = true)) return null
    return h.substring(7).trim().takeIf { it.isNotEmpty() }
}

private suspend inline fun <reified T> ApplicationCall.receiveJson(): T {
    val bytes = receiveChannel().readRemaining((MAX_BODY + 1).toLong()).readByteArray()
    if (bytes.size > MAX_BODY) throw ApiException(HttpStatusCode.PayloadTooLarge, "too_large", "请求内容过大")
    return try {
        ApiJson.decodeFromString<T>(bytes.toString(Charsets.UTF_8))
    } catch (e: Exception) {
        throw badRequest("bad_request", "请求格式不正确")
    }
}

private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

private fun ApplicationCall.ip(): String = request.origin.remoteAddress

fun Application.kboardModule(deps: ServerDeps) {
    val settings = deps.settings
    val limiter = RateLimiter(deps.clock)
    val wsLimiter = RateLimiter()
    val auth = AuthService(deps.db, deps.hasher, settings, deps.mailer != null, limiter, deps.clock)
    val connections = Connections(settings.ws.maxConnections, settings.ws.maxPerUser)

    install(ContentNegotiation) { json(ApiJson) }
    install(WebSockets) {
        maxFrameSize = settings.ws.maxFrameBytes
        masking = false
        pingPeriodMillis = settings.ws.pingSeconds * 1000
        timeoutMillis = settings.ws.pingSeconds * 2000
    }
    install(StatusPages) {
        exception<ApiException> { call, e -> call.respond(e.status, ErrorResp(e.code, e.message)) }
        exception<Throwable> { call, e ->
            log.error("unhandled error on {}: {}", call.request.local.uri.substringBefore('?'), e.toString())
            call.respond(HttpStatusCode.InternalServerError, ErrorResp("internal", "服务器内部错误"))
        }
        status(HttpStatusCode.NotFound) { call, _ -> call.respond(HttpStatusCode.NotFound, ErrorResp("not_found", "接口不存在")) }
        status(HttpStatusCode.MethodNotAllowed) { call, _ ->
            call.respond(HttpStatusCode.MethodNotAllowed, ErrorResp("method_not_allowed", "请求方法不支持"))
        }
    }

    suspend fun ApplicationCall.requireAuth(): AuthContext {
        val token = bearerToken(this) ?: throw ApiException(HttpStatusCode.Unauthorized, "unauthorized", "未登录或登录已过期")
        return io { auth.authenticate(token) } ?: throw ApiException(HttpStatusCode.Unauthorized, "unauthorized", "未登录或登录已过期")
    }

    fun IssuedSession.toResp() = AuthResp(token, expiresAt, user.toDto())

    routing {
        route("/api/v1") {
            get("/health") { call.respond(HealthResp(connections = connections.count())) }

            post("/register") {
                val r = call.receiveJson<RegisterReq>()
                val s = io { auth.register(call.ip(), r.username, r.password, r.nickname, r.email, r.inviteCode) }
                call.respond(HttpStatusCode.Created, s.toResp())
            }
            post("/login") {
                val r = call.receiveJson<LoginReq>()
                call.respond(io { auth.login(call.ip(), r.username, r.password) }.toResp())
            }
            post("/logout") {
                val ctx = call.requireAuth()
                io { auth.logout(ctx) }
                call.respond(OkResp())
            }
            get("/me") { call.respond(call.requireAuth().user.toDto()) }
            post("/me") {
                val ctx = call.requireAuth()
                // Each edit may carry an 11 KB portrait and is one SQLite write.
                if (!limiter.tryAcquire("me:${ctx.user.id}", 10, 0.2)) throw ApiException(HttpStatusCode.TooManyRequests, "rate_limited", "修改太频繁，请稍后再试")
                val r = call.receiveJson<UpdateMeReq>()
                val updated = io { auth.updateProfile(ctx, r.nickname, r.avatar, r.email, r.photo) }
                (deps.gateway as? RoutingGateway)?.parties?.portraitChanged(updated)
                call.respond(updated.toDto())
            }
            post("/password") {
                val ctx = call.requireAuth()
                val r = call.receiveJson<ChangePasswordReq>()
                io { auth.changePassword(ctx, call.ip(), r.oldPassword, r.newPassword) }
                call.respond(OkResp(message = "密码已修改，其他设备已退出登录"))
            }
            post("/forgot") {
                val r = call.receiveJson<ForgotReq>()
                val mail = io { auth.forgot(call.ip(), r.username) }
                if (mail != null) {
                    val mailer = deps.mailer
                    // Sent in the background so response timing does not reveal whether the user exists.
                    call.application.launch(deps.mailDispatcher) {
                        try {
                            mailer?.send(mail.to, mail.subject, mail.body)
                        } catch (e: Exception) {
                            log.warn("sending reset mail failed: {}", e.toString())
                        }
                    }
                }
                call.respond(OkResp(message = "如果该账号绑定了邮箱，验证码已发送，10 分钟内有效"))
            }
            post("/reset") {
                val r = call.receiveJson<ResetReq>()
                io { auth.reset(call.ip(), r.username, r.code, r.newPassword) }
                call.respond(OkResp(message = "密码已重置，请重新登录"))
            }
        }
        val routing = deps.gateway as? RoutingGateway
        (routing?.parties)?.let { hub ->
            route("/api/v1/parties") {
                post {
                    val user = call.requireAuth().user
                    val r = call.receiveJson<CreatePartyReq>()
                    if (!limiter.tryAcquire("party:${user.id}", 6, 0.1)) throw ApiException(HttpStatusCode.TooManyRequests, "rate_limited", "开账本太频繁，请稍后再试")
                    call.respond(io { hub.create(user, r) })
                }
                get("/{code}") {
                    call.requireAuth()
                    val code = call.parameters["code"].orEmpty()
                    val party = if (code.matches(Regex("[0-9]{4}"))) hub.find(code) else null
                    call.respond(party ?: throw ApiException(HttpStatusCode.NotFound, "no_party", "账本不存在或已结束"))
                }
                post("/{code}/end") {
                    val user = call.requireAuth().user
                    val code = call.parameters["code"].orEmpty()
                    if (!code.matches(Regex("[0-9]{4}")) || !io { hub.end(user, code) })
                        throw ApiException(HttpStatusCode.NotFound, "no_party", "账本不存在或已结束")
                    call.respond(OkResp(message = "账本已结束"))
                }
            }
        }
        (routing?.rooms ?: deps.gateway as? RoomHub)?.let { hub ->
            route("/api/v1/rooms") {
                post {
                    val user = call.requireAuth().user
                    val r = call.receiveJson<CreateRoomReq>()
                    if (!limiter.tryAcquire("room:${user.id}", 6, 0.1)) throw ApiException(HttpStatusCode.TooManyRequests, "rate_limited", "开房太频繁，请稍后再试")
                    call.respond(io { hub.create(user, r) })
                }
                get("/{code}") {
                    call.requireAuth()
                    val code = call.parameters["code"].orEmpty()
                    val room = if (code.matches(Regex("[0-9]{4}"))) io { hub.find(code) } else null
                    call.respond(room ?: throw ApiException(HttpStatusCode.NotFound, "no_room", "房间不存在或已结束"))
                }
            }
        }
        adminRoutes(settings, deps.db, routing?.rooms ?: deps.gateway as? RoomHub, connections, RateLimiter(deps.clock), deps.startedAt)
        gameSocket(auth, deps.gateway, settings.ws, connections, wsLimiter)
    }
}
