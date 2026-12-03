package cn.seekcloud.app.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.seekcloud.app.R
import cn.seekcloud.app.net.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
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
    /** 正在保存 key、启用停用、删除。 */
    val busy: Boolean = false,
    /** 等确认删除的提供方，和用着它的模型的会话有几个。 */
    val deleting: DeleteConfirm? = null,
)

data class DeleteConfirm(val provider: ModelProvider, val sessions: Int)

/** "添加模型提供商"的两个标签（照 dsh）：目录里的第三方、自定义接口。 */
enum class AddTab { Catalog, Custom }

/** 自定义接口的表单。key 只放在内存里（不进保存的页面状态）。 */
data class CustomDraft(
    val id: String = "",
    val name: String = "",
    val baseUrl: String = "",
    val protocol: String = MODEL_PROTOCOLS.first(),
    val key: String = "",
    val keyEnv: String = "",
    val models: List<ModelSpec> = emptyList(),
) {
    val idValid: Boolean get() = PROVIDER_ID.matches(id)
    val ready: Boolean get() = idValid && baseUrl.isNotBlank() && models.isNotEmpty()
    fun has(id: String) = models.any { it.id == id }
}

data class AddProviderUi(
    val tab: AddTab = AddTab.Catalog,
    /** 目录；null 是还在读。 */
    val catalog: List<CatalogEntry>? = null,
    val catalogFailed: Boolean = false,
    val chosen: CatalogEntry? = null,
    val catalogKey: String = "",
    val custom: CustomDraft = CustomDraft(),
    /** 从接口获取到的模型；null 是还没获取。 */
    val probed: List<ProbedModel>? = null,
    val probing: Boolean = false,
    /** 按输入的文字在 dsh 内置目录里搜到的（自定义接口加模型时的候选）。 */
    val found: List<KnownModel> = emptyList(),
    /** 保存前查出来的地址提示（文案资源），等管理员确认。 */
    val urlWarnings: List<Int> = emptyList(),
    val saving: Boolean = false,
)

