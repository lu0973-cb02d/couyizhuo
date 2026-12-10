package com.kc.board.shared.ai

/**
 * AI-model opponents (OpenAI-compatible chat models). The model only ever answers a multiple-choice question:
 * the program lists every legal move with a number and whatever it can work out about each (captures, checks,
 * exchanges, hand strength, pot odds); the model replies with the number it picks. It can therefore never make
 * an illegal move, and what it is told decides much of how well it plays.
 *
 * This package is pure logic shared by the app, the web page and the server: building the question, reading the
 * reply, and the one retry. Network calls belong to each side (coroutines, fetch, java.net.http).
 */

/** How much the program works out for the model before it chooses. */
enum class AiAssist(val key: String, val title: String) {
    /** The position, the rules and the numbered legal moves only. */
    NONE("none", "只给局面"),
    /** Plus what each move does (captures, checks, threatened squares, exchanges) or the hand's strength and odds. */
    TACTICS("tactics", "附战术/牌力提示"),
    /** Plus the built-in computer's own choice, marked among the options. */
    ENGINE("engine", "附内置电脑建议");

    companion object {
        fun of(key: String?): AiAssist = entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: TACTICS
    }
}

/** A model a player can choose as opponent: [id] is what the server (or the local config) knows it by. */
data class AiProfile(val id: String, val name: String, val assist: AiAssist = AiAssist.TACTICS)

data class AiMessage(val role: String, val content: String) {
    companion object {
        fun system(text: String) = AiMessage("system", text)
        fun user(text: String) = AiMessage("user", text)
        fun assistant(text: String) = AiMessage("assistant", text)
    }
}

/** One numbered choice: [move] is the game's own move encoding, [label] what the model reads. */
data class AiOption(val move: String, val label: String)

/** A decision put to the model. [options] are numbered from 1 in the order given. */
class AiQuestion(val system: String, val user: String, val options: List<AiOption>) {
    init { require(options.isNotEmpty()) { "a question needs at least one option" } }

    /** Nothing to decide (one legal move, or only "next hand"): play it without asking. */
    val obvious: AiOption? get() = options.singleOrNull()
}

/** What the model chose, and the short remark it may add for the table. */
data class AiChoice(val option: AiOption, val say: String?)

/**
 * One question's conversation: [start] gives the messages to send; every answer goes to [reply], every failure
 * (timeout, HTTP error) to [failed]. Each returns the next step: [Step.Chosen], [Step.Ask] (send these messages
 * once more) or [Step.GiveUp] (let the built-in computer play). There is at most one retry.
 */
class AiExchange(val question: AiQuestion, private val maxAttempts: Int = 2) {
    sealed interface Step {
        data class Chosen(val choice: AiChoice) : Step
        data class Ask(val messages: List<AiMessage>) : Step
        data class GiveUp(val reason: String) : Step
    }

    private val base = listOf(AiMessage.system(question.system), AiMessage.user(question.user))
    private var attempts = 0

    fun start(): List<AiMessage> { attempts = 1; return base }

    fun reply(text: String): Step {
        val parsed = AiReply.parse(text, question.options.size)
        if (parsed != null) return Step.Chosen(AiChoice(question.options[parsed.index], parsed.say))
        if (attempts >= maxAttempts) return Step.GiveUp("模型的回复无法识别")
        attempts++
        return Step.Ask(base + AiMessage.assistant(text.take(2000)) + AiMessage.user(
            "上面的回复无法识别。请只回复一行 JSON，例如 {\"choice\": 3, \"say\": \"\"}，" +
                "choice 必须是 1 到 ${question.options.size} 之间的选项编号。"))
    }

    /**
     * The call failed. A quick failure (a dropped connection) is asked once more; a [timedOut] one is not: a model
     * that ran out the clock would only run it out again while the table waits.
     */
    fun failed(reason: String, timedOut: Boolean = false): Step {
        if (timedOut || attempts >= maxAttempts) return Step.GiveUp(reason)
        attempts++
        return Step.Ask(base)
    }
}

/** Reads `{"choice": n, "say": "..."}` from a reply, tolerating code fences, reasoning blocks and stray words. */
object AiReply {
    data class Parsed(val index: Int, val say: String?)

    // [\s\S] rather than (?s): JavaScript regular expressions have no inline DOTALL flag.
    private val think = Regex("<think>[\\s\\S]*?</think>")
    private val choice = Regex("\"?choice\"?\\s*[:：=]\\s*\"?(\\d{1,3})")
    private val say = Regex("\"say\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
    private val lone = Regex("^\\D{0,12}?(\\d{1,3})\\D{0,12}$")

    fun parse(text: String, count: Int): Parsed? {
        val clean = text.replace(think, "").trim()
        val n = choice.find(clean)?.groupValues?.get(1)?.toIntOrNull()
            ?: lone.find(clean.replace("\n", " ").trim())?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        if (n !in 1..count) return null
        val remark = say.find(clean)?.groupValues?.get(1)
            ?.replace("\\\"", "\"")?.replace("\\n", " ")?.replace("\\\\", "\\")
            ?.trim()?.take(MAX_SAY)?.takeIf { it.isNotEmpty() }
        return Parsed(n - 1, remark)
    }

    const val MAX_SAY = 30
}

/** Shared closing instruction of every system prompt. */
internal fun answerFormat(count: Int): String =
    "从用户给出的编号选项中选一个。只回复一行 JSON：{\"choice\": 选项编号, \"say\": \"一句不超过 20 字的场上发言，可为空\"}。" +
        "choice 必须是 1 到 $count 之间的整数，不要输出其他内容。"

internal fun numbered(options: List<AiOption>): String =
    options.mapIndexed { i, o -> "${i + 1}. ${o.label}" }.joinToString("\n")

/**
 * How hard a thinking model should think, sent as the OpenAI-compatible `reasoning_effort`. "" sends nothing, so the
 * provider's own default applies; some providers ignore the field and a few refuse it (a connection test shows which).
 */
object AiThinking {
    val keys = listOf("", "low", "medium", "high")
    val titles = listOf("不指定", "低", "中", "高")
    fun of(key: String?): String = key?.trim()?.lowercase()?.takeIf { it in keys } ?: ""
    fun title(key: String): String = titles[keys.indexOf(of(key))]
}
