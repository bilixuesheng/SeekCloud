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

data class ModelsUi(
    val providers: List<ModelProvider> = emptyList(),
    /** 主站比 App 旧、没有这一项。 */
    val providersMissing: Boolean = false,
    val platform: SiteSetting<PlatformModelState> = SiteSetting(),
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val failure: Throwable? = null,
    /** 正在保存 key、启用停用。 */
    val busy: Boolean = false,
)

/**
 * 设置里的"模型"（#181，照网页、照 dsh 的"设置 → 模型"）：每个提供方的 key（只写不读）、启用停用、模型和它们的能力，
 * 平台调用的模型。添加提供方、改模型列表和模型选项在网页上做（页面上有入口）。
 */
class ModelsViewModel(
    private val api: ModelsApi,
    private val onSignedOut: () -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _ui = MutableStateFlow(ModelsUi())
    val ui: StateFlow<ModelsUi> = _ui.asStateFlow()

    private val _messages = Channel<AccountMessage>(Channel.BUFFERED)
    val messages: Flow<AccountMessage> = _messages.receiveAsFlow()

    private var savingPlatform = false

    fun refresh() {
        _ui.update { it.copy(loading = true) }
        viewModelScope.launch {
            val providers = call { api.providers() }
            val platform = call { api.platformModel() }
            val failure = listOf(providers, platform).firstNotNullOfOrNull { it.exceptionOrNull() }
            if (failure is ApiException && failure.status == 401) {
                onSignedOut()
                return@launch
            }
            _ui.update { ui ->
                ui.copy(
                    providers = providers.getOrNull() ?: ui.providers,
                    providersMissing = providers.isSuccess && providers.getOrNull() == null,
                    platform = platform.fold(
                        onSuccess = { value -> if (savingPlatform) ui.platform else ui.platform.copy(value = value, missing = value == null) },
                        onFailure = { ui.platform },
                    ),
                    loaded = ui.loaded || failure == null,
                    loading = false,
                    failure = failure,
                )
            }
        }
    }

    /** 保存或删除（[key] 为 null）一个提供方的 key。成功了平台调用的模型也重新读（能用的模型变了）。 */
    fun setKey(provider: ModelProvider, key: String?, onSuccess: () -> Unit) = submit {
        val saved = io { api.setKey(provider.id, key) }
        replace(saved)
        _messages.trySend(AccountMessage.Done(R.string.models_saved_connection))
        onSuccess()
        reloadPlatform()
    }

    fun setEnabled(provider: ModelProvider, enabled: Boolean, name: String) = submit {
        val saved = io { api.setEnabled(provider.id, enabled) }
        replace(saved)
        _messages.trySend(AccountMessage.Done(if (enabled) R.string.models_enabled_toast else R.string.models_disabled_toast, name))
        reloadPlatform()
    }

    /** 平台调用的模型：auto 或"提供方/模型"。当场保存，没存上拨回去；主站回 403 时标成不能修改。 */
    fun choosePlatform(model: String) {
        val before = _ui.value.platform
        val current = before.value ?: return
        if (before.locked || savingPlatform || current.model == model) return
        _ui.update { it.copy(platform = before.copy(value = current.copy(model = model))) }
        savingPlatform = true
        viewModelScope.launch {
            val result = call { api.setPlatformModel(model) }
            savingPlatform = false
            result.fold(
                onSuccess = { saved -> _ui.update { it.copy(platform = before.copy(value = saved)) } },
                onFailure = { e ->
                    val locked = e is ApiException && e.status == 403 && e.error?.code == "setting_locked"
                    _ui.update { it.copy(platform = before.copy(locked = locked)) }
                    report(e)
                },
            )
        }
    }

    private fun replace(saved: ModelProvider) {
        _ui.update { ui -> ui.copy(providers = ui.providers.map { if (it.id == saved.id) saved else it }) }
    }

    private suspend fun reloadPlatform() {
        call { api.platformModel() }.onSuccess { value ->
            if (value != null) _ui.update { it.copy(platform = it.platform.copy(value = value)) }
        }
    }

    private fun submit(block: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report(e)
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    private fun report(e: Throwable) {
        if (e is ApiException && e.status == 401) onSignedOut() else _messages.trySend(AccountMessage.Failed(e))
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
