package cn.seekcloud.app.settings

import cn.seekcloud.app.R
import cn.seekcloud.app.net.ApiError
import cn.seekcloud.app.net.ApiException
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModelsViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private class FakeApi : ModelsApi {
        var providers: List<ModelProvider>? = listOf(
            ModelProvider("deepseek", "", "deepseek", credential = ProviderCredential(masked = "sk-...abcd")),
            ModelProvider("kimi", "Kimi", "catalog", enabled = false, credential = ProviderCredential(env = listOf("MOONSHOT_API_KEY"))),
        )
        var platform: PlatformModelState? = PlatformModelState("auto", "deepseek/deepseek-flash", "price")
        var failPlatform: Exception? = null
        val calls = mutableListOf<String>()

        override fun providers() = providers

        override fun setKey(id: String, key: String?): ModelProvider {
            calls += "key $id $key"
            val masked = key?.let { "${it.take(3)}...${it.takeLast(4)}" }
            return providers!!.first { it.id == id }.copy(credential = ProviderCredential(masked = masked))
        }

        override fun setEnabled(id: String, enabled: Boolean): ModelProvider {
            calls += "enabled $id $enabled"
            return providers!!.first { it.id == id }.copy(enabled = enabled)
        }

        override fun platformModel() = platform

        override fun setPlatformModel(model: String): PlatformModelState {
            failPlatform?.let { throw it }
            calls += "platform $model"
            return PlatformModelState(model, model, "chosen")
        }
    }

    private fun viewModel(api: ModelsApi) = ModelsViewModel(api, onSignedOut = {}, io = dispatcher).also { it.refresh() }

    @Test
    fun readsProvidersAndThePlatformModel() = runTest(dispatcher) {
        val vm = viewModel(FakeApi())
        advanceUntilIdle()
        assertTrue(vm.ui.value.loaded)
        assertEquals(listOf("deepseek", "kimi"), vm.ui.value.providers.map { it.id })
        assertEquals("auto", vm.ui.value.platform.value?.model)
    }

    @Test
    fun keysAreSavedAndDeletedWithoutReadingThemBack() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        var closed = false
        vm.setKey(vm.ui.value.providers[1], "sk-new-key-9876") { closed = true }
        advanceUntilIdle()
        assertTrue(closed)
        assertEquals("sk-...9876", vm.ui.value.providers[1].credential.masked)
        assertEquals(AccountMessage.Done(R.string.models_saved_connection), vm.messages.first())

        vm.setKey(vm.ui.value.providers[0], null) {}
        advanceUntilIdle()
        assertNull(vm.ui.value.providers[0].credential.masked)
        assertEquals(listOf("key kimi sk-new-key-9876", "key deepseek null"), api.calls)
    }

    @Test
    fun enablingAProviderSaysSo() = runTest(dispatcher) {
        val vm = viewModel(FakeApi())
        advanceUntilIdle()
        vm.setEnabled(vm.ui.value.providers[1], true, "Kimi")
        advanceUntilIdle()
        assertTrue(vm.ui.value.providers[1].enabled)
        assertEquals(AccountMessage.Done(R.string.models_enabled_toast, "Kimi"), vm.messages.first())
    }

    @Test
    fun platformModelSavesAndRevertsWhenLocked() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.choosePlatform("deepseek/deepseek-flash")
        advanceUntilIdle()
        assertEquals("deepseek/deepseek-flash", vm.ui.value.platform.value?.model)

        api.failPlatform = ApiException(403, ApiError("setting_locked", "这项设置不能修改。"))
        vm.choosePlatform("auto")
        advanceUntilIdle()
        assertEquals("deepseek/deepseek-flash", vm.ui.value.platform.value?.model)
        assertTrue(vm.ui.value.platform.locked)
    }

    @Test
    fun olderSiteWithoutModelSettingsHidesThem() = runTest(dispatcher) {
        val vm = viewModel(FakeApi().apply {
            providers = null
            platform = null
        })
        advanceUntilIdle()
        assertTrue(vm.ui.value.providersMissing)
        assertTrue(vm.ui.value.platform.missing)
        assertFalse(vm.ui.value.busy)
    }
}
