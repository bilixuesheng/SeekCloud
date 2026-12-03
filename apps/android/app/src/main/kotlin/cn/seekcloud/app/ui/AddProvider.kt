package cn.seekcloud.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.seekcloud.app.R
import cn.seekcloud.app.settings.AddProviderUi
import cn.seekcloud.app.settings.AddTab
import cn.seekcloud.app.settings.CatalogEntry
import cn.seekcloud.app.settings.MODEL_PROTOCOLS
import cn.seekcloud.app.settings.ModelFacts
import cn.seekcloud.app.settings.ModelsViewModel
import cn.seekcloud.app.settings.factsOf
import cn.seekcloud.app.settings.looksLikeModelId
import cn.seekcloud.app.settings.pricePair
import cn.seekcloud.app.settings.protocolLabel
import cn.seekcloud.app.settings.shortTokens

/**
 * "添加模型提供商"（#181，照网页的 `AddProvider`、照 dsh）：默认在"第三方模型提供商"，从目录里选一个、填 key 就行
 * （地址、协议、模型列表由目录给）；"自定义模型 API" 给中转站、公司网关、自建服务：Provider ID、显示名称、基础 URL、
 * API 协议、凭据和至少一个模型（"添加模型"另开一页）。
 */
@Composable
internal fun AddProviderPage(form: AddProviderUi, viewModel: ModelsViewModel, onAddModels: () -> Unit) {
    val tabs = listOf(AddTab.Catalog to R.string.models_third_party, AddTab.Custom to R.string.models_custom_api)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
        tabs.forEachIndexed { index, (tab, label) ->
            SegmentedButton(
                selected = form.tab == tab,
                onClick = { viewModel.addTab(tab) },
                shape = SegmentedButtonDefaults.itemShape(index, tabs.size),
                label = { Text(stringResource(label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
    when (form.tab) {
        AddTab.Catalog -> CatalogForm(form, viewModel)
        AddTab.Custom -> CustomForm(form, viewModel, onAddModels)
    }
    if (form.urlWarnings.isNotEmpty()) {
        val name = form.custom.name.ifBlank { form.custom.id }
        AlertDialog(
            onDismissRequest = viewModel::dismissUrlWarnings,
            title = { Text(stringResource(R.string.models_confirm_url)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (warning in form.urlWarnings) Text(stringResource(warning))
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.saveCustom(name, confirmed = true) }) { Text(stringResource(R.string.models_add_anyway)) }
            },
            dismissButton = { TextButton(onClick = viewModel::dismissUrlWarnings) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** 第三方：搜目录、选一个、填 key（不填读环境变量）。 */
@Composable
private fun CatalogForm(form: AddProviderUi, viewModel: ModelsViewModel) {
    val chosen = form.chosen
    if (chosen == null) {
        var query by rememberSaveable { mutableStateOf("") }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            label = { Text(stringResource(R.string.models_search_provider)) },
            placeholder = { Text(stringResource(R.string.models_search_provider_hint)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
        )
        val catalog = form.catalog
        when {
            catalog == null && form.catalogFailed -> Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.settings_load_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = viewModel::retryCatalog) { Text(stringResource(R.string.settings_retry)) }
            }
            catalog == null -> Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator()
            }
            else -> {
                val q = query.trim().lowercase()
                val labels = catalog.associate { it.id to providerName(it.id, it.name) }
                val shown = catalog.filter { entry ->
                    !entry.added && (q.isEmpty() || entry.id.contains(q) || entry.name.lowercase().contains(q) ||
                        labels[entry.id].orEmpty().lowercase().contains(q))
                }
                for (entry in shown) {
                    CatalogRow(labels[entry.id].orEmpty(), catalogLine(entry)) { viewModel.chooseCatalog(entry) }
                }
                if (shown.isEmpty()) Hint(stringResource(R.string.models_no_provider_match))
            }
        }
        return
    }

    val name = providerName(chosen.id, chosen.name)
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            val line = listOf(
                chosen.id,
                chosen.protocols.joinToString(" / ") { protocolLabel(it) },
                pluralStringResource(R.plurals.models_model_count, chosen.models, chosen.models),
            ).filter { it.isNotBlank() }.joinToString(" · ")
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = { viewModel.chooseCatalog(null) }, enabled = !form.saving) { Text(stringResource(R.string.models_change)) }
    }
    KeyField(
        value = form.catalogKey,
        onValue = viewModel::setCatalogKey,
        env = chosen.env.joinToString(" / "),
        envDetected = chosen.envDetected,
    )
    Hint(stringResource(R.string.models_env_hint))
    SaveRow(saving = form.saving, enabled = true) { viewModel.saveCatalog(name) }
}

/** 目录里一个提供方下面那一行：ID、模型个数、检测到的环境变量。 */
@Composable
private fun catalogLine(entry: CatalogEntry): String = buildList {
    add(entry.id)
    add(pluralStringResource(R.plurals.models_model_count, entry.models, entry.models))
    entry.envDetected?.let { add(stringResource(R.string.models_detected, it)) }
}.joinToString(" · ")

@Composable
private fun CatalogRow(title: String, line: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 自定义接口：Provider ID、显示名称、基础 URL、协议、key、环境变量名和模型列表。 */
@Composable
private fun CustomForm(form: AddProviderUi, viewModel: ModelsViewModel, onAddModels: () -> Unit) {
    val draft = form.custom
    val edit = viewModel::editCustom
    val fieldModifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp)
    OutlinedTextField(
        value = draft.id,
        onValueChange = { value -> edit { it.copy(id = value.take(40)) } },
        singleLine = true,
        // 不是界面文案：和网页、dsh 一样写 Provider ID
        label = { Text("Provider ID") },
        placeholder = { Text("my-gateway") },
        isError = draft.id.isNotEmpty() && !draft.idValid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        modifier = fieldModifier,
    )
    Hint(stringResource(R.string.models_provider_id_hint), error = draft.id.isNotEmpty() && !draft.idValid)
    OutlinedTextField(
        value = draft.name,
        onValueChange = { value -> edit { it.copy(name = value.take(60)) } },
        singleLine = true,
        label = { Text(stringResource(R.string.models_display_name)) },
        placeholder = { Text(draft.id.ifEmpty { stringResource(R.string.models_name_placeholder) }) },
        modifier = fieldModifier,
    )
    OutlinedTextField(
        value = draft.baseUrl,
        onValueChange = { value -> edit { it.copy(baseUrl = value.take(500)) } },
        singleLine = true,
        label = { Text(stringResource(R.string.models_base_url)) },
        placeholder = { Text("https://gateway.example/v1") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        modifier = fieldModifier,
    )
    SectionTitle(stringResource(R.string.models_protocol))
    Column(Modifier.selectableGroup()) {
        for (protocol in MODEL_PROTOCOLS) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(selected = draft.protocol == protocol, role = Role.RadioButton) { edit { it.copy(protocol = protocol) } }
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = draft.protocol == protocol, onClick = null)
                Text(protocolLabel(protocol), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
    Hint(stringResource(R.string.models_protocol_hint, "https://gateway.example/v1beta"))
    KeyField(
        value = draft.key,
        onValue = { value -> edit { it.copy(key = value) } },
        env = draft.keyEnv.trim(),
        envDetected = null,
    )
    OutlinedTextField(
        value = draft.keyEnv,
        onValueChange = { value -> edit { it.copy(keyEnv = value.take(100)) } },
        singleLine = true,
        label = { Text(stringResource(R.string.models_env_name)) },
        placeholder = { Text("MY_GATEWAY_API_KEY") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        modifier = fieldModifier,
    )

    SectionTitle(stringResource(R.string.model_list))
    if (draft.models.isEmpty()) Hint(stringResource(R.string.models_empty))
    for (model in draft.models) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ModelText(
                title = model.name ?: model.id,
                id = model.id.takeIf { model.name != null && model.name != model.id },
                facts = factsText(factsOf(model), custom = true),
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { viewModel.removeModel(model.id) }, enabled = !form.saving) {
                Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.models_remove, model.id))
            }
        }
    }
    OutlinedButton(onClick = onAddModels, enabled = !form.saving, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) {
        Icon(painterResource(R.drawable.ic_add), contentDescription = null)
        Text(stringResource(R.string.models_add_model), modifier = Modifier.padding(start = 8.dp))
    }
    SaveRow(saving = form.saving, enabled = draft.ready) { viewModel.saveCustom(draft.name.trim().ifEmpty { draft.id }) }
}

/** 填 key 的输入框（只写不读，照 dsh 的 API 密钥输入框）：不填时读环境变量。 */
@Composable
private fun KeyField(value: String, onValue: (String) -> Unit, env: String, envDetected: String?) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        singleLine = true,
        label = { Text(stringResource(R.string.models_api_key)) },
        placeholder = {
            Text(stringResource(if (env.isNotEmpty()) R.string.models_key_placeholder_env else R.string.models_key_enter))
        },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
    )
    val hint = when {
        value.isNotBlank() -> stringResource(R.string.models_key_use_new)
        envDetected != null -> stringResource(R.string.models_key_env_detected, envDetected)
        env.isNotEmpty() -> stringResource(R.string.models_key_env_missing, env)
        else -> null
    }
    if (hint != null) Hint(hint)
}

@Composable
private fun SaveRow(saving: Boolean, enabled: Boolean, onSave: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.End) {
        Button(onClick = onSave, enabled = enabled && !saving) {
            Text(stringResource(if (saving) R.string.common_please_wait else R.string.common_save))
        }
    }
}

