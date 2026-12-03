package cn.seekcloud.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import cn.seekcloud.app.R
import cn.seekcloud.app.settings.AccountUi
import cn.seekcloud.app.settings.AccountViewModel
import cn.seekcloud.app.settings.LoginDevice
import java.time.Instant
import kotlinx.coroutines.launch

/** 账户里的几个弹窗。 */
private enum class AccountDialog { None, Nickname, Password, EnableTwoFactor, DisableTwoFactor, Regenerate, LogoutAll }

/**
 * 设置里的"账户"（#181，照网页设置窗口的账户）：昵称、管理员密码、两步验证、登录着的设备、在所有设备上退出。
 * 退出当前这台设备走 App 自己的退出登录（[onSignOut]）。
 */
@Composable
internal fun AccountSettings(
    ui: AccountUi,
    viewModel: AccountViewModel,
    onSignOut: () -> Unit,
) {
    var dialog by rememberSaveable { mutableStateOf(AccountDialog.None) }
    var leaving by rememberSaveable { mutableStateOf<String?>(null) }
    val close = { dialog = AccountDialog.None }
    // 两步验证开好了（拿到恢复码）：关掉开启的弹窗，接着显示恢复码
    LaunchedEffect(ui.recoveryCodes) {
        if (ui.recoveryCodes != null && dialog == AccountDialog.EnableTwoFactor) dialog = AccountDialog.None
    }
    if (!ui.loaded) {
        if (ui.failure != null && !ui.loading) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.settings_load_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = viewModel::refresh) { Text(stringResource(R.string.settings_retry)) }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator()
            }
        }
        return
    }

    // 昵称
    ActionRow(
        title = ui.nickname ?: stringResource(R.string.nickname_unset),
        hint = stringResource(R.string.nickname_hint),
        action = stringResource(if (ui.nickname != null) R.string.common_change else R.string.common_set),
    ) { dialog = AccountDialog.Nickname }
    // 管理员密码
    ActionRow(
        title = stringResource(R.string.password_admin),
        hint = stringResource(R.string.password_hint),
        action = stringResource(R.string.common_change),
    ) { dialog = AccountDialog.Password }

    // 两步验证（主站比 App 旧、没有这一项时不显示）
    val twoFactor = ui.twoFactor
    if (!ui.twoFactorMissing && twoFactor != null) {
        SectionDivider()
        SectionTitle(stringResource(R.string.two_factor_title))
        val left = twoFactor.recoveryCodesLeft
        ActionRow(
            title = stringResource(R.string.two_factor_app),
            hint = when {
                !twoFactor.enabled -> stringResource(R.string.two_factor_off_hint)
                left <= 3 -> pluralStringResource(R.plurals.two_factor_on_low, left, left)
                else -> pluralStringResource(R.plurals.two_factor_on, left, left)
            },
            action = stringResource(if (twoFactor.enabled) R.string.two_factor_turn_off else R.string.two_factor_turn_on),
            secondary = if (twoFactor.enabled) stringResource(R.string.two_factor_regenerate) else null,
            onSecondary = { dialog = AccountDialog.Regenerate },
        ) { dialog = if (twoFactor.enabled) AccountDialog.DisableTwoFactor else AccountDialog.EnableTwoFactor }
    }

    // 登录着的设备：当前这台在最前
    if (ui.devices.isNotEmpty()) {
        SectionDivider()
        SectionTitle(stringResource(R.string.account_sessions))
        for (device in ui.devices.sortedByDescending { it.current }) {
            val name = deviceLabel(device)
            ActionRow(
                title = if (device.current) "$name · ${stringResource(R.string.device_current)}" else name,
                hint = deviceHint(device),
                action = stringResource(R.string.device_logout),
            ) { leaving = device.id }
        }
    }
    ActionRow(
        title = stringResource(R.string.account_logout_all),
        hint = stringResource(R.string.account_logout_all_hint),
        action = stringResource(R.string.account_logout_all_confirm),
        danger = true,
    ) { dialog = AccountDialog.LogoutAll }

    when (dialog) {
        AccountDialog.None -> Unit
        AccountDialog.Nickname -> NicknameDialog(ui.nickname.orEmpty(), ui.busy, close) { viewModel.setNickname(it, close) }
        AccountDialog.Password -> PasswordDialog(twoFactor?.enabled == true, ui.busy, close) { current, new, confirm, code ->
            viewModel.changePassword(current, new, confirm, code, close)
        }
        AccountDialog.EnableTwoFactor -> EnableTwoFactorDialog(ui, viewModel) {
            viewModel.cancelTwoFactorSetup()
            close()
        }
        AccountDialog.DisableTwoFactor -> ReauthDialog(
            title = stringResource(R.string.two_factor_disable_title),
            body = stringResource(R.string.two_factor_disable_hint),
            confirm = stringResource(R.string.two_factor_turn_off),
            busy = ui.busy,
            onDismiss = close,
        ) { password, code -> viewModel.disableTwoFactor(password, code, close) }
        AccountDialog.Regenerate -> ReauthDialog(
            title = stringResource(R.string.two_factor_regenerate_title),
            body = null,
            confirm = stringResource(R.string.two_factor_regenerate),
            busy = ui.busy,
            onDismiss = close,
        ) { password, code -> viewModel.regenerateRecoveryCodes(password, code, close) }
        AccountDialog.LogoutAll -> ConfirmDialog(
            title = stringResource(R.string.account_logout_all_title),
            body = stringResource(R.string.account_logout_all_body),
            confirm = stringResource(R.string.account_logout_all_confirm),
            onConfirm = {
                close()
                viewModel.logoutAll()
            },
            onDismiss = close,
        )
    }
    // 退出某一台设备：当前这台就是 App 的退出登录
    val device = ui.devices.firstOrNull { it.id == leaving }
    if (device != null) {
        val name = deviceLabel(device)
        ConfirmDialog(
            title = if (device.current) {
                stringResource(R.string.device_logout_current_title)
            } else {
                stringResource(R.string.device_logout_title, name)
            },
            body = stringResource(if (device.current) R.string.device_logout_current_body else R.string.device_logout_body),
            confirm = stringResource(R.string.device_logout),
            onConfirm = {
                leaving = null
                if (device.current) onSignOut() else viewModel.logoutDevice(device, name)
            },
            onDismiss = { leaving = null },
        )
    }
    // 刚拿到的恢复码：只显示这一次
    ui.recoveryCodes?.let { codes -> RecoveryCodesDialog(codes, viewModel::dismissRecoveryCodes) }
}

