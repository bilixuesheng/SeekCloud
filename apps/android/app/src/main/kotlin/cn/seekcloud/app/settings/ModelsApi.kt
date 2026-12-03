package cn.seekcloud.app.settings

import cn.seekcloud.app.net.ApiException
import cn.seekcloud.app.net.ServerClient
import cn.seekcloud.app.net.toApiException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** 提供方的 key：只给脱敏预览（照 dsh，原文不出主站），没填时读哪些环境变量、检测到了哪个。 */
@Serializable
data class ProviderCredential(
    val masked: String? = null,
    val env: List<String> = emptyList(),
    val envDetected: String? = null,
    val apiKeyEnv: String? = null,
)

/** 提供方的一个模型（只读的那几项，改模型在网页上）。 */
@Serializable
data class ProviderModel(
    val id: String,
    val name: String = "",
    val contextWindow: Long = 0,
    val maxTokens: Long = 0,
    val input: List<String> = emptyList(),
    val efforts: List<String> = emptyList(),
    /** 每百万 token 的输入、输出价格（美元）。 */
    val cost: List<Double>? = null,
    val listedCost: List<Double>? = null,
)

/** 一个模型提供方（`/api/settings/model-providers`）。kind 是 deepseek、catalog、custom。 */
@Serializable
data class ModelProvider(
    val id: String,
    val name: String = "",
    val kind: String = "custom",
    val enabled: Boolean = true,
    val credential: ProviderCredential = ProviderCredential(),
    val keyRejectedAt: String? = null,
    val models: List<ProviderModel> = emptyList(),
)

@Serializable
data class PlatformCandidate(
    val ref: String,
    val name: String = "",
    val providerName: String = "",
    val cost: List<Double>? = null,
    /** 估一次平台调用的价钱（美元）。 */
    val callCost: Double? = null,
    val canSkipThinking: Boolean = false,
)

/** 目录里的一个第三方提供方（`/api/settings/model-providers/catalog`）。[models] 是它目录里有几个模型。 */
@Serializable
data class CatalogEntry(
    val id: String,
    val name: String = "",
    val env: List<String> = emptyList(),
    val protocols: List<String> = emptyList(),
    val baseUrl: String? = null,
    val models: Int = 0,
    val added: Boolean = false,
    val envDetected: String? = null,
)

/** dsh 内置目录里认得出来的模型：上下文、输出、图片、思考档位、价格都已知。 */
@Serializable
data class KnownModel(
    val id: String,
    val name: String = "",
    val provider: String = "",
    val providerName: String = "",
    val api: String = "openai-completions",
    val contextWindow: Long? = null,
    val maxTokens: Long? = null,
    val input: List<String> = listOf("text"),
    val efforts: List<String> = emptyList(),
    /** 各档位发给接口的参数值里和档位名不一样的。 */
    val wire: Map<String, String>? = null,
    val cost: List<Double>? = null,
)

/** 获取可用模型时接口列出的一个模型；认得出来的带着 [known]。 */
@Serializable
data class ProbedModel(
    val id: String,
    val name: String? = null,
    val contextWindow: Long? = null,
    val maxTokens: Long? = null,
    val known: KnownModel? = null,
)

/** 保存前看一下接口地址：不是 HTTPS（明文）、在内网或本机。只提示不拦。 */
@Serializable
data class UrlCheck(val plaintext: Boolean = false, val internal: Boolean = false)

/** 添加一个提供方：从目录里选（[kind] = catalog，只要 [id] 和可选的 key），或自定义接口（custom）。 */
@Serializable
data class NewProvider(
    val kind: String,
    val id: String,
    val name: String? = null,
    val api: String? = null,
    val baseUrl: String? = null,
    val apiKey: String? = null,
    val apiKeyEnv: String? = null,
    val models: List<ModelSpec>? = null,
)

/** 平台调用的模型：选的（auto 或"提供方/模型"）、现在实际用的、为什么。 */
@Serializable
data class PlatformModelState(
    val model: String = "auto",
    val resolved: String? = null,
    /** chosen、price、order、none */
    val basis: String = "none",
    val candidates: List<PlatformCandidate> = emptyList(),
)

/**
 * 设置里"模型"一类（#181）用的接口，和网页一样照 dsh 的"设置 → 模型"。key 只写不读。
 * 读的接口主站没有（404，比 App 旧）时返回 null。出错抛 [ApiException]，连不上抛 IOException。
 */