/**
 * 自定义接口的"添加模型"（照网页的 `AddModels`）：从接口获取列出的模型（认得出来的带着资料），点一下加入、再点一下移出；
 * 按名字搜 dsh 内置目录；搜索框里的文字不在候选里时，可以直接用它作为模型 ID 添加。
 */
@Composable
internal fun AddModelsPage(form: AddProviderUi, viewModel: ModelsViewModel, onDone: () -> Unit) {
    val draft = form.custom
    var query by rememberSaveable { mutableStateOf("") }
    val q = query.trim()
    val match = { id: String, name: String? -> q.isEmpty() || "$id ${name.orEmpty()}".lowercase().contains(q.lowercase()) }
    val probed = form.probed.orEmpty().filter { match(it.id, it.name ?: it.known?.name) }
    val exact = probed.any { it.id == q } || draft.has(q)
    val offerId = looksLikeModelId(q) && !exact

    OutlinedTextField(
        value = query,
        onValueChange = {
            query = it
            viewModel.searchKnown(it)
        },
        singleLine = true,
        label = { Text(stringResource(R.string.models_search_or_id)) },
        placeholder = { Text(stringResource(R.string.models_search_or_id_placeholder)) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = {
            if (offerId) {
                viewModel.addById(q)
                query = ""
                viewModel.searchKnown("")
            }
        }),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
    )
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = viewModel::probe, enabled = draft.baseUrl.isNotBlank() && !form.probing) {
            Text(
                stringResource(
                    when {
                        form.probing -> R.string.models_probing
                        form.probed != null -> R.string.models_reprobe
                        else -> R.string.models_probe
                    },
                ),
            )
        }
        if (draft.baseUrl.isBlank()) {
            Text(
                stringResource(R.string.models_need_base_url),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
    if (offerId) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable {
                    viewModel.addById(q)
                    query = ""
                    viewModel.searchKnown("")
                }
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_add), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.models_add_by_id, q), modifier = Modifier.padding(start = 12.dp))
        }
    }
    if (form.probed != null && (probed.isNotEmpty() || q.isEmpty())) {
        SectionTitle(stringResource(R.string.models_probed_models, probed.size))
        for (model in probed) {
            val known = model.known
            val facts = when {
                known != null -> factsText(factsOf(known, model), custom = false)
                model.contextWindow != null -> stringResource(R.string.models_fact_context, shortTokens(model.contextWindow))
                else -> stringResource(R.string.models_unknown_specs)
            }
            CandidateRow(model.name ?: known?.name, model.id, facts, chosen = draft.has(model.id)) { viewModel.toggleProbed(model) }
        }
    }
    if (form.found.isNotEmpty()) {
        SectionTitle(stringResource(R.string.models_dsh_catalog))
        Hint(stringResource(R.string.models_dsh_catalog_note))
        for (known in form.found) {
            val facts = factsText(factsOf(known), custom = false) + " · " + providerName(known.provider, known.providerName)
            CandidateRow(known.name, known.id, facts, chosen = draft.has(known.id)) { viewModel.toggleKnown(known) }
        }
    }
    if (form.probed == null && q.isEmpty()) {
        Hint(stringResource(if (draft.baseUrl.isNotBlank()) R.string.models_probe_hint else R.string.models_probe_hint_no_url))
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.End) {
        Button(onClick = onDone) { Text(stringResource(R.string.models_done)) }
    }
}