/**
 * 设置里的"模型"（#181，照网页、照 dsh 的"设置 → 模型"）：每个提供方的 key（只写不读）、启用停用、删除、模型和它们的能力，
 * 平台调用的模型；添加提供方（目录里的、自定义接口）。改模型列表和模型选项在网页上做（页面上有入口）。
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

    private val _add = MutableStateFlow<AddProviderUi?>(null)

    /** 正在添加提供方时的表单；null 是没在添加。 */
    val add: StateFlow<AddProviderUi?> = _add.asStateFlow()

    private var searchJob: Job? = null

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

    /** 删除前先问用着它的会话有几个，再等确认。 */
    fun askDelete(provider: ModelProvider) = submit {
        val sessions = io { api.sessionsUsing(provider.id) }
        _ui.update { it.copy(deleting = DeleteConfirm(provider, sessions)) }
    }

    fun cancelDelete() = _ui.update { it.copy(deleting = null) }

    fun confirmDelete(name: String) {
        val provider = _ui.value.deleting?.provider ?: return
        _ui.update { it.copy(deleting = null) }
        submit {
            io { api.deleteProvider(provider.id) }
            _ui.update { ui -> ui.copy(providers = ui.providers.filter { it.id != provider.id }) }
            _messages.trySend(AccountMessage.Done(R.string.models_deleted, name))
            reloadPlatform()
        }
    }

    // —— 添加模型提供商 ——

    /** 打开"添加模型提供商"：默认在第三方的标签，读一次目录。 */
    fun openAdd() {
        _add.value = AddProviderUi()
        loadCatalog()
    }

    fun closeAdd() {
        searchJob?.cancel()
        _add.value = null
    }

    private fun loadCatalog() {
        _add.update { it?.copy(catalogFailed = false) }
        viewModelScope.launch {
            call { api.catalog() }.fold(
                onSuccess = { list -> _add.update { it?.copy(catalog = list) } },
                onFailure = { e ->
                    _add.update { it?.copy(catalogFailed = true) }
                    report(e)
                },
            )
        }
    }

    fun retryCatalog() = loadCatalog()

    fun addTab(tab: AddTab) = _add.update { it?.copy(tab = tab) }

    fun chooseCatalog(entry: CatalogEntry?) = _add.update { it?.copy(chosen = entry, catalogKey = "") }

    fun setCatalogKey(key: String) = _add.update { it?.copy(catalogKey = key) }

    /** 从目录里添加：地址、协议、模型列表由目录给，key 不填时读环境变量。 */
    fun saveCatalog(name: String) {
        val form = _add.value ?: return
        val chosen = form.chosen ?: return
        if (form.saving) return
        val key = form.catalogKey.trim().ifEmpty { null }
        saveProvider(NewProvider(kind = "catalog", id = chosen.id, apiKey = key), name)
    }

    /** 改自定义接口的表单。换了协议时，已经加的模型的思考档位按新协议调整。 */
    fun editCustom(change: (CustomDraft) -> CustomDraft) = _add.update { form ->
        form ?: return@update null
        val next = change(form.custom)
        val models = if (next.protocol != form.custom.protocol) {
            next.models.map { it.copy(reasoningEfforts = fitLevels(it.reasoningEfforts, next.protocol)) }
        } else {
            next.models
        }
        form.copy(custom = next.copy(id = next.id.lowercase(), models = models), urlWarnings = emptyList())
    }

    /** 从接口获取可用模型（用表单里的协议、地址、key，什么都不存）。 */
    fun probe() {
        val form = _add.value ?: return
        val custom = form.custom
        if (form.probing || custom.baseUrl.isBlank()) return
        _add.update { it?.copy(probing = true) }
        viewModelScope.launch {
            val result = call { api.probe(custom.protocol, custom.baseUrl, custom.key.ifBlank { null }) }
            _add.update { it?.copy(probing = false, probed = result.getOrNull() ?: it.probed) }
            result.fold(
                onSuccess = { if (it.isEmpty()) _messages.trySend(AccountMessage.Done(R.string.models_probe_empty)) },
                onFailure = { report(it) },
            )
        }
    }

    /** 按输入的文字搜 dsh 内置目录（停下 200 毫秒再搜，照网页）。 */
    fun searchKnown(query: String) {
        searchJob?.cancel()
        val q = query.trim()
        if (q.isEmpty()) {
            _add.update { it?.copy(found = emptyList()) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(200)
            val found = call { api.knownModels(q, null, KNOWN_LIMIT) }.getOrElse { emptyList() }
            _add.update { it?.copy(found = found) }
        }
    }

    /** 接口列出的模型：点一下加进列表（认得出来的带着资料），再点一下移出。 */
    fun toggleProbed(model: ProbedModel) = toggle(model.id) { protocol -> specFromKnown(model.id, model.known, protocol, model) }

    /** dsh 内置目录里搜到的模型：照目录填好资料。 */
    fun toggleKnown(model: KnownModel) = toggle(model.id) { protocol -> specFromKnown(model.id, model, protocol) }

    /** 以输入的文字为模型 ID 添加；搜到的里有同一个模型时照它填资料。 */
    fun addById(id: String) {
        val trimmed = id.trim()
        val form = _add.value ?: return
        if (!looksLikeModelId(trimmed) || form.custom.has(trimmed)) return
        val known = form.found.firstOrNull { sameModel(it.id, trimmed) }
        editCustom { it.copy(models = it.models + specFromKnown(trimmed, known, it.protocol)) }
    }

    fun removeModel(id: String) = editCustom { draft -> draft.copy(models = draft.models.filter { it.id != id }) }

    private fun toggle(id: String, make: (protocol: String) -> ModelSpec) = editCustom { draft ->
        if (draft.has(id)) draft.copy(models = draft.models.filter { it.id != id }) else draft.copy(models = draft.models + make(draft.protocol))
    }

    /**
     * 添加自定义接口。地址不是 HTTPS、在内网时先列出提示等确认（[confirmed] 为 true 时不再查；自己部署的模型可以是内网地址，
     * 只提示不拦）；查不了地址时不提示，由保存时的校验报错。
     */
    fun saveCustom(name: String, confirmed: Boolean = false) {
        val form = _add.value ?: return
        val custom = form.custom
        if (form.saving || !custom.ready) return
        if (!confirmed) {
            _add.update { it?.copy(saving = true) }
            viewModelScope.launch {
                val check = call { api.checkUrl(custom.baseUrl) }.getOrNull()
                val warnings = buildList {
                    if (check?.plaintext == true) add(R.string.models_url_plaintext)
                    if (check?.internal == true) add(R.string.models_url_internal)
                }
                _add.update { it?.copy(saving = false, urlWarnings = warnings) }
                if (warnings.isEmpty()) saveCustom(name, confirmed = true)
            }
            return
        }
        _add.update { it?.copy(urlWarnings = emptyList()) }
        saveProvider(
            NewProvider(
                kind = "custom",
                id = custom.id,
                name = custom.name.trim().ifEmpty { null },
                api = custom.protocol,
                baseUrl = custom.baseUrl.trim(),
                apiKey = custom.key.trim().ifEmpty { null },
                apiKeyEnv = custom.keyEnv.trim().ifEmpty { null },
                models = custom.models,
            ),
            name,
        )
    }

    fun dismissUrlWarnings() = _add.update { it?.copy(urlWarnings = emptyList()) }

    private fun saveProvider(provider: NewProvider, name: String) {
        _add.update { it?.copy(saving = true) }
        viewModelScope.launch {
            val result = call { api.addProvider(provider) }
            _add.update { it?.copy(saving = false) }
            result.fold(
                onSuccess = { saved ->
                    _ui.update { ui -> ui.copy(providers = ui.providers.filter { it.id != saved.id } + saved) }
                    closeAdd()
                    _messages.trySend(AccountMessage.Done(R.string.models_added, name))
                    reloadPlatform()
                },
                onFailure = { report(it) },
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

    private companion object {
        /** 按名字搜 dsh 内置目录时最多列几个（照网页）。 */
        const val KNOWN_LIMIT = 12
    }
}
