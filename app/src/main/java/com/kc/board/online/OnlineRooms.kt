package com.kc.board.online

import android.content.Context
import com.kc.board.net.ComputerPace
import com.kc.board.shared.table.TableGame
import org.json.JSONObject

/** A room the server hosts, as returned by `POST /rooms` and `GET /rooms/{code}`. */
internal data class OnlineRoom(val code: String, val instance: String, val game: TableGame, val seats: Int, val members: Int)

internal object OnlineRooms {
    /** [ai]: a server model id for the computer-filled seats (charged to this account), or null for the built-in computer. */
    suspend fun create(context: Context, game: TableGame, seats: Int, rules: String, fill: Boolean, pace: ComputerPace, ai: String? = null): OnlineRoom {
        val body = JSONObject().put("game", game.name).put("seats", seats).put("fill", fill).put("pace", pace.name)
        if (ai != null && fill) body.put("ai", ai)
        if (game.isDeal && rules.isNotEmpty()) body.put("rules", rules)
        return parse(OnlineApi.call(context, "POST", "/rooms", body))
    }

    suspend fun find(context: Context, code: String): OnlineRoom = parse(OnlineApi.call(context, "GET", "/rooms/$code"))

    private fun parse(json: JSONObject): OnlineRoom {
        val game = TableGame.entries.find { it.name == json.optString("game") }
            ?: throw OnlineException("bad_room", "这个房间的玩法需要更新弈叙才能加入")
        val code = json.optString("code")
        val instance = json.optString("instance")
        if (!code.matches(Regex("[0-9]{4}")) || !instance.matches(Regex("[a-f0-9]{14}")))
            throw OnlineException("bad_room", "服务器返回的房间信息无效")
        return OnlineRoom(code, instance, game, json.optInt("seats"), json.optInt("members"))
    }
}
