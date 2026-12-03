package cn.seekcloud.app.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.seekcloud.app.R
import cn.seekcloud.app.net.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AccountUi(
    val nickname: String? = null,
    /** 读到过一次（昵称、设备列表能显示了）。 */
    val loaded: Boolean = false,
    /** 两步验证的状态；主站没有这一项（比 App 旧）时 [twoFactorMissing]。 */
    val twoFactor: TwoFactorStatus? = null,
    val twoFactorMissing: Boolean = false,
    val devices: List<LoginDevice> = emptyList(),
    val loading: Boolean = false,
    /** 上一次读失败了，页面上给"重试"。 */
    val failure: Throwable? = null,
    /** 正在提交：弹窗里的按钮不能再点。 */
    val busy: Boolean = false,
    /** 开启两步验证走到了第二步：第一步拿到的密钥。 */
    val setup: TwoFactorSetup? = null,
    /** 刚拿到的恢复码，只显示这一次。 */
    val recoveryCodes: List<String>? = null,
)

/** 页面底部提示一句：成功的说明（文案和参数），或者没做成的原因。 */
sealed interface AccountMessage {
    data class Done(val text: Int, val arg: String? = null) : AccountMessage
    data class Failed(val error: Throwable) : AccountMessage
}

/**
 * 设置里的"账户"（#181，照网页设置窗口的账户）：昵称、管理员密码、两步验证、登录着的设备、在所有设备上退出。
 * 每次进这一页重新读。弹窗里的操作成功了调 onSuccess 关弹窗，没成功在底部说明原因、弹窗留着。
 */
class AccountViewModel(
    private val api: AccountApi,
    private val onSignedOut: () -> Unit,
    /** 昵称改了：侧栏和问候语跟着换。 */
    private val onNicknameChanged: (String?) -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _ui = MutableStateFlow(AccountUi())
    val ui: StateFlow<AccountUi> = _ui.asStateFlow()

    private val _messages = Channel<AccountMessage>(Channel.BUFFERED)
    val messages: Flow<AccountMessage> = _messages.receiveAsFlow()

    fun refresh() {
        _ui.update { it.copy(loading = true) }
        viewModelScope.launch {
            val nickname = call { api.nickname() }
            val twoFactor = call { api.twoFactor() }
            val devices = call { api.devices() }
            val failure = listOf(nickname, twoFactor, devices).firstNotNullOfOrNull { it.exceptionOrNull() }
            if (failure is ApiException && failure.status == 401) {
                onSignedOut()
                return@launch
            }
            _ui.update { ui ->
                ui.copy(
                    nickname = nickname.getOrDefault(ui.nickname),
                    loaded = ui.loaded || failure == null,
                    twoFactor = twoFactor.getOrNull() ?: ui.twoFactor,
                    twoFactorMissing = twoFactor.isSuccess && twoFactor.getOrNull() == null,
                    devices = devices.getOrDefault(ui.devices),
                    loading = false,
                    failure = failure,
                )
            }
        }
    }

    fun setNickname(nickname: String, onSuccess: () -> Unit) = submit {
        val saved = io { api.setNickname(nickname.trim()) }
        _ui.update { it.copy(nickname = saved.ifEmpty { null }) }
        onNicknameChanged(saved.ifEmpty { null })
        onSuccess()
    }

    /** 改管理员密码：两次输入的新密码不一样时不发请求。改完以后其他设备都退出了，列表重新读。 */
    fun changePassword(current: String, new: String, confirm: String, code: String?, onSuccess: () -> Unit) {
        if (new != confirm) {
            _messages.trySend(AccountMessage.Done(R.string.password_mismatch))
            return
        }
        submit {
            io { api.changePassword(current, new, code) }
            _messages.trySend(AccountMessage.Done(R.string.password_changed))
            onSuccess()
            val devices = call { api.devices() }
            _ui.update { it.copy(devices = devices.getOrDefault(it.devices)) }
        }
    }

    /** 开启两步验证的第一步：输密码，拿到密钥。 */
    fun startTwoFactor(password: String) = submit {
        val setup = io { api.setupTwoFactor(password) }
        _ui.update { it.copy(setup = setup) }
    }

    /** 第二步：输一次验证码确认，拿到恢复码。设置超时了回到第一步。 */
    fun enableTwoFactor(code: String) {
        val setup = _ui.value.setup ?: return
        submit(onError = { e ->
            if (e is ApiException && e.error?.code == "setup_expired") _ui.update { it.copy(setup = null) }
        }) {
            val codes = io { api.enableTwoFactor(setup.setupToken, code) }
            _ui.update {
                it.copy(setup = null, recoveryCodes = codes, twoFactor = TwoFactorStatus(true, codes.size))
            }
            _messages.trySend(AccountMessage.Done(R.string.two_factor_enabled))
        }
    }

    fun cancelTwoFactorSetup() = _ui.update { it.copy(setup = null) }

    fun disableTwoFactor(password: String, code: String, onSuccess: () -> Unit) = submit {
        io { api.disableTwoFactor(password, code) }
        _ui.update { it.copy(twoFactor = TwoFactorStatus(false, 0)) }
        _messages.trySend(AccountMessage.Done(R.string.two_factor_disabled))
        onSuccess()
    }

    fun regenerateRecoveryCodes(password: String, code: String, onSuccess: () -> Unit) = submit {
        val codes = io { api.regenerateRecoveryCodes(password, code) }
        _ui.update { it.copy(recoveryCodes = codes, twoFactor = TwoFactorStatus(true, codes.size)) }
        _messages.trySend(AccountMessage.Done(R.string.two_factor_regenerated))
        onSuccess()
    }

    /** 恢复码看过了（点了"我已保存"）。 */
    fun dismissRecoveryCodes() = _ui.update { it.copy(recoveryCodes = null) }

    /** 退出另一台设备。退出这一台走 [logoutAll] 或者 App 自己的"退出登录"。 */
    fun logoutDevice(device: LoginDevice, name: String) = submit {
        io { api.logoutDevice(device.id) }
        _ui.update { ui -> ui.copy(devices = ui.devices.filterNot { it.id == device.id }) }
        _messages.trySend(AccountMessage.Done(R.string.device_logged_out, name))
    }

    /** 在所有设备上退出：包括这一台，回登录页。 */
    fun logoutAll() = submit {
        io { api.logoutAll() }
        onSignedOut()
    }

    private fun submit(onError: (Throwable) -> Unit = {}, block: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
                if (e is ApiException && e.status == 401) onSignedOut() else _messages.trySend(AccountMessage.Failed(e))
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    private suspend fun <T> call(block: () -> T): Result<T> = try {
        Result.success(withContext(io) { block() })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun <T> io(block: () -> T): T = withContext(io) { block() }
}
