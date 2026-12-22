package com.screentrace.app.uikit

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screentrace.app.R
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.theme.ScreenTimeTheme
import kotlin.math.roundToInt

/** U-11：极淡组内分割线（`0.5.dp` + `onSurface` 8% alpha）。 */
@Composable
fun FreshDivider(modifier: Modifier = Modifier) {
    val palette = LocalFreshPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(palette.onSurface.copy(alpha = 0.08f))
    )
}

/**
 * U-10：标题右侧轻量化 `?` 帮助按钮，点击弹出半屏 BottomSheet 展示说明文案。
 * 保持 48dp 无障碍点击区，视觉为 24dp 柔和圆底。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpSheetTrigger(
    title: String,
    body: String,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    val cd = stringResource(R.string.help_button_cd)
    var open by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .semantics {
                role = Role.Button
                contentDescription = cd
            }
            .clickable { open = true },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(palette.surfaceVariant.copy(alpha = 0.85f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "?",
                style = FreshType.labelBold,
                color = palette.onSurfaceVariant
            )
        }
    }

    if (open) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { open = false },
            sheetState = sheetState,
            modifier = Modifier.statusBarsPadding(),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = palette.panelSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = title,
                    style = FreshType.sectionTitle,
                    color = palette.onSurface
                )
                Text(
                    text = body,
                    style = FreshType.body.copy(lineHeight = 22.sp),
                    color = palette.onSurfaceVariant
                )
                SecondaryButton(
                    text = stringResource(R.string.action_close),
                    onClick = { open = false },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/**
 * U-12：轻量化柔和胶囊开关（`46dp x 26dp` 轨 + `20dp` 圆点），替代粗厚原生 Material 3 `Switch`。
 * - 当 [onCheckedChange] 非空时自带 48dp 无障碍点击区；
 * - 当 [onCheckedChange] 为空时仅渲染视觉胶囊（供整行可切换的 `SettingSwitchRow` 复用）。
 */
@Composable
fun FreshSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val palette = LocalFreshPalette.current
    val trackColor by animateColorAsState(
        targetValue = if (checked) palette.primary else palette.onSurface.copy(alpha = 0.18f),
        animationSpec = tween(durationMillis = 160),
        label = "freshSwitchTrack"
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) palette.onPrimary else Color.White,
        animationSpec = tween(durationMillis = 160),
        label = "freshSwitchThumb"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 23.dp else 3.dp,
        animationSpec = tween(durationMillis = 160),
        label = "freshSwitchThumbOffset"
    )

    val capsule: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .width(46.dp)
                .height(26.dp)
                .alpha(if (enabled) 1f else 0.45f)
                .clip(CircleShape)
                .background(trackColor),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(thumbColor)
                    .border(
                        width = 0.5.dp,
                        color = palette.onSurface.copy(alpha = if (checked) 0f else 0.12f),
                        shape = CircleShape
                    )
            )
        }
    }

    if (onCheckedChange != null) {
        Box(
            modifier = modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange
                ),
            contentAlignment = Alignment.Center
        ) {
            capsule()
        }
    } else {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            capsule()
        }
    }
}

/**
 * P0-1：纯函数计算滑块在触摸横向偏移 [xPx] 对应的目标值（JVM 单测可覆盖，避免闭包捕获陈旧轨宽）。
 */
internal fun sliderValueForOffset(
    xPx: Float,
    trackWidthPx: Float,
    thumbRadiusPx: Float,
    valueRange: ClosedFloatingPointRange<Float>
): Float {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.001f)
    val usable = (trackWidthPx - thumbRadiusPx * 2f).coerceAtLeast(1f)
    val ratio = ((xPx - thumbRadiusPx) / usable).coerceIn(0f, 1f)
    return valueRange.start + ratio * span
}

/**
 * U-12：细轨道轻量化滑块（`6dp` 轨 + `18dp` 圆点 + 拖动时浮出数值气泡 + 可选快捷预设胶囊）。
 */
