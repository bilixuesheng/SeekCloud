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
class AccountViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private class FakeApi : AccountApi {
        var nickname: String? = "Ada"
        var twoFactor: TwoFactorStatus? = TwoFactorStatus(false, 0)
        var devices = mutableListOf(
            LoginDevice("d1", "app", "Pixel 9", current = true, createdAt = "2026-11-01T00:00:00Z"),
            LoginDevice("d2", "browser", "Chrome", createdAt = "2026-11-02T00:00:00Z", lastUsedAt = "2026-11-03T00:00:00Z"),
        )
        var failRead: Exception? = null
        var failWrite: Exception? = null
        val calls = mutableListOf<String>()

        override fun nickname(): String? {
            failRead?.let { throw it }
            return nickname
        }

        override fun setNickname(nickname: String): String {
            failWrite?.let { throw it }
            calls += "nickname $nickname"
            this.nickname = nickname
            return nickname
        }

        override fun changePassword(current: String, new: String, code: String?) {
            failWrite?.let { throw it }
            calls += "password $current $new $code"
        }

        override fun twoFactor(): TwoFactorStatus? {
            failRead?.let { throw it }
            return twoFactor
        }

        override fun setupTwoFactor(password: String): TwoFactorSetup {
            failWrite?.let { throw it }
            calls += "setup $password"
            return TwoFactorSetup("JBSWY3DPEHPK3PXP", "otpauth://totp/x", "token-1")
        }

        override fun enableTwoFactor(setupToken: String, code: String): List<String> {
            failWrite?.let { throw it }
            calls += "enable $setupToken $code"
            return listOf("aaaa-bbbb", "cccc-dddd")
        }

        override fun disableTwoFactor(password: String, code: String) {
            failWrite?.let { throw it }
            calls += "disable $password $code"
        }

        override fun regenerateRecoveryCodes(password: String, code: String): List<String> {
            failWrite?.let { throw it }
            calls += "regenerate $password $code"
            return listOf("eeee-ffff")
        }

        override fun devices(): List<LoginDevice> {
            failRead?.let { throw it }
            return devices.toList()
        }

        override fun logoutDevice(id: String) {
            failWrite?.let { throw it }
            calls += "logout $id"
            devices.removeAll { it.id == id }
        }

