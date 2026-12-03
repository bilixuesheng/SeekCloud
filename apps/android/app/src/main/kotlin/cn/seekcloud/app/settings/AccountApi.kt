package cn.seekcloud.app.settings

import cn.seekcloud.app.net.ApiException
import cn.seekcloud.app.net.ServerClient
import cn.seekcloud.app.net.toApiException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** 一台登录着的设备（主站的 `/api/auth/devices`）。 */
@Serializable
data class LoginDevice(
    val id: String,
    /** "browser" 或 "app"。 */
    val client: String,
    val deviceName: String? = null,
    /** 是不是这台设备（发请求的这台）。 */
    val current: Boolean = false,
    val createdAt: String,
    val lastUsedAt: String? = null,
)

/** 两步验证开了没有，恢复码还剩几个。 */
@Serializable
data class TwoFactorStatus(val enabled: Boolean, val recoveryCodesLeft: Int = 0)

/** 开启两步验证的第一步拿到的：密钥（手动输入验证器用）、otpauth 地址、5 分钟内有效的设置令牌。 */
@Serializable
data class TwoFactorSetup(val secret: String, val otpauthUrl: String, val setupToken: String)

/**
 * 设置里"账户"一类（#181）用的接口，和网页设置窗口的账户一样：昵称、管理员密码、两步验证、登录着的设备。
 * 出错抛 [ApiException]，连不上抛 IOException。
 */
interface AccountApi {
    fun nickname(): String?
    fun setNickname(nickname: String): String
    fun changePassword(current: String, new: String, code: String?)
    /** 主站比 App 旧、没有两步验证时返回 null（那一节不显示）。 */
    fun twoFactor(): TwoFactorStatus?
    fun setupTwoFactor(password: String): TwoFactorSetup
    /** 返回恢复码（只显示这一次）。 */
    fun enableTwoFactor(setupToken: String, code: String): List<String>
    fun disableTwoFactor(password: String, code: String)
    fun regenerateRecoveryCodes(password: String, code: String): List<String>
    fun devices(): List<LoginDevice>
    fun logoutDevice(id: String)
    fun logoutAll()
}

class HttpAccountApi(private val client: ServerClient) : AccountApi {
    override fun nickname(): String? = decode<MeBody>(get("/api/me") ?: "{}").nickname

    override fun setNickname(nickname: String): String =
        decode<NicknameBody>(send("PUT", "/api/me/nickname", "nickname" to JsonPrimitive(nickname))).nickname

    override fun changePassword(current: String, new: String, code: String?) {
        val fields = buildList {
            add("currentPassword" to JsonPrimitive(current))
            add("newPassword" to JsonPrimitive(new))
            if (!code.isNullOrBlank()) add("code" to JsonPrimitive(code.trim()))
        }
        send("POST", "/api/auth/password", *fields.toTypedArray())
    }

    override fun twoFactor(): TwoFactorStatus? = get("/api/auth/two-factor")?.let { decode<TwoFactorStatus>(it) }

    override fun setupTwoFactor(password: String): TwoFactorSetup =
        decode(send("POST", "/api/auth/two-factor/setup", "password" to JsonPrimitive(password)))

    override fun enableTwoFactor(setupToken: String, code: String): List<String> = decode<CodesBody>(
        send("POST", "/api/auth/two-factor/enable", "setupToken" to JsonPrimitive(setupToken), "code" to JsonPrimitive(code.trim())),
    ).recoveryCodes

    override fun disableTwoFactor(password: String, code: String) {
        send("POST", "/api/auth/two-factor/disable", "password" to JsonPrimitive(password), "code" to JsonPrimitive(code.trim()))
    }

    override fun regenerateRecoveryCodes(password: String, code: String): List<String> = decode<CodesBody>(
        send("POST", "/api/auth/two-factor/recovery-codes", "password" to JsonPrimitive(password), "code" to JsonPrimitive(code.trim())),
    ).recoveryCodes

    override fun devices(): List<LoginDevice> = decode<DevicesBody>(get("/api/auth/devices") ?: "{}").devices

    override fun logoutDevice(id: String) {
        val request = Request.Builder().url(client.address.url("/api/auth/devices/$id")).delete().build()
        client.http.newCall(request).execute().use { if (!it.isSuccessful) throw it.toApiException() }
    }

    override fun logoutAll() {
        send("POST", "/api/auth/logout-all")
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

    private fun send(method: String, path: String, vararg fields: Pair<String, JsonPrimitive>): String {
        val body = buildJsonObject { for ((k, v) in fields) put(k, v) }.toString().toRequestBody(JSON)
        val request = Request.Builder().url(client.address.url(path)).method(method, body).build()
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
    private data class MeBody(val nickname: String? = null)

    @Serializable
    private data class NicknameBody(val nickname: String = "")

    @Serializable
    private data class CodesBody(val recoveryCodes: List<String> = emptyList())

    @Serializable
    private data class DevicesBody(val devices: List<LoginDevice> = emptyList())

    companion object {
        private val JSON = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
    }
}
