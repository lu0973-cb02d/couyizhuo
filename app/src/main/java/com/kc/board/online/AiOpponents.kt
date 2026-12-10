package com.kc.board.online

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.kc.board.shared.ai.*
import com.kc.board.shared.table.TableGame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A model configured on this phone: an OpenAI-compatible endpoint. Its key is kept apart, encrypted. */
internal data class LocalAiModel(
    val id: String,
    val name: String,
    val baseUrl: String,
    val model: String,
    val assist: AiAssist = AiAssist.TACTICS,
    val timeoutSeconds: Int = 40,
    val maxTokens: Int = 800,
    /** [com.kc.board.shared.ai.AiThinking] key; "" sends none. */
    val reasoningEffort: String = "",
)

/** A model offered by the signed-in server, with today's remaining decisions (-1 = no limit). */
internal data class ServerAiModel(val id: String, val name: String, val assist: AiAssist, val remaining: Int)

/** A server model as its AI administrator edits it; the key itself never comes back from the server. */
internal data class ServerAiAdminModel(
    val id: String,
    val name: String,
    val baseUrl: String,
    val model: String,
    val hasKey: Boolean = false,
    val assist: AiAssist = AiAssist.TACTICS,
    val dailyLimit: Int = 500,
    val timeoutSeconds: Int = 40,
    val maxTokens: Int = 800,
    /** False for models in the server's configuration file. */
    val editable: Boolean = true,
    val reasoningEffort: String = "",
)

/** Who plays the computer seats: [id] is "" for the built-in computer, "s:<id>" for a server model, "l:<id>" for a local one. */
internal data class AiBrain(val id: String, val name: String) {
    val builtIn: Boolean get() = id.isEmpty()
    companion object { val BUILT_IN = AiBrain("", "内置电脑") }
}

/** The outcome of asking a model: a move in the game's own encoding, or why the built-in computer must play. */
internal sealed interface AiAnswer {
    data class Move(val move: String, val say: String?) : AiAnswer
    data class Fallback(val reason: String) : AiAnswer
}

internal object AiOpponents {
    private const val PREFS = "kboard.ai"
    private const val ALIAS = "kboard.ai.keys"

    val supported = setOf(TableGame.XIANGQI) + DealQuestion.games

