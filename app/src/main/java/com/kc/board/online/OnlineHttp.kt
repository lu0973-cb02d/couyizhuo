package com.kc.board.online

import android.content.Context
import com.kc.board.BuildConfig
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Where the (optional) internet server lives. Nothing is built in: the open-source build has no server, and
 * the player fills in one they or a friend deployed (server/deploy). A build can carry a default with
 * `-Pkboard.server=host:port -Pkboard.serverPin=<pin>`; once the player saves or clears the setting, that wins.
 *
 * Debug builds can point at a development server instead (`--plain` on the host machine, reached from the
 * emulator as 10.0.2.2:8080) through [devServer].
 */
internal object ServerConfig {
    private const val DEV_KEY = "online.devServer"
    private const val SERVER_KEY = "online.server"
    private const val PIN_KEY = "online.serverPin"
    /** Set once the player saved or cleared the server; from then on the build's default is ignored. */
    private const val CHOSEN_KEY = "online.serverChosen"

    /** Bumped on every change so screens can follow the setting. */
    val changes = MutableStateFlow(0)

    private fun prefs(context: Context) = context.getSharedPreferences("kboard.settings", Context.MODE_PRIVATE)

    fun builtIn(): ServerAddress? = ServerAddress.parse(BuildConfig.DEFAULT_SERVER, BuildConfig.DEFAULT_SERVER_PIN)

    /** The server internet play uses, or null when internet play is off. */
    fun server(context: Context): ServerAddress? {
        val prefs = prefs(context)
        if (!prefs.getBoolean(CHOSEN_KEY, false)) return builtIn()
        return ServerAddress.parse(prefs.getString(SERVER_KEY, null).orEmpty(), prefs.getString(PIN_KEY, null).orEmpty())
    }

    /** Null turns internet play off. A token from one server means nothing on another, so changing it signs out. */
    fun setServer(context: Context, server: ServerAddress?) {
        if (server == server(context) && prefs(context).getBoolean(CHOSEN_KEY, false)) return
        prefs(context).edit()
            .putBoolean(CHOSEN_KEY, true)
            .putString(SERVER_KEY, server?.label)
            .putString(PIN_KEY, server?.pin)
            .apply()
        AccountStore.clear(context)
        changes.value++
    }

    /** Debug only: "10.0.2.2:8080" style plain-HTTP server, or null for the configured one. */
    fun devServer(context: Context): String? =
        if (!BuildConfig.DEBUG) null
        else prefs(context).getString(DEV_KEY, null)?.takeIf { it.isNotBlank() }

    fun setDevServer(context: Context, value: String?) {
        if (!BuildConfig.DEBUG) return
        prefs(context).edit().putString(DEV_KEY, value).apply()
        changes.value++
    }

    fun configured(context: Context): Boolean = devServer(context) != null || server(context) != null

    private fun noServer() = OnlineException("no_server", OnlineParsing.MSG_NO_SERVER, 0)

    fun httpBase(context: Context): String =
        devServer(context)?.let { "http://$it" } ?: server(context)?.let { "https://${it.label}" } ?: throw noServer()

    fun wsBase(context: Context): String =
        devServer(context)?.let { "ws://$it" } ?: server(context)?.let { "wss://${it.label}" } ?: throw noServer()
}

/** Accepts exactly the certificates whose public key is pinned; the CA system plays no part. */
internal class PinnedTrustManager(private val pins: Set<String>) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("client certificates are not used")

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("empty chain")
        leaf.checkValidity()
        if (spkiPin(leaf) !in pins) throw CertificateException("server key does not match the pinned fingerprint")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    companion object {
        fun spkiPin(cert: X509Certificate): String =
            android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded), android.util.Base64.NO_WRAP)
    }
}

/** One shared OkHttp client for the API and the game WebSocket, rebuilt when the server setting changes. */
internal object OnlineHttp {
    @Volatile private var cached: Pair<String, OkHttpClient>? = null

    fun client(context: Context): OkHttpClient {
        val dev = ServerConfig.devServer(context)
        val server = if (dev == null) ServerConfig.server(context) else null
        val key = dev ?: server?.toString().orEmpty()
        cached?.let { (k, client) -> if (k == key) return client }
        return build(server).also { cached = key to it }
    }

    /** A client for [server] (null: plain defaults, as for the debug server). Also used to test a server before saving it. */
    fun build(server: ServerAddress?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            // The server pings every 20 s; this detects a dead connection from our side too.
            .pingInterval(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
        val pin = server?.pin
        if (pin != null) {
            val trust = PinnedTrustManager(setOf(pin))
            val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
            builder.sslSocketFactory(tls.socketFactory, trust)
            // The pinned key is the identity; the name must still be the one set so a redirect cannot go elsewhere.
            builder.hostnameVerifier(HostnameVerifier { host, _ -> host.equals(server.host, ignoreCase = true) })
        }
        // Without a pin, OkHttp's defaults apply: the system CA store and the usual host name check.
        return builder.build()
    }
}
