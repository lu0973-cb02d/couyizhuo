package com.kc.board.online

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

internal object OnlineApi {
    private val JSON = "application/json; charset=utf-8".toMediaType()

    /** Generic JSON call; [path] is relative to `/api/v1` (e.g. "/login"). Never logs bodies or tokens. */
    suspend fun call(
        context: Context,
        method: String,
        path: String,
        body: JSONObject? = null,
        auth: Boolean = true,
    ): JSONObject = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val builder = Request.Builder().url(ServerConfig.httpBase(app) + "/api/v1" + (if (path.startsWith("/")) path else "/$path"))
        if (auth) AccountStore.token(app)?.let { builder.header("Authorization", "Bearer $it") }
        val upper = method.uppercase()
        if (upper == "GET" || upper == "HEAD") builder.method(upper, null)
        else builder.method(upper, (body ?: JSONObject()).toString().toRequestBody(JSON))
        try {
            OnlineHttp.client(app).newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val json = runCatching { if (text.isBlank()) JSONObject() else JSONObject(text) }.getOrNull()
                if (resp.isSuccessful) return@withContext json ?: JSONObject()
                if (resp.code == 401 && auth) AccountStore.clear(app)
                throw OnlineParsing.failure(
                    resp.code,
                    json?.optString("error")?.takeIf { it.isNotEmpty() },
                    json?.optString("message")?.takeIf { it.isNotEmpty() },
                    authed = auth,
                )
            }
        } catch (e: OnlineException) {
            throw e
        } catch (e: IOException) {
            if (OnlineParsing.isTlsFailure(e)) throw OnlineException("tls", OnlineParsing.MSG_TLS, 0)
            throw OnlineException("network", OnlineParsing.MSG_NETWORK, 0)
        }
    }
}

/** Null when [server] answers /api/v1/health with its own trust settings, else a message for the player. */
internal suspend fun OnlineApi.check(server: ServerAddress): String? = withContext(Dispatchers.IO) {
    val request = Request.Builder().url("https://${server.label}/api/v1/health").build()
    try {
        OnlineHttp.build(server).newCall(request).execute().use { resp ->
            if (resp.isSuccessful) null else "服务器返回 ${resp.code}，请确认地址指向凑一桌服务器"
        }
    } catch (e: IOException) {
        if (OnlineParsing.isTlsFailure(e)) OnlineParsing.MSG_TLS else OnlineParsing.MSG_NETWORK
    }
}

/** Account calls on top of [OnlineApi]. */
internal object AccountApi {
    private fun credentials(username: String, password: String) =
        JSONObject().put("username", username.trim()).put("password", password)

    /** The portrait this phone and the account last agreed on; see [OnlineParsing.faceAction]. */
    private const val FACE_SYNCED = "avatarSynced"

    /**
     * Signing in brings the account's portrait to this phone; registering leaves no agreed portrait,
     * so the watcher in KBoardApp uploads this phone's.
     */
    private fun saveSession(context: Context, resp: JSONObject, signIn: Boolean): OnlineUser {
        val user = OnlineParsing.user(resp.getJSONObject("user"))
        // Before the session is visible, so the upload watcher already sees the adopted portrait.
        if (signIn) adoptFace(context, OnlineParsing.accountFace(user))
        else com.kc.board.ui.profilePrefs(context).edit().remove(FACE_SYNCED).apply()
        AccountStore.save(context, resp.getString("token"), resp.optLong("expiresAt", 0), user)
        return user
    }

    /**
     * Uses the account's portrait on this phone. A different photo also drops the local photo's edit
     * source; a preset keeps it, as choosing a preset in settings does, so the photo can be picked again.
     */
    private fun adoptFace(context: Context, face: String) {
        val prefs = com.kc.board.ui.profilePrefs(context)
        if (!com.kc.board.net.Avatars.valid(face)) return
        val local = prefs.getString("avatar", "p0") ?: "p0"
        if (local != face && face.startsWith('j')) runCatching { com.kc.board.ui.removeBackground(context, com.kc.board.ui.ImageSlot.AVATAR) }
        prefs.edit().putString("avatar", face).putString(FACE_SYNCED, face).apply()
    }

