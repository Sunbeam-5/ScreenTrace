package com.screentrace.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.screentrace.app.uikit.FreshSwitch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.data.ai.AssistantAppChip
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.uikit.AppIcon
import com.screentrace.app.uikit.SimpleMarkdownText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 屏迹助手全屏对话页（极简卡片流 + 底部快捷胶囊与输入栏，适配 Fresh 主题与输入法）。
 *
 * 当嵌入 [com.screentrace.app.uikit.PageScaffold] 时可直接组合 [AssistantTopBar] 与 [AssistantChatBody]，
 * 让顶栏转场、壁纸背景与状态栏边距与其余二级页完全一致。
 */
@Composable
fun AssistantScreen(
    messages: List<AssistantChatMessage>,
    modeSubtitle: String,
    onlineReady: Boolean,
    busy: Boolean,
    hasConversation: Boolean,
    quickPrompts: List<String>,
    includeAppNames: Boolean,
    privacyPreview: AssistantDataScopePreview?,
    onBack: () -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onClear: () -> Unit,
    onOpenDataScope: () -> Unit,
    onConfirmPrivacy: () -> Unit,
    onDismissPrivacy: () -> Unit,
    onIncludeAppNamesChange: (Boolean) -> Unit,
    onOpenAiSettings: () -> Unit,
    onBuildOfflinePrompt: suspend (String) -> String,
    onNotice: (String) -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        AssistantTopBar(
            subtitle = modeSubtitle,
            onlineReady = onlineReady,
            hasConversation = hasConversation,
            onBack = onBack,
            onOpenDataScope = onOpenDataScope,
            onClear = onClear,
            onOpenAiSettings = onOpenAiSettings
        )
        AssistantChatBody(
            messages = messages,
            onlineReady = onlineReady,
            busy = busy,
            quickPrompts = quickPrompts,
            includeAppNames = includeAppNames,
            privacyPreview = privacyPreview,
            onSend = onSend,
            onStop = onStop,
            onConfirmPrivacy = onConfirmPrivacy,
            onDismissPrivacy = onDismissPrivacy,
            onIncludeAppNamesChange = onIncludeAppNamesChange,
            onOpenAiSettings = onOpenAiSettings,
            onBuildOfflinePrompt = onBuildOfflinePrompt,
            onNotice = onNotice,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
internal fun AssistantChatBody(
    messages: List<AssistantChatMessage>,
    busy: Boolean,
    quickPrompts: List<String>,
    includeAppNames: Boolean,
    privacyPreview: AssistantDataScopePreview?,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onConfirmPrivacy: () -> Unit,
    onDismissPrivacy: () -> Unit,
    onIncludeAppNamesChange: (Boolean) -> Unit,
    onOpenAiSettings: () -> Unit,
    onBuildOfflinePrompt: suspend (String) -> String,
    onNotice: (String) -> Unit = {},
    onlineReady: Boolean = false,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    val listState = rememberLazyListState()
    val keyboardController = LocalSoftwareKeyboardController.current
    var inputText by rememberSaveable { mutableStateOf("") }

    val lastMsg = messages.lastOrNull()
    val bottomAnchorIndex = messages.size
    LaunchedEffect(messages.size, lastMsg?.isStreaming) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(bottomAnchorIndex)
        }
    }
    LaunchedEffect(lastMsg?.text?.length, lastMsg?.reasoning?.length) {
        if (messages.isNotEmpty() && lastMsg?.isStreaming == true) {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            if (lastVisible >= bottomAnchorIndex - 2) {
                listState.scrollToItem(bottomAnchorIndex)
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        if (!onlineReady) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .align(Alignment.CenterHorizontally)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(palette.primaryContainer.copy(alpha = 0.72f))
                        .clickable(onClick = onOpenAiSettings)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(palette.primary)
                    )
                    Text(
                        text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.assistant_offline_pill),
                        style = FreshType.label,
                        color = palette.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .align(Alignment.CenterHorizontally),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                when (msg.role) {
                    AssistantMsgRole.USER -> UserBubble(msg.text)
                    AssistantMsgRole.WELCOME,
                    AssistantMsgRole.ASSISTANT -> AssistantBubble(
                        message = msg,
                        onOpenAiSettings = onOpenAiSettings,
                        onBuildOfflinePrompt = onBuildOfflinePrompt,
                        onNotice = onNotice
                    )
                }
            }
            item(key = "bottom_anchor") {
                Spacer(modifier = Modifier.height(1.dp))
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .align(Alignment.CenterHorizontally)
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(top = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val quickPromptListState = rememberLazyListState()
            val showLeftFade by remember { derivedStateOf { quickPromptListState.canScrollBackward } }
            val showRightFade by remember { derivedStateOf { quickPromptListState.canScrollForward } }
            LazyRow(
                state = quickPromptListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        if ((showLeftFade || showRightFade) && size.width > 0f) {
                            val fadeFrac = (28.dp.toPx() / size.width).coerceIn(0f, 0.18f)
                            val leftStop = if (showLeftFade) fadeFrac else 0f
                            val rightStop = if (showRightFade) 1f - fadeFrac else 1f
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    0f to if (showLeftFade) Color.Transparent else Color.Black,
                                    leftStop to Color.Black,
                                    rightStop to Color.Black,
                                    1f to if (showRightFade) Color.Transparent else Color.Black
                                ),
                                blendMode = BlendMode.DstIn
                            )
                        }
                    },
                contentPadding = PaddingValues(start = 16.dp, end = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(quickPrompts, key = { it }) { prompt ->
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(palette.panelSurface)
                            .border(1.dp, palette.outline.copy(alpha = 0.24f), CircleShape)
                            .clickable(enabled = !busy) { onSend(prompt) }
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = prompt,
                            style = FreshType.label,
                            color = palette.onSurface,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp, max = 120.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(palette.panelSurface)
                        .border(1.dp, palette.outline.copy(alpha = 0.26f), RoundedCornerShape(24.dp))
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    val inputHint = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.assistant_input_placeholder)
                    if (inputText.isEmpty()) {
                        Text(
                            text = inputHint,
                            style = FreshType.body,
                            color = palette.onSurfaceVariant
                        )
                    }
                    BasicTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = inputHint },
                        textStyle = FreshType.body.copy(color = palette.onSurface),
                        cursorBrush = SolidColor(palette.primary),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                val trimmed = inputText.trim()
                                if (trimmed.isNotEmpty() && !busy) {
                                    inputText = ""
                                    keyboardController?.hide()
                                    onSend(trimmed)
                                }
                            }
                        )
                    )
                }

                val canSend = inputText.isNotBlank() && !busy
                val buttonColor = when {
                    busy -> palette.error
                    canSend -> palette.primary
                    else -> palette.surfaceVariant
                }
                val iconTint = when {
                    busy || canSend -> palette.onPrimary
                    else -> palette.onSurfaceVariant
                }
                val sendCd = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.assistant_send_cd)
                val stopCd = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.assistant_stop_cd)
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(buttonColor)
                        .semantics {
                            contentDescription = if (busy) stopCd else sendCd
                            role = Role.Button
                        }
                        .clickable(enabled = busy || canSend) {
                            if (busy) {
                                onStop()
                            } else {
                                val trimmed = inputText.trim()
                                if (trimmed.isNotEmpty()) {
                                    inputText = ""
                                    keyboardController?.hide()
                                    onSend(trimmed)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (busy) {
                        StopSquareIcon(color = iconTint)
                    } else {
                        SendArrowUpIcon(color = iconTint)
                    }
                }
            }
        }
    }

    if (privacyPreview != null) {
        AssistantDataScopeDialog(
            preview = privacyPreview,
            includeAppNames = includeAppNames,
            onIncludeAppNamesChange = onIncludeAppNamesChange,
            onConfirm = onConfirmPrivacy,
            onDismiss = onDismissPrivacy,
            onOpenAiSettings = {
                onDismissPrivacy()
                onOpenAiSettings()
            }
        )
    }
}

