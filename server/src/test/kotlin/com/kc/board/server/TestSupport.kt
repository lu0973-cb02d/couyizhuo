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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong

const val TEST_INVITE = "Test-Invite-42"

/** Test harness: temp-file database and a fake clock. */
class Env(
    val settings: Settings,
    val gateway: Gateway,
    /** Share one database with a hub built outside (e.g. a PartyHub that looks up accounts). */
    sharedDb: Database? = null,
    /** Stands in for the model API; null uses the real OpenAI-compatible client (never reached without ai.models). */
    aiTransport: AiTransport? = null,
) {
    val now = AtomicLong(1_700_000_000_000L)
    private val dbFile = Files.createTempFile("kboard-test", ".db").also { it.toFile().deleteOnExit() }
    val db = sharedDb ?: Database(dbFile.toString())
    val cipher = AiKeyCipher(ByteArray(32) { it.toByte() })
    val deps = ServerDeps(
        settings = settings,
        db = db,
        gateway = gateway,
        clock = { now.get() },
        ai = AiService(settings.ai, aiTransport ?: OpenAiTransport(), clock = { now.get() }, store = DbAiModelStore(db, cipher)),
    )

    fun advance(ms: Long) = now.addAndGet(ms)
}

fun testSettings(
    rate: RateSettings = RateSettings(joinBurst = 1000, joinPerHour = 1000.0),
    ws: WsSettings = WsSettings(),
    inviteCode: String = TEST_INVITE,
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

    /** Joins with the (by default correct) invite code. */
    suspend fun join(nickname: String, invite: String? = TEST_INVITE): HttpResponse =
        post("/join", buildJsonObject {
            if (invite != null) put("inviteCode", invite)
            put("nickname", nickname)
        }.toString())

    suspend fun joinToken(nickname: String): String = json(join(nickname))["token"]!!.jsonPrimitive.content

    suspend fun importIdentity(code: String): HttpResponse = post("/join", buildJsonObject { put("identityCode", code) }.toString())
}

suspend fun json(r: HttpResponse): JsonObject = Json.parseToJsonElement(r.bodyAsText()).jsonObject

suspend fun errorCode(r: HttpResponse): String? = json(r)["error"]?.jsonPrimitive?.contentOrNull

/** Runs [block] against the application in memory (no socket is opened). */
fun runApi(
    settings: Settings = testSettings(),
    gateway: Gateway = EchoGateway(),
    db: Database? = null,
    aiTransport: AiTransport? = null,
    block: suspend Api.() -> Unit,
) {
    val env = Env(settings, gateway, db, aiTransport)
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