    /** Brings this phone and the signed-in account to the same portrait, whichever side changed. */
    suspend fun syncFace(context: Context): OnlineUser? {
        val user = AccountStore.user(context) ?: return null
        val prefs = com.kc.board.ui.profilePrefs(context)
        val local = prefs.getString("avatar", "p0") ?: "p0"
        val remote = OnlineParsing.accountFace(user)
        when (OnlineParsing.faceAction(local, remote, prefs.getString(FACE_SYNCED, null))) {
            OnlineParsing.FaceAction.NONE -> prefs.edit().putString(FACE_SYNCED, remote).apply()
            OnlineParsing.FaceAction.ADOPT -> adoptFace(context, remote)
            OnlineParsing.FaceAction.UPLOAD -> {
                val (preset, photo) = OnlineParsing.faceUpdate(local) ?: return user
                val body = JSONObject().put("photo", photo)
                if (preset != null) body.put("avatar", preset)
                val updated = OnlineParsing.user(OnlineApi.call(context, "POST", "/me", body))
                prefs.edit().putString(FACE_SYNCED, OnlineParsing.accountFace(updated)).apply()
                AccountStore.updateUser(context, updated)
                return updated
            }
        }
        return user
    }

    suspend fun login(context: Context, username: String, password: String): OnlineUser =
        saveSession(context, OnlineApi.call(context, "POST", "/login", credentials(username, password), auth = false), signIn = true)

    suspend fun register(
        context: Context, username: String, password: String, nickname: String, email: String, inviteCode: String,
    ): OnlineUser {
        val body = credentials(username, password)
        if (nickname.isNotBlank()) body.put("nickname", nickname.trim())
        if (email.isNotBlank()) body.put("email", email.trim())
        if (inviteCode.isNotBlank()) body.put("inviteCode", inviteCode.trim())
        return saveSession(context, OnlineApi.call(context, "POST", "/register", body, auth = false), signIn = false)
    }

    /** Best effort: the local session is cleared whatever the server says. */
    suspend fun logout(context: Context) {
        try {
            OnlineApi.call(context, "POST", "/logout", JSONObject())
        } catch (_: OnlineException) {
        } finally {
            AccountStore.clear(context)
        }
    }

    suspend fun refresh(context: Context): OnlineUser {
        val user = OnlineParsing.user(OnlineApi.call(context, "GET", "/me"))
        AccountStore.updateUser(context, user)
        // A portrait changed on another phone arrives here; a change made here goes up.
        return try { syncFace(context) ?: user } catch (_: OnlineException) { user }
    }

    /** An empty [email] removes the stored address. */
    suspend fun updateProfile(context: Context, nickname: String, email: String): OnlineUser {
        val body = JSONObject().put("nickname", nickname.trim()).put("email", email.trim())
        val user = OnlineParsing.user(OnlineApi.call(context, "POST", "/me", body))
        AccountStore.updateUser(context, user)
        return user
    }

    suspend fun changePassword(context: Context, old: String, new: String): String? =
        OnlineApi.call(context, "POST", "/password", JSONObject().put("oldPassword", old).put("newPassword", new))
            .optString("message").takeIf { it.isNotEmpty() }

    suspend fun forgot(context: Context, username: String): String? =
        OnlineApi.call(context, "POST", "/forgot", JSONObject().put("username", username.trim()), auth = false)
            .optString("message").takeIf { it.isNotEmpty() }

    suspend fun reset(context: Context, username: String, code: String, newPassword: String): String? =
        OnlineApi.call(
            context, "POST", "/reset",
            JSONObject().put("username", username.trim()).put("code", code.trim()).put("newPassword", newPassword),
            auth = false,
        ).optString("message").takeIf { it.isNotEmpty() }
}