@Composable
internal fun AssistantTopBar(
    subtitle: String,
    onlineReady: Boolean,
    hasConversation: Boolean,
    onBack: () -> Unit,
    onOpenDataScope: () -> Unit,
    onClear: () -> Unit,
    onOpenAiSettings: () -> Unit
) {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        TopCircleIconButton(
            contentDescription = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.action_back),
            onClick = onBack
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = null,
                tint = palette.onSurface,
                modifier = Modifier.size(20.dp)
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.assistant_short_title),
                style = FreshType.sectionTitle,
                color = palette.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = FreshType.label,
                color = if (onlineReady) palette.primary else palette.onSurface.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        TopCircleIconButton(
            contentDescription = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.assistant_scope_cd),
            onClick = onOpenDataScope
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = palette.onSurface,
                modifier = Modifier.size(19.dp)
            )
        }

        if (hasConversation) {
            TopCircleIconButton(
                contentDescription = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.assistant_clear_cd),
                onClick = onClear
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    tint = palette.onSurface,
                    modifier = Modifier.size(19.dp)
                )
            }
        }

        TopCircleIconButton(
            contentDescription = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.assistant_ai_settings_cd),
            onClick = onOpenAiSettings
        ) {
            Icon(
                imageVector = Icons.Default.Settings,
                contentDescription = null,
                tint = palette.onSurface,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

@Composable
private fun TopCircleIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit
) {
    val palette = LocalFreshPalette.current
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(palette.buttonSurface)
            .semantics {
                this.contentDescription = contentDescription
                this.role = Role.Button
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        icon()
    }
}

@Composable
private fun UserBubble(text: String) {
    val palette = LocalFreshPalette.current
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterEnd
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 280.dp)
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp))
                .background(palette.primary)
                .padding(horizontal = 15.dp, vertical = 11.dp)
        ) {
            Text(
                text = text,
                style = FreshType.body,
                color = palette.onPrimary
            )
        }
    }
}

