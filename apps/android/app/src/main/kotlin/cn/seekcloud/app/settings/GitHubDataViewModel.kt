package cn.seekcloud.app.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.seekcloud.app.R
import cn.seekcloud.app.net.ApiException
import java.io.OutputStream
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

data class GitHubDataUi(
    val github: GitHubLink? = null,
    val githubMissing: Boolean = false,
    val labels: SiteSetting<AiLabels> = SiteSetting(),
    val export: ExportOverview? = null,
    val exportMissing: Boolean = false,
    /** 读到过一次。 */
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val failure: Throwable? = null,
    /** 正在解除关联、申请导出。 */
    val busy: Boolean = false,
    /** 正在把导出的压缩包存到选好的位置。 */
    val downloading: Boolean = false,
) {
    /** 正在打包（页面上每 5 秒再读一次，照网页）。 */
    val exporting: Boolean get() = export?.latest?.status.let { it == "pending" || it == "building" }
}

/**
 * 设置里的"GitHub"和"数据"（#181，照网页设置窗口）：关联的账号、AI 标识的两个开关；导出数据、下载。
 * 关联 GitHub 要在浏览器里授权（网页的设置页），App 里只看状态、解除关联。
 */
class GitHubDataViewModel(
    private val api: GitHubDataApi,
    private val onSignedOut: () -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _ui = MutableStateFlow(GitHubDataUi())
    val ui: StateFlow<GitHubDataUi> = _ui.asStateFlow()

    private val _messages = Channel<AccountMessage>(Channel.BUFFERED)
    val messages: Flow<AccountMessage> = _messages.receiveAsFlow()

    /** 正在保存的开关：读回来的旧值不盖掉它。 */
    private var savingLabels = false

    fun refresh() {
        _ui.update { it.copy(loading = true) }
        viewModelScope.launch {
            val github = call { api.github() }
            val labels = call { api.aiLabels() }
            val export = call { api.exportOverview() }
            val failure = listOf(github, labels, export).firstNotNullOfOrNull { it.exceptionOrNull() }
            if (failure is ApiException && failure.status == 401) {
                onSignedOut()
                return@launch
            }
            _ui.update { ui ->
                ui.copy(
                    github = github.getOrNull() ?: ui.github,
                    githubMissing = github.isSuccess && github.getOrNull() == null,
                    labels = labels.fold(
                        onSuccess = { value -> if (savingLabels) ui.labels else ui.labels.copy(value = value, missing = value == null) },
                        onFailure = { ui.labels },
                    ),
                    export = export.getOrNull() ?: ui.export,
                    exportMissing = export.isSuccess && export.getOrNull() == null,
                    loaded = ui.loaded || failure == null,
                    loading = false,
                    failure = failure,
                )
            }
        }
    }

    /** 打包的时候页面上每隔一会儿读一次导出的状态。 */
    fun refreshExport() {
        viewModelScope.launch {
            call { api.exportOverview() }.onSuccess { overview -> _ui.update { it.copy(export = overview ?: it.export) } }
        }
    }

    fun unlinkGitHub() = submit {
        io { api.unlinkGitHub() }
        _ui.update { it.copy(github = it.github?.copy(connected = false, login = null)) }
        _messages.trySend(AccountMessage.Done(R.string.github_unlinked))
    }

    fun setSignature(on: Boolean) = setLabels { it.copy(signature = on) }

    fun setCommitTrailer(on: Boolean) = setLabels { it.copy(commitTrailer = on) }

    /** 开关当场保存：先显示新的，没存上拨回去；主站回 403 时标成不能修改。 */
    private fun setLabels(change: (AiLabels) -> AiLabels) {
        val before = _ui.value.labels
        val current = before.value ?: return
        if (before.locked || savingLabels) return
        val next = change(current)
        if (next == current) return
        _ui.update { it.copy(labels = before.copy(value = next)) }
        savingLabels = true
        viewModelScope.launch {
            val result = call { api.setAiLabels(next) }
            savingLabels = false
            result.fold(
                onSuccess = { saved -> _ui.update { it.copy(labels = before.copy(value = saved)) } },
                onFailure = { e ->
                    val locked = e is ApiException && e.status == 403 && e.error?.code == "setting_locked"
                    _ui.update { it.copy(labels = before.copy(locked = locked)) }
                    report(e)
                },
            )
        }
    }

    fun requestExport() = submit {
        val overview = io { api.requestExport() }
        _ui.update { it.copy(export = overview) }
    }

    /** 把导出的压缩包存到用户选好的位置（系统的"保存到"）。[open] 打开写入的流，打不开时返回 null。 */
    fun download(id: String, open: () -> OutputStream?) {
        if (_ui.value.downloading) return
        _ui.update { it.copy(downloading = true) }
        viewModelScope.launch {
            val result = call { requireNotNull(open()).use { api.downloadExport(id, it) } }
            _ui.update { it.copy(downloading = false) }
            result.fold(
                onSuccess = { _messages.trySend(AccountMessage.Done(R.string.export_saved)) },
                onFailure = { e ->
                    // 过期了：重新读一次，页面上换回"导出"
                    if (e is ApiException && e.status == 404) refreshExport()
                    report(e)
                },
            )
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
