package cn.seekcloud.app.settings

import cn.seekcloud.app.R
import cn.seekcloud.app.net.ApiError
import cn.seekcloud.app.net.ApiException
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GitHubDataViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private class FakeApi : GitHubDataApi {
        var github: GitHubLink? = GitHubLink(true, "octo", "https://github.com/apps/x/installations/new")
        var labels: AiLabels? = AiLabels(signature = true, commitTrailer = true)
        var export: ExportOverview? = ExportOverview()
        var failLabels: Exception? = null
        var zip = "PK-zip".toByteArray()
        val calls = mutableListOf<String>()

        override fun github() = github
        override fun unlinkGitHub() {
            calls += "unlink"
        }
        override fun aiLabels() = labels
        override fun setAiLabels(labels: AiLabels): AiLabels {
            failLabels?.let { throw it }
            calls += "labels ${labels.signature} ${labels.commitTrailer}"
            this.labels = labels
            return labels
        }
        override fun exportOverview() = export
        override fun requestExport(): ExportOverview {
            calls += "export"
            export = ExportOverview(DataExport("e1", "pending", "2026-12-01T00:00:00Z"), "2026-12-02T00:00:00Z")
            return export!!
        }
        override fun downloadExport(id: String, sink: OutputStream) {
            calls += "download $id"
            sink.write(zip)
        }
    }

    private fun viewModel(api: GitHubDataApi, onSignedOut: () -> Unit = {}) =
        GitHubDataViewModel(api, onSignedOut, io = dispatcher).also { it.refresh() }

    @Test
    fun readsGitHubLabelsAndExport() = runTest(dispatcher) {
        val vm = viewModel(FakeApi())
        advanceUntilIdle()
        val ui = vm.ui.value
        assertTrue(ui.loaded)
        assertEquals("octo", ui.github?.login)
        assertEquals(AiLabels(true, true), ui.labels.value)
        assertFalse(ui.exporting)
    }

    @Test
    fun unlinkingClearsTheLogin() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.unlinkGitHub()
        advanceUntilIdle()
        assertEquals(listOf("unlink"), api.calls)
        assertFalse(vm.ui.value.github!!.connected)
        assertEquals(AccountMessage.Done(R.string.github_unlinked), vm.messages.first())
    }

    @Test
    fun aiLabelSwitchesSaveAndRevertWhenLocked() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.setCommitTrailer(false)
        assertEquals(false, vm.ui.value.labels.value?.commitTrailer)
        advanceUntilIdle()
        assertEquals(listOf("labels true false"), api.calls)

        api.failLabels = ApiException(403, ApiError("setting_locked", "这项设置不能修改。"))
        vm.setSignature(false)
        advanceUntilIdle()
        assertEquals(AiLabels(true, false), vm.ui.value.labels.value)
        assertTrue(vm.ui.value.labels.locked)
        // 锁住以后不再发
        vm.setSignature(false)
        advanceUntilIdle()
        assertEquals(1, api.calls.size)
    }

    @Test
    fun olderSiteHidesWhatItDoesNotHave() = runTest(dispatcher) {
        val vm = viewModel(FakeApi().apply {
            github = null
            labels = null
            export = null
        })
        advanceUntilIdle()
        assertTrue(vm.ui.value.githubMissing)
        assertTrue(vm.ui.value.labels.missing)
        assertTrue(vm.ui.value.exportMissing)
    }

    @Test
    fun exportIsRequestedAndDownloadedToTheChosenPlace() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.requestExport()
        advanceUntilIdle()
        assertTrue(vm.ui.value.exporting)

        val sink = ByteArrayOutputStream()
        vm.download("e1") { sink }
        advanceUntilIdle()
        assertEquals("PK-zip", sink.toString())
        assertFalse(vm.ui.value.downloading)
        assertEquals(AccountMessage.Done(R.string.export_saved), vm.messages.first())

        // 打不开写入的位置：说明原因
        vm.download("e1") { null }
        advanceUntilIdle()
        assertTrue(vm.messages.first() is AccountMessage.Failed)
    }
}
