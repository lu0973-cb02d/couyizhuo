package com.kc.board.server

import com.kc.board.shared.ai.*
import com.kc.board.shared.table.TableGame
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** One configured model (server.conf `ai.<id>.*`). The key never leaves the server. */
data class AiModelSettings(
    val id: String,
    val name: String,
    val baseUrl: String,
    val model: String,
    val key: String?,
    val assist: AiAssist = AiAssist.TACTICS,
    /** Decisions per account per day; 0 = no limit. */
    val dailyLimit: Int = 500,
    val timeoutSeconds: Int = 40,
    val temperature: Double? = null,
    val maxTokens: Int = 800,
    /** [AiThinking] key; "" leaves the thinking effort to the provider. */
    val reasoningEffort: String = "",
) {
    override fun toString() = "AiModelSettings($id, $name, $model)"
}

data class AiSettings(
    val models: List<AiModelSettings> = emptyList(),
    /** Model calls in flight at once across the server. */
    val maxConcurrent: Int = 4,
    /** Accounts (usernames, any case) that may add, change and remove models from the app (`ai.admins`). */
    val admins: Set<String> = emptySet(),
    /** Secret that seals the keys administrators enter (`ai.secret_file`); blank = beside the database. */
    val secretFile: String = "",
)

/** Sends one chat completion; returns the assistant's text or throws. */
fun interface AiTransport {
    suspend fun complete(model: AiModelSettings, messages: List<AiMessage>): String
}

/** OpenAI-compatible `POST {base_url}/chat/completions`. */
class OpenAiTransport(private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) : AiTransport {
    override suspend fun complete(model: AiModelSettings, messages: List<AiMessage>): String {
        val body = buildJsonObject {
            put("model", model.model)
            putJsonArray("messages") {
                for (m in messages) addJsonObject { put("role", m.role); put("content", m.content) }
            }
            model.temperature?.let { put("temperature", it) }
            put("max_tokens", model.maxTokens)
            if (model.reasoningEffort.isNotEmpty()) put("reasoning_effort", model.reasoningEffort)
            put("stream", false)
        }
        val request = HttpRequest.newBuilder(URI.create(model.baseUrl.trimEnd('/') + "/chat/completions"))
            .timeout(Duration.ofSeconds(model.timeoutSeconds.toLong()))
            .header("Content-Type", "application/json")
            .apply { model.key?.let { header("Authorization", "Bearer $it") } }
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()
        val response = client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
        if (response.statusCode() !in 200..299) throw java.io.IOException("模型接口返回 ${response.statusCode()}")
        val json = Json.parseToJsonElement(response.body()).jsonObject
        return json["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")
            ?.jsonPrimitive?.contentOrNull ?: throw java.io.IOException("模型回复格式不对")
    }
}

@Serializable data class AiModelDto(val id: String, val name: String, val assist: String, val games: List<String>, val remaining: Int)
@Serializable data class AiModelsResp(val models: List<AiModelDto>, val admin: Boolean = false)
@Serializable data class AiMoveReq(val model: String = "", val game: String = "", val state: String = "")
@Serializable data class AiMoveResp(val move: String? = null, val say: String? = null, val fallback: Boolean = false, val reason: String? = null)

/**
 * The model opponents this server offers. Players never send prompts: they send a game and its position, the
 * question is built here from the shared code, so the configured keys cannot be used as a general chat service.
 * Each account has a daily number of decisions per model (in memory; a restart starts the day afresh).
 */
