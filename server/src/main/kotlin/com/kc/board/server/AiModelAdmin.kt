package com.kc.board.server

import com.kc.board.shared.ai.AiAssist
import com.kc.board.shared.ai.AiThinking
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Seals API keys before they reach the database (AES-256-GCM), so a copied database or one of its backups does
 * not give the keys away. The secret lives in its own file beside the database, never in the database itself.
 */
class AiKeyCipher(secret: ByteArray) {
    private val key = SecretKeySpec(secret.copyOf(32), "AES")
    private val random = SecureRandom()

    init { require(secret.size == 32) { "AI key secret must be 32 bytes" } }

    fun seal(plain: String): String {
        val iv = ByteArray(12).also(random::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        return "v1:" + Base64.getEncoder().encodeToString(iv + c.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    /** Null when [sealed] was made with another secret (e.g. the secret file was lost) or is damaged. */
    fun open(sealed: String): String? = try {
        require(sealed.startsWith("v1:"))
        val bytes = Base64.getDecoder().decode(sealed.substring(3))
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12)) }
        String(c.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    companion object {
        /** Reads the secret from [file], creating it (owner-only where the file system allows) on first use. */
        fun fromFile(file: File): AiKeyCipher {
            if (!file.exists()) {
                file.absoluteFile.parentFile?.mkdirs()
                val secret = ByteArray(32).also(SecureRandom()::nextBytes)
                val path = file.toPath()
                try {
                    Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                } catch (_: UnsupportedOperationException) {
                    Files.createFile(path)
                }
                Files.write(path, Base64.getEncoder().encode(secret))
            }
            val secret = Base64.getDecoder().decode(file.readText().trim())
            return AiKeyCipher(secret)
        }
    }
}

/** Where administrator-added models are kept. */
interface AiModelStore {
    fun load(): List<AiModelSettings>
    fun save(model: AiModelSettings, position: Int, by: Long, now: Long)
    fun delete(id: String): Boolean
}

class DbAiModelStore(private val db: Database, private val cipher: AiKeyCipher) : AiModelStore {
    private val log = LoggerFactory.getLogger("ai")

    override fun load(): List<AiModelSettings> = db.aiModels().map { r ->
        val key = r.keyEnc?.let { sealed ->
            cipher.open(sealed) ?: run {
                log.warn("ai model {}: the saved key cannot be decrypted (secret file replaced?); enter it again", r.id)
                null
            }
        }
        AiModelSettings(
            id = r.id, name = r.name, baseUrl = r.baseUrl, model = r.model, key = key,
            assist = AiAssist.entries.firstOrNull { it.key == r.assist } ?: AiAssist.TACTICS,
            dailyLimit = r.dailyLimit, timeoutSeconds = r.timeoutSeconds, temperature = r.temperature, maxTokens = r.maxTokens,
            reasoningEffort = AiThinking.of(r.reasoningEffort),
        )
    }

    override fun save(model: AiModelSettings, position: Int, by: Long, now: Long) { db.putAiModel(AiModelRow(
        id = model.id, position = position, name = model.name, baseUrl = model.baseUrl, model = model.model,
        keyEnc = model.key?.let(cipher::seal), assist = model.assist.key, dailyLimit = model.dailyLimit,
        timeoutSeconds = model.timeoutSeconds, temperature = model.temperature, maxTokens = model.maxTokens,
        updatedAt = now, updatedBy = by, reasoningEffort = model.reasoningEffort.ifEmpty { null },
    )) }

    override fun delete(id: String) = db.deleteAiModel(id)
}

/** A model as the administrator sees it: everything except the key itself. */
@Serializable data class AiAdminModelDto(
    val id: String,
    val name: String,
    val baseUrl: String,
    val model: String,
    val hasKey: Boolean,
    val assist: String,
    val dailyLimit: Int,
    val timeoutSeconds: Int,
    val temperature: Double? = null,
    val maxTokens: Int,
    /** False for models written in the server's configuration file, which only that file can change. */
    val editable: Boolean,
    val reasoningEffort: String = "",
)

@Serializable data class AiAdminResp(val models: List<AiAdminModelDto>)

/** [key]: null keeps the saved key, a value replaces it; [clearKey] removes it (for endpoints without keys). */
@Serializable data class AiAdminModelReq(
    val name: String = "",
    val baseUrl: String = "",
    val model: String = "",
    val key: String? = null,
    val clearKey: Boolean = false,
    val assist: String = "tactics",
    val dailyLimit: Int = 500,
    val timeoutSeconds: Int = 40,
    val temperature: Double? = null,
    val maxTokens: Int = 800,
    /** low / medium / high, or "" to send no thinking effort. */
    val reasoningEffort: String = "",
)

/** [id]: the saved model whose key to use when [model] leaves the key empty. */
@Serializable data class AiAdminTestReq(val id: String? = null, val model: AiAdminModelReq = AiAdminModelReq())
@Serializable data class AiAdminTestResp(val ok: Boolean, val message: String, val millis: Long = 0)

internal fun badAiModel(message: String) = ApiException(HttpStatusCode.BadRequest, "bad_ai_model", message)

/** Checks an administrator's model form and turns it into settings, keeping [previousKey] unless told otherwise. */
internal fun AiAdminModelReq.toSettings(id: String, previousKey: String?): AiModelSettings {
    val name = name.trim()
    if (name.isEmpty() || name.length > 20) throw badAiModel("名称要 1–20 个字")
    val url = baseUrl.trim().trimEnd('/')
    val uri = try { URI(url) } catch (_: Exception) { null }
    val host = uri?.host?.lowercase()
    if (uri == null || host.isNullOrEmpty() || uri.scheme !in setOf("https", "http")) throw badAiModel("接口地址要以 https:// 开头，例如 https://api.example.com/v1")
    // A key travels in the request header, so plain http is only allowed to this machine (e.g. a local Ollama).
    if (uri.scheme == "http" && host !in setOf("localhost", "127.0.0.1", "[::1]", "::1")) throw badAiModel("接口地址必须是 https://（只有本机地址可以用 http://）")
    if (url.length > 300) throw badAiModel("接口地址太长")
    val modelName = model.trim()
    if (modelName.isEmpty() || modelName.length > 100) throw badAiModel("模型名要 1–100 个字符")
    val newKey = key?.trim()?.takeIf { it.isNotEmpty() }
    if (newKey != null && (newKey.length > 500 || newKey.any { it.isWhitespace() || it.code < 0x20 })) throw badAiModel("API Key 格式不对（不能有空格或换行）")
    val assist = AiAssist.entries.firstOrNull { it.key == assist } ?: throw badAiModel("提示方式只能是 none / tactics / engine")
    if (dailyLimit !in 0..100_000) throw badAiModel("每人每天步数应在 0–100000（0 表示不限）")
    if (timeoutSeconds !in 5..300) throw badAiModel("超时应在 5–300 秒")
    if (maxTokens !in 16..32_000) throw badAiModel("最多回复字数应在 16–32000")
    if (temperature != null && temperature !in 0.0..2.0) throw badAiModel("temperature 应在 0–2")
    val effort = reasoningEffort.trim().lowercase()
    if (effort !in AiThinking.keys) throw badAiModel("思考强度只能是 low / medium / high 或不指定")
    return AiModelSettings(
        id = id, name = name, baseUrl = url, model = modelName,
        key = when { clearKey -> null; newKey != null -> newKey; else -> previousKey },
        assist = assist, dailyLimit = dailyLimit, timeoutSeconds = timeoutSeconds, temperature = temperature, maxTokens = maxTokens,
        reasoningEffort = effort,
    )
}
