package cn.seekcloud.app.settings

import cn.seekcloud.app.sessions.THINKING_EFFORTS
import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * 模型列表里的一个模型怎么写、思考档位按协议怎么给（照网页的 `settings/models/types.ts`、`reasoning.ts`、`tokens.ts`，
 * 规则和主站的 `checkModels` 一致）。添加自定义接口、改模型列表时用。
 */

/** 四种协议，顺序和协议包的 MODEL_PROTOCOLS 一样。 */
val MODEL_PROTOCOLS = listOf("openai-completions", "openai-responses", "anthropic-messages", "google-generative-ai")

/** 协议的名字是各家的正式名称，两种语言一样（不是界面文案，照网页的 PROTOCOL_LABELS）。 */
fun protocolLabel(protocol: String): String = when (protocol) {
    "openai-completions" -> "OpenAI Chat Completions"
    "openai-responses" -> "OpenAI Responses"
    "anthropic-messages" -> "Anthropic Messages"
    "google-generative-ai" -> "Gemini API"
    else -> protocol
}

/** Provider ID：小写字母、数字和 -，以字母或数字开头（和主站的一样）。 */
val PROVIDER_ID = Regex("^[a-z0-9][a-z0-9-]{0,39}$")

/** 保存时发给接口的一个模型（主站的 ModelSpec）。没填的项不发，由主站按默认值算。 */
@Serializable
data class ModelSpec(
    val id: String,
    val name: String? = null,
    val contextWindow: Long? = null,
    val maxTokens: Long? = null,
    val input: List<String> = listOf("text"),
    /** 档位到发给接口的参数值；只有 off 可以是 null（不传）。为空是没声明推理等级（不思考）。 */
    val reasoningEfforts: Map<String, String?>? = null,
    /** 每百万 token 的输入、输出价格（美元）。 */
    val cost: List<Double>? = null,
)

/** 一个协议能选哪几档、参数值能不能改。 */
data class ProtocolRules(val levels: List<String>, val editableValues: Boolean)

/**
 * 照 dsh 用的 pi-ai 的实际行为：OpenAI 两种协议七档都有、参数值能改；Anthropic 默认按思考预算（关闭、极低到高），
 * 打开自适应思考后作为 effort 发送；Gemini 只有极低、低、中、高四档，关不掉思考。
 */
fun protocolRules(protocol: String, adaptive: Boolean = false): ProtocolRules = when (protocol) {
    "openai-completions", "openai-responses" -> ProtocolRules(THINKING_EFFORTS, editableValues = true)
    "anthropic-messages" ->
        if (adaptive) {
            ProtocolRules(listOf("off", "low", "medium", "high", "xhigh", "max"), editableValues = true)
        } else {
            ProtocolRules(listOf("off", "minimal", "low", "medium", "high"), editableValues = false)
        }
    else -> ProtocolRules(listOf("minimal", "low", "medium", "high"), editableValues = false)
}

/** 一档的默认参数值：关闭不发，别的发档位名。 */
fun defaultValue(level: String): String? = if (level == "off") null else level

/** 打开思考时默认选哪几档：关闭加上常见的低、中、高（协议没有的去掉）。 */
fun defaultLevels(protocol: String, adaptive: Boolean = false): Map<String, String?> {
    val wanted = listOf("off", "low", "medium", "high")
    return protocolRules(protocol, adaptive).levels.filter { it in wanted }.associateWith { defaultValue(it) }
}

/**
 * 换了协议以后，把已有的声明改成适用于新协议的：新协议没有的档位去掉，参数值不能改的协议改回档位名；
 * 去掉以后一档都不剩（或者只剩关闭）时换成新协议的默认档位。
 */
fun fitLevels(efforts: Map<String, String?>?, protocol: String, adaptive: Boolean = false): Map<String, String?>? {
    if (efforts == null) return null
    val rules = protocolRules(protocol, adaptive)
    val kept = THINKING_EFFORTS.filter { it in efforts && it in rules.levels }
        .associateWith { if (rules.editableValues) efforts[it] ?: defaultValue(it) else defaultValue(it) }
    return if (kept.keys.any { it != "off" }) kept else defaultLevels(protocol, adaptive)
}

