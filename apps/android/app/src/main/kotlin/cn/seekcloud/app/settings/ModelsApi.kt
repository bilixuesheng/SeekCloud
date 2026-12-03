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

    companion object {
        private const val PROVIDERS = "/api/settings/model-providers"
        private const val PLATFORM = "/api/settings/platform-model"
        private val JSON = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
    }
}
