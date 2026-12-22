package com.screentrace.app.uikit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.theme.ScreenTimeTheme

/**
 * U-02：全应用统一柔和填充输入框，替换原生硬边框 Material 3 `OutlinedTextField`。
 *
 * - 外置上方 `FreshType.label` 标题（不切开边框）；
 * - `RoundedCornerShape(16.dp)` + `surfaceVariant` 柔和填充底色；
 * - 失焦极浅描边（`outline` 16%）、获焦 `1.5.dp` 主色描边、错误态 `error` 描边；
 * - 点击容器任意内边距或空白区域均可无涟漪转发获焦并唤起输入法（P2-1）；
 * - `String` 与 `TextFieldValue` 共享 [FreshTextFieldContainer]（P3-1）。
 */
@Composable
fun FreshTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    supportingText: String? = null,
    errorText: String? = null,
    isError: Boolean = !errorText.isNullOrEmpty(),
    enabled: Boolean = true,
    readOnly: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingContent: (@Composable () -> Unit)? = null,
    onFocusChanged: ((Boolean) -> Unit)? = null
) {
    val palette = LocalFreshPalette.current
    var focused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    FreshTextFieldContainer(
        label = label,
        supportingText = supportingText,
        errorText = errorText,
        isError = isError,
        enabled = enabled,
        readOnly = readOnly,
        singleLine = singleLine,
        focused = focused,
        focusRequester = focusRequester,
        trailingContent = trailingContent,
        modifier = modifier
    ) { fieldModifier ->
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = fieldModifier.onFocusChanged { state ->
                focused = state.isFocused
                onFocusChanged?.invoke(state.isFocused)
            },
            enabled = enabled,
            readOnly = readOnly,
            textStyle = FreshType.body.copy(
                color = if (enabled) palette.onSurface else palette.onSurfaceVariant
            ),
            cursorBrush = SolidColor(palette.primary),
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            decorationBox = { innerTextField ->
                if (value.isEmpty() && !placeholder.isNullOrEmpty()) {
                    Text(
                        text = placeholder,
                        style = FreshType.label,
                        color = palette.onSurfaceVariant.copy(alpha = 0.70f)
                    )
                }
                innerTextField()
            }
        )
    }
}

/** `TextFieldValue` 重载：用于需要精细光标控制或显示掩码的输入场景（如 `DateSheet`）。 */
@Composable
fun FreshTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    supportingText: String? = null,
    errorText: String? = null,
    isError: Boolean = !errorText.isNullOrEmpty(),
    enabled: Boolean = true,
    readOnly: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingContent: (@Composable () -> Unit)? = null,
    onFocusChanged: ((Boolean) -> Unit)? = null
) {
    val palette = LocalFreshPalette.current
    var focused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    FreshTextFieldContainer(
        label = label,
        supportingText = supportingText,
        errorText = errorText,
        isError = isError,
        enabled = enabled,
        readOnly = readOnly,
        singleLine = singleLine,
        focused = focused,
        focusRequester = focusRequester,
        trailingContent = trailingContent,
        modifier = modifier
    ) { fieldModifier ->
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = fieldModifier.onFocusChanged { state ->
                focused = state.isFocused
                onFocusChanged?.invoke(state.isFocused)
            },
            enabled = enabled,
            readOnly = readOnly,
            textStyle = FreshType.body.copy(
                color = if (enabled) palette.onSurface else palette.onSurfaceVariant
            ),
            cursorBrush = SolidColor(palette.primary),
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            decorationBox = { innerTextField ->
                if (value.text.isEmpty() && !placeholder.isNullOrEmpty()) {
                    Text(
                        text = placeholder,
                        style = FreshType.label,
                        color = palette.onSurfaceVariant.copy(alpha = 0.70f)
                    )
                }
                innerTextField()
            }
        )
    }
}

@Composable
private fun FreshTextFieldContainer(
    label: String?,
    supportingText: String?,
    errorText: String?,
    isError: Boolean,
    enabled: Boolean,
    readOnly: Boolean,
    singleLine: Boolean,
    focused: Boolean,
    focusRequester: FocusRequester,
    trailingContent: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
    field: @Composable (Modifier) -> Unit
) {
    val palette = LocalFreshPalette.current
    val shape = RoundedCornerShape(16.dp)
    val borderColor = when {
        isError -> palette.error
        focused -> palette.primary
        else -> palette.outline.copy(alpha = 0.16f)
    }
    val borderWidth = if (focused || isError) 1.5.dp else 1.dp
    val containerColor = palette.surfaceVariant.copy(alpha = if (enabled) 0.72f else 0.40f)
    val interactionSource = remember { MutableInteractionSource() }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (!label.isNullOrEmpty()) {
            Text(
                text = label,
                style = FreshType.label,
                color = when {
                    isError -> palette.error
                    focused -> palette.primary
                    else -> palette.onSurfaceVariant
                },
                modifier = Modifier.padding(start = 4.dp)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(shape)
                .background(containerColor)
                .border(borderWidth, borderColor, shape)
                .clickable(
                    enabled = enabled && !readOnly,
                    interactionSource = interactionSource,
                    indication = null
                ) { focusRequester.requestFocus() }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart
            ) {
                field(
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
            }
            if (trailingContent != null) {
                Box(contentAlignment = Alignment.Center) {
                    trailingContent()
                }
            }
        }
        when {
            !errorText.isNullOrEmpty() -> Text(
                text = errorText,
                style = FreshType.label,
                color = palette.error,
                modifier = Modifier.padding(start = 4.dp)
            )
            !supportingText.isNullOrEmpty() -> Text(
                text = supportingText,
                style = FreshType.label,
                color = palette.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
    }
}

@Preview(widthDp = 360, showBackground = true, name = "FreshTextField")
@Composable
private fun FreshTextFieldPreview() {
    ScreenTimeTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FreshTextField(
                value = "https://dav.jianguoyun.com/dav/",
                onValueChange = {},
                label = "WebDAV 服务器地址",
                modifier = Modifier.fillMaxWidth()
            )
            FreshTextField(
                value = "",
                onValueChange = {},
                label = "API Key",
                placeholder = "sk-...",
                supportingText = "Stored encrypted on this device only",
                trailingContent = {
                    Text(
                        text = "Show",
                        style = FreshType.labelBold,
                        color = LocalFreshPalette.current.primary
                    )
                },
                modifier = Modifier.fillMaxWidth()
            )
            FreshTextField(
                value = "2026-13-01",
                onValueChange = {},
                label = "Start Date",
                errorText = "Month must be between 01 and 12",
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
