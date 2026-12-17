package com.screentrace.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.screentrace.app.R
import com.screentrace.app.data.ai.AiApiProtocol
import com.screentrace.app.data.ai.AiProviderPreset
import com.screentrace.app.data.ai.assessAiEndpointSecurity
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.uikit.SecondaryButton

@Composable
internal fun AiAnalysisGroup(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    activePreset: AiProviderPreset = AiProviderPreset.DEEPSEEK,
    onSelectPreset: (AiProviderPreset) -> Unit = {},
    protocol: AiApiProtocol = AiApiProtocol.OPENAI_COMPATIBLE,
    baseUrl: String,
    model: String,
    customInstruction: String = "",
    includeAppNames: Boolean,
    onIncludeAppNamesChange: (Boolean) -> Unit,
    apiKeySaved: Boolean,
    savedPresetIds: Set<String> = emptySet(),
    testing: Boolean,
    testStatus: Pair<Boolean, String>?,
    fetchingModels: Boolean = false,
    fetchedModels: List<String> = emptyList(),
    fetchModelsError: String? = null,
    onSaveConfig: (String, String, String?, AiApiProtocol, String?) -> Boolean,
    onClearApiKey: () -> Unit,
    onTestConnection: () -> Unit,
    onFetchModels: (String, String?, AiApiProtocol) -> Unit = { _, _, _ -> }
) {
    val palette = LocalFreshPalette.current
    var urlDraft by remember(activePreset, baseUrl) { mutableStateOf(baseUrl) }
    var modelDraft by remember(activePreset, model) { mutableStateOf(model) }
    var protocolDraft by remember(activePreset, protocol) { mutableStateOf(protocol) }
    var customDraft by remember(customInstruction) { mutableStateOf(customInstruction) }
    var keyDraft by remember(activePreset) { mutableStateOf("") }
    var showKeyPlain by remember(activePreset) { mutableStateOf(false) }
    var showAdvanced by remember(activePreset) {
        mutableStateOf(activePreset == AiProviderPreset.CUSTOM)
    }
    var showAllModelsDialog by remember { mutableStateOf(false) }

    val hasUrlWarning = urlDraft.isNotBlank() && assessAiEndpointSecurity(urlDraft).warningMessage != null
    LaunchedEffect(hasUrlWarning) {
        if (hasUrlWarning) showAdvanced = true
    }

    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.ai_online_group_title)) {
        SettingSwitchRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.ai_enable_title),
            subtitle = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.ai_enable_subtitle),
            checked = enabled,
            onCheckedChange = onEnabledChange
        )
        SettingSwitchRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.ai_include_names_title),
            subtitle = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.ai_include_names_subtitle),
            checked = includeAppNames,
            onCheckedChange = onIncludeAppNamesChange
        )
        Text(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.ai_offline_fallback_note),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }

    if (enabled) {
        SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.ai_model_config_title)) {
            // 服务商快捷预设胶囊条
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AiProviderPreset.entries.forEach { preset ->
                    val selected = preset == activePreset
                    val hasSavedKey = preset.id in savedPresetIds
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) palette.primary else palette.surfaceVariant)
                            .clickable { onSelectPreset(preset) }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (hasSavedKey) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (selected) palette.onPrimary else palette.primary)
                            )
                        }
                        Text(
                            text = preset.displayName,
                            style = FreshType.label.copy(
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (selected) palette.onPrimary else palette.onSurface
                        )
                    }
                }
            }

            // API Key（最常用字段置顶）
            OutlinedTextField(
                value = keyDraft,
                onValueChange = { keyDraft = it },
                label = {
                    Text(
                        androidx.compose.ui.res.stringResource(
                            if (apiKeySaved) com.screentrace.app.R.string.ai_api_key_saved
                            else com.screentrace.app.R.string.ai_api_key_label
                        ),
                        style = FreshType.label
                    )
                },
                placeholder = { Text(activePreset.keyHint, style = FreshType.label) },
                singleLine = true,
                visualTransformation = if (showKeyPlain) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { showKeyPlain = !showKeyPlain }) {
                        Text(
                            text = androidx.compose.ui.res.stringResource(
                                if (showKeyPlain) com.screentrace.app.R.string.action_hide
                                else com.screentrace.app.R.string.action_show
                            ),
                            style = FreshType.label,
                            color = palette.primary
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth()
            )
            if (apiKeySaved) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Text(
                        text = stringResource(R.string.ai_clear_saved_key),
                        style = FreshType.label,
                        color = palette.error,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                keyDraft = ""
                                onClearApiKey()
                            }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // 模型名称 + 一键拉取模型列表
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = modelDraft,
                    onValueChange = { modelDraft = it },
                    label = { Text(stringResource(R.string.ai_model_name_label), style = FreshType.label) },
                    placeholder = {
                        Text(
                            activePreset.defaultModel.ifEmpty { "gpt-4o-mini / deepseek-chat" },
                            style = FreshType.label
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (fetchingModels) palette.track else palette.buttonSurface)
                        .clickable(enabled = !fetchingModels) {
                            onFetchModels(
                                urlDraft.trim(),
                                keyDraft.takeIf { it.isNotBlank() },
                                protocolDraft
                            )
                        }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(
                            if (fetchingModels) R.string.ai_fetching_models else R.string.ai_fetch_models_btn
                        ),
                        style = FreshType.label.copy(fontWeight = FontWeight.SemiBold),
                        color = if (fetchingModels) palette.onSurfaceVariant else palette.primary
                    )
                }
            }

            // 推荐或拉取到的模型快捷胶囊
            val chipModels = fetchedModels.ifEmpty { activePreset.suggestedModels }
            if (chipModels.isNotEmpty()) {
                val previewModels = chipModels.take(8)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    previewModels.forEach { candidate ->
                        val active = modelDraft.trim() == candidate
                        Text(
                            text = candidate,
                            style = FreshType.label,
                            color = if (active) palette.onSecondaryContainer else palette.onSurfaceVariant,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (active) palette.secondaryContainer else palette.surfaceVariant
                                )
                                .clickable { modelDraft = candidate }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                    if (chipModels.size > 8) {
                        Text(
                            text = stringResource(R.string.ai_all_models_count, chipModels.size),
                            style = FreshType.label.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.primary,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(palette.surfaceVariant)
                                .clickable { showAllModelsDialog = true }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            fetchModelsError?.let { err ->
                Text(text = err, style = FreshType.label, color = palette.error)
            }

            // 更多选项（接口地址 / 协议 / 分析偏好）
            Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showAdvanced = !showAdvanced }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.ai_advanced_options),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
                Icon(
                    imageVector = if (showAdvanced) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = palette.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = urlDraft,
                        onValueChange = { urlDraft = it },
                        label = { Text(stringResource(R.string.ai_endpoint_url_label), style = FreshType.label) },
                        placeholder = { Text("https://api.openai.com/v1", style = FreshType.label) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Next
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (urlDraft.isNotBlank()) {
                        assessAiEndpointSecurity(urlDraft).warningMessage?.let { warning ->
                            Text(
                                text = warning,
                                style = FreshType.label,
                                color = palette.error
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.ai_protocol_label),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AiApiProtocol.entries.forEach { proto ->
                            val selected = proto == protocolDraft
                            Text(
                                text = proto.label,
                                style = FreshType.label,
                                color = if (selected) palette.onSecondaryContainer else palette.onSurfaceVariant,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (selected) palette.secondaryContainer else palette.surfaceVariant
                                    )
                                    .clickable { protocolDraft = proto }
                                    .padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = customDraft,
                        onValueChange = { customDraft = it.take(300) },
                        label = { Text(stringResource(R.string.ai_custom_pref_label), style = FreshType.label) },
                        placeholder = { Text(stringResource(R.string.ai_custom_pref_hint), style = FreshType.label) },
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // 保存 + 测试连接
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SecondaryButton(
                    text = stringResource(R.string.sync_save_config_btn),
                    onClick = {
                        if (onSaveConfig(
                                urlDraft.trim(),
                                modelDraft.trim(),
                                keyDraft.takeIf { it.isNotBlank() },
                                protocolDraft,
                                customDraft.trim()
                            )
                        ) {
                            keyDraft = ""
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                SecondaryButton(
                    text = stringResource(if (testing) R.string.ai_testing_btn else R.string.sync_test_btn),
                    enabled = !testing,
                    onClick = {
                        if (onSaveConfig(
                                urlDraft.trim(),
                                modelDraft.trim(),
                                keyDraft.takeIf { it.isNotBlank() },
                                protocolDraft,
                                customDraft.trim()
                            )
                        ) {
                            keyDraft = ""
                            onTestConnection()
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            testStatus?.let { (ok, message) ->
                Text(
                    text = message,
                    style = FreshType.label,
                    color = if (ok) palette.primary else palette.error
                )
            }
            Text(
                text = stringResource(R.string.ai_key_storage_note),
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
        }
    }

    if (showAllModelsDialog) {
        ModelPickerDialog(
            models = fetchedModels.ifEmpty { activePreset.suggestedModels },
            currentModel = modelDraft.trim(),
            onSelect = { selected ->
                modelDraft = selected
                showAllModelsDialog = false
            },
            onDismiss = { showAllModelsDialog = false }
        )
    }
}

@Composable
private fun ModelPickerDialog(
    models: List<String>,
    currentModel: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalFreshPalette.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(models, query) {
        val q = query.trim()
        if (q.isEmpty()) models else models.filter { it.contains(q, ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.panelSurface,
        title = {
            Text(
                stringResource(R.string.ai_pick_model_title, models.size),
                style = FreshType.sectionTitle,
                color = palette.onSurface
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.ai_search_model_hint), style = FreshType.label) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filtered) { item ->
                        val active = item == currentModel
                        Text(
                            text = item,
                            style = FreshType.body,
                            color = if (active) palette.primary else palette.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (active) palette.secondaryContainer else palette.surfaceVariant.copy(alpha = 0.45f)
                                )
                                .clickable { onSelect(item) }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close), color = palette.onSurfaceVariant)
            }
        }
    )
}
