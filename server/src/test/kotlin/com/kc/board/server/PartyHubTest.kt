package com.kc.board.server

import com.kc.board.shared.party.LedgerOp
import com.kc.board.shared.party.PartyLedger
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

class PartyHubTest {
    private class State(val revision: Int, val me: Int, val creator: Boolean, val canUndo: Boolean, val title: String, val ledger: PartyLedger)

    private sealed interface Msg
    private data class StateMsg(val s: State) : Msg
    private data class ErrMsg(val text: String) : Msg

    private suspend fun DefaultClientWebSocketSession.next(): Msg = withTimeout(8000) {
        while (true) {
            val f = incoming.receive()
            if (f !is Frame.Binary) continue
            val lines = f.readBytes().toString(Charsets.UTF_8).split('\n', limit = 9)
            when (lines[0]) {
                "state" -> return@withTimeout StateMsg(State(lines[1].toInt(), lines[2].toInt(), lines[3] == "1", lines[6] == "1", lines[7],
                    checkNotNull(PartyLedger.decode(lines[8]))))
                "err", "closed" -> return@withTimeout ErrMsg(lines[1])
            }
        }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }

    private suspend fun DefaultClientWebSocketSession.state(match: (State) -> Boolean = { true }): State {
        while (true) { val m = next(); if (m is StateMsg && match(m.s)) return m.s }
    }

    private suspend fun DefaultClientWebSocketSession.err(): String {
        while (true) { val m = next(); if (m is ErrMsg) return m.text }
    }

    private suspend fun DefaultClientWebSocketSession.op(op: LedgerOp) = send(Frame.Binary(true, ("op\n" + op.encode()).toByteArray()))

