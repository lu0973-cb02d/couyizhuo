package com.kc.board.net

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.kc.board.online.OnlineHttp
import com.kc.board.online.ServerConfig
import com.kc.board.shared.table.TableGame
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import javax.net.ssl.SSLException

/**
 * Internet rooms: the KBoard server hosts the room and this phone is an ordinary guest. The bytes on the
 * WebSocket are exactly what a nearby host would send, so [RoomController] treats this like any other
 * transport. Rooms are created and looked up over HTTP (see the online package), never discovered.
 */
internal class InternetTransport(
    private val context: Context,
    private val events: NearbyEvents,
    /** `room` for game rooms, `party` for shared party ledgers. */
    private val kind: String = "room",
    private val token: () -> String?,
) : RoomTransport {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var socket: WebSocket? = null

    private inner class Link(val ws: WebSocket) : FlushingLink {
        override fun send(bytes: ByteArray) { ws.send(bytes.toByteString()) }
        override fun close() { ws.cancel() }
        // OkHttp sends the close frame only after everything already queued.
        override fun closeAfterFlush() { ws.close(1000, null) }
    }

    override fun discover() = events.failure("互联网房间请输入房间码加入")

    override fun host(code: String, game: TableGame, instance: String, party: Boolean) = events.failure("互联网房间由服务器创建")

    override fun connect(code: String, instance: String) {
        val bearer = token()
        if (bearer.isNullOrEmpty()) { events.failure("请先加入服务器（设置 › 联机服务器）"); return }
        val base = try { ServerConfig.wsBase(context) } catch (e: com.kc.board.online.OnlineException) {
            events.failure(e.message.orEmpty()); return
        }
        val request = Request.Builder()
            .url(base + "/ws?$kind=" + code)
            .header("Authorization", "Bearer $bearer")
            .build()
        var link: Link? = null
        socket = OnlineHttp.client(context).newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val opened = Link(webSocket).also { link = it }
                post { events.opened(opened) }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val target = link ?: return
                val frame = bytes.toByteArray()
                post { events.received(target, frame) }
            }
            override fun onMessage(webSocket: WebSocket, text: String) = webSocket.cancel()
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                link?.let { target -> post { events.closed(target) } }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val target = link
                if (target != null) { post { events.closed(target) }; return }
                val message = when {
                    response?.code == 401 -> "这个身份已失效（可能已被服务器主人移出），请重新加入服务器"
                    response?.code == 503 -> "服务器繁忙，请稍后再试"
                    t is SSLException -> com.kc.board.online.OnlineParsing.MSG_TLS
                    else -> com.kc.board.online.OnlineParsing.MSG_NETWORK
                }
                post { events.failure(message) }
            }
        })
    }

    override fun close() {
        closed = true
        socket?.close(1000, null)
        socket = null
    }

    private fun post(block: () -> Unit) = main.post { if (!closed) block() }
}