class AiService(
    private val settings: AiSettings,
    private val transport: AiTransport = OpenAiTransport(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** Models administrators add from the app; null = only the configuration file's. */
    private val store: AiModelStore? = null,
) {
    private val log = LoggerFactory.getLogger("ai")
    private val gate = Semaphore(settings.maxConcurrent.coerceAtLeast(1))
    private val used = ConcurrentHashMap<String, AtomicInteger>()
    private var usedDay = ""

    @Volatile private var stored: List<AiModelSettings> = try {
        store?.load().orEmpty()
    } catch (e: Exception) {
        log.error("cannot load the saved AI models", e)
        emptyList()
    }

    /** The configuration file's models first, then the ones administrators added. Changes apply at once. */
    val models: List<AiModelSettings> get() = settings.models + stored
    val enabled: Boolean get() = models.isNotEmpty()
    fun model(id: String): AiModelSettings? = models.firstOrNull { it.id == id }
    fun isAdmin(username: String): Boolean = store != null && settings.admins.any { it.equals(username, ignoreCase = true) }

    private fun day(): String = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate().toString()

    @Synchronized private fun counter(userId: Long, model: String): AtomicInteger {
        val today = day()
        if (today != usedDay) { used.clear(); usedDay = today }
        return used.getOrPut("$userId/$model") { AtomicInteger() }
    }

    fun remaining(userId: Long, model: AiModelSettings): Int =
        if (model.dailyLimit <= 0) -1 else (model.dailyLimit - counter(userId, model.id).get()).coerceAtLeast(0)

    fun list(userId: Long, admin: Boolean = false) = AiModelsResp(models.map { m ->
        AiModelDto(m.id, m.name, m.assist.key, GAMES.map { it.name }, remaining(userId, m))
    }, admin)

    // ---- administration (callers check isAdmin) ----------------------------------------------

    fun adminList() = AiAdminResp(models.map { m ->
        AiAdminModelDto(m.id, m.name, m.baseUrl, m.model, m.key != null, m.assist.key, m.dailyLimit, m.timeoutSeconds,
            m.temperature, m.maxTokens, editable = settings.models.none { it.id == m.id }, reasoningEffort = m.reasoningEffort)
    })

    /** Adds a model ([id] null) or changes a saved one; the new list is live for every table at once. */
    @Synchronized fun save(id: String?, request: AiAdminModelReq, by: Long): AiAdminResp {
        val store = store ?: throw badAiModel("这台服务器没有开启 AI 模型管理")
        if (id != null && settings.models.any { it.id == id }) throw badAiModel("这个模型写在服务器配置文件里，只能改配置文件")
        val previous = id?.let { i -> stored.firstOrNull { it.id == i } ?: throw ApiException(io.ktor.http.HttpStatusCode.NotFound, "not_found", "没有这个模型") }
        if (previous == null && stored.size >= MAX_STORED) throw badAiModel("最多添加 $MAX_STORED 个模型")
        val newId = id ?: generateSequence { "m" + java.util.UUID.randomUUID().toString().take(6) }.first { c -> models.none { it.id == c } }
        val model = request.toSettings(newId, previous?.key)
        val position = previous?.let { stored.indexOf(it) } ?: stored.size
        store.save(model, position, by, clock())
        stored = store.load()
        log.info("ai model {} {} by user {}: {} {} (key {})", newId, if (previous == null) "added" else "changed", by, model.name,
            model.model, when { model.key == previous?.key -> "unchanged"; model.key == null -> "removed"; else -> "set" })
        return adminList()
    }

    @Synchronized fun delete(id: String, by: Long): AiAdminResp {
        val store = store ?: throw badAiModel("这台服务器没有开启 AI 模型管理")
        if (settings.models.any { it.id == id }) throw badAiModel("这个模型写在服务器配置文件里，只能改配置文件")
        if (!store.delete(id)) throw ApiException(io.ktor.http.HttpStatusCode.NotFound, "not_found", "没有这个模型")
        stored = store.load()
        log.info("ai model {} removed by user {}", id, by)
        return adminList()
    }

    /** Asks the model about the opening position exactly as a game would, so a working test means a working opponent. */
    suspend fun test(request: AiAdminTestReq): AiAdminTestResp {
        val previous = request.id?.let { model(it) }
        val model = request.model.toSettings(request.id ?: "test", previous?.key)
        val question = XiangqiQuestion.buildFor(com.kc.board.shared.games.chess.ChineseChessGame(), model.assist)
            ?: return AiAdminTestResp(false, "无法生成测试局面")
        val started = clock()
        val outcome = decide(model, question)
        val millis = clock() - started
        return when (outcome) {
            is AiExchange.Step.Chosen -> AiAdminTestResp(true, "连接正常：模型在开局选了「${outcome.choice.option.label.substringBefore("；")}」" +
                (outcome.choice.say?.let { "，说「$it」" } ?: ""), millis)
            is AiExchange.Step.GiveUp -> AiAdminTestResp(false, outcome.reason, millis)
            is AiExchange.Step.Ask -> AiAdminTestResp(false, "模型没有回答", millis)
        }
    }

    /** A decision for [userId]'s table; obvious positions cost nothing and never reach the model. */
    suspend fun move(userId: Long, request: AiMoveReq): AiMoveResp {
        val model = model(request.model) ?: return AiMoveResp(fallback = true, reason = "没有这个模型")
        val game = TableGame.entries.firstOrNull { it.name == request.game }?.takeIf { it in GAMES }
            ?: return AiMoveResp(fallback = true, reason = "这个游戏不支持 AI 对手")
        val question = question(game, request.state, model.assist) ?: return AiMoveResp(fallback = true, reason = "局面无法识别")
        question.obvious?.let { return AiMoveResp(move = it.move) }
        val count = counter(userId, model.id)
        if (model.dailyLimit > 0 && count.incrementAndGet() > model.dailyLimit) {
            count.decrementAndGet()
            return AiMoveResp(fallback = true, reason = "今天的 AI 次数已用完")
        }
        val started = clock()
        val outcome = decide(model, question)
        log.info("ai move user={} model={} game={} took={}ms result={}", userId, model.id, game, clock() - started,
            if (outcome is AiExchange.Step.Chosen) "chosen" else (outcome as AiExchange.Step.GiveUp).reason)
        return when (outcome) {
            is AiExchange.Step.Chosen -> AiMoveResp(move = outcome.choice.option.move, say = outcome.choice.say)
            is AiExchange.Step.GiveUp -> AiMoveResp(fallback = true, reason = outcome.reason)
            is AiExchange.Step.Ask -> AiMoveResp(fallback = true, reason = "模型没有回答")
        }
    }

    /** Runs one question to a choice or a give-up: at most two calls (one retry). */
    suspend fun decide(model: AiModelSettings, question: AiQuestion): AiExchange.Step {
        val exchange = AiExchange(question)
        var messages = exchange.start()
        while (true) {
            val reply = try {
                gate.withPermit {
                    withTimeoutOrNull(model.timeoutSeconds * 1000L + 2000) { transport.complete(model, messages) }
                } ?: throw java.io.IOException("模型响应超时")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                val timedOut = e is java.net.http.HttpTimeoutException || e is java.net.SocketTimeoutException || e.message == "模型响应超时"
                when (val next = exchange.failed(aiFailure(e), timedOut)) {
                    is AiExchange.Step.Ask -> { messages = next.messages; continue }
                    else -> return next
                }
            }
            when (val next = exchange.reply(reply)) {
                is AiExchange.Step.Ask -> messages = next.messages
                else -> return next
            }
        }
    }

    companion object {
        const val MAX_STORED = 12
        val GAMES = listOf(TableGame.XIANGQI) + DealQuestion.games

        fun question(game: TableGame, state: String, assist: AiAssist): AiQuestion? = when (game) {
            TableGame.XIANGQI -> XiangqiQuestion.build(state, assist)
            in DealQuestion.games -> DealQuestion.build(game, state, assist)
            else -> null
        }
    }
}

/** A network failure in words a player understands (the platform's messages are English and technical). */
internal fun aiFailure(e: Throwable): String = when (e) {
    is java.net.UnknownHostException -> "找不到这个接口地址（域名无法解析）"
    is java.net.SocketTimeoutException, is java.net.http.HttpTimeoutException -> "模型接口响应超时"
    is java.net.ConnectException -> "连不上模型接口"
    is javax.net.ssl.SSLException -> "接口的 HTTPS 证书校验失败"
    else -> e.message?.takeIf { m -> m.any { it.code > 0x2E80 } } ?: "模型接口调用失败"
}