    @Test
    fun friendsShareOneLedgerWithOwnershipRules() {
        val env = java.nio.file.Files.createTempFile("kb-party", ".db").toFile().also { it.deleteOnExit() }
        val db = Database(env.path)
        val parties = PartyHub(db, cleaner = null)
        val hub = RoutingGateway(RoomHub(), parties)
        try {
            runApi(gateway = hub) {
                val alice = registerToken("alice01", extra = ""","nickname":"艾丽丝"""")
                val bob = registerToken("bobby01", extra = ""","nickname":"鲍勃"""")
                val r = post("/parties", """{"title":"周五局","mode":"CHIPS","chips":500}""", alice)
                assertEquals(200, r.status.value)
                val code = json(r)["code"]!!.jsonPrimitive.content
                assertEquals("周五局", json(get("/parties/$code", bob))["title"]!!.jsonPrimitive.content)

                val aliceIn = CompletableDeferred<Unit>()
                val bobIn = CompletableDeferred<Int>()
                val bobBet = CompletableDeferred<Unit>()
                coroutineScope {
                    launch {
                        client.webSocket("/ws?party=$code", request = { header(HttpHeaders.Authorization, "Bearer $alice") }) {
                            val first = state()
                            assertTrue(first.creator)
                            assertEquals(listOf("艾丽丝"), first.ledger.playerList.map { it.name })
                            aliceIn.complete(Unit)
                            val bobId = bobIn.await()
                            state { it.ledger.playerList.size == 2 }
                            // Alice cannot bet with Bob's chips.
                            op(LedgerOp.Bet(bobId, 50))
                            assertTrue(err().contains("自己"))
                            op(LedgerOp.Bet(first.me, 100))
                            state { s -> s.ledger.player(first.me)!!.bet == 100 }
                            bobBet.await()
                            val pot = state { it.ledger.pot == 300 }
                            assertEquals(300, pot.ledger.pot)
                            op(LedgerOp.Collect(listOf(first.me)))
                            val after = state { it.ledger.pot == 0 }
                            assertEquals(700, after.ledger.player(first.me)!!.balance)
                            // The creator may take back anyone's step, including her own.
                            assertTrue(after.canUndo)
                            send(Frame.Binary(true, "undo".toByteArray()))
                            assertEquals(300, state { it.ledger.pot == 300 }.ledger.pot)
                        }
                    }
                    launch {
                        aliceIn.await()
                        client.webSocket("/ws?party=$code", request = { header(HttpHeaders.Authorization, "Bearer $bob") }) {
                            val mine = state { it.me >= 0 }
                            assertEquals("鲍勃", mine.ledger.player(mine.me)!!.name)
                            assertTrue(!mine.creator)
                            bobIn.complete(mine.me)
                            state { it.ledger.pot == 100 }
                            op(LedgerOp.Bet(mine.me, 200))
                            val bet = state { it.ledger.pot == 300 }
                            assertTrue(bet.canUndo)
                            bobBet.complete(Unit)
                            // Alice collected: the latest step is hers, so Bob may not undo it.
                            state { it.ledger.pot == 0 }
                            send(Frame.Binary(true, "undo".toByteArray()))
                            assertTrue(err().contains("自己"))
                            state { it.ledger.pot == 300 }
                        }
                    }
                }
            }
            // Saved after every change: a restarted server still has the ledger.
            val reloaded = PartyHub(db, cleaner = null)
            assertEquals(1, reloaded.count())
        } finally {
            parties.close()
            db.close()
        }
    }

    /** Collects `face` messages until [count] distinct players are known. */
    private suspend fun DefaultClientWebSocketSession.faces(count: Int): Map<Int, String> = withTimeout(8000) {
        val seen = HashMap<Int, String>()
        while (seen.size < count) {
            val f = incoming.receive()
            if (f !is Frame.Binary) continue
            val text = f.readBytes().toString(Charsets.UTF_8)
            com.kc.board.shared.party.PartyTable.parseFace(text)?.let { seen[it.first] = it.second }
        }
        seen
    }

    @Test
    fun accountPortraitsReachEveryone() {
        val env = java.nio.file.Files.createTempFile("kb-faces", ".db").toFile().also { it.deleteOnExit() }
        val db = Database(env.path)
        val hub = RoutingGateway(RoomHub(), PartyHub(db, cleaner = null))
        try {
            runApi(gateway = hub, db = db) {
                val alice = registerToken("alice03")
                val bob = registerToken("bobby03")
                val photo = testPhoto()
                assertEquals(200, post("/me", "{\"photo\":\"$photo\"}", alice).status.value)
                assertEquals(200, post("/me", """{"avatar":5}""", bob).status.value)
                val code = json(post("/parties", """{"title":"","mode":"CHIPS","chips":500}""", alice))["code"]!!.jsonPrimitive.content
                val aliceIn = CompletableDeferred<Unit>()
                coroutineScope {
                    launch {
                        client.webSocket("/ws?party=$code", request = { header(HttpHeaders.Authorization, "Bearer $alice") }) {
                            assertEquals(mapOf(1 to photo), faces(1))
                            aliceIn.complete(Unit)
                            // Bob's preset arrives when he joins, and his new one when he changes it.
                            assertEquals(mapOf(2 to "p5"), faces(1))
                            assertEquals(mapOf(2 to "p6"), faces(1))
                        }
                    }
                    aliceIn.await()
                    client.webSocket("/ws?party=$code", request = { header(HttpHeaders.Authorization, "Bearer $bob") }) {
                        val seen = faces(2)
                        assertEquals(photo, seen[1])
                        assertEquals("p5", seen[2])
                        assertEquals(200, post("/me", """{"avatar":6}""", bob).status.value)
                        assertEquals(mapOf(2 to "p6"), faces(1))
                    }
                }
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun unknownLedgerIsClosedAndIdleOnesAreSwept() {
        val file = java.nio.file.Files.createTempFile("kb-party", ".db").toFile().also { it.deleteOnExit() }
        val db = Database(file.path)
        var now = 1_000_000L
        val parties = PartyHub(db, clock = { now }, cleaner = null)
        try {
            runApi(gateway = RoutingGateway(RoomHub(), parties)) {
                val alice = registerToken("alice01")
                client.webSocket("/ws?party=1234", request = { header(HttpHeaders.Authorization, "Bearer $alice") }) {
                    assertTrue(err().contains("不存在"))
                }
                assertEquals(400, post("/parties", """{"mode":"DICE"}""", alice).status.value)
                assertEquals(200, post("/parties", """{"mode":"POINTS"}""", alice).status.value)
            }
            assertEquals(1, parties.count())
            now += 25 * 3600_000L
            parties.sweep()
            assertEquals(0, parties.count())
            assertNotNull(db)
        } finally {
            parties.close()
            db.close()
        }
    }
}
