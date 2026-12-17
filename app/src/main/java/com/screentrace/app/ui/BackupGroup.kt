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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.screentrace.app.R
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
private enum class ExportRangePreset(val labelRes: Int) {
    ALL(R.string.backup_range_all),
    LAST_7(R.string.backup_range_7),
    LAST_30(R.string.backup_range_30),
    CUSTOM(R.string.backup_range_custom)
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
        onNotice(
            if (ok) context.getString(com.screentrace.app.R.string.backup_exported_json, payload.first)
            else context.getString(com.screentrace.app.R.string.backup_export_failed)
        )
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
        onNotice(
            if (ok) context.getString(com.screentrace.app.R.string.backup_exported_csv, payload.first)
            else context.getString(com.screentrace.app.R.string.backup_csv_export_failed)
        )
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
                onNotice(context.getString(com.screentrace.app.R.string.backup_read_failed))
                return@launch
            }
            when (val decoded = onDecode(text)) {
                is BackupCodec.DecodeResult.Invalid -> onNotice(
                    context.getString(com.screentrace.app.R.string.backup_cannot_read, decoded.reason)
                )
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
        Text(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.backup_export_title),
            style = FreshType.sectionTitle,
            color = palette.onSurface
        )
        Text(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.backup_export_desc),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = stringResource(R.string.backup_btn_export_json),
                enabled = !busy,
                onClick = { exportSheetFormat = ExportFormat.JSON },
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = stringResource(R.string.backup_btn_export_csv),
                enabled = !busy,
                onClick = { exportSheetFormat = ExportFormat.CSV_ZIP },
                modifier = Modifier.weight(1f)
            )
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))

        Text(
            text = stringResource(R.string.backup_restore_section_title),
            style = FreshType.sectionTitle,
            color = palette.onSurface
        )
        Text(
            text = stringResource(R.string.backup_restore_section_desc),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = stringResource(R.string.backup_btn_inspect),
                enabled = !busy,
                onClick = {
                    openModeInspect = true
                    openLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                },
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = stringResource(R.string.backup_btn_restore_file),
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
            label = stringResource(R.string.backup_row_cloud_sync),
            value = cloudSummary,
            onClick = onOpenCloudSync
        )

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
        ActionRow(
            label = stringResource(R.string.backup_row_switch_device),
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
                                onNotice(context.getString(R.string.backup_export_read_err))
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
                                onNotice(context.getString(R.string.backup_csv_read_err))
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
                        onNotice(context.getString(R.string.backup_restore_failed))
                    } else {
                        onNotice(
                            context.getString(
                                R.string.backup_restore_done,
                                result.added,
                                result.updated,
                                result.skipped
                            )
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
                text = stringResource(
                    if (format == ExportFormat.JSON) R.string.backup_sheet_json_title
                    else R.string.backup_sheet_csv_title
                ),
                style = FreshType.sectionTitle,
                color = palette.onSurface
            )
            Text(
                text = stringResource(
                    if (format == ExportFormat.JSON) R.string.backup_sheet_json_desc
                    else R.string.backup_sheet_csv_desc
                ),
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
                            text = stringResource(item.labelRes),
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
                stringResource(
                    R.string.backup_sheet_range_span,
                    it.start.format(EXPORT_DATE_FMT),
                    it.end.format(EXPORT_DATE_FMT)
                )
            } ?: stringResource(R.string.backup_sheet_range_all)
            Text(text = summaryText, style = FreshType.label, color = palette.primary)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SecondaryButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                PrimaryButton(
                    text = stringResource(R.string.backup_btn_pick_location),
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
                Text(
                    text = stringResource(R.string.backup_restore_section_title),
                    style = FreshType.sectionTitle,
                    color = palette.onSurface
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (report.passed) palette.primaryContainer else palette.error.copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (report.passed) R.string.backup_inspect_passed
                            else R.string.backup_inspect_warn
                        ),
                        style = FreshType.label,
                        color = if (report.passed) palette.onPrimaryContainer else palette.error
                    )
                }
            }
            SummaryLine(
                stringResource(R.string.backup_meta_schema),
                "schema v${report.schemaVersion} · App v${report.appVersion}"
            )
            SummaryLine(stringResource(R.string.backup_meta_exported_at), report.exportedAt)
            SummaryLine(stringResource(R.string.backup_meta_date_range), report.rangeText)
            SummaryLine(stringResource(R.string.backup_meta_devices), report.deviceLabels.joinToString(", "))
            SummaryLine(
                stringResource(R.string.backup_meta_tables),
                stringResource(
                    R.string.backup_meta_tables_val,
                    report.dayRows,
                    report.appRows,
                    report.hourRows,
                    report.sessionRows,
                    report.unlockRows,
                    report.notificationRows
                )
            )
            SummaryLine(
                stringResource(R.string.backup_meta_has_settings),
                stringResource(if (report.hasSettings) R.string.common_yes else R.string.common_no)
            )

            if (report.topApps.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
                Text(
                    text = stringResource(R.string.backup_top_apps, report.topApps.size),
                    style = FreshType.body,
                    color = palette.onSurface
                )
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
                            text = localizedDuration(app.totalMinutes),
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
                    text = stringResource(R.string.action_close),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                PrimaryButton(
                    text = stringResource(R.string.backup_btn_proceed_restore),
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
            Text(
                text = stringResource(R.string.backup_summary_title),
                style = FreshType.sectionTitle,
                color = palette.onSurface
            )
            SummaryLine(stringResource(R.string.backup_meta_exported_at), summary.exportedAt)
            SummaryLine(stringResource(R.string.backup_meta_app_version), summary.appVersion)
            SummaryLine(stringResource(R.string.backup_meta_range), summary.rangeText)
            SummaryLine(
                stringResource(R.string.backup_meta_rows),
                stringResource(
                    R.string.backup_meta_rows_val,
                    summary.dayCount,
                    summary.appRows,
                    summary.hourRows,
                    summary.sessionRows,
                    summary.unlockRows,
                    summary.notificationRows
                )
            )
            SummaryLine(
                stringResource(R.string.backup_meta_contains_settings),
                stringResource(if (summary.hasSettings) R.string.common_yes else R.string.common_no)
            )
            if (summary.missingTables.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.backup_missing_tables,
                        summary.missingTables.joinToString(", ")
                    ),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }

            Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))

            StrategyOption(
                title = stringResource(R.string.backup_strategy_merge_title),
                description = stringResource(R.string.backup_strategy_merge_desc),
                selected = !overwrite,
                onClick = {
                    overwrite = false
                    overwriteArmed = false
                }
            )
            StrategyOption(
                title = stringResource(R.string.backup_strategy_overwrite_title),
                description = stringResource(R.string.backup_strategy_overwrite_desc),
                selected = overwrite,
                danger = true,
                onClick = { overwrite = true }
            )
            if (overwrite) {
                Text(
                    text = stringResource(R.string.backup_strategy_overwrite_warn),
                    style = FreshType.label,
                    color = palette.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.backup_restore_settings_toggle),
                    style = FreshType.body,
                    color = palette.onSurface
                )
                Switch(
                    checked = importSettings,
                    onCheckedChange = { importSettings = it },
                    enabled = summary.hasSettings
                )
            }
            Text(
                text = stringResource(
                    if (summary.hasSettings) R.string.backup_restore_settings_yes
                    else R.string.backup_restore_settings_no
                ),
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )

            PrimaryButton(
                text = stringResource(
                    when {
                        !overwrite -> R.string.backup_btn_start_merge
                        !overwriteArmed -> R.string.backup_btn_arm_overwrite
                        else -> R.string.backup_btn_confirm_overwrite
                    }
                ),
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
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = stringResource(R.string.backup_current_app_ver, appVersion),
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