/** 候选的一个模型：勾上是已经在列表里，点一下加入或移出。 */
@Composable
private fun CandidateRow(name: String?, id: String, facts: String, chosen: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = chosen, role = Role.Checkbox, onValueChange = { onClick() })
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = chosen, onCheckedChange = null)
        ModelText(
            title = name?.takeIf { it.isNotBlank() } ?: id,
            id = id.takeIf { !name.isNullOrBlank() && name != id },
            facts = facts,
            modifier = Modifier.padding(start = 8.dp).weight(1f),
        )
    }
}

/** 模型的名字、ID（有名字时）和能力那一行。 */
@Composable
private fun ModelText(title: String, id: String?, facts: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (id != null) {
            Text(id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(facts, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * 一个模型能做什么（照网页的 `modelFacts`、`knownFacts`）：上下文、输出、图片、思考、价格。
 * [custom] 是自定义接口列表里的模型：没填上下文窗口时写明，思考写出档位的范围、价格写两个数；候选只写会不会思考、价格写全。
 */
@Composable
internal fun factsText(facts: ModelFacts, custom: Boolean): String = buildList {
    when {
        facts.context != null -> add(stringResource(R.string.models_fact_context, shortTokens(facts.context)))
        custom -> add(stringResource(R.string.models_fact_no_context))
    }
    if (custom) facts.output?.let { add(stringResource(R.string.models_fact_output, shortTokens(it))) }
    if (facts.image) add(stringResource(R.string.models_fact_image))
    val thinking = facts.thinking
    when {
        thinking.isEmpty() -> add(stringResource(R.string.models_fact_no_thinking))
        custom -> {
            val range = if (thinking.size == 1) effortName(thinking.first()) else "${effortName(thinking.first())}–${effortName(thinking.last())}"
            add(stringResource(if (facts.canSkipThinking) R.string.models_fact_thinking else R.string.models_fact_thinking_forced, range))
        }
        else -> add(stringResource(if (facts.canSkipThinking) R.string.models_fact_thinks else R.string.models_fact_thinks_forced))
    }
    facts.cost?.let { cost ->
        val (input, output) = pricePair(cost)
        add(if (custom) "$input / $output" else stringResource(R.string.models_cost, input, output))
    }
}.joinToString(" · ")