    // ---------------------------------------------------------------- local models

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun localModels(context: Context): List<LocalAiModel> {
        val array = runCatching { JSONArray(prefs(context).getString("models", "[]")) }.getOrElse { JSONArray() }
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            LocalAiModel(
                o.optString("id").ifEmpty { return@mapNotNull null }, o.optString("name"), o.optString("baseUrl"), o.optString("model"),
                AiAssist.of(o.optString("assist")), o.optInt("timeout", 40).coerceIn(5, 300), o.optInt("maxTokens", 800).coerceIn(16, 32000),
                com.kc.board.shared.ai.AiThinking.of(o.optString("reasoning")),
            )
        }
    }

    private fun saveModels(context: Context, models: List<LocalAiModel>) {
        val array = JSONArray()
        models.forEach { m ->
            array.put(JSONObject().put("id", m.id).put("name", m.name).put("baseUrl", m.baseUrl).put("model", m.model)
                .put("assist", m.assist.key).put("timeout", m.timeoutSeconds).put("maxTokens", m.maxTokens)
                .put("reasoning", m.reasoningEffort))
        }
        prefs(context).edit().putString("models", array.toString()).apply()
    }

    /** Problems with a configuration the player typed, or null when it can be saved. */
    fun check(name: String, baseUrl: String, model: String): String? = when {
        name.isBlank() -> "请填写名称"
        !baseUrl.trim().startsWith("https://") -> "接口地址需以 https:// 开头（例如 https://api.example.com/v1）"
        runCatching { java.net.URI(baseUrl.trim()).host }.getOrNull().isNullOrEmpty() -> "接口地址无效"
        model.isBlank() -> "请填写模型名"
        else -> null
    }

    /** Saves [model] (new when its id is blank); [key] null keeps the stored key, "" removes it. */
    fun saveLocal(context: Context, model: LocalAiModel, key: String?): LocalAiModel {
        val m = model.copy(id = model.id.ifEmpty { UUID.randomUUID().toString().take(8) }, name = model.name.trim(),
            baseUrl = model.baseUrl.trim().trimEnd('/'), model = model.model.trim())
        val old = localModels(context)
        saveModels(context, if (old.any { it.id == m.id }) old.map { if (it.id == m.id) m else it } else old + m)
        if (key != null) {
            if (key.isBlank()) prefs(context).edit().remove("key.${m.id}").apply()
            else prefs(context).edit().putString("key.${m.id}", encrypt(key.trim())).apply()
        }
        return m
    }

    fun deleteLocal(context: Context, id: String) {
        saveModels(context, localModels(context).filter { it.id != id })
        prefs(context).edit().remove("key.$id").apply()
    }

    fun hasKey(context: Context, id: String) = prefs(context).contains("key.$id")

    private fun key(context: Context, id: String): String? =
        prefs(context).getString("key.$id", null)?.let { runCatching { decrypt(it) }.getOrNull() }

    // Android Keystore: the AES key never leaves the secure hardware, so a copied preferences file is useless.
    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    private fun encrypt(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val sealed = cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(sealed, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes, 0, 12))
        }
        return String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }

    // ---------------------------------------------------------------- server models

    @Volatile var serverCache: List<ServerAiModel> = emptyList()
        private set
    /** Whether the signed-in account may manage the server's models (server.conf `ai.admins`). */
    @Volatile var serverAdmin: Boolean = false
        private set

    /** The signed-in server's models; empty when not signed in or the server offers none. */
    suspend fun serverModels(context: Context): List<ServerAiModel> {
        if (AccountStore.token(context) == null) return emptyList()
        val json = try { OnlineApi.call(context, "GET", "/ai/models") } catch (_: OnlineException) { return serverCache }
        serverAdmin = json.optBoolean("admin", false)
        val array = json.optJSONArray("models") ?: JSONArray()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i) }.map {
            ServerAiModel(it.optString("id"), it.optString("name"), AiAssist.of(it.optString("assist")), it.optInt("remaining", -1))
        }.also { serverCache = it }
    }

    // The administrator's calls throw OnlineException with the server's message (e.g. a field it refuses).

    private fun adminList(json: JSONObject): List<ServerAiAdminModel> {
        val array = json.optJSONArray("models") ?: JSONArray()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i) }.map {
            ServerAiAdminModel(
                it.optString("id"), it.optString("name"), it.optString("baseUrl"), it.optString("model"), it.optBoolean("hasKey"),
                AiAssist.of(it.optString("assist")), it.optInt("dailyLimit", 500), it.optInt("timeoutSeconds", 40),
                it.optInt("maxTokens", 800), it.optBoolean("editable", true),
                com.kc.board.shared.ai.AiThinking.of(it.optString("reasoningEffort")),
            )
        }
    }

    private fun adminForm(m: ServerAiAdminModel, key: String?) = JSONObject().apply {
        put("name", m.name.trim()); put("baseUrl", m.baseUrl.trim()); put("model", m.model.trim())
        key?.trim()?.takeIf { it.isNotEmpty() }?.let { put("key", it) }
        put("assist", m.assist.key); put("dailyLimit", m.dailyLimit); put("timeoutSeconds", m.timeoutSeconds); put("maxTokens", m.maxTokens)
        put("reasoningEffort", m.reasoningEffort)
    }

    suspend fun adminModels(context: Context): List<ServerAiAdminModel> =
        adminList(OnlineApi.call(context, "GET", "/ai/admin/models"))

    /** Adds ([ServerAiAdminModel.id] empty) or changes a server model; a blank [key] keeps the saved one. */
    suspend fun adminSave(context: Context, m: ServerAiAdminModel, key: String?): List<ServerAiAdminModel> =
        adminList(OnlineApi.call(context, "POST", if (m.id.isEmpty()) "/ai/admin/models" else "/ai/admin/models/${m.id}", adminForm(m, key)))

    suspend fun adminDelete(context: Context, id: String): List<ServerAiAdminModel> =
        adminList(OnlineApi.call(context, "POST", "/ai/admin/models/$id/delete"))

    /** The server asks the model about an opening position; returns (ok, what happened). */
    suspend fun adminTest(context: Context, m: ServerAiAdminModel, key: String?): Pair<Boolean, String> {
        val body = JSONObject().apply { if (m.id.isNotEmpty()) put("id", m.id); put("model", adminForm(m, key)) }
        val r = OnlineApi.call(context, "POST", "/ai/admin/test", body, readTimeoutSeconds = m.timeoutSeconds * 2 + 20)
        return r.optBoolean("ok") to r.optString("message")
    }

    /** Every model the player can pick right now, server ones first. */
    fun brains(context: Context, server: List<ServerAiModel>): List<AiBrain> =
        server.map { AiBrain("s:${it.id}", it.name) } + localModels(context).map { AiBrain("l:${it.id}", it.name) }

    // ---------------------------------------------------------------- deciding

    private val http by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).build() }
    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

    /**
     * Asks [brain] for [game]: [state] is the encoded xiangqi session or the seat's encoded deal view.
     * Never throws; every failure becomes a [AiAnswer.Fallback] with a short reason for the player.
     */
    suspend fun decide(context: Context, brain: AiBrain, game: TableGame, state: String): AiAnswer = withContext(Dispatchers.IO) {
        try {
            when {
                brain.id.startsWith("s:") -> viaServer(context, brain.id.substring(2), game, state)
                brain.id.startsWith("l:") -> {
                    val model = localModels(context).firstOrNull { it.id == brain.id.substring(2) }
                        ?: return@withContext AiAnswer.Fallback("找不到 AI 配置「${brain.name}」")
                    direct(context, model, game, state)
                }
                else -> AiAnswer.Fallback("未选择 AI")
            }
        } catch (e: OnlineException) {
            AiAnswer.Fallback(e.message ?: "无法连接服务器")
        } catch (e: Exception) {
            AiAnswer.Fallback("AI 调用失败")
        }
    }

    private suspend fun viaServer(context: Context, id: String, game: TableGame, state: String): AiAnswer {
        val json = OnlineApi.call(context, "POST", "/ai/move", JSONObject().put("model", id).put("game", game.name).put("state", state))
        val move = json.optString("move").takeIf { !json.optBoolean("fallback") && it.isNotEmpty() }
            ?: return AiAnswer.Fallback(json.optString("reason").ifEmpty { "AI 没有给出着法" })
        // JSONObject.optString turns a JSON null into the word "null": a model that said nothing is no remark.
        val say = if (json.isNull("say")) null else json.optString("say").trim().takeIf { it.isNotEmpty() && it != "null" }
        return AiAnswer.Move(move, say)
    }

    fun question(game: TableGame, state: String, assist: AiAssist): AiQuestion? = when (game) {
        TableGame.XIANGQI -> XiangqiQuestion.build(state, assist)
        in DealQuestion.games -> DealQuestion.build(game, state, assist)
        else -> null
    }

    private fun direct(context: Context, model: LocalAiModel, game: TableGame, state: String): AiAnswer {
        val question = question(game, state, model.assist) ?: return AiAnswer.Fallback("局面无法识别")
        question.obvious?.let { return AiAnswer.Move(it.move, null) }
        val key = key(context, model.id)
        val exchange = AiExchange(question)
        var messages = exchange.start()
        while (true) {
            val step = try {
                exchange.reply(complete(model, key, messages))
            } catch (e: java.io.IOException) {
                exchange.failed(aiFailure(e), timedOut = e is java.net.SocketTimeoutException || e is java.io.InterruptedIOException)
            }
            when (step) {
                is AiExchange.Step.Chosen -> return AiAnswer.Move(step.choice.option.move, step.choice.say)
                is AiExchange.Step.GiveUp -> return AiAnswer.Fallback(step.reason)
                is AiExchange.Step.Ask -> messages = step.messages
            }
        }
    }

    /** One OpenAI-compatible chat completion; the key goes only to the address the player configured. */
    fun complete(model: LocalAiModel, key: String?, messages: List<AiMessage>): String {
        val body = JSONObject().put("model", model.model).put("max_tokens", model.maxTokens).put("stream", false)
        if (model.reasoningEffort.isNotEmpty()) body.put("reasoning_effort", model.reasoningEffort)
            .put("messages", JSONArray().apply { messages.forEach { put(JSONObject().put("role", it.role).put("content", it.content)) } })
        val request = Request.Builder().url(model.baseUrl.trimEnd('/') + "/chat/completions")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .apply { if (!key.isNullOrEmpty()) header("Authorization", "Bearer $key") }
            .build()
        val client = http.newBuilder().callTimeout(model.timeoutSeconds.toLong(), TimeUnit.SECONDS).readTimeout(model.timeoutSeconds.toLong(), TimeUnit.SECONDS).build()
        client.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw java.io.IOException("接口返回 ${resp.code}")
            return runCatching {
                JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            }.getOrElse { throw java.io.IOException("接口回复格式不对") }
        }
    }

    /** A quick test of a configuration: asks a trivial question, returns null on success or what went wrong. */
    suspend fun test(context: Context, model: LocalAiModel, key: String?): String? = withContext(Dispatchers.IO) {
        val useKey = key?.takeIf { it.isNotBlank() }?.trim() ?: key(context, model.id)
        try {
            val reply = complete(model, useKey, listOf(
                AiMessage.system("只回复一行 JSON：{\"choice\": 选项编号}"),
                AiMessage.user("1. 红\n2. 蓝\n请选择 2。"),
            ))
            if (AiReply.parse(reply, 2) != null) null else "接口可用，但回复不是要求的格式：${reply.take(60)}"
        } catch (e: Exception) {
            aiFailure(e)
        }
    }
}

/** A network failure in words a player understands (the platform's messages are English and technical). */
internal fun aiFailure(e: Throwable): String = when (e) {
    is java.net.UnknownHostException -> "找不到这个接口地址（域名无法解析）"
    is java.io.InterruptedIOException -> "模型接口响应超时"
    is java.net.ConnectException -> "连不上模型接口"
    is javax.net.ssl.SSLException -> "接口的 HTTPS 证书校验失败"
    else -> e.message?.takeIf { m -> m.any { it.code > 0x2E80 } } ?: "模型接口调用失败"
}
