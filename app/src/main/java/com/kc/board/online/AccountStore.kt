package com.kc.board.online

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Token and signed-in user, in `kboard-account` (excluded from backups). The password is never stored. */
internal object AccountStore {
    private const val FILE = "kboard-account"
    private val flow = MutableStateFlow<OnlineUser?>(null)
    @Volatile private var loaded = false

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            flow.value = readUser(prefs(context))
            loaded = true
        }
    }

    private fun readUser(p: SharedPreferences): OnlineUser? {
        if (p.getString("token", null) == null || !p.contains("userId")) return null
        return OnlineUser(
            p.getLong("userId", 0), p.getString("username", "") ?: "", p.getString("nickname", "") ?: "",
            p.getInt("avatar", 0), p.getString("email", null), p.getString("photo", null),
        )
    }

    fun token(context: Context): String? = prefs(context).getString("token", null)

    fun user(context: Context): OnlineUser? {
        ensureLoaded(context)
        return flow.value
    }

    fun userFlow(context: Context): StateFlow<OnlineUser?> {
        ensureLoaded(context)
        return flow
    }

    fun save(context: Context, token: String, expiresAt: Long, user: OnlineUser) {
        prefs(context).edit()
            .putString("token", token).putLong("expiresAt", expiresAt)
            .putLong("userId", user.id).putString("username", user.username).putString("nickname", user.nickname)
            .putInt("avatar", user.avatar).putString("email", user.email).putString("photo", user.photo)
            .apply()
        loaded = true
        flow.value = user
    }

    /** Updates the cached profile (after /me) without touching the token. */
    fun updateUser(context: Context, user: OnlineUser) {
        val p = prefs(context)
        if (p.getString("token", null) == null) return
        p.edit().putLong("userId", user.id).putString("username", user.username).putString("nickname", user.nickname)
            .putInt("avatar", user.avatar).putString("email", user.email).putString("photo", user.photo).apply()
        loaded = true
        flow.value = user
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
        loaded = true
        flow.value = null
    }
}
