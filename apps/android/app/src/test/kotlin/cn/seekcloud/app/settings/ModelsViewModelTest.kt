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
        var urlCheck = UrlCheck()
        var probed = listOf(
            ProbedModel("gpt-x", known = KnownModel("gpt-x", "GPT X", "openai", "OpenAI", contextWindow = 400_000, efforts = listOf("minimal", "low", "high"), cost = listOf(1.25, 10.0))),
            ProbedModel("mystery-1"),
        )
        val known = listOf(
            KnownModel("claude-sonnet", "Claude Sonnet", "anthropic", "Anthropic", "anthropic-messages", 200_000, 64_000, listOf("text", "image"), listOf("off", "low", "high"), wire = mapOf("off" to "none")),
        )
        val added = mutableListOf<NewProvider>()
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

        override fun catalog() = listOf(
            CatalogEntry("kimi", "Kimi", added = true),
            CatalogEntry("openai", "OpenAI", env = listOf("OPENAI_API_KEY"), protocols = listOf("openai-responses"), models = 40),
        )

        override fun knownModels(query: String?, provider: String?, limit: Int): List<KnownModel> {
            calls += "known $query"
            return known.filter { query == null || it.id.contains(query) || it.name.contains(query, ignoreCase = true) }
        }

        override fun probe(api: String, baseUrl: String, apiKey: String?): List<ProbedModel> {
            calls += "probe $api $baseUrl $apiKey"
            return probed
        }

        override fun checkUrl(url: String) = urlCheck

        override fun addProvider(provider: NewProvider): ModelProvider {
            added += provider
            return ModelProvider(provider.id, provider.name ?: "", provider.kind)
        }

        override fun sessionsUsing(id: String) = 3

        override fun deleteProvider(id: String) {
            calls += "delete $id"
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
    fun addsACatalogProviderWithItsKey() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.openAdd()
        advanceUntilIdle()
        val catalog = vm.add.value!!.catalog!!
        vm.chooseCatalog(catalog.first { it.id == "openai" })
        vm.setCatalogKey("  sk-openai  ")
        vm.saveCatalog("OpenAI")
        advanceUntilIdle()
        assertEquals(listOf(NewProvider(kind = "catalog", id = "openai", apiKey = "sk-openai")), api.added)
        assertEquals("openai", vm.ui.value.providers.last().id)
        assertNull(vm.add.value)
        assertEquals(AccountMessage.Done(R.string.models_added, "OpenAI"), vm.messages.first())
    }

    @Test
    fun customProviderModelsComeFromTheEndpointTheCatalogOrAnId() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.openAdd()
        vm.addTab(AddTab.Custom)
        vm.editCustom { it.copy(id = "My-Gateway", baseUrl = "https://gw.example/v1", key = "sk-gw") }
        assertEquals("my-gateway", vm.add.value!!.custom.id)

        vm.probe()
        advanceUntilIdle()
        assertEquals(listOf("probe openai-completions https://gw.example/v1 sk-gw"), api.calls.filter { it.startsWith("probe") })
        val (gpt, mystery) = vm.add.value!!.probed!!
        vm.toggleProbed(gpt)
        vm.toggleProbed(mystery)
        vm.toggleProbed(mystery)
        val added = vm.add.value!!.custom.models
        assertEquals(listOf("gpt-x"), added.map { it.id })
        // 认得出来的照目录填好：上下文、价格、思考档位（没有关闭的模型也照样）
        assertEquals(400_000L, added[0].contextWindow)
        assertEquals(listOf(1.25, 10.0), added[0].cost)
        assertEquals(mapOf("minimal" to "minimal", "low" to "low", "high" to "high"), added[0].reasoningEfforts)

        // 搜 dsh 内置目录，以输入的 ID 添加时认出同一个模型
        vm.searchKnown("sonnet")
        advanceUntilIdle()
        assertEquals(listOf("claude-sonnet"), vm.add.value!!.found.map { it.id })
        vm.addById("Claude.Sonnet")
        val sonnet = vm.add.value!!.custom.models.last()
        assertEquals("Claude.Sonnet", sonnet.id)
        assertEquals(listOf("text", "image"), sonnet.input)
        // OpenAI 兼容的协议照目录的参数值：关闭发 none
        assertEquals(mapOf("off" to "none", "low" to "low", "high" to "high"), sonnet.reasoningEfforts)

        // 换成 Gemini：关闭和极低以外的保留，参数值改回档位名
        vm.editCustom { it.copy(protocol = "google-generative-ai") }
        assertEquals(mapOf("low" to "low", "high" to "high"), vm.add.value!!.custom.models.last().reasoningEfforts)

        vm.removeModel("gpt-x")
        assertEquals(listOf("Claude.Sonnet"), vm.add.value!!.custom.models.map { it.id })
    }

    @Test
    fun aPlaintextOrInternalAddressNeedsConfirming() = runTest(dispatcher) {
        val api = FakeApi().apply { urlCheck = UrlCheck(plaintext = true, internal = true) }
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.openAdd()
        vm.editCustom { it.copy(id = "local", baseUrl = "http://10.0.0.2:8000/v1", keyEnv = " LOCAL_KEY ") }
        // 一个模型都没有时不能保存
        vm.saveCustom("local")
        advanceUntilIdle()
        assertTrue(api.added.isEmpty())

        vm.addById("qwen3")
        vm.saveCustom("local")
        advanceUntilIdle()
        assertEquals(listOf(R.string.models_url_plaintext, R.string.models_url_internal), vm.add.value!!.urlWarnings)
        assertTrue(api.added.isEmpty())

        vm.saveCustom("local", confirmed = true)
        advanceUntilIdle()
        val saved = api.added.single()
        assertEquals("custom", saved.kind)
        assertEquals("openai-completions", saved.api)
        assertEquals("LOCAL_KEY", saved.apiKeyEnv)
        assertNull(saved.apiKey)
        assertEquals(listOf(ModelSpec("qwen3")), saved.models)
        assertNull(vm.add.value)
    }

    @Test
    fun deletingAProviderAsksFirstAndSaysHowManySessionsUseIt() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.askDelete(vm.ui.value.providers[1])
        advanceUntilIdle()
        assertEquals(3, vm.ui.value.deleting?.sessions)
        vm.cancelDelete()
        assertNull(vm.ui.value.deleting)
        assertTrue(api.calls.none { it.startsWith("delete") })

        vm.askDelete(vm.ui.value.providers[1])
        advanceUntilIdle()
        vm.confirmDelete("Kimi")
        advanceUntilIdle()
        assertEquals(listOf("delete kimi"), api.calls.filter { it.startsWith("delete") })
        assertEquals(listOf("deepseek"), vm.ui.value.providers.map { it.id })
        assertEquals(AccountMessage.Done(R.string.models_deleted, "Kimi"), vm.messages.first())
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
