package com.kc.board.server

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.get
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

class SentMail(val to: String, val subject: String, val body: String) {
    val code: String get() = Regex("\\d{6}").find(body)!!.value
}

/** Test harness: temp-file database, fake clock, fake mailer, cheap password hashing. */
class Env(
    val settings: Settings,
    val gateway: Gateway,
    withMailer: Boolean,
    /** Share one database with a hub built outside (e.g. a PartyHub that looks up accounts). */
    sharedDb: Database? = null,
) {
    val mails = CopyOnWriteArrayList<SentMail>()
    val now = AtomicLong(1_700_000_000_000L)
    private val dbFile = Files.createTempFile("kboard-test", ".db").also { it.toFile().deleteOnExit() }
    val db = sharedDb ?: Database(dbFile.toString())
    val deps = ServerDeps(
        settings = settings,
        db = db,
        gateway = gateway,
        hasher = PasswordHasher(iterations = 1000),
        mailer = if (withMailer) Mailer { to, subject, body -> mails.add(SentMail(to, subject, body)) } else null,
        clock = { now.get() },
        mailDispatcher = Dispatchers.Unconfined,
    )

    fun advance(ms: Long) = now.addAndGet(ms)
}

fun testSettings(
    rate: RateSettings = RateSettings(ipBurst = 1000, ipPerMinute = 1000.0, userBurst = 1000, userPerMinute = 1000.0, forgotBurst = 1000, forgotPerHour = 1000.0),
    ws: WsSettings = WsSettings(),
    inviteCode: String? = null,
) = Settings(rate = rate, ws = ws, inviteCode = inviteCode)

class Api(val env: Env, val client: HttpClient, val builder: ApplicationTestBuilder) {
    suspend fun post(path: String, body: String, token: String? = null): HttpResponse =
        client.post("/api/v1$path") {
            contentType(ContentType.Application.Json)
            if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
            setBody(body)
        }

    suspend fun get(path: String, token: String? = null): HttpResponse =
        client.get("/api/v1$path") {
            if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
        }

    suspend fun register(user: String, pw: String = "password123", extra: String = ""): HttpResponse =
        post("/register", """{"username":"$user","password":"$pw"$extra}""")

    suspend fun login(user: String, pw: String = "password123"): HttpResponse =
        post("/login", """{"username":"$user","password":"$pw"}""")

    suspend fun registerToken(user: String, pw: String = "password123", extra: String = ""): String =
        json(register(user, pw, extra))["token"]!!.jsonPrimitive.content

    suspend fun loginToken(user: String, pw: String = "password123"): String =
        json(login(user, pw))["token"]!!.jsonPrimitive.content
}

suspend fun json(r: HttpResponse): JsonObject = Json.parseToJsonElement(r.bodyAsText()).jsonObject

suspend fun errorCode(r: HttpResponse): String? = json(r)["error"]?.jsonPrimitive?.contentOrNull

/** Runs [block] against the application in memory (no socket is opened). */
fun runApi(
    settings: Settings = testSettings(),
    gateway: Gateway = EchoGateway(),
    withMailer: Boolean = true,
    db: Database? = null,
    block: suspend Api.() -> Unit,
) {
    val env = Env(settings, gateway, withMailer, db)
    try {
        testApplication {
            application { kboardModule(env.deps) }
            val client = createClient { install(WebSockets) }
            Api(env, client, this).block()
        }
    } finally {
        env.db.close()
    }
}

/** A portrait the way the apps send one: "j" + Base64 of a small baseline JPEG. */
fun testPhoto(side: Int = 32): String {
    val img = java.awt.image.BufferedImage(side, side, java.awt.image.BufferedImage.TYPE_INT_RGB)
    for (x in 0 until side) for (y in 0 until side) img.setRGB(x, y, (x * 7 shl 16) or (y * 7 shl 8) or 90)
    val out = java.io.ByteArrayOutputStream()
    check(javax.imageio.ImageIO.write(img, "jpg", out))
    return "j" + java.util.Base64.getEncoder().encodeToString(out.toByteArray())
}
