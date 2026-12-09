package com.kc.board.server

import com.kc.board.shared.ai.AiAssist
import com.kc.board.shared.ai.AiMessage
import com.kc.board.shared.table.TableGame
import com.kc.board.shared.table.TableSession
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

class AiAdminTest {
    private val fileModel = AiModelSettings("file", "文件里的", "https://example.invalid/v1", "m0", "sk-file", AiAssist.TACTICS)
    private val settings = testSettings().copy(ai = AiSettings(listOf(fileModel), admins = setOf("AI_Boss")))

    /** Always picks the first option; remembers which key each call carried. */
    private class Recorder : AiTransport {
        val keys = CopyOnWriteArrayList<String?>()
        val efforts = CopyOnWriteArrayList<String>()
        override suspend fun complete(model: AiModelSettings, messages: List<AiMessage>): String {
            keys += model.key
            efforts += model.reasoningEffort
            return "{\"choice\": 1, \"say\": \"好\"}"
        }
    }

    private fun form(name: String = "新模型", url: String = "https://api.example.com/v1", key: String? = "sk-secret-1", clearKey: Boolean = false) =
        buildJsonObject {
            put("name", name); put("baseUrl", url); put("model", "gpt-x"); key?.let { put("key", it) }
            put("clearKey", clearKey); put("assist", "engine"); put("dailyLimit", 7); put("timeoutSeconds", 30); put("maxTokens", 900); put("reasoningEffort", "high")
        }.toString()

    private val opening = TableSession(TableGame.XIANGQI, 2).encode()

    /** Members get random account names on joining; administrators are named by theirs, so make one with a known name. */
    private fun Api.memberToken(username: String): String {
        val user = env.db.createMember(username, username, env.now.get())!!
        val token = "t-" + username + "-" + "x".repeat(20)
        env.db.insertSession(AuthService.sha256Hex(token), user.id, env.now.get(), Long.MAX_VALUE)
        return token
    }

    @Test fun onlyAdministratorsManageModels() {
        runApi(settings = settings) {
            val player = joinToken("someone")
            assertEquals(false, json(get("/ai/models", player))["admin"]!!.jsonPrimitive.boolean)
            assertEquals(HttpStatusCode.Forbidden, get("/ai/admin/models", player).status)
            assertEquals(HttpStatusCode.Forbidden, post("/ai/admin/models", form(), player).status)
            assertEquals(HttpStatusCode.Unauthorized, get("/ai/admin/models").status)
            val boss = memberToken("ai_boss")
            assertEquals(true, json(get("/ai/models", boss))["admin"]!!.jsonPrimitive.boolean)
            val list = json(get("/ai/admin/models", boss))["models"]!!.jsonArray
            assertEquals(false, list.single().jsonObject["editable"]!!.jsonPrimitive.boolean)
            assertEquals(true, list.single().jsonObject["hasKey"]!!.jsonPrimitive.boolean)
        }
    }

    @Test fun addedModelsWorkAtOnceAndKeysStaySecret() {
        val recorder = Recorder()
        runApi(settings = settings, aiTransport = recorder) {
            val boss = memberToken("ai_boss")
            val added = post("/ai/admin/models", form(), boss)
            assertEquals(HttpStatusCode.OK, added.status, added.bodyAsText())
            val text = added.bodyAsText()
            assertFalse("sk-secret-1" in text, text)
            val m = json(added)["models"]!!.jsonArray.last().jsonObject
            val id = m["id"]!!.jsonPrimitive.content
            assertEquals(true, m["hasKey"]!!.jsonPrimitive.boolean)
            assertEquals("engine", m["assist"]!!.jsonPrimitive.content)

            // Everyone sees it straight away, and a game uses it with the saved key.
            val player = joinToken("player1")
            val models = json(get("/ai/models", player))["models"]!!.jsonArray
            assertEquals(listOf("file", id), models.map { it.jsonObject["id"]!!.jsonPrimitive.content })
            assertEquals(7, models[1].jsonObject["remaining"]!!.jsonPrimitive.int)
            val move = json(post("/ai/move", buildJsonObject { put("model", id); put("game", "XIANGQI"); put("state", opening) }.toString(), player))
            assertNotNull(move["move"]!!.jsonPrimitive.contentOrNull)
            assertEquals("sk-secret-1", recorder.keys.last())
            assertEquals("high", recorder.efforts.last())
            assertEquals("high", m["reasoningEffort"]!!.jsonPrimitive.content)

            // The database only holds the sealed key.
            val row = env.db.aiModels().single()
            assertFalse("sk-secret-1" in row.keyEnc!!)
            assertEquals("sk-secret-1", env.cipher.open(row.keyEnc!!))

            // Editing without a key keeps it; clearKey removes it.
            json(post("/ai/admin/models/$id", form(name = "改名", key = null), boss))
            assertEquals("sk-secret-1", env.deps.ai.model(id)!!.key)
            assertEquals("改名", env.deps.ai.model(id)!!.name)
            val cleared = json(post("/ai/admin/models/$id", form(name = "改名", key = null, clearKey = true), boss))["models"]!!.jsonArray.last().jsonObject
            assertEquals(false, cleared["hasKey"]!!.jsonPrimitive.boolean)
            assertNull(env.deps.ai.model(id)!!.key)

            // A restarted server reads the same models back.
            val again = AiService(settings.ai, recorder, store = DbAiModelStore(env.db, env.cipher))
            assertEquals("改名", again.model(id)!!.name)

            val gone = json(post("/ai/admin/models/$id/delete", "{}", boss))["models"]!!.jsonArray
            assertEquals(listOf("file"), gone.map { it.jsonObject["id"]!!.jsonPrimitive.content })
            assertNull(env.deps.ai.model(id))
        }
    }

