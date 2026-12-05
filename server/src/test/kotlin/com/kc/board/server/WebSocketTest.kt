package com.kc.board.server

import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WebSocketTest {
    private class RecordingGateway : Gateway {
        val events = CopyOnWriteArrayList<String>()
        val closed = CountDownLatch(1)
        override fun open(session: ClientSession) {
            events.add("open:${session.username}:${session.nickname}:${session.avatar}")
        }
        override fun binary(session: ClientSession, bytes: ByteArray) {
            events.add("bin:${bytes.size}")
            session.send(bytes)
        }
        override fun close(session: ClientSession) {
            events.add("close")
            closed.countDown()
        }
    }

    @Test
    fun unauthenticatedConnectionsAreRejected() = runApi {
        assertFailsWith<Exception> { client.webSocket("/ws") { } }
        assertFailsWith<Exception> {
            client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer not-a-token") }) { }
        }
        // Logged-out tokens do not work either.
        val t = registerToken("alice01")
        post("/logout", "{}", t)
        assertFailsWith<Exception> {
            client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) { }
        }
    }

    @Test
    fun authenticatedEchoAndGatewayLifecycle() {
        val gw = RecordingGateway()
        runApi(gateway = gw) {
            val t = registerToken("alice01", extra = ""","nickname":"艾丽丝"""")
            client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) {
                val payload = byteArrayOf(1, 2, 3, 4, 5)
                send(Frame.Binary(true, payload))
                val echoed = withTimeout(5000) { incoming.receive() }
                assertContentEquals(payload, echoed.readBytes())
                close()
            }
            assertTrue(gw.closed.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("open:alice01:艾丽丝:0", "bin:5", "close"), gw.events.toList())
        }
    }

    @Test
    fun echoGatewayEchoes() = runApi {
        val t = registerToken("alice01")
        client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) {
            send(Frame.Binary(true, "hello".toByteArray()))
            assertEquals("hello", String(withTimeout(5000) { incoming.receive() }.readBytes()))
        }
    }

    @Test
    fun oversizedFrameIsRejected() {
        val gw = RecordingGateway()
        runApi(gateway = gw) {
            val t = registerToken("alice01")
            client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) {
                send(Frame.Binary(true, ByteArray(100 * 1024)))
                val reason = withTimeout(5000) { closeReason.await() }
                assertEquals(CloseReason.Codes.TOO_BIG.code, reason?.code)
            }
            assertTrue(gw.closed.await(5, TimeUnit.SECONDS))
            assertTrue(gw.events.none { it.startsWith("bin:") })
        }
    }

    @Test
    fun frameJustUnderLimitIsAccepted() = runApi {
        val t = registerToken("alice01")
        client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) {
            send(Frame.Binary(true, ByteArray(60 * 1024)))
            assertEquals(60 * 1024, withTimeout(5000) { incoming.receive() }.readBytes().size)
        }
    }

    @Test
    fun textFramesAreRefused() = runApi {
        val t = registerToken("alice01")
        client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) {
            send(Frame.Text("hi"))
            val reason = withTimeout(5000) { closeReason.await() }
            assertEquals(CloseReason.Codes.CANNOT_ACCEPT.code, reason?.code)
        }
    }

    @Test
    fun messageRateLimitClosesTheConnection() = runApi(
        settings = testSettings(ws = WsSettings(msgBurst = 5, msgPerSecond = 0.001)),
    ) {
        val t = registerToken("alice01")
        client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) {
            repeat(20) { runCatching { send(Frame.Binary(true, byteArrayOf(1))) } }
            val reason = withTimeout(5000) { closeReason.await() }
            assertEquals(CloseReason.Codes.VIOLATED_POLICY.code, reason?.code)
        }
    }

    @Test
    fun idleConnectionsAreClosed() = runApi(
        settings = testSettings(ws = WsSettings(idleSeconds = 1)),
    ) {
        val t = registerToken("alice01")
        client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) {
            val reason = withTimeout(8000) { closeReason.await() }
            assertEquals(CloseReason.Codes.GOING_AWAY.code, reason?.code)
        }
    }

    @Test
    fun quietConnectionsThatSpokeStayOpen() = runApi(
        settings = testSettings(ws = WsSettings(idleSeconds = 1)),
    ) {
        val t = registerToken("alice01")
        client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) {
            send(Frame.Binary(true, byteArrayOf(1, 2, 3, 4)))
            // A spectator or an open ledger may say nothing for minutes; only the first message is due.
            val closed = kotlinx.coroutines.withTimeoutOrNull(3000) { closeReason.await() }
            assertEquals(null, closed)
        }
    }

    @Test
    fun perUserCapClosesTheOldestConnection() = runApi(
        settings = testSettings(ws = WsSettings(maxPerUser = 1)),
    ) {
        val t = registerToken("alice01")
        client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) {
            val first = this
            Thread.sleep(300) // let the first connection register on the server
            client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) {
                val reason = withTimeout(5000) { first.closeReason.await() }
                assertEquals("账号在别处登录", reason?.message)
                send(Frame.Binary(true, byteArrayOf(9)))
                assertEquals(1, withTimeout(5000) { incoming.receive() }.readBytes().size)
            }
        }
    }

    @Test
    fun queuedFramesAreDeliveredBeforeAServerSideClose() {
        val gw = object : Gateway {
            override fun open(session: ClientSession) {
                session.send(byteArrayOf(1))
                session.send(byteArrayOf(2))
                session.close("bye")
            }
            override fun binary(session: ClientSession, bytes: ByteArray) {}
            override fun close(session: ClientSession) {}
        }
        runApi(gateway = gw) {
            val t = registerToken("alice01")
            client.webSocket("/ws", request = { header(HttpHeaders.Authorization, "Bearer $t") }) {
                assertEquals(1, withTimeout(5000) { incoming.receive() }.readBytes()[0].toInt())
                assertEquals(2, withTimeout(5000) { incoming.receive() }.readBytes()[0].toInt())
                assertEquals("bye", withTimeout(5000) { closeReason.await() }?.message)
            }
        }
    }
}