@Composable
private fun AssistantBubble(
    message: AssistantChatMessage,
    onOpenAiSettings: () -> Unit,
    onBuildOfflinePrompt: suspend (String) -> String,
    onNotice: (String) -> Unit
) {
    val palette = LocalFreshPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showReasoning by remember(message.id) { mutableStateOf(false) }
    var copiedReply by remember(message.id, message.text) { mutableStateOf(false) }
    var copiedOfflinePrompt by remember(message.id) { mutableStateOf(false) }

    if (copiedReply) {
        LaunchedEffect(message.id) {
            delay(2_000)
            copiedReply = false
        }
    }
    if (copiedOfflinePrompt) {
        LaunchedEffect(message.id) {
            delay(2_000)
            copiedOfflinePrompt = false
        }
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterStart
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 20.dp))
                .background(palette.panelSurface)
                .border(
                    width = 1.dp,
                    color = palette.outline.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(topStart = 6.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 20.dp)
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (message.highlightedApps.isNotEmpty() && !message.isError) {
                HighlightedAppRow(apps = message.highlightedApps)
            }

            if (message.isStreaming && message.text.isBlank()) {
                Text(
                    text = androidx.compose.ui.res.stringResource(
                        if (message.isThinking) com.screentrace.app.R.string.assistant_thinking_hint
                        else com.screentrace.app.R.string.assistant_reading_hint
                    ),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }

            if (!message.reasoning.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.surfaceVariant.copy(alpha = 0.65f))
                        .clickable { showReasoning = !showReasoning }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = androidx.compose.ui.res.stringResource(
                                if (message.isThinking && message.isStreaming) {
                                    com.screentrace.app.R.string.assistant_thinking_label
                                } else {
                                    com.screentrace.app.R.string.assistant_reasoning_label
                                }
                            ),
                            style = FreshType.label.copy(fontWeight = FontWeight.Medium),
                            color = palette.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (showReasoning) {
                                Icons.Default.KeyboardArrowUp
                            } else {
                                Icons.Default.KeyboardArrowDown
                            },
                            contentDescription = null,
                            tint = palette.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    AnimatedVisibility(visible = showReasoning) {
                        Text(
                            text = message.reasoning,
                            style = FreshType.label,
                            color = palette.onSurfaceVariant
                        )
                    }
                }
            }

            if (message.text.isNotBlank()) {
                if (message.isError) {
                    Text(
                        text = message.text,
                        style = FreshType.body,
                        color = palette.error
                    )
                } else {
                    SimpleMarkdownText(markdown = message.text)
                }
            }

            if (!message.isStreaming && message.role == AssistantMsgRole.ASSISTANT) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (message.suggestOnlineAi) {
                        InlineActionPill(
                            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.assistant_go_config_ai),
                            highlighted = true,
                            onClick = onOpenAiSettings
                        )
                        InlineActionPill(
                            text = androidx.compose.ui.res.stringResource(
                                if (copiedOfflinePrompt) com.screentrace.app.R.string.assistant_copied_prompt
                                else com.screentrace.app.R.string.assistant_copy_prompt
                            ),
                            highlighted = false,
                            onClick = {
                                scope.launch {
                                    val q = message.sourceQuestion ?: "Summarize my recent screen time"
                                    val prompt = onBuildOfflinePrompt(q)
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    clipboard?.setPrimaryClip(ClipData.newPlainText("ScreenTrace Prompt", prompt))
                                    copiedOfflinePrompt = true
                                }
                            }
                        )
                    } else if (!message.isError && message.text.isNotBlank()) {
                        InlineActionPill(
                            text = androidx.compose.ui.res.stringResource(
                                if (copiedReply) com.screentrace.app.R.string.assistant_copied
                                else com.screentrace.app.R.string.assistant_copy
                            ),
                            highlighted = false,
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText("ScreenTrace Assistant", message.text))
                                copiedReply = true
                                onNotice(context.getString(com.screentrace.app.R.string.assistant_copied_notice))
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HighlightedAppRow(apps: List<AssistantAppChip>) {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        apps.take(5).forEach { app ->
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(palette.surfaceVariant.copy(alpha = 0.72f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                AppIcon(pkg = app.pkg, name = app.name, size = 18.dp)
                val label = if (app.minutes > 0) {
                    "${app.name} ${localizedDuration(app.minutes)}"
                } else {
                    app.name
                }
                Text(
                    text = label,
                    style = FreshType.label,
                    color = palette.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun InlineActionPill(
    text: String,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalFreshPalette.current
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (highlighted) palette.primaryContainer else palette.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = text,
            style = FreshType.label,
            color = if (highlighted) palette.onPrimaryContainer else palette.onSurfaceVariant
        )
    }
}

@Composable
private fun AssistantDataScopeDialog(
    preview: AssistantDataScopePreview,
    includeAppNames: Boolean,
    onIncludeAppNamesChange: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onOpenAiSettings: () -> Unit
) {
    val palette = LocalFreshPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.panelSurface,
        title = {
            Text(
                text = if (preview.isFirstConsent) "联网回答数据范围确认" else "当前对话携带的数据范围",
                style = FreshType.sectionTitle
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (preview.isFirstConsent) {
                        "首次使用联网回答前请确认：系统只会向你配置的模型发送下方聚合统计与近期对话，不包含应用包名和精确时间戳。确认后日常提问将直接发送。"
                    } else {
                        "范围：${preview.snapshot.dateRangeLabel}。仅包含统计摘要，绝不包含包名或单次事件时间戳。"
                    },
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "包含应用展示名", style = FreshType.body, color = palette.onSurface)
                        Text(
                            text = if (includeAppNames) "已开启（显示真实应用名）" else "已脱敏（仅显示 应用 #1 等代号）",
                            style = FreshType.label,
                            color = palette.onSurfaceVariant
                        )
                    }
                    FreshSwitch(
                        checked = includeAppNames,
                        onCheckedChange = onIncludeAppNamesChange
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 100.dp, max = 260.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.surfaceVariant)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Text(
                        text = preview.snapshot.contextText,
                        style = FreshType.label,
                        color = palette.onSurface
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = if (preview.isFirstConsent) onConfirm else onDismiss) {
                Text(if (preview.isFirstConsent) "同意并发送" else "知道了")
            }
        },
        dismissButton = {
            if (preview.isFirstConsent) {
                TextButton(onClick = onDismiss) {
                    Text("取消")
                }
            } else {
                TextButton(onClick = onOpenAiSettings) {
                    Text("AI 设置")
                }
            }
        }
    )
}

@Composable
private fun SendArrowUpIcon(color: Color) {
    Canvas(modifier = Modifier.size(18.dp)) {
        val stroke = 2.2.dp.toPx()
        val cx = size.width / 2f
        val top = size.height * 0.22f
        val bottom = size.height * 0.80f
        val wing = size.width * 0.28f
        drawLine(
            color = color,
            start = Offset(cx, bottom),
            end = Offset(cx, top),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        val path = Path().apply {
            moveTo(cx - wing, top + wing)
            lineTo(cx, top)
            lineTo(cx + wing, top + wing)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun StopSquareIcon(color: Color) {
    Canvas(modifier = Modifier.size(14.dp)) {
        drawRoundRect(
            color = color,
            topLeft = Offset.Zero,
            size = Size(size.width, size.height),
            cornerRadius = CornerRadius(3.dp.toPx())
        )
    }
}