        override fun logoutAll() {
            calls += "logout-all"
        }
    }

    private fun viewModel(
        api: AccountApi,
        onSignedOut: () -> Unit = {},
        onNickname: (String?) -> Unit = {},
    ) = AccountViewModel(api, onSignedOut, onNickname, io = dispatcher).also { it.refresh() }

    @Test
    fun readsNicknameTwoFactorAndDevices() = runTest(dispatcher) {
        val vm = viewModel(FakeApi())
        advanceUntilIdle()
        val ui = vm.ui.value
        assertTrue(ui.loaded)
        assertEquals("Ada", ui.nickname)
        assertEquals(false, ui.twoFactor?.enabled)
        assertEquals(listOf("d1", "d2"), ui.devices.map { it.id })
    }

    @Test
    fun olderSiteWithoutTwoFactorHidesIt() = runTest(dispatcher) {
        val vm = viewModel(FakeApi().apply { twoFactor = null })
        advanceUntilIdle()
        assertTrue(vm.ui.value.twoFactorMissing)
    }

    @Test
    fun signedOutDeviceGoesBackToSignIn() = runTest(dispatcher) {
        var signedOut = false
        viewModel(FakeApi().apply { failRead = ApiException(401, null) }, onSignedOut = { signedOut = true })
        advanceUntilIdle()
        assertTrue(signedOut)
    }

    @Test
    fun nicknameIsSavedAndPassedOn() = runTest(dispatcher) {
        var passed: String? = null
        var closed = false
        val api = FakeApi()
        val vm = viewModel(api, onNickname = { passed = it })
        advanceUntilIdle()
        vm.setNickname("  Grace ", onSuccess = { closed = true })
        advanceUntilIdle()
        assertEquals("nickname Grace", api.calls.single())
        assertEquals("Grace", vm.ui.value.nickname)
        assertEquals("Grace", passed)
        assertTrue(closed)
    }

    @Test
    fun passwordsThatDoNotMatchAreNotSent() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.changePassword("old", "new-password", "other-password", null) {}
        assertEquals(AccountMessage.Done(R.string.password_mismatch), vm.messages.first())
        assertTrue(api.calls.isEmpty())

        var closed = false
        vm.changePassword("old", "new-password", "new-password", "123456") { closed = true }
        advanceUntilIdle()
        assertEquals("password old new-password 123456", api.calls.single())
        assertEquals(AccountMessage.Done(R.string.password_changed), vm.messages.first())
        assertTrue(closed)
    }

    @Test
    fun wrongPasswordKeepsTheDialogOpen() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        val wrong = ApiException(400, ApiError("wrong_password", "密码错误。"))
        api.failWrite = wrong
        var closed = false
        vm.changePassword("bad", "new-password", "new-password", null) { closed = true }
        advanceUntilIdle()
        assertFalse(closed)
        assertEquals(AccountMessage.Failed(wrong), vm.messages.first())
        assertFalse(vm.ui.value.busy)
    }

    @Test
    fun turningOnTwoFactorShowsTheRecoveryCodesOnce() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.startTwoFactor("pw")
        advanceUntilIdle()
        assertEquals("token-1", vm.ui.value.setup?.setupToken)

        vm.enableTwoFactor("123456")
        advanceUntilIdle()
        assertEquals(listOf("setup pw", "enable token-1 123456"), api.calls)
        assertNull(vm.ui.value.setup)
        assertEquals(listOf("aaaa-bbbb", "cccc-dddd"), vm.ui.value.recoveryCodes)
        assertEquals(TwoFactorStatus(true, 2), vm.ui.value.twoFactor)
        vm.dismissRecoveryCodes()
        assertNull(vm.ui.value.recoveryCodes)
    }

    @Test
    fun expiredSetupGoesBackToThePasswordStep() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.startTwoFactor("pw")
        advanceUntilIdle()
        api.failWrite = ApiException(400, ApiError("setup_expired", "设置已超时。"))
        vm.enableTwoFactor("123456")
        advanceUntilIdle()
        assertNull(vm.ui.value.setup)
        assertNull(vm.ui.value.recoveryCodes)
    }

    @Test
    fun turningOffAndRegenerating() = runTest(dispatcher) {
        val api = FakeApi().apply { twoFactor = TwoFactorStatus(true, 2) }
        val vm = viewModel(api)
        advanceUntilIdle()
        vm.regenerateRecoveryCodes("pw", "123456") {}
        advanceUntilIdle()
        assertEquals(listOf("eeee-ffff"), vm.ui.value.recoveryCodes)
        assertEquals(TwoFactorStatus(true, 1), vm.ui.value.twoFactor)
        vm.disableTwoFactor("pw", "eeee-ffff") {}
        advanceUntilIdle()
        assertEquals(false, vm.ui.value.twoFactor?.enabled)
        assertEquals(listOf("regenerate pw 123456", "disable pw eeee-ffff"), api.calls)
    }

    @Test
    fun signingOutAnotherDeviceAndEverywhere() = runTest(dispatcher) {
        var signedOut = false
        val api = FakeApi()
        val vm = viewModel(api, onSignedOut = { signedOut = true })
        advanceUntilIdle()
        vm.logoutDevice(vm.ui.value.devices[1], "Chrome")
        advanceUntilIdle()
        assertEquals(listOf("d1"), vm.ui.value.devices.map { it.id })
        assertEquals(AccountMessage.Done(R.string.device_logged_out, "Chrome"), vm.messages.first())

        vm.logoutAll()
        advanceUntilIdle()
        assertEquals("logout-all", api.calls.last())
        assertTrue(signedOut)
    }
}