/** 认得出来的模型换成自定义接口上的声明：目录说不思考的为空；按目录的档位和参数值，再适配这个接口的协议。 */
fun levelsFromKnown(known: KnownModel, protocol: String): Map<String, String?>? {
    if (known.efforts.none { it != "off" }) return null
    val declared = known.efforts.associateWith { known.wire?.get(it) ?: defaultValue(it) }
    return fitLevels(declared, protocol)
}

/** 自定义接口上加一个模型：认得出来的（dsh 内置目录里有的）先填好上下文、输出、图片、思考和价格。 */
fun specFromKnown(id: String, known: KnownModel?, protocol: String, probed: ProbedModel? = null): ModelSpec = ModelSpec(
    id = id,
    name = probed?.name ?: known?.name,
    contextWindow = probed?.contextWindow ?: known?.contextWindow,
    maxTokens = probed?.maxTokens ?: known?.maxTokens,
    input = known?.input ?: listOf("text"),
    reasoningEfforts = known?.let { levelsFromKnown(it, protocol) },
    cost = known?.cost,
)

/** 两个模型 ID 是不是同一个（大小写、点和连字符、路径前缀不计）。和主站的 normalizeModelId 一样。 */
fun sameModel(a: String, b: String): Boolean {
    fun norm(id: String) = id.trim().lowercase()
        .replace(Regex("^.*/"), "")
        .replace(Regex(":.*$"), "")
        .replace(Regex("[._\\s]+"), "-")
    return norm(a) == norm(b)
}

/** 模型 ID 里没有空格：带空格的是在搜名字，不提供"以它为 ID 添加"。 */
fun looksLikeModelId(text: String): Boolean = text.isNotBlank() && text.none { it.isWhitespace() }

/** 列表上一个模型名字下面那一行的内容（界面按语言写成文字）。[thinking] 是除了关闭以外的档位，从低到高。 */
data class ModelFacts(
    val context: Long?,
    val output: Long?,
    val image: Boolean,
    val thinking: List<String>,
    val canSkipThinking: Boolean,
    val cost: List<Double>?,
)

fun factsOf(spec: ModelSpec): ModelFacts {
    val levels = THINKING_EFFORTS.filter { it in spec.reasoningEfforts.orEmpty() }
    return ModelFacts(
        context = spec.contextWindow,
        output = spec.maxTokens,
        image = "image" in spec.input,
        thinking = levels.filter { it != "off" },
        canSkipThinking = levels.isEmpty() || "off" in levels,
        cost = spec.cost,
    )
}

fun factsOf(known: KnownModel, probed: ProbedModel? = null): ModelFacts = ModelFacts(
    context = probed?.contextWindow ?: known.contextWindow,
    output = probed?.maxTokens ?: known.maxTokens,
    image = "image" in known.input,
    thinking = THINKING_EFFORTS.filter { it in known.efforts && it != "off" },
    canSkipThinking = known.efforts.none { it != "off" } || "off" in known.efforts,
    cost = known.cost,
)

/** 上下文窗口、输出写成 128K、1.05M（三位有效数字，照网页的 shortTokens）。 */
fun shortTokens(value: Long): String {
    fun fmt(n: Double) = BigDecimal.valueOf(n).round(MathContext(3)).stripTrailingZeros().toPlainString()
    return when {
        value >= 1_000_000 -> "${fmt(value / 1_000_000.0)}M"
        value >= 1_000 -> "${fmt(value / 1_000.0)}K"
        else -> value.toString()
    }
}

/** 价格：每百万 token 多少美元。整数写 $15，别的写两位小数 $0.30，很小的留两位有效数字 $0.055。 */
fun priceText(value: Double): String = when {
    value % 1.0 == 0.0 -> "$${value.toLong()}"
    value < 0.1 -> "$${BigDecimal.valueOf(value).round(MathContext(2)).stripTrailingZeros().toPlainString()}"
    else -> "$" + String.format(Locale.ROOT, "%.2f", value)
}

/** 输入、输出两个价格一起写：都是整数时都写整数，否则都写两位小数（很小的留两位有效数字）。 */
fun pricePair(cost: List<Double>): Pair<String, String> {
    val input = cost.getOrElse(0) { 0.0 }
    val output = cost.getOrElse(1) { 0.0 }
    if (input % 1.0 == 0.0 && output % 1.0 == 0.0) return "$${input.toLong()}" to "$${output.toLong()}"
    fun one(n: Double) = if (n > 0 && n < 0.1) priceText(n) else "$" + String.format(Locale.ROOT, "%.2f", n)
    return one(input) to one(output)
}