interface ModelsApi {
    fun providers(): List<ModelProvider>?
    /** [key] 为 null 是删掉已保存的 key（之后读环境变量）。 */
    fun setKey(id: String, key: String?): ModelProvider
    fun setEnabled(id: String, enabled: Boolean): ModelProvider
    fun platformModel(): PlatformModelState?
    fun setPlatformModel(model: String): PlatformModelState
    fun catalog(): List<CatalogEntry>
    /** 搜 dsh 内置目录：[provider] 给了只搜目录里那个提供方的。 */
    fun knownModels(query: String?, provider: String?, limit: Int): List<KnownModel>
    /** 获取可用模型：用填的协议、地址、key 问接口（什么都不存）。 */
    fun probe(api: String, baseUrl: String, apiKey: String?): List<ProbedModel>
    fun checkUrl(url: String): UrlCheck
    fun addProvider(provider: NewProvider): ModelProvider
    /** 用着这个提供方的模型的会话有几个（删除前提示，不算已归档的）。 */
    fun sessionsUsing(id: String): Int
    fun deleteProvider(id: String)
}

class HttpModelsApi(private val client: ServerClient) : ModelsApi {
    override fun providers(): List<ModelProvider>? =
        get(PROVIDERS)?.let { decode<ProvidersBody>(it).providers }

    override fun setKey(id: String, key: String?): ModelProvider =
        decode(send("PATCH", "$PROVIDERS/$id", buildJsonObject { put("apiKey", key?.let { JsonPrimitive(it.trim()) } ?: JsonNull) }.toString()))

    override fun setEnabled(id: String, enabled: Boolean): ModelProvider =
        decode(send("PATCH", "$PROVIDERS/$id", buildJsonObject { put("enabled", JsonPrimitive(enabled)) }.toString()))

    override fun platformModel(): PlatformModelState? = get(PLATFORM)?.let { decode<PlatformModelState>(it) }

    override fun setPlatformModel(model: String): PlatformModelState =
        decode(send("PUT", PLATFORM, buildJsonObject { put("model", JsonPrimitive(model)) }.toString()))

    override fun catalog(): List<CatalogEntry> = decode<CatalogBody>(require(get(CATALOG))).providers

    override fun knownModels(query: String?, provider: String?, limit: Int): List<KnownModel> {
        val url = client.address.url(KNOWN_MODELS).newBuilder().apply {
            if (!query.isNullOrBlank()) addQueryParameter("q", query.trim())
            if (provider != null) addQueryParameter("provider", provider)
            addQueryParameter("limit", limit.toString())
        }.build()
        val request = Request.Builder().url(url).get().build()
        val text = client.http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw response.toApiException()
            response.body.string()
        }
        return decode<KnownBody>(text).models
    }

    override fun probe(api: String, baseUrl: String, apiKey: String?): List<ProbedModel> {
        val body = buildJsonObject {
            put("api", JsonPrimitive(api))
            put("baseUrl", JsonPrimitive(baseUrl.trim()))
            if (!apiKey.isNullOrBlank()) put("apiKey", JsonPrimitive(apiKey.trim()))
        }
        return decode<ProbeBody>(send("POST", "$PROVIDERS/probe", body.toString())).models
    }

    override fun checkUrl(url: String): UrlCheck =
        decode(send("POST", "$PROVIDERS/check-url", buildJsonObject { put("url", JsonPrimitive(url.trim())) }.toString()))

    override fun addProvider(provider: NewProvider): ModelProvider = decode(send("POST", PROVIDERS, json.encodeToString(provider)))

    override fun sessionsUsing(id: String): Int = decode<SessionsBody>(require(get("$PROVIDERS/$id/sessions"))).sessions

    override fun deleteProvider(id: String) {
        send("DELETE", "$PROVIDERS/$id", "{}")
    }

    /** 读的接口回 404：这里只用于主站一定有的接口（没有就当作提供方不存在）。 */
    private fun require(text: String?): String = text ?: throw ApiException(404, null)

    private fun get(path: String): String? {
        val request = Request.Builder().url(client.address.url(path)).get().build()
        return client.http.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) throw response.toApiException()
            response.body.string()
        }
    }

    private fun send(method: String, path: String, body: String): String {
        val request = Request.Builder().url(client.address.url(path)).method(method, body.toRequestBody(JSON)).build()
        return client.http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw response.toApiException()
            response.body.string()
        }
    }

    private inline fun <reified T> decode(text: String): T = try {
        json.decodeFromString<T>(text.ifBlank { "{}" })
    } catch (_: SerializationException) {
        throw ApiException(200, null)
    } catch (_: IllegalArgumentException) {
        throw ApiException(200, null)
    }

    @Serializable
    private data class ProvidersBody(val providers: List<ModelProvider> = emptyList())

    @Serializable
    private data class CatalogBody(val providers: List<CatalogEntry> = emptyList())

    @Serializable
    private data class KnownBody(val models: List<KnownModel> = emptyList())

    @Serializable
    private data class ProbeBody(val models: List<ProbedModel> = emptyList())

    @Serializable
    private data class SessionsBody(val sessions: Int = 0)

    companion object {
        private const val PROVIDERS = "/api/settings/model-providers"
        private const val PLATFORM = "/api/settings/platform-model"
        private const val CATALOG = "$PROVIDERS/catalog"
        private const val KNOWN_MODELS = "$PROVIDERS/known-models"
        private val JSON = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
    }
}
