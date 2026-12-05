package com.kc.board.server

/**
 * One authenticated WebSocket connection, as seen by game/room code.
 * Implementations are thread safe; [send] and [close] never block.
 */
interface ClientSession {
    val userId: Long
    val username: String
    val nickname: String
    val avatar: Int

    /** Free slot for the gateway implementation (e.g. the player's room state). */
    var attachment: Any?

    /** Queues a binary frame. If the client is too slow and the queue is full, the connection is closed. */
    fun send(bytes: ByteArray)

    /** Closes the connection with a short human readable reason (truncated to fit a close frame). */
    fun close(reason: String)
}

/**
 * Entry point for everything that talks over WebSocket (rooms, games).
 *
 * Threading: for one session, [open], [binary] and [close] are called sequentially and in that order
 * ([close] exactly once, even when [open] threw). Different sessions run concurrently, so shared state
 * must be synchronized. Implementations must not block for long; an exception thrown from [open] or
 * [binary] closes that connection.
 */
interface Gateway {
    fun open(session: ClientSession)
    fun binary(session: ClientSession, bytes: ByteArray)
    fun close(session: ClientSession)
}

/** Sends every binary frame straight back. Useful for connectivity tests. */
class EchoGateway : Gateway {
    override fun open(session: ClientSession) {}
    override fun binary(session: ClientSession, bytes: ByteArray) = session.send(bytes)
    override fun close(session: ClientSession) {}
}
