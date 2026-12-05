package com.kc.board.server

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdminTest {
    private val token = "debug-token-for-tests"
    private val hash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun tokenCheckIsExact() {
        assertTrue(adminTokenMatches(hash, token))
        assertFalse(adminTokenMatches(hash, token + "x"))
        assertFalse(adminTokenMatches(hash, null))
        assertFalse(adminTokenMatches("", token))
    }

    @Test
    fun adminNeedsTheTokenAndReportsRooms() {
        val hub = RoomHub()
        try {
            runApi(settings = testSettings().copy(adminTokenSha256 = hash), gateway = hub) {
                assertEquals(404, client.get("/admin/status").status.value)
                assertEquals(404, client.get("/admin/status") { header("X-Admin-Token", "wrong") }.status.value)
                val alice = registerToken("alice01")
                val code = json(post("/rooms", """{"game":"GOMOKU","seats":2}""", alice))["code"]!!.jsonPrimitive.content
                val status = client.get("/admin/status") { header("X-Admin-Token", token) }
                assertEquals(200, status.status.value)
                val body = kotlinx.serialization.json.Json.parseToJsonElement(status.bodyAsText()).jsonObject
                assertEquals("1", body["users"]!!.jsonPrimitive.content)
                assertEquals("1", body["rooms"]!!.jsonObject["rooms"]!!.jsonPrimitive.content)
                assertEquals(200, client.post("/admin/rooms/$code/dissolve") { header("X-Admin-Token", token) }.status.value)
                assertEquals(404, get("/rooms/$code", alice).status.value)
                assertEquals(200, client.get("/admin/logs?lines=5") { header("X-Admin-Token", token) }.status.value)
            }
        } finally {
            hub.close()
        }
    }

    @Test
    fun adminIsOffWithoutAHash() = runApi {
        assertEquals(404, client.get("/admin/status") { header("X-Admin-Token", token) }.status.value)
    }

    @Test
    fun tailKeepsTheLastMatchingLines() {
        val f = Files.createTempFile("kb-log", ".log").toFile().also(File::deleteOnExit)
        f.writeText((1..50).joinToString("\n") { "line $it ${if (it % 2 == 0) "even" else "odd"}" } + "\n")
        assertEquals("line 49 odd\nline 50 even\n", tail(f, 2, null))
        assertEquals("line 46 even\nline 48 even\nline 50 even\n", tail(f, 3, "even"))
    }
}
