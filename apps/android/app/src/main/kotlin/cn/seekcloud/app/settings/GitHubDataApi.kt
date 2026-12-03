package cn.seekcloud.app.settings

import cn.seekcloud.app.net.ApiException
import cn.seekcloud.app.net.ServerClient
import cn.seekcloud.app.net.toApiException
import java.io.OutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** GitHub 的关联状态（`/api/github/status`）。[installUrl] 是在 GitHub 上安装、管理 App 的地址。 */
@Serializable
data class GitHubLink(val connected: Boolean = false, val login: String? = null, val installUrl: String = "")

/** Agent 在 GitHub 上留的 AI 标识的两个开关（`/api/settings/ai-labels`）。 */
@Serializable
data class AiLabels(val signature: Boolean = true, val commitTrailer: Boolean = true)

/** 一次数据导出（`/api/account/export`）。 */
@Serializable
data class DataExport(
    val id: String,
    /** pending、building、ready、failed、expired */
    val status: String,
    val createdAt: String,
    val expiresAt: String? = null,
    val sizeBytes: Long? = null,
)

@Serializable
data class ExportOverview(val latest: DataExport? = null, val nextAvailableAt: String? = null)

/**
 * 设置里"GitHub"和"数据"两类（#181，照网页设置窗口）用的接口。出错抛 [ApiException]，连不上抛 IOException。
 * 读的接口主站没有（404，比 App 旧）时返回 null，那一项不显示。
 */
interface GitHubDataApi {
    fun github(): GitHubLink?
    fun unlinkGitHub()
    fun aiLabels(): AiLabels?
    fun setAiLabels(labels: AiLabels): AiLabels
    fun exportOverview(): ExportOverview?
    fun requestExport(): ExportOverview
    /** 把导出的压缩包写进 [sink]（调用的人负责关掉它）。 */
    fun downloadExport(id: String, sink: OutputStream)
}

class HttpGitHubDataApi(private val client: ServerClient) : GitHubDataApi {
    override fun github(): GitHubLink? = get("/api/github/status")?.let { decode<GitHubLink>(it) }

    override fun unlinkGitHub() {
        send("POST", "/api/github/unlink", "{}")
    }

    override fun aiLabels(): AiLabels? = get(AI_LABELS)?.let { decode<AiLabels>(it) }

    override fun setAiLabels(labels: AiLabels): AiLabels = decode(send("PUT", AI_LABELS, json.encodeToString(labels)))

    override fun exportOverview(): ExportOverview? = get(EXPORT)?.let { decode<ExportOverview>(it) }

    override fun requestExport(): ExportOverview = decode(send("POST", EXPORT, "{}"))

    override fun downloadExport(id: String, sink: OutputStream) {
        val request = Request.Builder().url(client.address.url("$EXPORT/$id/download")).get().build()
        client.http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw response.toApiException()
            response.body.byteStream().use { it.copyTo(sink) }
        }
    }

    /** 404 返回 null（主站没有这个接口），别的错误抛出。 */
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

    companion object {
        private const val AI_LABELS = "/api/settings/ai-labels"
        private const val EXPORT = "/api/account/export"
        private val JSON = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
    }
}
