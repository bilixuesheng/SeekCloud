package cn.seekcloud.app.ui

import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import cn.seekcloud.app.R
import cn.seekcloud.app.settings.GitHubDataUi
import cn.seekcloud.app.settings.GitHubDataViewModel
import java.time.Instant
import kotlinx.coroutines.delay

/**
 * 设置里的"GitHub"（#181，照网页）：关联的账号，Agent 在 GitHub 上留的 AI 标识的两个开关。
 * 关联要在浏览器里授权：打开网页上的这一页（网页用自己的登录状态，App 的设备令牌不给浏览器）。
 */
@Composable
internal fun GitHubSettingsPage(origin: String, ui: GitHubDataUi, viewModel: GitHubDataViewModel) {
    val context = LocalContext.current
    var confirmUnlink by rememberSaveable { mutableStateOf(false) }
    if (!loadedOrRetry(ui, viewModel::refresh)) return
    val github = ui.github
    if (!ui.githubMissing && github != null) {
        SectionTitle(stringResource(R.string.ai_labels_accounts))
        val login = github.login.takeIf { github.connected }
        ActionRow(
            title = "GitHub",
            hint = login ?: stringResource(R.string.github_not_connected),
            action = stringResource(if (login != null) R.string.github_unlink else R.string.github_connect),
            danger = login != null,
            secondary = if (login != null && github.installUrl.isNotBlank()) stringResource(R.string.github_install) else null,
            onSecondary = { context.startActivity(Intent(Intent.ACTION_VIEW, github.installUrl.toUri())) },
        ) {
            if (login != null) {
                confirmUnlink = true
            } else {
                context.startActivity(Intent(Intent.ACTION_VIEW, "$origin/settings/github".toUri()))
            }
        }
    }
    val labels = ui.labels.value
    if (!ui.labels.missing && labels != null) {
        SectionDivider()
        SectionTitle(stringResource(R.string.ai_labels_title))
        SwitchRow(
            title = stringResource(R.string.ai_labels_signature),
            hint = stringResource(R.string.ai_labels_signature_hint),
            checked = labels.signature,
            enabled = !ui.labels.locked,
            onChange = viewModel::setSignature,
        )
        SwitchRow(
            title = stringResource(R.string.ai_labels_trailer),
            hint = stringResource(R.string.ai_labels_trailer_hint),
            checked = labels.commitTrailer,
            enabled = !ui.labels.locked,
            onChange = viewModel::setCommitTrailer,
        )
        SettingsHint(stringResource(if (ui.labels.locked) R.string.error_setting_locked else R.string.ai_labels_hint))
    }
    if (confirmUnlink) {
        ConfirmDialog(
            title = stringResource(R.string.github_unlink_title),
            body = stringResource(R.string.github_unlink_body),
            confirm = stringResource(R.string.github_unlink),
            onConfirm = {
                confirmUnlink = false
                viewModel.unlinkGitHub()
            },
            onDismiss = { confirmUnlink = false },
        )
    }
}

/**
 * 设置里的"数据"（#181，照网页）：导出账户数据，打包好了下载。下载存到用户在系统的"保存到"里选的位置，
 * App 不用存储权限。打包的时候每 5 秒读一次状态。
 */
@Composable
internal fun DataSettingsPage(ui: GitHubDataUi, viewModel: GitHubDataViewModel) {
    val context = LocalContext.current
    if (!loadedOrRetry(ui, viewModel::refresh)) return
    if (ui.exportMissing) return
    LaunchedEffect(ui.exporting) {
        while (ui.exporting) {
            delay(5_000)
            viewModel.refreshExport()
        }
    }
    val latest = ui.export?.latest
    val expiresAt = latest?.expiresAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
    val downloadable = latest?.status == "ready" && expiresAt != null && expiresAt > System.currentTimeMillis()
    val next = ui.export?.nextAvailableAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val id = latest?.id
        if (uri != null && id != null) viewModel.download(id) { context.contentResolver.openOutputStream(uri) }
    }
    fun time(ms: Long) = DateUtils.formatDateTime(
        context,
        ms,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )
    SectionTitle(stringResource(R.string.data_title))
    val hint = when {
        ui.exporting -> stringResource(R.string.data_building)
        downloadable -> stringResource(R.string.data_ready, time(expiresAt))
        latest?.status == "failed" -> stringResource(R.string.data_failed)
        else -> stringResource(R.string.data_export_hint)
    }
    val size = latest?.sizeBytes
    ActionRow(
        title = stringResource(R.string.data_export),
        hint = hint,
        action = when {
            ui.downloading || ui.exporting -> stringResource(R.string.data_preparing)
            downloadable && size != null -> stringResource(R.string.data_download_size, Formatter.formatShortFileSize(context, size))
            downloadable -> stringResource(R.string.data_download)
            else -> stringResource(R.string.data_export_button)
        },
    ) {
        when {
            ui.downloading || ui.exporting || ui.busy -> Unit
            downloadable -> save.launch("seekcloud-export.zip")
            else -> viewModel.requestExport()
        }
    }
    if (!ui.exporting && !downloadable && next != null && next > System.currentTimeMillis()) {
        SettingsHint(stringResource(R.string.data_next_at, time(next)))
    }
}

/** 还没读到时转圈或者给"重试"；读到了返回 true。 */
@Composable
private fun loadedOrRetry(ui: GitHubDataUi, onRetry: () -> Unit): Boolean {
    if (ui.loaded) return true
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
            TextButton(onClick = onRetry) { Text(stringResource(R.string.settings_retry)) }
        } else {
            CircularProgressIndicator()
        }
    }
    return false
}

/** 带开关的一行（整行能点，读屏读成开关）。 */
@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun SettingsHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
    )
}
