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
        /** For calls that wait on something slow behind the server (e.g. testing an AI model). */
        readTimeoutSeconds: Int? = null,
    ): JSONObject = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val builder = Request.Builder().url(ServerConfig.httpBase(app) + "/api/v1" + (if (path.startsWith("/")) path else "/$path"))
        if (auth) AccountStore.token(app)?.let { builder.header("Authorization", "Bearer $it") }
        val upper = method.uppercase()
        if (upper == "GET" || upper == "HEAD") builder.method(upper, null)
        else builder.method(upper, (body ?: JSONObject()).toString().toRequestBody(JSON))
        try {
            OnlineHttp.client(app).let { c ->
                readTimeoutSeconds?.let { c.newBuilder().readTimeout(it.toLong(), java.util.concurrent.TimeUnit.SECONDS).build() } ?: c
            }.newCall(builder.build()).execute().use { resp ->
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
            if (resp.isSuccessful) OnlineParsing.healthError(resp.body?.string().orEmpty())
            else "服务器返回 ${resp.code}，请确认地址指向弈叙服务器"
        }
    } catch (e: IOException) {
        if (OnlineParsing.isTlsFailure(e)) OnlineParsing.MSG_TLS else OnlineParsing.MSG_NETWORK
    }
}

/** Account calls on top of [OnlineApi]. */
internal object AccountApi {
    /** The portrait this phone and the account last agreed on; see [OnlineParsing.faceAction]. */
    private const val FACE_SYNCED = "avatarSynced"

    /**
     * Taking over an identity brings its portrait to this phone; joining as a new member leaves no agreed
     * portrait, so the watcher in KBoardApp uploads this phone's.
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

    /** The server only knows /join when it takes invite codes; an older or private server answers 404 there. */
    private fun needsPassword(e: OnlineException): OnlineException =
        if (e.status == 404 || e.status == 405) OnlineException("needs_password", OnlineParsing.MSG_NEEDS_PASSWORD, e.status) else e

    /** Joins with the server's invite code under [nickname] (unique on that server). */
    suspend fun join(context: Context, inviteCode: String, nickname: String): OnlineUser {
        val body = JSONObject().put("inviteCode", inviteCode.trim()).put("nickname", nickname.trim())
        val resp = try { OnlineApi.call(context, "POST", "/join", body, auth = false) } catch (e: OnlineException) { throw needsPassword(e) }
        return saveSession(context, resp, signIn = false)
    }

    /** Takes over the identity of an identity code (made on another phone); this phone then is that member. */
    suspend fun importIdentity(context: Context, identityCode: String): OnlineUser {
        val body = JSONObject().put("identityCode", identityCode.trim())
        val resp = try { OnlineApi.call(context, "POST", "/join", body, auth = false) } catch (e: OnlineException) { throw needsPassword(e) }
        return saveSession(context, resp, signIn = true)
    }

    /** The identity code to copy, or null when not signed in. It is the token: keep it like a password. */
    fun identityCode(context: Context): String? = AccountStore.token(context)

    /**
     * Leaves this identity on this phone only. The server is not told: the identity code stays valid, so
     * whoever saved it can still come back; the owner ends an identity with `remove-member`.
     */
    fun leave(context: Context) = AccountStore.clear(context)

    suspend fun refresh(context: Context): OnlineUser {
        val user = OnlineParsing.user(OnlineApi.call(context, "GET", "/me"))
        AccountStore.updateUser(context, user)
        // A portrait changed on another phone arrives here; a change made here goes up.
        return try { syncFace(context) ?: user } catch (_: OnlineException) { user }
    }

    suspend fun updateNickname(context: Context, nickname: String): OnlineUser {
        val user = OnlineParsing.user(OnlineApi.call(context, "POST", "/me", JSONObject().put("nickname", nickname.trim())))
        AccountStore.updateUser(context, user)
        return user
    }
}
