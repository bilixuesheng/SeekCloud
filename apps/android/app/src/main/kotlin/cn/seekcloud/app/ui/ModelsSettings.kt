package cn.seekcloud.app.ui

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import cn.seekcloud.app.R
import cn.seekcloud.app.settings.DeleteConfirm
import cn.seekcloud.app.settings.ModelProvider
import cn.seekcloud.app.settings.ModelsUi
import cn.seekcloud.app.settings.ModelsViewModel
import cn.seekcloud.app.settings.PlatformCandidate
import cn.seekcloud.app.settings.ProviderModel
import cn.seekcloud.app.settings.shortTokens
import java.time.Instant

/** 每个提供方的卡片上直接列几个模型，多的写"还有 N 个"（照网页）。 */
private const val SHOWN_MODELS = 4

/**
 * 设置里的"模型"（#181，照网页的设置页、照 dsh 的"设置 → 模型"）：平台调用的模型；每个提供方的 key（只写不读，
 * 显示脱敏预览和环境变量的检测）、启用停用、删除、模型和能力；添加提供方另开一页（[onAddProvider]）。
 * 改模型列表和模型选项在网页上做。
 */
@Composable
internal fun ModelsSettingsPage(origin: String, ui: ModelsUi, viewModel: ModelsViewModel, onAddProvider: () -> Unit) {
    val context = LocalContext.current
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    if (!ui.loaded) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (ui.failure != null && !ui.loading) Arrangement.SpaceBetween else Arrangement.Center,
        ) {
            if (ui.failure != null && !ui.loading) {
                Text(
                    stringResource(R.string.settings_load_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = viewModel::refresh) { Text(stringResource(R.string.settings_retry)) }
            } else {
                CircularProgressIndicator()
            }
        }
        return
    }
    val openWeb = { context.startActivity(Intent(Intent.ACTION_VIEW, "$origin/settings/model".toUri())) }

    // 平台调用的模型
    val platform = ui.platform.value
    if (!ui.platform.missing && platform != null) {
        SectionTitle(stringResource(R.string.models_platform))
        val names = platform.candidates.associate { it.ref to it.name }
        Column(Modifier.selectableGroup()) {
            val resolved = platform.resolved?.let { names[it] ?: it }
            ChoiceRow(
                title = stringResource(R.string.models_auto),
                hint = when {
                    resolved == null -> stringResource(R.string.models_no_available)
                    platform.basis == "order" -> stringResource(R.string.models_auto_now_order, resolved)
                    else -> stringResource(R.string.models_auto_now_price, resolved)
                },
                selected = platform.model == "auto",
                enabled = !ui.platform.locked,
            ) { viewModel.choosePlatform("auto") }
            for (candidate in platform.candidates) {
                ChoiceRow(
                    title = candidate.name.ifBlank { candidate.ref },
                    hint = candidateHint(candidate),
                    selected = platform.model == candidate.ref,
                    enabled = !ui.platform.locked && candidate.canSkipThinking,
                ) { viewModel.choosePlatform(candidate.ref) }
            }
        }
        Hint(stringResource(if (ui.platform.locked) R.string.error_setting_locked else R.string.models_platform_hint))
        SectionDivider()
    }

    // 模型服务：每个提供方一张卡片
    if (!ui.providersMissing) {
        SectionTitle(stringResource(R.string.models_service))
        Hint(stringResource(R.string.models_service_hint))
        for (provider in ui.providers) {
            ProviderCard(provider, ui.busy, onKey = { editing = provider.id }, viewModel = viewModel)
        }
        OutlinedButton(onClick = onAddProvider, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
            Icon(painterResource(R.drawable.ic_add), contentDescription = null)
            Text(stringResource(R.string.models_add_provider), modifier = Modifier.padding(start = 8.dp))
        }
        ActionRow(
            title = stringResource(R.string.models_manage),
            hint = stringResource(R.string.settings_models_web_hint),
            action = stringResource(R.string.settings_web),
            onAction = openWeb,
        )
    }

    val provider = ui.providers.firstOrNull { it.id == editing }
    if (provider != null) {
        KeyDialog(provider, ui.busy, onDismiss = { editing = null }) { key -> viewModel.setKey(provider, key) { editing = null } }
    }
    ui.deleting?.let { DeleteDialog(it, viewModel) }
}

/** 删除提供方前确认：连同它的 key 和模型列表一起删；有会话用着它的模型时写明。 */
@Composable
private fun DeleteDialog(confirm: DeleteConfirm, viewModel: ModelsViewModel) {
    val name = providerName(confirm.provider.id, confirm.provider.name)
    AlertDialog(
        onDismissRequest = viewModel::cancelDelete,
        title = { Text(stringResource(R.string.models_delete_title, name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.models_delete_body))
                if (confirm.sessions > 0) {
                    Text(pluralStringResource(R.plurals.models_delete_sessions, confirm.sessions, confirm.sessions))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.confirmDelete(name) }) {
                Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = viewModel::cancelDelete) { Text(stringResource(R.string.cancel)) } },
    )
}

