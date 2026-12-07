package com.kc.board.server

import com.kc.board.net.Request
import com.kc.board.net.RoomIdentity
import com.kc.board.net.RoomWire
import com.kc.board.net.Update
import com.kc.board.shared.party.LedgerOp
import com.kc.board.shared.party.PartyView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Capacity check against a running server (not part of the normal test run): set KBOARD_LOAD_URL to a
 * server started in plain mode, e.g. `KBOARD_LOAD_URL=http://127.0.0.1:8090`. KBOARD_LOAD_SECONDS sets the
 * length (default 180), KBOARD_LOAD_TABLES the number of tables (default 10).
 *
 * Per table: a Dou Dizhu room with computer fill where one player keeps joining, starting a deal and
 * leaving it to the computer (churn plus continuous computer play), two spectators who receive every
 * update, and a shared party ledger where three players bet every ~1.5 s and one collects every 10 s.
 */
class LoadTest {
    private val base = System.getenv("KBOARD_LOAD_URL").orEmpty()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    private val errors = ConcurrentLinkedQueue<String>()
    private val deals = AtomicInteger()
    private val noSeat = AtomicInteger()
    private val joinedRunning = AtomicInteger()
    private val startFailed = AtomicInteger()
    private val spectatorFrames = AtomicLong()
    private val spectatorBytes = AtomicLong()
    private val latencies = ConcurrentLinkedQueue<Long>()

    private fun note(e: String) { if (errors.size < 200) errors += e }