/** 设备的名字：App 登录时报的设备名，没有时写"安卓设备""浏览器"（照网页）。 */
@Composable
private fun deviceLabel(device: LoginDevice): String =
    device.deviceName ?: stringResource(if (device.client == "app") R.string.device_android else R.string.device_browser)

/** "安卓 App · 最后使用于 …"（没用过时写登录于什么时候）。时间按系统语言写。 */
@Composable
private fun deviceHint(device: LoginDevice): String {
    val context = LocalContext.current
    val kind = stringResource(if (device.client == "app") R.string.device_app else R.string.device_web)
    val iso = device.lastUsedAt ?: device.createdAt
    val time = runCatching {
        DateUtils.formatDateTime(
            context,
            Instant.parse(iso).toEpochMilli(),
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
        )
    }.getOrDefault(iso)
    return stringResource(if (device.lastUsedAt != null) R.string.device_last_used else R.string.device_signed_in, kind, time)
}

/** 一行：名称、说明，右边一两个按钮（照网页设置里的一行加 pill 按钮）。 */
@Composable
internal fun ActionRow(
    title: String,
    hint: String?,
    action: String,
    danger: Boolean = false,
    secondary: String? = null,
    onSecondary: () -> Unit = {},
    onAction: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (hint != null) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (secondary != null) TextButton(onClick = onSecondary) { Text(secondary) }
        TextButton(onClick = onAction) {
            Text(action, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun NicknameDialog(current: String, busy: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf(current) }
    FormDialog(
        title = stringResource(R.string.nickname_label),
        confirm = stringResource(R.string.common_save),
        busy = busy,
        canConfirm = draft.trim().length <= 20,
        onDismiss = onDismiss,
        onConfirm = { onSave(draft) },
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = { if (it.length <= 20) draft = it },
            singleLine = true,
            label = { Text(stringResource(R.string.nickname_label)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PasswordDialog(
    twoFactor: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (current: String, new: String, confirm: String, code: String?) -> Unit,
) {
    var current by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var new by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    FormDialog(
        title = stringResource(R.string.password_title),
        confirm = stringResource(R.string.password_submit),
        busy = busy,
        canConfirm = current.isNotEmpty() && new.length >= 8 && confirm.isNotEmpty() && (!twoFactor || code.isNotBlank()),
        onDismiss = onDismiss,
        onConfirm = { onSubmit(current, new, confirm, code.takeIf { twoFactor }) },
    ) {
        Text(stringResource(R.string.password_modal_hint), style = MaterialTheme.typography.bodyMedium)
        PasswordField(current, { current = it }, stringResource(R.string.password_current))
        if (twoFactor) CodeField(code, { code = it }, stringResource(R.string.two_factor_code_or_recovery))
        PasswordField(new, { new = it }, stringResource(R.string.setup_new_password))
        PasswordField(confirm, { confirm = it }, stringResource(R.string.password_confirm))
    }
}

/** 关闭两步验证、重新生成恢复码：再输一次密码和验证码（或恢复码）。 */
@Composable
private fun ReauthDialog(
    title: String,
    body: String?,
    confirm: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (password: String, code: String) -> Unit,
) {
    var password by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    FormDialog(
        title = title,
        confirm = confirm,
        busy = busy,
        canConfirm = password.isNotEmpty() && code.isNotBlank(),
        onDismiss = onDismiss,
        onConfirm = { onSubmit(password, code) },
    ) {
        if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium)
        PasswordField(password, { password = it }, stringResource(R.string.password_current))
        CodeField(code, { code = it }, stringResource(R.string.two_factor_code_or_recovery))
    }
}

/**
 * 开启两步验证（照网页）：先输密码拿到密钥，再输一次验证器里的验证码。手机上扫不了自己屏幕上的二维码，
 * 所以给"在验证器 App 中打开"（otpauth 地址交给装着的验证器）和可以复制的密钥。
 */
@Composable
private fun EnableTwoFactorDialog(ui: AccountUi, viewModel: AccountViewModel, onDismiss: () -> Unit) {
    val setup = ui.setup
    if (setup == null) {
        var password by rememberSaveable { mutableStateOf("") }
        FormDialog(
            title = stringResource(R.string.two_factor_enable_title),
            confirm = stringResource(R.string.common_continue),
            busy = ui.busy,
            canConfirm = password.isNotEmpty(),
            onDismiss = onDismiss,
            onConfirm = { viewModel.startTwoFactor(password) },
        ) {
            Text(stringResource(R.string.two_factor_off_hint), style = MaterialTheme.typography.bodyMedium)
            PasswordField(password, { password = it }, stringResource(R.string.password_current))
        }
        return
    }
    // 开好了（拿到恢复码）：这个弹窗由外面关掉，恢复码另起一个
    if (ui.recoveryCodes != null) return
    var code by rememberSaveable { mutableStateOf("") }
    var missing by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    FormDialog(
        title = stringResource(R.string.two_factor_enable_title),
        confirm = stringResource(R.string.two_factor_confirm_enable),
        busy = ui.busy,
        canConfirm = code.trim().length == 6,
        onDismiss = onDismiss,
        onConfirm = { viewModel.enableTwoFactor(code) },
    ) {
        Text(stringResource(R.string.two_factor_scan_hint), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, setup.otpauthUrl.toUri()))
            } catch (_: ActivityNotFoundException) {
                missing = true
            }
        }) { Text(stringResource(R.string.authenticator_open)) }
        if (missing) {
            Text(
                stringResource(R.string.authenticator_missing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Text(stringResource(R.string.two_factor_secret), style = MaterialTheme.typography.labelLarge)
        SelectionContainer {
            Text(setup.secret.chunked(4).joinToString(" "), fontFamily = FontFamily.Monospace)
        }
        TextButton(onClick = {
            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("secret", setup.secret))) }
        }) { Text(stringResource(R.string.two_factor_copy_secret)) }
        CodeField(code, { if (it.length <= 6) code = it.filter(Char::isDigit) }, stringResource(R.string.two_factor_code), digits = true)
    }
}

/** 恢复码：只显示这一次，复制下来再点"我已保存"。 */
@Composable
private fun RecoveryCodesDialog(codes: List<String>, onDone: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.two_factor_save_codes)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.two_factor_codes_hint), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                SelectionContainer {
                    Text(codes.joinToString("\n"), fontFamily = FontFamily.Monospace)
                }
                TextButton(onClick = {
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("codes", codes.joinToString("\n")))) }
                }) { Text(stringResource(R.string.two_factor_copy_codes)) }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.two_factor_saved)) } },
    )
}

/** 填东西的弹窗：确认的按钮在提交时转圈、不能再点。 */
@Composable
private fun FormDialog(
    title: String,
    confirm: String,
    busy: Boolean,
    canConfirm: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                content()
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = canConfirm && !busy) {
                if (busy) {
                    CircularProgressIndicator(Modifier.width(16.dp).height(16.dp), strokeWidth = 2.dp)
                } else {
                    Text(confirm)
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun CodeField(value: String, onChange: (String) -> Unit, label: String, digits: Boolean = false) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = if (digits) KeyboardType.NumberPassword else KeyboardType.Ascii),
        modifier = Modifier.fillMaxWidth(),
    )
}
