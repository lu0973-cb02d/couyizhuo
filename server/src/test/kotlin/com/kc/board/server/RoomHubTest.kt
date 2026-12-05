package com.kc.board.server

import com.kc.board.net.Request
import com.kc.board.net.RoomIdentity
import com.kc.board.net.RoomWire
import com.kc.board.net.Update
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RoomHubTest {
    /** Reads updates until one matches, failing after a few seconds. */
    private suspend fun DefaultClientWebSocketSession.await(what: String, match: (Update) -> Boolean): Update =
        withTimeout(8000) {
            while (true) {
                val frame = incoming.receive()
                if (frame !is Frame.Binary) continue
                val update = RoomWire.update(frame.readBytes()) ?: error("undecodable update while waiting for $what")
                if (match(update)) return@withTimeout update
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }

    private suspend fun DefaultClientWebSocketSession.join(code: String, instance: String, name: String = "随便", watching: Boolean = false) {
        val challenge = await("challenge") { it is Update.Challenge } as Update.Challenge
        assertEquals(instance, challenge.instance)
        val identity = RoomIdentity.create()
        val signature = identity.sign(code, instance, challenge.nonce, "")
        send(Frame.Binary(true, RoomWire.encode(Request.Join(code, name, "", watching, "p1", instance, identity.publicKey, signature))))
    }

    private suspend fun Api.createRoom(token: String, body: String): kotlinx.serialization.json.JsonObject {
        val r = post("/rooms", body, token)
        assertEquals(200, r.status.value, "create failed: ${r.status}")
        return json(r)
    }

    @Test
    fun serverHostedDealRoomSeatsAccountsAndDeals() {
        val hub = RoomHub()
        try {
            runApi(gateway = hub) {
                val alice = registerToken("alice01", extra = ""","nickname":"艾丽丝"""")
                val bob = registerToken("bobby01", extra = ""","nickname":"鲍勃"""")
                val room = createRoom(alice, """{"game":"DOUDIZHU","seats":3,"fill":true,"pace":"FAST"}""")
                val code = room["code"]!!.jsonPrimitive.content
                val instance = room["instance"]!!.jsonPrimitive.content
                assertTrue(code.matches(Regex("[0-9]{4}")))
                assertEquals("DOUDIZHU", json(get("/rooms/$code", bob))["game"]!!.jsonPrimitive.content)

                val aliceSeated = CompletableDeferred<Unit>()
                coroutineScope {
                    launch {
                        client.webSocket("/ws?room=$code", request = { header(HttpHeaders.Authorization, "Bearer $alice") }) {
                            join(code, instance, name = "冒名")
                            val roster = await("alice roster") { it is Update.Roster && it.state.mySeat >= 0 } as Update.Roster
                            // The account nickname wins over whatever name the client sends.
                            assertEquals("艾丽丝", roster.state.members.first { it.seat == roster.state.mySeat }.name)
                            aliceSeated.complete(Unit)
                            await("bob seated") { u -> u is Update.Roster && u.state.members.any { it.name == "鲍勃" } }
                            send(Frame.Binary(true, RoomWire.encode(Request.Ready(true))))
                            await("bob ready") { u -> u is Update.Roster && u.state.members.count { it.ready } == 2 }
                            // Alice joined first, so she moderates the room the server hosts.
                            send(Frame.Binary(true, RoomWire.encode(Request.Start)))
                            val deal = await("deal") { it is Update.Deal } as Update.Deal
                            assertTrue(deal.view.isNotEmpty())
                        }
                    }
                    launch {
                        aliceSeated.await()
                        client.webSocket("/ws?room=$code", request = { header(HttpHeaders.Authorization, "Bearer $bob") }) {
                            join(code, instance)
                            await("bob roster") { it is Update.Roster && it.state.mySeat >= 0 }
                            send(Frame.Binary(true, RoomWire.encode(Request.Ready(true))))
                            assertNotNull(await("bob deal") { it is Update.Deal })
                        }
                    }
                }
                assertEquals(1, hub.stats().rooms)
            }
        } finally {
            hub.close()
        }
    }

    @Test
    fun aWatcherWhoCameFirstDoesNotHoldUpTheSeatedPlayers() {
        val hub = RoomHub()
        try {
            runApi(gateway = hub) {
                val watcher = registerToken("watch01")
                val player = registerToken("player01")
                val room = createRoom(player, """{"game":"DOUDIZHU","seats":3,"fill":true,"pace":"FAST"}""")
                val code = room["code"]!!.jsonPrimitive.content
                val instance = room["instance"]!!.jsonPrimitive.content
                val watching = CompletableDeferred<Unit>()
                val dealt = CompletableDeferred<Unit>()
                coroutineScope {
                    launch {
                        client.webSocket("/ws?room=$code", request = { header(HttpHeaders.Authorization, "Bearer $watcher") }) {
                            join(code, instance, watching = true)
                            await("watcher roster") { it is Update.Roster }
                            watching.complete(Unit)
                            dealt.await()
                        }
                    }
                    launch {
                        watching.await()
                        client.webSocket("/ws?room=$code", request = { header(HttpHeaders.Authorization, "Bearer $player") }) {
                            join(code, instance)
                            await("player seated") { it is Update.Roster && it.state.mySeat >= 0 }
                            send(Frame.Binary(true, RoomWire.encode(Request.Ready(true))))
                            await("ready") { u -> u is Update.Roster && u.state.members.any { it.ready } }
                            send(Frame.Binary(true, RoomWire.encode(Request.Start)))
                            assertNotNull(await("deal started by the seated player") { it is Update.Deal })
                            dealt.complete(Unit)
                        }
                    }
                }
            }
        } finally {
            hub.close()
        }
    }

    @Test
    fun unknownRoomIsClosedAndBadRequestsAreRejected() {
        val hub = RoomHub()
        try {
            runApi(gateway = hub) {
                val alice = registerToken("alice01")
                assertEquals(404, get("/rooms/1234", alice).status.value)
                assertEquals(400, post("/rooms", """{"game":"CHESS","seats":2}""", alice).status.value)
                assertEquals(400, post("/rooms", """{"game":"DOUDIZHU","seats":4}""", alice).status.value)
                assertEquals(400, post("/rooms", """{"game":"HOLDEM","seats":6,"rules":"garbage"}""", alice).status.value)
                assertEquals(401, post("/rooms", """{"game":"GOMOKU","seats":2}""").status.value)
                client.webSocket("/ws?room=1234", request = { header(HttpHeaders.Authorization, "Bearer $alice") }) {
                    val closed = await("closed") { it is Update.Closed } as Update.Closed
                    assertTrue(closed.reason.contains("不存在"))
                }
            }
        } finally {
            hub.close()
        }
    }

    @Test
    fun perUserRoomLimit() {
        val hub = RoomHub(maxRoomsPerUser = 2)
        try {
            runApi(gateway = hub) {
                val alice = registerToken("alice01")
                repeat(2) { assertEquals(200, post("/rooms", """{"game":"GOMOKU","seats":2}""", alice).status.value) }
                assertEquals(429, post("/rooms", """{"game":"GOMOKU","seats":2}""", alice).status.value)
            }
        } finally {
            hub.close()
        }
    }
}
