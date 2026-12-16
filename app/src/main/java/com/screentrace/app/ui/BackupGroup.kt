package com.screentrace.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.data.backup.BackupCodec
import com.screentrace.app.data.backup.BackupFile
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.backup.BackupSummary
import com.screentrace.app.data.backup.BackupVerificationReport
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.uikit.PrimaryButton
import com.screentrace.app.uikit.SecondaryButton
import com.screentrace.app.uikit.SelectableMonthGrid
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

private enum class ExportFormat { JSON, CSV_ZIP }
private enum class ExportRangePreset(val label: String) {
    ALL("全部数据"),
    LAST_7("近 7 天"),
    LAST_30("近 30 天"),
    CUSTOM("自定义范围")
}

private val EXPORT_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

/**
 * §5.10 设置页「导出与备份」组（v1.1.0 升级）：
 * - 支持自定义日期范围导出 JSON 与单文件 CSV ZIP（含 overview.csv + 6 张明细表）；
 * - 支持手机端内置 JSON 备份预览与结构核验（兼容明文与端到端加密备份），并可一键衔接恢复；
 * - 恢复流程严格保持校验 → 摘要 → 选策略（合并默认 / 覆盖二次确认）→ 单事务执行。
 */
@Composable
fun BackupGroup(
    appVersion: String,
    onBuildJson: suspend (DateSelection.Range?) -> Pair<String, String>?,
    onBuildCsvZip: suspend (DateSelection.Range?) -> Pair<String, ByteArray>?,
    /** CR-28 三层兼容：导出含多来源分量时的旧版本兼容警告（null = 无需提示）。 */
    onExportWarning: (suspend () -> String?)? = null,
    onDecode: suspend (String) -> BackupCodec.DecodeResult,
    onRestore: suspend (BackupFile, Boolean, Boolean) -> BackupRepository.RestoreResult?,
    /** v1.1.0：按月有记录日期映射，用于自定义导出范围的日历标点。 */
    recordedDatesByMonth: Map<YearMonth, Set<LocalDate>> = emptyMap(),
    onMonthVisible: (YearMonth) -> Unit = {},
    cloudSummary: String = "",
    onOpenCloudSync: () -> Unit = {},
    currentDeviceLabel: String = "本机",
    onOpenDevicePanel: () -> Unit = {},
    onNotice: (String) -> Unit
) {
    val palette = LocalFreshPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var pendingJson by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingZip by remember { mutableStateOf<Pair<String, ByteArray>?>(null) }
    var exportSheetFormat by remember { mutableStateOf<ExportFormat?>(null) }
    var openModeInspect by remember { mutableStateOf(false) }
    var inspectCandidate by remember { mutableStateOf<Triple<BackupFile, BackupSummary, BackupVerificationReport>?>(null) }
    var restoreCandidate by remember { mutableStateOf<Pair<BackupFile, BackupSummary>?>(null) }
    var busy by remember { mutableStateOf(false) }

    val jsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val payload = pendingJson
        pendingJson = null
        if (uri == null || payload == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(payload.second.toByteArray(Charsets.UTF_8))
            } ?: error("写入失败")
        }.isSuccess
        onNotice(if (ok) "已导出 ${payload.first}" else "导出失败，请换个位置再试")
    }

    val zipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val payload = pendingZip
        pendingZip = null
        if (uri == null || payload == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(payload.second)
            } ?: error("写入失败")
        }.isSuccess
        onNotice(if (ok) "已导出 ${payload.first}（含总览与 6 张明细 CSV）" else "CSV 导出失败，请换个位置再试")
    }

    val openLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val inspectOnly = openModeInspect
        scope.launch {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            if (text == null) {
                onNotice("读取文件失败")
                return@launch
            }
            when (val decoded = onDecode(text)) {
                is BackupCodec.DecodeResult.Invalid -> onNotice("无法读取：${decoded.reason}")
                is BackupCodec.DecodeResult.Ok -> {
                    if (inspectOnly) {
                        val report = BackupCodec.verify(decoded.file)
                        inspectCandidate = Triple(decoded.file, decoded.summary, report)
                    } else {
                        restoreCandidate = decoded.file to decoded.summary
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(palette.surface)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(text = "导出数据", style = FreshType.sectionTitle, color = palette.onSurface)
        Text(
            text = "可按全部或自定义日期范围导出。JSON 用于换机与完整备份；CSV 打包为单个 ZIP，解压即可用 Excel 打开。",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = "导出 JSON",
                enabled = !busy,
                onClick = { exportSheetFormat = ExportFormat.JSON },
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = "导出 CSV",
                enabled = !busy,
                onClick = { exportSheetFormat = ExportFormat.CSV_ZIP },
                modifier = Modifier.weight(1f)
            )
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))

        Text(text = "备份预览与恢复", style = FreshType.sectionTitle, color = palette.onSurface)
        Text(
            text = "支持在手机端直接预览 JSON 备份并核验结构，恢复前可选择「合并」或「覆盖」。",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = "预览与核验",
                enabled = !busy,
                onClick = {
                    openModeInspect = true
                    openLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                },
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = "从文件恢复",
                enabled = !busy,
                onClick = {
                    openModeInspect = false
                    openLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                },
                modifier = Modifier.weight(1f)
            )
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
        ActionRow(
            label = "云端同步（WebDAV）",
            value = cloudSummary,
            onClick = onOpenCloudSync
        )

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
        ActionRow(
            label = "切换设备与多设备合并",
            value = currentDeviceLabel,
            onClick = onOpenDevicePanel
        )
    }

    val activeFormat = exportSheetFormat
    if (activeFormat != null) {
        ExportOptionsSheet(
            format = activeFormat,
            recordedDatesByMonth = recordedDatesByMonth,
            onMonthVisible = onMonthVisible,
            onDismiss = { exportSheetFormat = null },
            onConfirm = { range ->
                exportSheetFormat = null
                if (busy) return@ExportOptionsSheet
                busy = true
                scope.launch {
                    when (activeFormat) {
                        ExportFormat.JSON -> {
                            val payload = onBuildJson(range)
                            busy = false
                            if (payload == null) {
                                onNotice("导出失败：数据读取异常")
                            } else {
                                pendingJson = payload
                                val warning = onExportWarning?.invoke()
                                if (warning != null) onNotice(warning)
                                jsonLauncher.launch(payload.first)
                            }
                        }
                        ExportFormat.CSV_ZIP -> {
                            val payload = onBuildCsvZip(range)
                            busy = false
                            if (payload == null) {
                                onNotice("CSV 导出失败：数据读取异常")
                            } else {
                                pendingZip = payload
                                zipLauncher.launch(payload.first)
                            }
                        }
                    }
                }
            }
        )
    }

    val inspect = inspectCandidate
    if (inspect != null) {
        BackupInspectSheet(
            report = inspect.third,
            onDismiss = { inspectCandidate = null },
            onProceedRestore = {
                inspectCandidate = null
                restoreCandidate = inspect.first to inspect.second
            }
        )
    }

    val candidate = restoreCandidate
    if (candidate != null) {
        RestoreSheet(
            summary = candidate.second,
            appVersion = appVersion,
            onDismiss = { restoreCandidate = null },
            onConfirm = { overwrite, importSettings ->
                scope.launch {
                    busy = true
                    val result = onRestore(candidate.first, overwrite, importSettings)
                    busy = false
                    restoreCandidate = null
                    if (result == null) {
                        onNotice("恢复失败，本地数据未改动")
                    } else {
                        onNotice(
                            "已恢复：新增 ${result.added} 条、更新 ${result.updated} 条、跳过 ${result.skipped} 条"
                        )
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportOptionsSheet(
    format: ExportFormat,
    recordedDatesByMonth: Map<YearMonth, Set<LocalDate>>,
    onMonthVisible: (YearMonth) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (DateSelection.Range?) -> Unit
) {
    val palette = LocalFreshPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val today = remember { LocalDate.now() }
    var preset by remember { mutableStateOf(ExportRangePreset.ALL) }
    var customStart by remember { mutableStateOf<LocalDate?>(today.minusDays(6)) }
    var customEnd by remember { mutableStateOf<LocalDate?>(today) }
    var visibleMonth by remember { mutableStateOf(YearMonth.from(today)) }

    LaunchedEffect(preset, visibleMonth) {
        if (preset == ExportRangePreset.CUSTOM) {
            onMonthVisible(visibleMonth)
        }
    }

    val resolvedRange: DateSelection.Range? = when (preset) {
        ExportRangePreset.ALL -> null
        ExportRangePreset.LAST_7 -> DateSelection.Range(today.minusDays(6), today)
        ExportRangePreset.LAST_30 -> DateSelection.Range(today.minusDays(29), today)
        ExportRangePreset.CUSTOM -> {
            val s = customStart
            val e = customEnd ?: customStart
            if (s != null && e != null) {
                if (s <= e) DateSelection.Range(s, e) else DateSelection.Range(e, s)
            } else null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = palette.panelSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = if (format == ExportFormat.JSON) "导出 JSON 备份" else "导出 CSV (ZIP)",
                style = FreshType.sectionTitle,
                color = palette.onSurface
            )
            Text(
                text = if (format == ExportFormat.JSON) {
                    "选择要包含的数据日期范围，完整备份建议选「全部数据」。"
                } else {
                    "打包为单个 ZIP 文件，内含 overview.csv 总览与 6 张明细表（UTF-8 BOM）。"
                },
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ExportRangePreset.entries.forEach { item ->
                    val selected = preset == item
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(if (selected) palette.primary else palette.track)
                            .clickable { preset = item }
                            .padding(vertical = 9.dp, horizontal = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = item.label,
                            style = FreshType.label,
                            color = if (selected) palette.onPrimary else palette.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }
            if (preset == ExportRangePreset.CUSTOM) {
                SelectableMonthGrid(
                    displayedMonth = visibleMonth,
                    today = today,
                    recordedDates = recordedDatesByMonth[visibleMonth].orEmpty(),
                    selectedStart = customStart,
                    selectedEnd = customEnd,
                    isRangeMode = true,
                    onMonthChange = { visibleMonth = it },
                    onDateClick = { clicked ->
                        val s = customStart
                        val e = customEnd
                        if (s == null || e != null) {
                            customStart = clicked
                            customEnd = null
                        } else if (clicked < s) {
                            customEnd = s
                            customStart = clicked
                        } else {
                            customEnd = clicked
                        }
                    }
                )
            }
            val summaryText = resolvedRange?.let {
                "导出范围：${it.start.format(EXPORT_DATE_FMT)} 至 ${it.end.format(EXPORT_DATE_FMT)}"
            } ?: "导出范围：全部历史记录"
            Text(text = summaryText, style = FreshType.label, color = palette.primary)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SecondaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                PrimaryButton(
                    text = "选择保存位置",
                    enabled = preset != ExportRangePreset.CUSTOM || resolvedRange != null,
                    onClick = { onConfirm(resolvedRange) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackupInspectSheet(
    report: BackupVerificationReport,
    onDismiss: () -> Unit,
    onProceedRestore: () -> Unit
) {
    val palette = LocalFreshPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = palette.panelSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "备份预览与核验", style = FreshType.sectionTitle, color = palette.onSurface)
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (report.passed) palette.primaryContainer else palette.error.copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (report.passed) "结构核验通过" else "发现异常提醒",
                        style = FreshType.label,
                        color = if (report.passed) palette.onPrimaryContainer else palette.error
                    )
                }
            }
            SummaryLine("协议 / App 版本", "schema v${report.schemaVersion} · App v${report.appVersion}")
            SummaryLine("导出时间", report.exportedAt)
            SummaryLine("数据日期范围", report.rangeText)
            SummaryLine("来源设备", report.deviceLabels.joinToString("、"))
            SummaryLine(
                "数据表统计",
                "日汇总 ${report.dayRows} · 应用 ${report.appRows} · 时段 ${report.hourRows} · " +
                    "会话 ${report.sessionRows} · 解锁 ${report.unlockRows} · 通知 ${report.notificationRows}"
            )
            SummaryLine("包含设置快照", if (report.hasSettings) "是" else "否")

            if (report.topApps.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
                Text(text = "累计使用 Top ${report.topApps.size}", style = FreshType.body, color = palette.onSurface)
                report.topApps.forEachIndexed { idx, app ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${idx + 1}. ${app.name}",
                            style = FreshType.label,
                            color = palette.onSurface
                        )
                        Text(
                            text = UsageCalculator.formatDuration(app.totalMinutes),
                            style = FreshType.label,
                            color = palette.onSurfaceVariant
                        )
                    }
                }
            }

            if (report.warnings.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
                report.warnings.forEach { warn ->
                    Text(
                        text = "• $warn",
                        style = FreshType.label,
                        color = if (report.passed) palette.onSurfaceVariant else palette.error
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SecondaryButton(
                    text = "关闭",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                PrimaryButton(
                    text = "去恢复这份备份",
                    onClick = onProceedRestore,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RestoreSheet(
    summary: BackupSummary,
    appVersion: String,
    onDismiss: () -> Unit,
    onConfirm: (overwrite: Boolean, importSettings: Boolean) -> Unit
) {
    val palette = LocalFreshPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var overwrite by remember { mutableStateOf(false) }
    var importSettings by remember { mutableStateOf(false) }
    var overwriteArmed by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = palette.panelSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(text = "备份摘要", style = FreshType.sectionTitle, color = palette.onSurface)
            SummaryLine("导出时间", summary.exportedAt)
            SummaryLine("App 版本", summary.appVersion)
            SummaryLine("数据范围", summary.rangeText)
            SummaryLine(
                "记录条数",
                "日 ${summary.dayCount} · 应用 ${summary.appRows} · 时段 ${summary.hourRows} · " +
                    "会话 ${summary.sessionRows} · 解锁 ${summary.unlockRows} · 通知 ${summary.notificationRows}"
            )
            SummaryLine("是否含设置", if (summary.hasSettings) "是" else "否")
            if (summary.missingTables.isNotEmpty()) {
                Text(
                    text = "该备份版本较旧：" + summary.missingTables.joinToString("、") + " 不包含。",
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }

            Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))

            StrategyOption(
                title = "合并本地（推荐）",
                description = "同日数据取较大值、事件按主键去重，不清空现有数据。",
                selected = !overwrite,
                onClick = {
                    overwrite = false
                    overwriteArmed = false
                }
            )
            StrategyOption(
                title = "覆盖本地",
                description = "将删除本机全部统计数据后导入，无法撤销。",
                selected = overwrite,
                danger = true,
                onClick = { overwrite = true }
            )
            if (overwrite) {
                Text(
                    text = "⚠ 覆盖会清空本机统计数据（含会话区间）。确认前请先导出一份当前备份。",
                    style = FreshType.label,
                    color = palette.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(text = "同时恢复设置", style = FreshType.body, color = palette.onSurface)
                Switch(
                    checked = importSettings,
                    onCheckedChange = { importSettings = it },
                    enabled = summary.hasSettings
                )
            }
            Text(
                text = if (summary.hasSettings) {
                    "目标 / 主题 / 分类 / 阈值 / 提醒时间 / 拉取频率会一起恢复；不勾选则只恢复统计数据。"
                } else {
                    "该备份不含设置，只能恢复统计数据。"
                },
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )

            PrimaryButton(
                text = when {
                    !overwrite -> "开始合并"
                    !overwriteArmed -> "我要覆盖（下一步确认）"
                    else -> "确认覆盖并导入"
                },
                onClick = {
                    if (overwrite && !overwriteArmed) {
                        overwriteArmed = true
                    } else {
                        onConfirm(overwrite, importSettings)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            SecondaryButton(
                text = "取消",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "当前 App v$appVersion",
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SummaryLine(label: String, value: String) {
    val palette = LocalFreshPalette.current
    Column {
        Text(text = label, style = FreshType.label, color = palette.onSurfaceVariant)
        Text(text = value, style = FreshType.body, color = palette.onSurface)
    }
}

@Composable
private fun StrategyOption(
    title: String,
    description: String,
    selected: Boolean,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) palette.surfaceVariant else palette.track)
            .semantics { role = Role.Button }
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            Modifier
                .size(if (selected) 12.dp else 8.dp)
                .clip(CircleShape)
                .background(
                    when {
                        selected && danger -> palette.error
                        selected -> palette.primary
                        else -> palette.onSurfaceVariant
                    }
                )
        )
        Column {
            Text(
                text = title,
                style = FreshType.body,
                color = when {
                    danger && selected -> palette.error
                    else -> palette.onSurface
                }
            )
            Text(text = description, style = FreshType.label, color = palette.onSurfaceVariant)
        }
    }
}