/** 一张提供方的卡片：名字、类型、key 的状态、启用开关、几个模型。 */
@Composable
private fun ProviderCard(provider: ModelProvider, busy: Boolean, onKey: () -> Unit, viewModel: ModelsViewModel) {
    val context = LocalContext.current
    val name = providerName(provider.id, provider.name)
    val kind = stringResource(
        when (provider.kind) {
            "deepseek" -> R.string.models_kind_deepseek
            "catalog" -> R.string.models_kind_catalog
            else -> R.string.models_kind_custom
        },
    )
    val credential = provider.credential
    val keyStatus = when {
        credential.masked != null -> stringResource(R.string.models_key_saved, credential.masked)
        credential.envDetected != null -> stringResource(R.string.models_key_env, credential.envDetected)
        credential.env.isNotEmpty() -> stringResource(R.string.models_key_missing_env, credential.env.joinToString(" / "))
        else -> stringResource(R.string.models_key_missing)
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                val status = if (provider.enabled) kind else "$kind · ${stringResource(R.string.models_disabled)}"
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val enableLabel = stringResource(R.string.models_enable, name)
            Switch(
                checked = provider.enabled,
                enabled = !busy,
                onCheckedChange = { viewModel.setEnabled(provider, it, name) },
                modifier = Modifier.semantics { contentDescription = enableLabel },
            )
        }
        ActionRow(title = stringResource(R.string.models_api_key), hint = keyStatus, action = stringResource(R.string.common_change), onAction = onKey)
        provider.keyRejectedAt?.let { at ->
            val time = runCatching {
                DateUtils.formatDateTime(
                    context,
                    Instant.parse(at).toEpochMilli(),
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
                )
            }.getOrDefault(at)
            Hint(stringResource(R.string.models_key_rejected, time), error = true)
        }
        if (provider.models.isEmpty()) {
            Hint(stringResource(R.string.models_no_models_yet))
        } else {
            for (model in provider.models.take(SHOWN_MODELS)) ModelLine(model)
            val more = provider.models.size - SHOWN_MODELS
            // 不是界面文案：只写个数（"+3"），两种语言一样
            if (more > 0) Hint("+$more")
        }
        // 内置的 DeepSeek 不能删，只能停用
        if (provider.kind != "deepseek") {
            TextButton(onClick = { viewModel.askDelete(provider) }, enabled = !busy, modifier = Modifier.padding(start = 12.dp)) {
                Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** 一个模型：名字，下面一行是上下文、思考档位（照网页模型列表的一行，App 上只看）。 */
@Composable
private fun ModelLine(model: ProviderModel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp)) {
        Text(model.name.ifBlank { model.id }, style = MaterialTheme.typography.bodyMedium)
        val efforts = model.efforts.map { effortName(it) }
        val parts = buildList {
            if (model.contextWindow > 0) add(shortTokens(model.contextWindow))
            if (efforts.isNotEmpty()) add(efforts.joinToString(" / "))
        }
        if (parts.isNotEmpty()) {
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 候选模型下面一行：提供方、估一次调用的价钱；不能关掉思考的写明（不能选）。 */
@Composable
private fun candidateHint(candidate: PlatformCandidate): String {
    val price = when {
        !candidate.canSkipThinking -> stringResource(R.string.models_always_thinks)
        candidate.callCost == null -> stringResource(R.string.models_no_price)
        candidate.callCost < 0.0001 -> stringResource(R.string.models_per_call_tiny)
        else -> stringResource(R.string.models_per_call, "$%.4f".format(candidate.callCost))
    }
    return listOf(candidate.providerName, price).filter { it.isNotBlank() }.joinToString(" · ")
}

/** 单选的一行。 */
@Composable
private fun ChoiceRow(title: String, hint: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.padding(start = 8.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * 填 key 的弹窗（照 dsh 的 API 密钥输入框）：原文不显示，只写不读；已保存过的可以删掉，删了以后读环境变量。
 */
@Composable
private fun KeyDialog(provider: ModelProvider, busy: Boolean, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    // key 不放进保存的页面状态（只在内存里）
    var key by remember { mutableStateOf("") }
    val credential = provider.credential
    val env = credential.env.joinToString(" / ")
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.models_api_key)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(providerName(provider.id, provider.name), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.models_api_key)) },
                    placeholder = { Text(stringResource(R.string.models_key_enter)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                val hint = when {
                    key.isNotBlank() && credential.masked != null -> stringResource(R.string.models_key_replace)
                    key.isNotBlank() -> stringResource(R.string.models_key_use_new)
                    credential.envDetected != null -> stringResource(R.string.models_key_env_detected, credential.envDetected)
                    env.isNotEmpty() -> stringResource(R.string.models_key_env_missing, env)
                    else -> null
                }
                if (hint != null) {
                    Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (credential.masked != null) {
                    TextButton(onClick = { onSave(null) }, enabled = !busy) {
                        Text(
                            if (env.isNotEmpty()) {
                                stringResource(R.string.models_key_delete_env, env)
                            } else {
                                stringResource(R.string.models_key_delete)
                            },
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(key) }, enabled = key.isNotBlank() && !busy) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}
