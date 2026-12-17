package com.screentrace.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.screentrace.app.data.sync.SyncBackend
import com.screentrace.app.data.sync.SyncManager
import com.screentrace.app.data.sync.deviceBackupSummary
import com.screentrace.app.data.sync.userMessage
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import kotlinx.coroutines.launch

/**
 * §5.2 CR-20 ① / CR-21 ①③：顶栏「切换设备」点开的**设备列表面板**浮层（v1.1 视觉重制）。
 *
 * 保留既有只读拉取、切换设备与合并二次确认能力，全面升级为现代分组卡片风格：
 * - 顶部微标题 + 圆形轻底色操作按钮
 * - 每台设备独立圆角卡片 + 手机矢量徽标 + 「本机 / 当前」胶囊标签 + 紧凑横向操作胶囊
 */
@Composable
fun DevicePanel(
    onClose: () -> Unit,
    onListDevices: suspend () -> SyncManager.DevicesResult,
    onRefreshDevices: (suspend () -> SyncManager.DevicesResult)? = null,
    onInspectDevice: suspend (String) -> SyncManager.DownloadedBackup,
    /** CR-21 ③：当前正在查看哪台设备（用于标「当前」徽章）。 */
    currentDeviceId: String,
    /** CR-21 ③：切换设备；返回一句给用户看的结果文案。 */
    onSwitchDevice: suspend (String) -> String,
    /** CR-21 ②：合并到本机；返回一句给用户看的结果文案。 */
    onMergeDevice: suspend (String) -> String,
    /** Phase 4：多云后端支持；Google Drive 已连接时展示后端切换胶囊。 */
    googleDriveConnected: Boolean = false,
    selectedBackend: SyncBackend = SyncBackend.WEBDAV,
    onSelectBackend: (SyncBackend) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<SyncManager.DeviceBackup>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var summary by remember { mutableStateOf<String?>(null) }
    var actionMessage by remember { mutableStateOf<String?>(null) }
    var mergeTarget by remember { mutableStateOf<SyncManager.DeviceBackup?>(null) }

    LaunchedEffect(selectedBackend) {
        busy = true
        summary = null
        actionMessage = null
        val result = onListDevices()
        busy = false
        val err = result.error
        if (err != null) {
            error = err.kind.userMessage()
            devices = null
        } else {
            error = null
            devices = result.devices
        }
    }

    Column(
        modifier = modifier
            .widthIn(min = 300.dp, max = 340.dp)
            .shadow(
                elevation = if (palette.darkTheme) 0.dp else 12.dp,
                shape = RoundedCornerShape(28.dp),
                ambientColor = palette.shadow,
                spotColor = palette.shadow
            )
            .clip(RoundedCornerShape(28.dp))
            // CR-20 ③：浮层底色用不透明的 panelSurface（否则壁纸透上来会与文字叠字）
            .background(palette.panelSurface)
            .border(1.dp, palette.outline.copy(alpha = 0.28f), RoundedCornerShape(28.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ---- 顶栏 ----
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.device_panel_title),
                    style = FreshType.sectionTitle,
                    color = palette.onSurface
                )
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.device_panel_subtitle),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            val refreshCd = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.device_panel_refresh_cd)
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(palette.surfaceVariant)
                    .semantics {
                        contentDescription = refreshCd
                        role = Role.Button
                    }
                    .clickable(enabled = !busy) {
                        scope.launch {
                            busy = true
                            summary = null
                            actionMessage = null
                            val result = (onRefreshDevices ?: onListDevices)()
                            busy = false
                            val err = result.error
                            if (err != null) {
                                error = err.kind.userMessage()
                            } else {
                                error = null
                                devices = result.devices
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    tint = palette.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            val closeCd = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.device_panel_close_cd)
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(palette.surfaceVariant)
                    .semantics {
                        contentDescription = closeCd
                        role = Role.Button
                    }
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    tint = palette.onSurface,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (googleDriveConnected) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(
                    label = "WebDAV",
                    selected = selectedBackend == SyncBackend.WEBDAV,
                    onClick = { onSelectBackend(SyncBackend.WEBDAV) }
                )
                ChoiceChip(
                    label = "Google Drive",
                    selected = selectedBackend == SyncBackend.GOOGLE_DRIVE,
                    onClick = { onSelectBackend(SyncBackend.GOOGLE_DRIVE) }
                )
            }
        }

        // CR-21 补记：动作结果提示置于设备列表之前，避免列表过长时被顶出视野
        actionMessage?.let { msg ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.primaryContainer)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = palette.onPrimaryContainer,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = msg,
                    style = FreshType.label,
                    color = palette.onPrimaryContainer
                )
            }
        }

        when {
            busy -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.surfaceVariant.copy(alpha = 0.55f))
                    .padding(horizontal = 14.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.device_panel_loading),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            error != null -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.overTargetSurface)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.sync_read_failed, error.orEmpty()),
                    style = FreshType.label,
                    color = palette.error
                )
            }
            devices.isNullOrEmpty() -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.surfaceVariant.copy(alpha = 0.55f))
                    .padding(horizontal = 14.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.device_panel_empty),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                devices.orEmpty().forEach { device ->
                    val isCurrent = device.deviceId == currentDeviceId
                    val cardBg = if (isCurrent) {
                        palette.primaryContainer.copy(alpha = 0.36f)
                    } else {
                        palette.surfaceVariant.copy(alpha = 0.55f)
                    }
                    val cardBorder = if (isCurrent) {
                        palette.primary.copy(alpha = 0.65f)
                    } else {
                        palette.outline.copy(alpha = 0.16f)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(cardBg)
                            .border(1.dp, cardBorder, RoundedCornerShape(20.dp))
                            .clickable(enabled = !busy && device.fileCount > 0) {
                                scope.launch {
                                    busy = true
                                    summary = deviceBackupSummary(onInspectDevice(device.deviceId))
                                    busy = false
                                }
                            }
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isCurrent) palette.primary else palette.surface),
                                contentAlignment = Alignment.Center
                            ) {
                                DevicePhoneGlyph(
                                    tint = if (isCurrent) palette.onPrimary else palette.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = device.label,
                                        style = FreshType.body,
                                        color = palette.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (device.isLocal) {
                                        DeviceBadgePill(
                                            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.device_local_short),
                                            containerColor = palette.chipSurface,
                                            contentColor = palette.chipOn
                                        )
                                    }
                                    if (isCurrent) {
                                        DeviceBadgePill(
                                            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.device_badge_current),
                                            containerColor = palette.primary,
                                            contentColor = palette.onPrimary
                                        )
                                    }
                                }
                                Text(
                                    text = (if (!device.isLegacy && device.model == null) {
                                        androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.sync_model_unknown)
                                    } else "") + androidx.compose.ui.res.stringResource(
                                        com.screentrace.app.R.string.sync_backup_count_fmt,
                                        device.fileCount,
                                        device.latestName ?: androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.sync_not_uploaded_yet)
                                    ),
                                    style = FreshType.label,
                                    color = palette.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        // 紧凑横向动作胶囊
                        val switchEnabled = !busy && !isCurrent && (device.isLocal || device.fileCount > 0)
                        val mergeEnabled = !busy && !device.isLocal && device.fileCount > 0
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DeviceCompactPillButton(
                                text = when {
                                    isCurrent -> "正在查看"
                                    device.isLocal -> "切回本机"
                                    else -> "切换查看"
                                },
                                emphasized = !isCurrent,
                                enabled = switchEnabled,
                                onClick = {
                                    scope.launch {
                                        busy = true
                                        actionMessage = onSwitchDevice(device.deviceId)
                                        busy = false
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                            if (!device.isLocal) {
                                DeviceCompactPillButton(
                                    text = "合并到本机",
                                    emphasized = false,
                                    enabled = mergeEnabled,
                                    onClick = { mergeTarget = device },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }

        summary?.let { text ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surfaceVariant.copy(alpha = 0.65f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(text = "备份摘要", style = FreshType.label, color = palette.primary)
                Text(text = text, style = FreshType.label, color = palette.onSurfaceVariant)
            }
        }

        Text(
            text = "轻点设备卡可预览云端备份摘要；合并将按累加口径并入本机。",
            style = FreshType.label,
            color = palette.onSurfaceMuted
        )
    }

    // CR-21 ②：合并二次确认（与云同步页共用同一个弹层）
    mergeTarget?.let { target ->
        MergeConfirmSheet(
            deviceLabel = target.label,
            onDismiss = { mergeTarget = null },
            onConfirm = {
                mergeTarget = null
                scope.launch {
                    busy = true
                    actionMessage = onMergeDevice(target.deviceId)
                    busy = false
                }
            }
        )
    }
}

@Composable
private fun DeviceBadgePill(
    text: String,
    containerColor: Color,
    contentColor: Color
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(containerColor)
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(text = text, style = FreshType.label, color = contentColor, maxLines = 1)
    }
}

@Composable
private fun DeviceCompactPillButton(
    text: String,
    emphasized: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    val bg = when {
        !enabled -> palette.track.copy(alpha = 0.65f)
        emphasized -> palette.primary
        else -> palette.surface
    }
    val fg = when {
        !enabled -> palette.onSurfaceMuted
        emphasized -> palette.onPrimary
        else -> palette.onSurface
    }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .then(
                if (!emphasized && enabled) {
                    Modifier.border(1.dp, palette.outline.copy(alpha = 0.25f), CircleShape)
                } else Modifier
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = FreshType.label,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun DevicePhoneGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.11f
        val left = size.width * 0.22f
        val top = size.height * 0.10f
        val w = size.width * 0.56f
        val h = size.height * 0.80f
        drawRoundRect(
            color = tint,
            topLeft = Offset(left, top),
            size = Size(w, h),
            cornerRadius = CornerRadius(size.minDimension * 0.16f),
            style = Stroke(width = stroke)
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.40f, size.height * 0.78f),
            end = Offset(size.width * 0.60f, size.height * 0.78f),
            strokeWidth = stroke
        )
    }
}