@Composable
fun FreshSlider(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    presets: List<Pair<Int, String>> = emptyList(),
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    val density = LocalDensity.current
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    var bubbleWidthPx by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (label.isNotEmpty() || valueLabel.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = label,
                    style = FreshType.body,
                    color = if (enabled) palette.onSurface else palette.onSurfaceMuted
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (enabled) palette.primaryContainer else palette.track)
                        .padding(horizontal = 10.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = valueLabel,
                        style = FreshType.label,
                        color = if (enabled) palette.onPrimaryContainer else palette.onSurfaceMuted
                    )
                }
            }
        }

        val thumbRadiusPx = with(density) { 9.dp.toPx() }
        val usableWidthPx = (trackWidthPx - thumbRadiusPx * 2f).coerceAtLeast(1f)
        val thumbCenterX = thumbRadiusPx + fraction * usableWidthPx
        val currentOnValueChange by rememberUpdatedState(onValueChange)
        val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .onSizeChanged { size ->
                    if (size.width > 0) trackWidthPx = size.width.toFloat()
                }
                .then(
                    if (enabled) {
                        Modifier
                            .pointerInput(valueRange, thumbRadiusPx) {
                                detectTapGestures { offset ->
                                    currentOnValueChange(
                                        sliderValueForOffset(
                                            xPx = offset.x,
                                            trackWidthPx = size.width.toFloat(),
                                            thumbRadiusPx = thumbRadiusPx,
                                            valueRange = valueRange
                                        )
                                    )
                                    currentOnValueChangeFinished()
                                }
                            }
                            .pointerInput(valueRange, thumbRadiusPx) {
                                detectHorizontalDragGestures(
                                    onDragStart = { dragging = true },
                                    onDragEnd = {
                                        dragging = false
                                        currentOnValueChangeFinished()
                                    },
                                    onDragCancel = {
                                        dragging = false
                                        currentOnValueChangeFinished()
                                    }
                                ) { change, _ ->
                                    change.consume()
                                    currentOnValueChange(
                                        sliderValueForOffset(
                                            xPx = change.position.x,
                                            trackWidthPx = size.width.toFloat(),
                                            thumbRadiusPx = thumbRadiusPx,
                                            valueRange = valueRange
                                        )
                                    )
                                }
                            }
                    } else Modifier
                ),
            contentAlignment = Alignment.CenterStart
        ) {
            // 细圆角底轨
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(palette.track.copy(alpha = if (enabled) 1f else 0.5f))
            )
            // 已填充主色段
            val fillFraction = if (trackWidthPx > 1f) (thumbCenterX / trackWidthPx).coerceIn(0f, 1f) else fraction
            Box(
                modifier = Modifier
                    .fillMaxWidth(fillFraction)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(if (enabled) palette.primary else palette.onSurfaceMuted.copy(alpha = 0.3f))
            )
            // 精致圆形滑块
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            x = (thumbCenterX - thumbRadiusPx).roundToInt(),
                            y = 0
                        )
                    }
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(palette.panelSurface)
                    .border(
                        width = 2.5.dp,
                        color = if (enabled) palette.primary else palette.onSurfaceMuted.copy(alpha = 0.4f),
                        shape = CircleShape
                    )
            )
            // 拖动数值气泡
            val maxBubbleX = (trackWidthPx - bubbleWidthPx).coerceAtLeast(0f)
            val bubbleX = (thumbCenterX - bubbleWidthPx / 2f).coerceIn(0f, maxBubbleX)
            val bubbleOffsetY = with(density) { (-34).dp.roundToPx() }
            androidx.compose.animation.AnimatedVisibility(
                visible = dragging && enabled && valueLabel.isNotEmpty(),
                enter = fadeIn(tween(120)) + scaleIn(tween(120), initialScale = 0.85f),
                exit = fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 0.85f),
                modifier = Modifier.offset { IntOffset(x = bubbleX.roundToInt(), y = bubbleOffsetY) }
            ) {
                Box(
                    modifier = Modifier
                        .onSizeChanged { bubbleWidthPx = it.width }
                        .clip(CircleShape)
                        .background(palette.primary)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = valueLabel,
                        style = FreshType.labelBold,
                        color = palette.onPrimary,
                        maxLines = 1
                    )
                }
            }
        }

        if (presets.isNotEmpty() && enabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                presets.forEach { (presetVal, presetText) ->
                    val selected = value.roundToInt() == presetVal
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(if (selected) palette.primaryContainer else palette.surfaceVariant.copy(alpha = 0.65f))
                            .clickable {
                                onValueChange(presetVal.toFloat())
                                onValueChangeFinished()
                            }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = presetText,
                            style = FreshType.label,
                            color = if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Preview(widthDp = 360, showBackground = true, name = "FreshControls")
@Composable
private fun FreshControlsPreview() {
    ScreenTimeTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "FreshSwitch / Help", style = FreshType.body)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FreshSwitch(checked = true, onCheckedChange = {})
                    FreshSwitch(checked = false, onCheckedChange = {})
                    HelpSheetTrigger(title = "Help", body = "Preview help content")
                }
            }
            FreshDivider()
            FreshSlider(
                label = "Wallpaper Dim",
                valueLabel = "30%",
                value = 30f,
                valueRange = 0f..60f,
                enabled = true,
                presets = listOf(0 to "0%", 20 to "20%", 40 to "40%", 60 to "60%"),
                onValueChange = {},
                onValueChangeFinished = {}
            )
        }
    }
}