    private fun post(path: String, body: String, token: String? = null): Map<String, String> {
        val b = HttpRequest.newBuilder(URI("$base/api/v1$path")).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body))
        if (token != null) b.header("Authorization", "Bearer $token")
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        check(r.statusCode() in 200..299) { "$path -> ${r.statusCode()} ${r.body().take(200)}" }
        return Json.parseToJsonElement(r.body()).jsonObject.filterValues { it is kotlinx.serialization.json.JsonPrimitive }.mapValues { it.value.jsonPrimitive.content }
    }

    /** A blocking view of one WebSocket: frames land in a queue. */
    private inner class Socket(query: String, token: String) : WebSocket.Listener {
        val frames = LinkedBlockingQueue<ByteArray>()
        @Volatile var open = true
        private var partial = java.io.ByteArrayOutputStream()
        val ws: WebSocket = http.newWebSocketBuilder().header("Authorization", "Bearer $token").connectTimeout(Duration.ofSeconds(5))
            .buildAsync(URI(base.replaceFirst("http", "ws") + "/ws?$query"), this).get(10, TimeUnit.SECONDS)

        override fun onBinary(webSocket: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? {
            val bytes = ByteArray(data.remaining()).also(data::get)
            partial.write(bytes)
            if (last) { frames += partial.toByteArray(); partial = java.io.ByteArrayOutputStream() }
            webSocket.request(1)
            return null
        }
        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String?): CompletionStage<*>? { open = false; return null }
        override fun onError(webSocket: WebSocket?, error: Throwable?) { open = false }

        fun send(bytes: ByteArray) { ws.sendBinary(ByteBuffer.wrap(bytes), true).get(5, TimeUnit.SECONDS) }
        fun next(ms: Long): ByteArray? = frames.poll(ms, TimeUnit.MILLISECONDS)
        fun close() { runCatching { ws.sendClose(WebSocket.NORMAL_CLOSURE, "").get(2, TimeUnit.SECONDS) }; ws.abort(); open = false }

        fun update(ms: Long, match: (Update) -> Boolean): Update? {
            val end = System.currentTimeMillis() + ms
            while (true) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) return null
                val u = RoomWire.update(next(left) ?: return null) ?: continue
                if (match(u)) return u
            }
        }

        fun join(code: String, instance: String, watching: Boolean): Boolean {
            val ch = update(5000) { it is Update.Challenge } as? Update.Challenge ?: return false
            val id = RoomIdentity.create()
            send(RoomWire.encode(Request.Join(code, "x", "", watching, "p1", instance, id.publicKey, id.sign(code, instance, ch.nonce, ""))))
            return true
        }
    }

    private fun player(code: String, instance: String, token: String, until: Long) {
        while (System.currentTimeMillis() < until) {
            try {
                val s = Socket("room=$code", token)
                try {
                    if (!s.join(code, instance, false)) { note("player: no challenge"); continue }
                    val roster = s.update(5000) { it is Update.Roster } as? Update.Roster
                    if (roster == null || roster.state.mySeat < 0) { noSeat.incrementAndGet(); Thread.sleep(2000); continue }
                    // Seated into a running deal: hand it straight back to the computer.
                    if (s.update(1500) { it is Update.Deal } != null) { joinedRunning.incrementAndGet(); s.send(RoomWire.encode(Request.Leave)); Thread.sleep(300); continue }
                    s.send(RoomWire.encode(Request.Ready(true)))
                    s.update(3000) { u -> u is Update.Roster && u.state.members.any { it.seat == roster.state.mySeat && it.ready } }
                    s.send(RoomWire.encode(Request.Start))
                    if (s.update(5000) { it is Update.Deal } == null) startFailed.incrementAndGet()
                    else {
                        deals.incrementAndGet()
                        Thread.sleep(1500)
                        s.send(RoomWire.encode(Request.Leave))
                        Thread.sleep(300)
                    }
                } finally { s.close() }
                Thread.sleep(3000)
            } catch (e: Exception) { note("player: $e"); Thread.sleep(1000) }
        }
    }

    private fun spectator(code: String, instance: String, token: String, until: Long) {
        while (System.currentTimeMillis() < until) {
            try {
                val s = Socket("room=$code", token)
                try {
                    if (!s.join(code, instance, true)) { note("spectator: no challenge"); continue }
                    while (s.open && System.currentTimeMillis() < until) {
                        val f = s.next(500) ?: continue
                        spectatorFrames.incrementAndGet(); spectatorBytes.addAndGet(f.size.toLong())
                    }
                } finally { s.close() }
                if (System.currentTimeMillis() < until) note("spectator: socket closed")
            } catch (e: Exception) { note("spectator: $e"); Thread.sleep(1000) }
        }
    }

    private fun partyMember(code: String, token: String, collector: Boolean, until: Long) {
        try {
            val s = Socket("party=$code", token)
            var view: PartyView? = null
            fun drain(ms: Long, match: (PartyView) -> Boolean = { true }): PartyView? {
                val end = System.currentTimeMillis() + ms
                while (true) {
                    val left = end - System.currentTimeMillis()
                    if (left <= 0) return null
                    val text = (s.next(left) ?: return null).toString(Charsets.UTF_8)
                    if (text.startsWith("err\n")) note("party err: ${text.drop(4)}")
                    val v = PartyView.parse(text) ?: continue
                    view = v
                    if (match(v)) return v
                }
            }
            drain(5000) { it.me >= 0 } ?: run { note("party: never seated"); s.close(); return }
            var lastCollect = System.currentTimeMillis()
            while (System.currentTimeMillis() < until && s.open) {
                val v = view!!
                val me = v.ledger.player(v.me) ?: break
                if (collector && System.currentTimeMillis() - lastCollect > 10_000 && v.ledger.pot > 0) {
                    s.send(("op\n" + LedgerOp.Collect(listOf(v.me)).encode()).toByteArray()); lastCollect = System.currentTimeMillis()
                    drain(3000) { it.ledger.pot == 0 }
                } else if (me.balance > 0) {
                    val old = me.bet
                    val t0 = System.nanoTime()
                    s.send(("op\n" + LedgerOp.Bet(v.me, 1).encode()).toByteArray())
                    // Confirmed when my bet moves (up by mine, or to zero by someone's collect).
                    if (drain(5000) { it.ledger.player(it.me)!!.bet != old } != null) latencies += (System.nanoTime() - t0) / 1_000_000
                    else note("party: bet not confirmed in 5 s")
                }
                // Think for a moment between bets, still reading everyone else's updates.
                drain(1200L + (0..600).random()) { false }
            }
            s.close()
        } catch (e: Exception) { note("party: $e") }
    }

    @Test
    fun tablesUnderLoad() {
        if (base.isEmpty()) return
        val seconds = System.getenv("KBOARD_LOAD_SECONDS")?.toLongOrNull() ?: 180
        val tables = System.getenv("KBOARD_LOAD_TABLES")?.toIntOrNull() ?: 10
        val run = System.currentTimeMillis().toString(36).takeLast(5)
        val until = System.currentTimeMillis() + seconds * 1000
        val threads = mutableListOf<Thread>()
        repeat(tables) { t ->
            val tokens = (0 until 3).map { i -> post("/join", """{"inviteCode":"${System.getenv("KBOARD_LOAD_INVITE") ?: ""}","nickname":"压测${run}t${t}u$i"}""")["token"]!! }
            val room = post("/rooms", """{"game":"DOUDIZHU","seats":3,"fill":true,"pace":"FAST"}""", tokens[0])
            val party = post("/parties", """{"title":"压测$t","mode":"CHIPS","chips":100000}""", tokens[0])
            val code = room["code"]!!; val instance = room["instance"]!!
            threads += thread(name = "player$t") { player(code, instance, tokens[0], until) }
            threads += thread(name = "spec$t-1") { spectator(code, instance, tokens[1], until) }
            threads += thread(name = "spec$t-2") { spectator(code, instance, tokens[2], until) }
            tokens.forEachIndexed { i, tok -> threads += thread(name = "party$t-$i") { partyMember(party["code"]!!, tok, i == 0, until) } }
        }
        threads.forEach { it.join(seconds * 1000 + 30_000) }
        val sorted = latencies.sorted()
        fun pct(p: Double) = if (sorted.isEmpty()) -1 else sorted[((sorted.size - 1) * p).toInt()]
        val report = buildString {
            appendLine("LOAD tables=$tables seconds=$seconds")
            appendLine("LOAD deals started=${deals.get()} spectatorFrames=${spectatorFrames.get()} spectatorKB=${spectatorBytes.get() / 1024} joinedRunning=${joinedRunning.get()} noSeat=${noSeat.get()} startFailed=${startFailed.get()}")
            appendLine("LOAD party ops=${sorted.size} latency ms p50=${pct(0.5)} p95=${pct(0.95)} p99=${pct(0.99)} max=${sorted.lastOrNull()}")
            appendLine("LOAD errors=${errors.size}")
            errors.groupingBy { it.take(80) }.eachCount().entries.sortedByDescending { it.value }.take(10).forEach { appendLine("LOAD   ${it.value}× ${it.key}") }
        }
        println(report)
        java.io.File(System.getenv("KBOARD_LOAD_REPORT") ?: "build/load-report.txt").writeText(report)
        assertTrue(deals.get() >= tables, report)
        assertTrue(sorted.isNotEmpty() && pct(0.95) < 1000, report)
    }
}