    @Test fun refusesBadFormsAndFileModels() {
        runApi(settings = settings) {
            val boss = memberToken("ai_boss")
            assertEquals("bad_ai_model", errorCode(post("/ai/admin/models", form(url = "http://api.example.com/v1"), boss)))
            assertEquals("bad_ai_model", errorCode(post("/ai/admin/models", form(url = "ftp://x"), boss)))
            assertEquals("bad_ai_model", errorCode(post("/ai/admin/models", form(name = ""), boss)))
            assertEquals("bad_ai_model", errorCode(post("/ai/admin/models", form(key = "sk with space"), boss)))
            assertEquals("bad_ai_model", errorCode(post("/ai/admin/models", form().replace("\"high\"", "\"extreme\""), boss)))
            assertEquals(HttpStatusCode.OK, post("/ai/admin/models", form(url = "http://127.0.0.1:11434/v1", key = null), boss).status)
            assertEquals("bad_ai_model", errorCode(post("/ai/admin/models/file", form(), boss)))
            assertEquals("bad_ai_model", errorCode(post("/ai/admin/models/file/delete", "{}", boss)))
            assertEquals(HttpStatusCode.NotFound, post("/ai/admin/models/nope", form(), boss).status)
        }
    }

    @Test fun testCallsTheModelLikeAGame() {
        val recorder = Recorder()
        runApi(settings = settings, aiTransport = recorder) {
            val boss = memberToken("ai_boss")
            val r = json(post("/ai/admin/test", buildJsonObject { put("model", Json.parseToJsonElement(form())) }.toString(), boss))
            assertTrue(r["ok"]!!.jsonPrimitive.boolean, r.toString())
            assertTrue("开局" in r["message"]!!.jsonPrimitive.content)
            assertEquals("sk-secret-1", recorder.keys.last())
            // Testing a saved model with an empty key field uses its saved key.
            json(post("/ai/admin/test", buildJsonObject { put("id", "file"); put("model", Json.parseToJsonElement(form(key = null))) }.toString(), boss))
            assertEquals("sk-file", recorder.keys.last())
        }
    }

    @Test fun keysSealedWithAnotherSecretDoNotOpen() {
        val a = AiKeyCipher(ByteArray(32) { 1 })
        val sealed = a.seal("sk-abc")
        assertEquals("sk-abc", a.open(sealed))
        assertNull(AiKeyCipher(ByteArray(32) { 2 }).open(sealed))
        assertNotEquals(sealed, a.seal("sk-abc"))
    }

    @Test fun secretFileIsCreatedOnce() {
        val dir = java.nio.file.Files.createTempDirectory("aisecret").toFile()
        val f = java.io.File(dir, "ai-secret.key")
        val sealed = AiKeyCipher.fromFile(f).seal("k")
        assertTrue(f.isFile)
        assertEquals("k", AiKeyCipher.fromFile(f).open(sealed))
        dir.deleteRecursively()
    }

    @Test fun configReadsAdministrators() {
        val s = Settings.from(mapOf("ai.admins" to " alice, Bob ")::get)
        assertEquals(setOf("alice", "Bob"), s.ai.admins)
    }
}
