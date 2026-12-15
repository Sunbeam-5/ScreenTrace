package com.screentrace.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.screentrace.app.contract.DEFAULT_LOW_THRESHOLD_MIN
import com.screentrace.app.data.prefs.LowUsageThreshold
import com.screentrace.app.data.prefs.PullFrequency
import com.screentrace.app.data.pull.HistoryCoverage
import com.screentrace.app.data.pull.PullChannel
import com.screentrace.app.data.pull.ProviderStatus
import com.screentrace.app.data.pull.ShizukuAuth
import com.screentrace.app.data.wallpaper.WallpaperColorScope
import com.screentrace.app.data.wallpaper.WallpaperConfig
import com.screentrace.app.data.wallpaper.WallpaperTuning
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.theme.ThemeVariant
import com.screentrace.app.uikit.NumberWheelSheet
import com.screentrace.app.uikit.PrimaryButton
import com.screentrace.app.uikit.SecondaryButton
import com.screentrace.app.uikit.SegmentedControl
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** 每日目标滑杆的小时范围（1–16 小时，1 小时一档）。 */
private val GOAL_HOURS = 1f..16f

private val PULL_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 HH:mm")

/**
 * 设置页（§5.8）：七组卡片，全部接真实状态。
 *
 * 原则（§6 红线）：**没有实现的功能不画可点击控件**。所以「备份与同步」（批 8）、
 * 「提醒与限额」（批 11）、「AI 分析」（14b）三组在这里是灰显说明而不是开关——
 * 让用户点到一个什么都不发生的开关，比没有这个开关更糟。
 */
@Composable
fun SettingsScreen(
    dailyGoalMin: Int,
    onDailyGoalChange: (Int) -> Unit,
    pullFrequency: PullFrequency,
    onPullFrequencyChange: (PullFrequency) -> Unit,
    lastPulledAt: Long?,
    pulling: Boolean,
    onPullNow: () -> Unit,
    channelStatuses: List<Pair<PullChannel, ProviderStatus>>,
    onRefreshStatuses: () -> Unit,
    coverage: HistoryCoverage?,
    onOpenAppCategories: () -> Unit,
    excludedAppsCount: Int = 0,
    onOpenExcludedApps: () -> Unit = {},
    themeVariant: ThemeVariant,
    onOpenStyleSheet: () -> Unit,
    /** §5.4 CR-04：自定义主题入口（种子色取色器）。 */
    customThemeEnabled: Boolean,
    onOpenCustomTheme: () -> Unit,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
    /** 批 14c：日夜间三态模式（默认兼容旧 darkTheme 调用）。 */
    themeMode: com.screentrace.app.data.prefs.ThemeMode =
        if (darkTheme) com.screentrace.app.data.prefs.ThemeMode.DARK
        else com.screentrace.app.data.prefs.ThemeMode.LIGHT,
    onThemeModeChange: (com.screentrace.app.data.prefs.ThemeMode) -> Unit = { mode ->
        onDarkThemeChange(mode == com.screentrace.app.data.prefs.ThemeMode.DARK)
    },
    dynamicColor: Boolean,
    onDynamicColorChange: (Boolean) -> Unit,
    /** §5.4 批 E：自定义壁纸（全部给默认值，Preview / 单测零改动）。 */
    /** 当前壁纸位图（预览缩略图用；null = 未设置）。 */
    wallpaperBitmap: androidx.compose.ui.graphics.ImageBitmap? = null,
    wallpaperConfig: WallpaperConfig = WallpaperConfig(),
    wallpaperMessage: String? = null,
    blurSupported: Boolean = false,
    onWallpaperPicked: (Uri?) -> Unit = {},
    onWallpaperDimPreview: (Int) -> Unit = {},
    onWallpaperDimChange: suspend (Int) -> Unit = {},
    onWallpaperBlurPreview: (Int) -> Unit = {},
    onWallpaperBlurChange: suspend (Int) -> Unit = {},
    /** §5.4 CR-20 ②：壁纸配色范围两套方案（仅卡片 / 整套主题）。 */
    onWallpaperColorScopeChange: suspend (WallpaperColorScope) -> Unit = {},
    onClearWallpaper: () -> Unit = {},
    onConsumeWallpaperMessage: () -> Unit = {},
    onOpenWallpaperEditor: () -> Unit = {},
    lowThresholdMin: Int = DEFAULT_LOW_THRESHOLD_MIN,
    onLowThresholdChange: (Int) -> Unit = {},
    appVersion: String,
    /** 14a 余项（v4）：打开独立的「分享长图」实时预览页。 */
    onOpenSharePoster: () -> Unit = {},
    /** 批 8 / v1.1.0：备份导出/恢复（支持自定义日期范围与单文件 CSV ZIP）。 */
    onBuildBackupJson: suspend (com.screentrace.app.contract.DateSelection.Range?) -> Pair<String, String>? = { null },
    /** CR-28 三层兼容：导出含多来源分量时的旧版本兼容警告。 */
    onBackupCompatWarning: (suspend () -> String?)? = null,
    onBuildCsvZip: suspend (com.screentrace.app.contract.DateSelection.Range?) -> Pair<String, ByteArray>? = { null },
    recordedDatesByMonth: Map<java.time.YearMonth, Set<java.time.LocalDate>> = emptyMap(),
    onMonthVisible: (java.time.YearMonth) -> Unit = {},
    onDecodeBackup: suspend (String) -> com.screentrace.app.data.backup.BackupCodec.DecodeResult =
        { com.screentrace.app.data.backup.BackupCodec.decode(it) },
    onRestoreBackup: suspend (
        com.screentrace.app.data.backup.BackupFile,
        Boolean,
        Boolean
    ) -> com.screentrace.app.data.backup.BackupRepository.RestoreResult? = { _, _, _ -> null },
    /** 批 8b：云端同步入口（真机反馈 #3：配置挪二级页，本页一行入口）。 */
    cloudSummary: String = "",
    onOpenCloudSync: () -> Unit = {},
    onNotice: (String) -> Unit = {},
    /** CR-30 §7-64：设置分类首页 + 三级子页（null = 分类首页）。 */
    selectedCategory: SettingsCategory? = null,
    onSelectCategory: (SettingsCategory) -> Unit = {},
    /** CR-30 §7-30：周期总结提醒（每周一 / 每月 1 日，默认关闭）。 */
    weeklyReminderEnabled: Boolean = false,
    onWeeklyReminderChange: (Boolean) -> Unit = {},
    monthlyReminderEnabled: Boolean = false,
    onMonthlyReminderChange: (Boolean) -> Unit = {},
    shizukuAlertEnabled: Boolean = false,
    onShizukuAlertChange: (Boolean) -> Unit = {},
    reminderHour: Int = 20,
    reminderMinute: Int = 0,
    onReminderTimeChange: (Int, Int) -> Unit = { _, _ -> },
    /** CR-30 阶段 E（§7-67）：「关于与诊断」所需的八态结论与诊断快照（默认 null 兼容既有调用）。 */
    collectionVerdict: com.screentrace.app.data.pull.DataCollectionVerdict? = null,
    diagnosticSnapshot: com.screentrace.app.data.pull.PullDiagnosticSnapshot? = null,
    /** 批 14b（§5.11）：AI 分析配置（默认关闭，全部给默认值兼容既有 Preview/单测）。 */
    aiEnabled: Boolean = false,
    onAiEnabledChange: (Boolean) -> Unit = {},
    aiBaseUrl: String = "",
    aiModel: String = "",
    aiIncludeAppNames: Boolean = false,
    onAiIncludeAppNamesChange: (Boolean) -> Unit = {},
    aiApiKeySaved: Boolean = false,
    aiConfigured: Boolean = false,
    aiTesting: Boolean = false,
    aiTestStatus: Pair<Boolean, String>? = null,
    onSaveAiConfig: (String, String, String?) -> Unit = { _, _, _ -> },
    onClearAiApiKey: () -> Unit = {},
    onTestAiConnection: () -> Unit = {}
) {
    val reduceMotion = com.screentrace.app.uikit.rememberReduceMotion()
    androidx.compose.animation.AnimatedContent(
        targetState = selectedCategory,
        transitionSpec = {
            if (reduceMotion) {
                androidx.compose.animation.EnterTransition.None togetherWith
                    androidx.compose.animation.ExitTransition.None
            } else if (initialState == null && targetState != null) {
                (androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.tween(220)) { it / 3 } +
                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200))) togetherWith
                    (androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(180)) { -it / 6 } +
                        androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)))
            } else {
                (androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.tween(220)) { -it / 4 } +
                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200))) togetherWith
                    (androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(200)) { it / 3 } +
                        androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)))
            }
        },
        label = "settingsCategoryTransition"
    ) { activeCategory ->
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
    if (activeCategory == null) {
        SettingsCategoryHome(
            dailyGoalMin = dailyGoalMin,
            pullFrequency = pullFrequency,
            channelStatuses = channelStatuses,
            cloudSummary = cloudSummary,
            weeklyReminderEnabled = weeklyReminderEnabled,
            monthlyReminderEnabled = monthlyReminderEnabled,
            shizukuAlertEnabled = shizukuAlertEnabled,
            reminderHour = reminderHour,
            reminderMinute = reminderMinute,
            themeVariant = themeVariant,
            customThemeEnabled = customThemeEnabled,
            dynamicColor = dynamicColor,
            wallpaperConfig = wallpaperConfig,
            themeMode = themeMode,
            darkTheme = darkTheme,
            aiEnabled = aiEnabled,
            aiConfigured = aiConfigured,
            appVersion = appVersion,
            onOpenSharePoster = onOpenSharePoster,
            onSelectCategory = onSelectCategory
        )
    } else when (activeCategory) {
        SettingsCategory.DATA -> {
            GoalGroup(
                dailyGoalMin = dailyGoalMin,
                onDailyGoalChange = onDailyGoalChange,
                lowThresholdMin = lowThresholdMin,
                onLowThresholdChange = onLowThresholdChange,
                pullFrequency = pullFrequency,
                onPullFrequencyChange = onPullFrequencyChange,
                lastPulledAt = lastPulledAt,
                pulling = pulling,
                onPullNow = onPullNow
            )
            PermissionGroup(
                channelStatuses = channelStatuses,
                onRefreshStatuses = onRefreshStatuses,
                coverage = coverage,
                onOpenAppCategories = onOpenAppCategories,
                excludedAppsCount = excludedAppsCount,
                onOpenExcludedApps = onOpenExcludedApps,
                onNotice = onNotice
            )
        }

        SettingsCategory.BACKUP -> {
            BackupGroup(
                appVersion = appVersion,
                onBuildJson = onBuildBackupJson,
                onBuildCsvZip = onBuildCsvZip,
                onExportWarning = onBackupCompatWarning,
                onDecode = onDecodeBackup,
                onRestore = onRestoreBackup,
                recordedDatesByMonth = recordedDatesByMonth,
                onMonthVisible = onMonthVisible,
                cloudSummary = cloudSummary,
                onOpenCloudSync = onOpenCloudSync,
                onNotice = onNotice
            )
        }

        SettingsCategory.REMINDERS -> {
            ReminderGroup(
                weeklyEnabled = weeklyReminderEnabled,
                onWeeklyChange = onWeeklyReminderChange,
                monthlyEnabled = monthlyReminderEnabled,
                onMonthlyChange = onMonthlyReminderChange,
                shizukuAlertEnabled = shizukuAlertEnabled,
                onShizukuAlertChange = onShizukuAlertChange,
                reminderHour = reminderHour,
                reminderMinute = reminderMinute,
                onReminderTimeChange = onReminderTimeChange,
                onNotice = onNotice
            )
        }

        SettingsCategory.AI -> {
            AiAnalysisGroup(
                enabled = aiEnabled,
                onEnabledChange = onAiEnabledChange,
                baseUrl = aiBaseUrl,
                model = aiModel,
                includeAppNames = aiIncludeAppNames,
                onIncludeAppNamesChange = onAiIncludeAppNamesChange,
                apiKeySaved = aiApiKeySaved,
                testing = aiTesting,
                testStatus = aiTestStatus,
                onSaveConfig = onSaveAiConfig,
                onClearApiKey = onClearAiApiKey,
                onTestConnection = onTestAiConnection,
                onNotice = onNotice
            )
        }

        SettingsCategory.APPEARANCE -> {
            AppearanceGroup(
                themeVariant = themeVariant,
                onOpenStyleSheet = onOpenStyleSheet,
                customThemeEnabled = customThemeEnabled,
                onOpenCustomTheme = onOpenCustomTheme,
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
                dynamicColor = dynamicColor,
                onDynamicColorChange = onDynamicColorChange,
                wallpaperConfig = wallpaperConfig,
                wallpaperMessage = wallpaperMessage,
                blurSupported = blurSupported,
                onWallpaperPicked = onWallpaperPicked,
                onWallpaperDimPreview = onWallpaperDimPreview,
                onWallpaperDimChange = onWallpaperDimChange,
                onWallpaperBlurPreview = onWallpaperBlurPreview,
                onWallpaperBlurChange = onWallpaperBlurChange,
                onWallpaperColorScopeChange = onWallpaperColorScopeChange,
                onClearWallpaper = onClearWallpaper,
                onConsumeWallpaperMessage = onConsumeWallpaperMessage,
                wallpaperBitmap = wallpaperBitmap,
                onOpenWallpaperEditor = onOpenWallpaperEditor
            )
        }

        SettingsCategory.ABOUT -> {
            CollectionDiagnosticsGroup(
                verdict = collectionVerdict,
                snapshot = diagnosticSnapshot,
                channelStatuses = channelStatuses,
                coverage = coverage,
                lastPulledAt = lastPulledAt,
                pulling = pulling,
                onPullNow = onPullNow,
                onRefreshStatuses = onRefreshStatuses,
                onNotice = onNotice
            )
            AboutGroup(coverage = coverage, appVersion = appVersion)
        }
    }
    }
    }
}

@Composable
private fun SettingsCategoryHome(
    dailyGoalMin: Int,
    pullFrequency: PullFrequency,
    channelStatuses: List<Pair<PullChannel, ProviderStatus>>,
    cloudSummary: String,
    weeklyReminderEnabled: Boolean,
    monthlyReminderEnabled: Boolean,
    shizukuAlertEnabled: Boolean,
    reminderHour: Int,
    reminderMinute: Int,
    themeVariant: ThemeVariant,
    customThemeEnabled: Boolean,
    dynamicColor: Boolean,
    wallpaperConfig: WallpaperConfig,
    themeMode: com.screentrace.app.data.prefs.ThemeMode,
    darkTheme: Boolean,
    aiEnabled: Boolean,
    aiConfigured: Boolean,
    appVersion: String,
    onOpenSharePoster: () -> Unit,
    onSelectCategory: (SettingsCategory) -> Unit
) {
    val palette = LocalFreshPalette.current
    val timeText = "%02d:%02d".format(reminderHour, reminderMinute)
    val reminderSummary = when {
        weeklyReminderEnabled || monthlyReminderEnabled -> timeText
        shizukuAlertEnabled -> "开着"
        else -> "未开启"
    }
    val themeSource = com.screentrace.app.theme.WallpaperPalette.resolveThemeSource(
        wallpaperEnabled = wallpaperConfig.enabled,
        wallpaperScope = wallpaperConfig.colorScope,
        customSeedActive = customThemeEnabled,
        dynamicColorActive = dynamicColor && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    )
    val themeLabel = when (themeSource) {
        com.screentrace.app.theme.ThemeColorSource.WALLPAPER_FULL_THEME -> "壁纸"
        com.screentrace.app.theme.ThemeColorSource.CUSTOM_SEED -> "自定义"
        com.screentrace.app.theme.ThemeColorSource.DYNAMIC_COLOR -> "动态"
        com.screentrace.app.theme.ThemeColorSource.PRESET -> themeVariant.label
    }
    val backupShort = when {
        cloudSummary.contains("成功") -> "已同步"
        cloudSummary.contains("失败") -> "待检查"
        else -> "本地"
    }
    val summaries = mapOf(
        SettingsCategory.DATA to "${dailyGoalMin / 60}h · ${pullFrequency.label}",
        SettingsCategory.BACKUP to backupShort,
        SettingsCategory.REMINDERS to reminderSummary,
        SettingsCategory.AI to when {
            !aiEnabled -> "未开启"
            aiConfigured -> "已配置"
            else -> "待配置"
        },
        SettingsCategory.APPEARANCE to "$themeLabel · ${themeMode.label}",
        SettingsCategory.ABOUT to "v$appVersion"
    )
    val catIcons = mapOf(
        SettingsCategory.DATA to Icons.Default.Refresh,
        SettingsCategory.BACKUP to Icons.Default.DateRange,
        SettingsCategory.REMINDERS to Icons.Default.Notifications,
        SettingsCategory.AI to Icons.Default.Edit,
        SettingsCategory.APPEARANCE to Icons.Default.Star,
        SettingsCategory.ABOUT to Icons.Default.Info
    )

    // 通道异常内联提示条（仅当已探测且无可用采集通道时出现）
    val noWorkingChannel = channelStatuses.isNotEmpty() &&
        channelStatuses.none { it.second == ProviderStatus.AVAILABLE }
    if (noWorkingChannel) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(palette.error.copy(alpha = 0.10f))
                .clickable { onSelectCategory(SettingsCategory.ABOUT) }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(palette.error)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = "数据采集通道未就绪", style = FreshType.body, color = palette.error)
                Text(
                    text = "Shizuku 或使用情况访问暂不可用，点此排查恢复",
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            Text(text = "›", style = FreshType.sectionTitle, color = palette.error)
        }
    }

    // 卡片 1：分享长图（独立强调入口，去冗余标题）
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(palette.surface)
            .clickable(onClick = onOpenSharePoster)
            .padding(horizontal = 18.dp, vertical = 15.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Share,
                contentDescription = null,
                tint = palette.primary,
                modifier = Modifier.size(22.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(text = "分享长图", style = FreshType.body, color = palette.onSurface)
                Text(
                    text = "挑选模块生成使用海报，保存相册或直接分享",
                    style = FreshType.label,
                    color = palette.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(text = "›", style = FreshType.sectionTitle, color = palette.onSurfaceVariant)
        }
    }

    // 卡片 2：核心功能分组（目标与采集 / 导出与备份 / 通知与提醒 / AI 分析）
    SettingsNavCard(
        categories = listOf(
            SettingsCategory.DATA,
            SettingsCategory.BACKUP,
            SettingsCategory.REMINDERS,
            SettingsCategory.AI
        ),
        icons = catIcons,
        summaries = summaries,
        onSelectCategory = onSelectCategory
    )

    // 卡片 3：外观与关于分组（外观与壁纸 / 关于与诊断）
    SettingsNavCard(
        categories = listOf(SettingsCategory.APPEARANCE, SettingsCategory.ABOUT),
        icons = catIcons,
        summaries = summaries,
        onSelectCategory = onSelectCategory
    )
}

@Composable
private fun SettingsNavCard(
    categories: List<SettingsCategory>,
    icons: Map<SettingsCategory, androidx.compose.ui.graphics.vector.ImageVector>,
    summaries: Map<SettingsCategory, String>,
    onSelectCategory: (SettingsCategory) -> Unit
) {
    val palette = LocalFreshPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(palette.surface)
            .padding(horizontal = 18.dp, vertical = 6.dp)
    ) {
        categories.forEachIndexed { idx, cat ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .semantics {
                        role = Role.Button
                        contentDescription = "${cat.title}，${summaries[cat]}"
                    }
                    .clickable { onSelectCategory(cat) }
                    .padding(vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Icon(
                    imageVector = icons[cat] ?: Icons.Default.Info,
                    contentDescription = null,
                    tint = palette.onSurfaceVariant,
                    modifier = Modifier.size(21.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(text = cat.title, style = FreshType.body, color = palette.onSurface)
                    Text(
                        text = cat.subtitle,
                        style = FreshType.label,
                        color = palette.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = summaries[cat].orEmpty(),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                    Text(text = "›", style = FreshType.sectionTitle, color = palette.onSurfaceVariant)
                }
            }
            if (idx < categories.lastIndex) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 35.dp)
                        .height(1.dp)
                        .background(palette.track)
                )
            }
        }
    }
}

// ---------------------------------------------------------------- 目标与同步

@Composable
private fun GoalGroup(
    dailyGoalMin: Int,
    onDailyGoalChange: (Int) -> Unit,
    lowThresholdMin: Int,
    onLowThresholdChange: (Int) -> Unit,
    pullFrequency: PullFrequency,
    onPullFrequencyChange: (PullFrequency) -> Unit,
    lastPulledAt: Long?,
    pulling: Boolean,
    onPullNow: () -> Unit
) {
    val palette = LocalFreshPalette.current
    var showGoalWheel by remember { mutableStateOf(false) }
    var showLowWheel by remember { mutableStateOf(false) }
    val goalHours = (dailyGoalMin / 60).coerceIn(
        GOAL_HOURS.start.roundToInt(),
        GOAL_HOURS.endInclusive.roundToInt()
    )
    val lowHours = LowUsageThreshold.hoursOf(lowThresholdMin)

    // ① 目标与口径双列瓷砖卡（对齐「关于与诊断」双列视觉风格）
    SettingsGroup("目标与口径") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.surfaceVariant)
                    .semantics {
                        role = Role.Button
                        contentDescription = "每日目标，当前 $goalHours 小时，点击修改"
                    }
                    .clickable { showGoalWheel = true }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(text = "每日目标", style = FreshType.label, color = palette.onSurfaceVariant)
                Text(text = "$goalHours 小时", style = FreshType.sectionTitle, color = palette.primary)
                Text(text = "仅提醒不锁机 ›", style = FreshType.label, color = palette.onSurfaceVariant)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.surfaceVariant)
                    .semantics {
                        role = Role.Button
                        contentDescription = "低使用阈值，当前 $lowHours 小时，点击修改"
                    }
                    .clickable { showLowWheel = true }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(text = "低使用阈值", style = FreshType.label, color = palette.onSurfaceVariant)
                Text(text = "$lowHours 小时", style = FreshType.sectionTitle, color = palette.primary)
                Text(text = "日历低使用线 ›", style = FreshType.label, color = palette.onSurfaceVariant)
            }
        }
        if (showGoalWheel) {
            com.screentrace.app.uikit.RulerGoalSheet(
                title = "每日目标",
                range = GOAL_HOURS.start.roundToInt()..GOAL_HOURS.endInclusive.roundToInt(),
                value = goalHours,
                unit = "小时",
                quickPresets = listOf(2, 4, 6, 8),
                hint = "到达目标只做提示，不会锁机",
                onConfirm = { onDailyGoalChange(it * 60) },
                onDismiss = { showGoalWheel = false }
            )
        }
        if (showLowWheel) {
            com.screentrace.app.uikit.RulerGoalSheet(
                title = "低于多少小时算少",
                range = LowUsageThreshold.MIN_HOURS..LowUsageThreshold.MAX_HOURS,
                value = lowHours,
                unit = "小时",
                quickPresets = listOf(2, 4, 6, 8),
                hint = "低于这个时长的天数会在日历页单独计数",
                onConfirm = { onLowThresholdChange(LowUsageThreshold.minutesOf(it)) },
                onDismiss = { showLowWheel = false }
            )
        }
    }

    // ② 后台采集与立即拉取
    SettingsGroup("后台拉取") {
        Text(text = "拉取频率", style = FreshType.body, color = palette.onSurface)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(PullFrequency.SIX_HOURS, PullFrequency.TWELVE_HOURS, PullFrequency.DAILY).forEach { frequency ->
                ChoiceChip(
                    label = frequency.label,
                    selected = frequency == pullFrequency,
                    onClick = { onPullFrequencyChange(frequency) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Text(
            text = "系统只保留约 9–10 天使用记录，拉取越勤历史越完整。",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = "最近成功拉取", style = FreshType.body, color = palette.onSurface)
                Text(
                    text = pullTimeText(lastPulledAt),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            SecondaryButton(
                text = if (pulling) "拉取中…" else "立即拉取",
                onClick = onPullNow,
                enabled = !pulling
            )
        }
    }
}

/** 最近一次成功拉取：今天/昨天用相对说法，更早给具体日期。 */
private fun pullTimeText(atMs: Long?): String {
    if (atMs == null || atMs <= 0L) return "还没有成功拉取过"
    val zone = ZoneId.systemDefault()
    val time = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDateTime()
    val date = time.toLocalDate()
    val today = LocalDate.now()
    return when {
        date == today -> "今天 ${time.format(DateTimeFormatter.ofPattern("HH:mm"))}"
        date == today.minusDays(1) -> "昨天 ${time.format(DateTimeFormatter.ofPattern("HH:mm"))}"
        else -> time.format(PULL_TIME_FORMAT)
    }
}

// ---------------------------------------------------------------- 权限与数据

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermissionGroup(
    channelStatuses: List<Pair<PullChannel, ProviderStatus>>,
    onRefreshStatuses: () -> Unit,
    coverage: HistoryCoverage?,
    onOpenAppCategories: () -> Unit,
    excludedAppsCount: Int = 0,
    onOpenExcludedApps: () -> Unit = {},
    onNotice: (String) -> Unit = {}
) {
    val palette = LocalFreshPalette.current
    val context = LocalContext.current

    val shizuku = channelStatuses.firstOrNull { it.first == PullChannel.SHIZUKU }?.second
    val usageStats = channelStatuses.firstOrNull { it.first == PullChannel.USAGE_STATS }?.second

    SettingsGroup("采集权限与数据") {
        val shizukuOk = shizuku == ProviderStatus.AVAILABLE
        DiagnosticChannelTile(
            title = "Shizuku 主通道",
            subtitle = when (shizuku) {
                ProviderStatus.AVAILABLE -> "亮屏会话、解锁与通知完整可用"
                ProviderStatus.NOT_INSTALLED -> "未检测到运行中的 Shizuku 服务"
                ProviderStatus.PERMISSION_DENIED -> "服务已运行，尚未授予屏迹权限"
                ProviderStatus.TEMPORARILY_UNAVAILABLE, null -> "服务暂时不可用，可重新检测"
                ProviderStatus.USAGE_ACCESS_DENIED -> "未授权"
            },
            badgeText = if (shizukuOk) "已连接" else "待处理",
            ok = shizukuOk,
            actionText = if (shizukuOk) null else if (shizuku == ProviderStatus.NOT_INSTALLED) "打开 Shizuku" else "请求授权",
            onAction = if (shizukuOk) null else {
                {
                    val requested = ShizukuAuth.request()
                    if (!requested && !ShizukuAuth.launchShizukuApp(context)) {
                        onNotice("Shizuku 服务未运行，请先安装并启动 Shizuku")
                    }
                }
            }
        )

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))

        val usageOk = usageStats == ProviderStatus.AVAILABLE
        DiagnosticChannelTile(
            title = "使用情况访问",
            subtitle = when (usageStats) {
                ProviderStatus.AVAILABLE -> "主通道断开时自动兜底应用与时段"
                ProviderStatus.USAGE_ACCESS_DENIED, ProviderStatus.PERMISSION_DENIED ->
                    "未授权 · 无法作为降级兜底通道"
                ProviderStatus.NOT_INSTALLED -> "当前系统未提供该入口"
                ProviderStatus.TEMPORARILY_UNAVAILABLE, null -> "暂时不可用"
            },
            badgeText = if (usageOk) "已授权" else "未开启",
            ok = usageOk,
            actionText = if (usageOk) null else "去开启",
            onAction = if (usageOk) null else {
                {
                    val intents = listOf(
                        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:${context.packageName}")
                        )
                    )
                    val launched = intents.any { intent ->
                        runCatching {
                            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.isSuccess
                    }
                    if (!launched) onNotice("没有找到系统授权页，请手动到系统设置里开启")
                }
            }
        )

        SecondaryButton(
            text = "重新检测通道",
            onClick = onRefreshStatuses,
            modifier = Modifier.fillMaxWidth()
        )

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))

        ActionRow(
            label = "应用分类",
            value = "按包名查看与修改",
            onClick = onOpenAppCategories
        )

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))

        ActionRow(
            label = "统计排除列表",
            value = if (excludedAppsCount > 0) "已排除 ${excludedAppsCount} 个应用" else "按包名排除展示",
            onClick = onOpenExcludedApps
        )

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))

        Text(
            text = coverageText(coverage),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }
}

private fun coverageText(coverage: HistoryCoverage?): String {
    if (coverage == null || !coverage.hasAny) {
        return "本机还没有入库的历史数据。"
    }
    val first = coverage.firstDate
    val last = coverage.lastDate
    if (first == null || last == null) return "本机还没有入库的历史数据。"
    return "已入库 ${first.monthValue}月${first.dayOfMonth}日 – " +
        "${last.monthValue}月${last.dayOfMonth}日，共 ${coverage.dayCount} 天。" +
        "系统只保留约 9–10 天记录，越早拉取越完整。"
}

// ---------------------------------------------------------------- 统计口径

@Composable
private fun ThresholdGroup(
    lowThresholdMin: Int,
    onLowThresholdChange: (Int) -> Unit
) {
    val palette = LocalFreshPalette.current
    var showWheel by remember { mutableStateOf(false) }
    val hours = LowUsageThreshold.hoursOf(lowThresholdMin)
    SettingsGroup("统计口径") {
        // §5.8（CR-05 修订）：入口是一行状态，点开底部弹层的**滚轮选择器**。
        // 以前是「滑杆 + 数字输入框」并列：24 档均摊到屏宽后每档约 12dp，
        // 拖到 6 小时要靠看数字确认，指下没有刻度感；改成滚轮后中间一格即当前值，
        // 吸附（snap）保证停下必然对齐整小时，也不需要再维护「滑杆↔输入框」两份草稿。
        ActionRow(
            label = "日历里「低于 x 小时」的判断标准",
            value = "$hours 小时",
            onClick = { showWheel = true }
        )
        Text(
            text = "低于这个时长的天数会在日历页单独计数。可在 1–24 小时之间调整，作息不同，这条线因人而异。",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        if (showWheel) {
            com.screentrace.app.uikit.RulerGoalSheet(
                title = "低于多少小时算少",
                range = LowUsageThreshold.MIN_HOURS..LowUsageThreshold.MAX_HOURS,
                value = hours,
                unit = "小时",
                quickPresets = listOf(2, 4, 6, 8),
                hint = "低于这个时长的天数会在日历页单独计数",
                onConfirm = { onLowThresholdChange(LowUsageThreshold.minutesOf(it)) },
                onDismiss = { showWheel = false }
            )
        }
    }
}

// ---------------------------------------------------------------- 外观

@Composable
private fun AiAnalysisGroup(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    baseUrl: String,
    model: String,
    includeAppNames: Boolean,
    onIncludeAppNamesChange: (Boolean) -> Unit,
    apiKeySaved: Boolean,
    testing: Boolean,
    testStatus: Pair<Boolean, String>?,
    onSaveConfig: (String, String, String?) -> Unit,
    onClearApiKey: () -> Unit,
    onTestConnection: () -> Unit,
    onNotice: (String) -> Unit
) {
    val palette = LocalFreshPalette.current
    var urlDraft by remember(baseUrl) { mutableStateOf(baseUrl) }
    var modelDraft by remember(model) { mutableStateOf(model) }
    var keyDraft by remember { mutableStateOf("") }

    SettingsGroup("AI 分析（自带密钥）") {
        SettingSwitchRow(
            label = "启用 AI 点评（模式 B）",
            subtitle = "默认关闭；仅在你点击「生成 AI 点评」并确认预览后发起一次请求",
            checked = enabled,
            onCheckedChange = onEnabledChange
        )
        Text(
            text = "数据边界：仅发送聚合周期统计，绝不包含事件明细、包名与时间戳；" +
                "API Key 仅存于本地加密区（EncryptedSharedPreferences），不进备份 JSON。" +
                "关闭本开关时，仍可在「周期总结」页使用纯离线的「复制 AI 分析提示词」。",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )

        if (enabled) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
            OutlinedTextField(
                value = urlDraft,
                onValueChange = { urlDraft = it },
                label = { Text("接口地址（OpenAI 兼容 HTTPS）", style = FreshType.label) },
                placeholder = { Text("https://api.openai.com/v1", style = FreshType.label) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth()
            )
            if (urlDraft.isNotBlank()) {
                com.screentrace.app.data.ai.assessAiEndpointSecurity(urlDraft).warningMessage?.let { warning ->
                    Text(
                        text = warning,
                        style = FreshType.label,
                        color = palette.overTarget
                    )
                }
            }
            OutlinedTextField(
                value = modelDraft,
                onValueChange = { modelDraft = it },
                label = { Text("模型名称", style = FreshType.label) },
                placeholder = { Text("gpt-4o-mini / deepseek-chat", style = FreshType.label) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = keyDraft,
                onValueChange = { keyDraft = it },
                label = {
                    Text(
                        if (apiKeySaved) "API Key（已保存，留空不改）" else "API Key",
                        style = FreshType.label
                    )
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth()
            )
            SettingSwitchRow(
                label = "发送时包含应用展示名",
                subtitle = "默认关闭，匿名写作「应用 #1」「应用 #2」；开启也绝不发送包名",
                checked = includeAppNames,
                onCheckedChange = onIncludeAppNamesChange
            )
            if (apiKeySaved) {
                SecondaryButton(
                    text = "清除已保存的 API Key",
                    onClick = {
                        keyDraft = ""
                        onClearApiKey()
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SecondaryButton(
                    text = "保存配置",
                    onClick = {
                        val trimmedUrl = urlDraft.trim()
                        if (trimmedUrl.isNotEmpty()) {
                            val security = com.screentrace.app.data.ai.assessAiEndpointSecurity(trimmedUrl)
                            if (security.warningMessage != null) {
                                onNotice(security.warningMessage)
                                return@SecondaryButton
                            }
                        }
                        onSaveConfig(trimmedUrl, modelDraft.trim(), keyDraft.takeIf { it.isNotBlank() })
                        keyDraft = ""
                    },
                    modifier = Modifier.weight(1f)
                )
                SecondaryButton(
                    text = if (testing) "测试中…" else "测试连接",
                    enabled = !testing,
                    onClick = {
                        onSaveConfig(
                            urlDraft.trim(),
                            modelDraft.trim(),
                            keyDraft.takeIf { it.isNotBlank() }
                        )
                        keyDraft = ""
                        onTestConnection()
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
        }
    }
}

// ---------------------------------------------------------------- 外观

@Composable
private fun AppearanceGroup(
    themeVariant: ThemeVariant,
    onOpenStyleSheet: () -> Unit,
    customThemeEnabled: Boolean,
    onOpenCustomTheme: () -> Unit,
    themeMode: com.screentrace.app.data.prefs.ThemeMode,
    onThemeModeChange: (com.screentrace.app.data.prefs.ThemeMode) -> Unit,
    dynamicColor: Boolean,
    onDynamicColorChange: (Boolean) -> Unit,
    wallpaperBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    wallpaperConfig: WallpaperConfig,
    wallpaperMessage: String?,
    blurSupported: Boolean,
    onWallpaperPicked: (Uri?) -> Unit,
    onWallpaperDimPreview: (Int) -> Unit,
    onWallpaperDimChange: suspend (Int) -> Unit,
    onWallpaperBlurPreview: (Int) -> Unit,
    onWallpaperBlurChange: suspend (Int) -> Unit,
    onWallpaperColorScopeChange: suspend (WallpaperColorScope) -> Unit,
    onClearWallpaper: () -> Unit,
    onConsumeWallpaperMessage: () -> Unit,
    onOpenWallpaperEditor: () -> Unit
) {
    val palette = LocalFreshPalette.current
    val scope = rememberCoroutineScope()
    val themeSource = com.screentrace.app.theme.WallpaperPalette.resolveThemeSource(
        wallpaperEnabled = wallpaperConfig.enabled,
        wallpaperScope = wallpaperConfig.colorScope,
        customSeedActive = customThemeEnabled,
        dynamicColorActive = dynamicColor && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    )
    val styleValue = when (themeSource) {
        com.screentrace.app.theme.ThemeColorSource.WALLPAPER_FULL_THEME -> "由壁纸驱动"
        com.screentrace.app.theme.ThemeColorSource.CUSTOM_SEED -> "预设（已自定义）"
        com.screentrace.app.theme.ThemeColorSource.DYNAMIC_COLOR -> "系统动态取色"
        com.screentrace.app.theme.ThemeColorSource.PRESET -> themeVariant.label
    }
    SettingsGroup("外观") {
        ActionRow(
            label = "界面风格",
            value = styleValue,
            onClick = onOpenStyleSheet
        )
        ActionRow(
            label = "自定义主题",
            value = when {
                themeSource == com.screentrace.app.theme.ThemeColorSource.WALLPAPER_FULL_THEME -> "当前由壁纸驱动"
                customThemeEnabled -> "已启用"
                else -> "未启用"
            },
            onClick = onOpenCustomTheme
        )
        Text(text = "深浅模式", style = FreshType.body, color = palette.onSurface)
        ThemeModePreviewRow(
            selected = themeMode,
            onSelect = onThemeModeChange
        )
        SettingSwitchRow(
            label = "跟随壁纸动态取色",
            checked = dynamicColor,
            onCheckedChange = onDynamicColorChange
        )
        Text(
            text = "仅在 Android 12+ 生效并同步驱动图表色板；自定义主题与壁纸「整套主题」优先级更高。",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )

        // §5.4 批 E：自定义壁纸（入口就在「外观」组内，不新增页面、不并入 StyleSheet）
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.track)
        )
        Text(text = "自定义壁纸", style = FreshType.body, color = palette.onSurface)
        Text(
            text = if (wallpaperConfig.enabled) "已设置 · 全 App 使用同一张" else "未设置 · 使用默认渐变背景",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        val pickWallpaper = rememberLauncherForActivityResult(
            ActivityResultContracts.PickVisualMedia()
        ) { uri -> onWallpaperPicked(uri) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = "选择图片",
                onClick = {
                    pickWallpaper.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = "恢复默认",
                enabled = wallpaperConfig.enabled,
                onClick = onClearWallpaper,
                modifier = Modifier.weight(1f)
            )
        }
        // §5.4 CR-19 ②：当前壁纸缩略预览（启用时才显示）
        if (wallpaperBitmap != null && wallpaperConfig.enabled) {
            Image(
                bitmap = wallpaperBitmap,
                contentDescription = "当前壁纸预览",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp)
                    .clip(RoundedCornerShape(18.dp))
            )
            SecondaryButton(
                text = "调整裁切",
                enabled = wallpaperConfig.enabled,
                onClick = onOpenWallpaperEditor,
                modifier = Modifier.fillMaxWidth()
            )
        }
        var dimSlider by remember(wallpaperConfig.dimPercent) {
            mutableFloatStateOf(wallpaperConfig.dimPercent.toFloat())
        }
        var blurSlider by remember(wallpaperConfig.blurDp) {
            mutableFloatStateOf(wallpaperConfig.blurDp.toFloat())
        }
        ExpressivePillSlider(
            label = "壁纸暗化（最高 ${WallpaperTuning.DIM_MAX}%）",
            valueLabel = "${dimSlider.toInt()}%",
            value = dimSlider,
            valueRange = WallpaperTuning.DIM_MIN.toFloat()..WallpaperTuning.DIM_MAX.toFloat(),
            enabled = wallpaperConfig.enabled,
            presets = listOf(0 to "0%", 20 to "20%", 40 to "40%", 60 to "60%"),
            onValueChange = { value ->
                dimSlider = value
                onWallpaperDimPreview(value.toInt())
            },
            onValueChangeFinished = {
                scope.launch { onWallpaperDimChange(dimSlider.toInt()) }
            }
        )
        ExpressivePillSlider(
            label = "高斯模糊（最高 ${WallpaperTuning.BLUR_MAX}dp）",
            valueLabel = if (blurSupported) "${blurSlider.toInt()}dp" else "需 Android 12+",
            value = blurSlider,
            valueRange = WallpaperTuning.BLUR_MIN.toFloat()..WallpaperTuning.BLUR_MAX.toFloat(),
            enabled = wallpaperConfig.enabled && blurSupported,
            presets = if (blurSupported) listOf(0 to "关闭", 4 to "轻柔", 10 to "适中", 16 to "浓郁") else emptyList(),
            onValueChange = { value ->
                blurSlider = value
                onWallpaperBlurPreview(value.toInt())
            },
            onValueChangeFinished = {
                scope.launch { onWallpaperBlurChange(blurSlider.toInt()) }
            }
        )
        Text(
            text = "图片只存在本机私有目录，不进备份、不上传云端；浅色/深色主题会自动调整遮罩。",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        // §5.4 CR-20 ②：壁纸配色范围两套方案——负责人要看真机对比，所以做成可切换。
        // 只在启用壁纸时出现（没壁纸时卡片走原主题色，这个开关没有意义）。
        if (wallpaperConfig.enabled) {
            Text(text = "卡片配色", style = FreshType.body, color = palette.onSurface)
            SegmentedControl(
                items = WallpaperColorScope.values().map { it.label },
                selectedIndex = WallpaperColorScope.values().indexOf(wallpaperConfig.colorScope),
                onSelect = { index ->
                    scope.launch {
                        onWallpaperColorScopeChange(WallpaperColorScope.values()[index])
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "「仅卡片」只有卡片底色跟着壁纸走，强调色与图表色仍用当前主题；" +
                    "「整套主题」连主色、图表色、月历色阶一起跟着壁纸走，风格更统一但图表色更容易和壁纸撞色。",
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
        }
        wallpaperMessage?.let { message ->
            Text(text = message, style = FreshType.label, color = palette.primary)
            LaunchedEffect(message) {
                kotlinx.coroutines.delay(2500L)
                onConsumeWallpaperMessage()
            }
        }
    }
}

// ---------------------------------------------------------------- 周期总结提醒（CR-30 §7-30）

@Composable
private fun ReminderGroup(
    weeklyEnabled: Boolean,
    onWeeklyChange: (Boolean) -> Unit,
    monthlyEnabled: Boolean,
    onMonthlyChange: (Boolean) -> Unit,
    shizukuAlertEnabled: Boolean,
    onShizukuAlertChange: (Boolean) -> Unit,
    reminderHour: Int,
    reminderMinute: Int,
    onReminderTimeChange: (Int, Int) -> Unit,
    onNotice: (String) -> Unit
) {
    val context = LocalContext.current
    val palette = LocalFreshPalette.current
    var hasPermission by remember {
        mutableStateOf(
            com.screentrace.app.data.reminder.PeriodReminderScheduler.hasNotificationPermission(context)
        )
    }
    var pendingEnableTarget by remember { mutableStateOf<String?>(null) }
    var showTimePicker by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
        if (granted) {
            when (pendingEnableTarget) {
                "WEEK" -> onWeeklyChange(true)
                "MONTH" -> onMonthlyChange(true)
                "SHIZUKU" -> onShizukuAlertChange(true)
                "TEST" -> {
                    val ok = com.screentrace.app.data.reminder.PeriodReminderScheduler
                        .sendTestNotification(context)
                    onNotice(if (ok) "已发送测试通知，请查看状态栏" else "测试通知发送失败")
                }
            }
        } else {
            onNotice("未授予通知权限，无法发送本地提醒通知")
        }
        pendingEnableTarget = null
    }

    fun toggleWithPermission(target: String, nextValue: Boolean, apply: (Boolean) -> Unit) {
        if (!nextValue) {
            apply(false)
            return
        }
        val granted = com.screentrace.app.data.reminder.PeriodReminderScheduler
            .hasNotificationPermission(context)
        hasPermission = granted
        if (granted) {
            apply(true)
        } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            pendingEnableTarget = target
            permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val timeLabel = "%02d:%02d".format(reminderHour, reminderMinute)

    SettingsGroup("周期总结") {
        SettingSwitchRow(
            label = "每周总结",
            subtitle = "每周一推送上一周使用报告",
            checked = weeklyEnabled,
            onCheckedChange = { toggleWithPermission("WEEK", it, onWeeklyChange) }
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
        SettingSwitchRow(
            label = "每月总结",
            subtitle = "每月 1 日推送上一月使用报告",
            checked = monthlyEnabled,
            onCheckedChange = { toggleWithPermission("MONTH", it, onMonthlyChange) }
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
        ActionRow(
            label = "推送时间",
            value = timeLabel,
            onClick = { showTimePicker = true }
        )
        Text(
            text = if (weeklyEnabled || monthlyEnabled) {
                "仅在完整周期结束后按 $timeLabel 附近推送，无有效记录时不打扰。"
            } else {
                "打开上方任一开关后，将按 $timeLabel 推送周期总结。"
            },
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }

    SettingsGroup("通道状态") {
        SettingSwitchRow(
            label = "Shizuku 掉线提醒",
            subtitle = "主通道断开超 24 小时提醒，22:00–08:00 免打扰",
            checked = shizukuAlertEnabled,
            onCheckedChange = { toggleWithPermission("SHIZUKU", it, onShizukuAlertChange) }
        )
    }

    SettingsGroup("通知权限与测试") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(if (hasPermission) palette.downSurface else palette.overTargetSurface)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(if (hasPermission) palette.primary else palette.overTarget),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (hasPermission) Icons.Default.Check else Icons.Default.Notifications,
                    contentDescription = null,
                    tint = palette.onPrimary,
                    modifier = Modifier.size(17.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = if (hasPermission) "通知权限已开启" else "通知权限未开启",
                    style = FreshType.body,
                    color = if (hasPermission) palette.downOn else palette.overTarget
                )
                Text(
                    text = if (hasPermission) "可正常接收周期总结与掉线提醒" else "开启任意提醒开关或点右侧按钮前往授权",
                    style = FreshType.label,
                    color = (if (hasPermission) palette.downOn else palette.overTarget).copy(alpha = 0.85f)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SecondaryButton(
                text = "发一条测试",
                onClick = {
                    val granted = com.screentrace.app.data.reminder.PeriodReminderScheduler
                        .hasNotificationPermission(context)
                    hasPermission = granted
                    if (granted) {
                        val ok = com.screentrace.app.data.reminder.PeriodReminderScheduler
                            .sendTestNotification(context)
                        onNotice(if (ok) "已发送测试通知，请查看状态栏" else "测试通知发送失败")
                    } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        pendingEnableTarget = "TEST"
                        permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        onNotice("通知权限未开启，请先在系统设置中放行")
                    }
                },
                modifier = Modifier.weight(1f)
            )
            if (!hasPermission) {
                SecondaryButton(
                    text = "去系统设置",
                    onClick = {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { context.startActivity(intent) }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    if (showTimePicker) {
        com.screentrace.app.uikit.TimeWheelSheet(
            title = "推送时间",
            hour = reminderHour,
            minute = reminderMinute,
            hint = "周总结在每周一、月总结在每月 1 日的这个时间附近送达。",
            onConfirm = { h, m ->
                onReminderTimeChange(h, m)
                showTimePicker = false
            },
            onDismiss = { showTimePicker = false }
        )
    }
}

// ---------------------------------------------------------------- 数据采集诊断（Fushi 现代卡片风）

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollectionDiagnosticsGroup(
    verdict: com.screentrace.app.data.pull.DataCollectionVerdict?,
    snapshot: com.screentrace.app.data.pull.PullDiagnosticSnapshot?,
    channelStatuses: List<Pair<PullChannel, ProviderStatus>>,
    coverage: HistoryCoverage?,
    lastPulledAt: Long?,
    pulling: Boolean,
    onPullNow: () -> Unit,
    onRefreshStatuses: () -> Unit,
    onNotice: (String) -> Unit
) {
    val palette = LocalFreshPalette.current
    val context = LocalContext.current
    val statuses = snapshot?.channelStatuses ?: channelStatuses
    val shizuku = statuses.firstOrNull { it.first == PullChannel.SHIZUKU }?.second
    val usageStats = statuses.firstOrNull { it.first == PullChannel.USAGE_STATS }?.second
    val activeCoverage = snapshot?.coverage ?: coverage
    val effectiveLastOk = snapshot?.lastOkAtMs ?: lastPulledAt
    val latestLog = snapshot?.latestLog
    val gapDates = snapshot?.recentGapDates.orEmpty()
    var showTechDetails by remember { mutableStateOf(false) }

    val stateTitle = verdict?.title ?: if (pulling) "正在采集数据…" else "通道检测中"
    val stateOk = verdict?.state == com.screentrace.app.data.pull.DataCollectionState.NORMAL

    // ① 顶部状态 Hero 卡片（柔和色块 + 双操作胶囊）
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(palette.surface)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(if (stateOk) palette.downSurface else palette.overTargetSurface)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (stateOk) palette.primary else palette.overTarget),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (stateOk) Icons.Default.Check else Icons.Default.Info,
                    contentDescription = null,
                    tint = palette.onPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stateTitle,
                    style = FreshType.body,
                    color = if (stateOk) palette.downOn else palette.overTarget
                )
                verdict?.detailReason?.let { reason ->
                    Text(
                        text = reason,
                        style = FreshType.label,
                        color = (if (stateOk) palette.downOn else palette.overTarget).copy(alpha = 0.85f)
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PrimaryButton(
                text = if (pulling) "拉取中…" else "立即拉取",
                enabled = !pulling,
                onClick = onPullNow,
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = "重新检测",
                onClick = onRefreshStatuses,
                modifier = Modifier.weight(1f)
            )
        }
    }

    // ② 采集通道分组卡片（徽标 + 状态胶囊）
    SettingsGroup("采集通道") {
        val shizukuOk = shizuku == ProviderStatus.AVAILABLE
        DiagnosticChannelTile(
            title = "Shizuku 主通道",
            subtitle = when (shizuku) {
                ProviderStatus.AVAILABLE -> "亮屏会话、解锁与通知完整可用"
                ProviderStatus.NOT_INSTALLED -> "未检测到运行中的 Shizuku 服务"
                ProviderStatus.PERMISSION_DENIED -> "服务已运行，尚未授予屏迹权限"
                ProviderStatus.TEMPORARILY_UNAVAILABLE, null -> "服务暂时不可用，可重新检测"
                ProviderStatus.USAGE_ACCESS_DENIED -> "未授权"
            },
            badgeText = if (shizukuOk) "已连接" else "待处理",
            ok = shizukuOk,
            actionText = if (shizukuOk) null else if (shizuku == ProviderStatus.NOT_INSTALLED) "打开 Shizuku" else "申请授权",
            onAction = if (shizukuOk) null else {
                {
                    val requested = ShizukuAuth.request()
                    if (!requested && !ShizukuAuth.launchShizukuApp(context)) {
                        onNotice("Shizuku 服务未运行，请先安装并启动 Shizuku")
                    }
                }
            }
        )

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))

        val usageOk = usageStats == ProviderStatus.AVAILABLE
        DiagnosticChannelTile(
            title = "使用情况访问",
            subtitle = when (usageStats) {
                ProviderStatus.AVAILABLE -> "主通道断开时自动兜底应用与时段"
                ProviderStatus.USAGE_ACCESS_DENIED, ProviderStatus.PERMISSION_DENIED ->
                    "未授权 · 无法作为降级兜底通道"
                ProviderStatus.NOT_INSTALLED -> "当前系统未提供该入口"
                ProviderStatus.TEMPORARILY_UNAVAILABLE, null -> "暂时不可用"
            },
            badgeText = if (usageOk) "已授权" else "未开启",
            ok = usageOk,
            actionText = if (usageOk) null else "去开启",
            onAction = if (usageOk) null else {
                {
                    val intents = listOf(
                        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:${context.packageName}")
                        )
                    )
                    val launched = intents.any { intent ->
                        runCatching {
                            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.isSuccess
                    }
                    if (!launched) onNotice("没有找到系统授权页，请手动到系统设置里开启")
                }
            }
        )
    }

    // ③ 采集概览双列瓷砖 + 可折叠技术明细
    SettingsGroup("数据完整度") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            DiagnosticMetricTile(
                label = "最近拉取",
                value = pullTimeText(effectiveLastOk),
                modifier = Modifier.weight(1f)
            )
            DiagnosticMetricTile(
                label = "近 7 天缺口",
                value = if (gapDates.isEmpty()) "无缺口" else "${gapDates.size} 天",
                accent = gapDates.isNotEmpty(),
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable { showTechDetails = !showTechDetails }
                .padding(vertical = 8.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "已入库覆盖 · ${coverageText(activeCoverage)}",
                style = FreshType.label,
                color = palette.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (showTechDetails) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = if (showTechDetails) "收起技术明细" else "展开技术明细",
                tint = palette.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        AnimatedVisibility(
            visible = showTechDetails,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surfaceVariant.copy(alpha = 0.55f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (latestLog != null) {
                    val statusTag = latestLog.collectionStatus ?: if (latestLog.ok) "OK" else "FAILED"
                    val noteSuffix = latestLog.note?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                    Text(
                        text = "最近日志：${latestLog.source} · $statusTag$noteSuffix",
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                }
                val gapText = if (gapDates.isEmpty()) {
                    "近 7 天失败记录：${snapshot?.recentFailedCount7d ?: 0} 次"
                } else {
                    val formatted = gapDates.joinToString("、") { "${it.monthValue}/${it.dayOfMonth}" }
                    "缺口日期：$formatted（失败 ${snapshot?.recentFailedCount7d ?: 0} 次）"
                }
                Text(
                    text = gapText,
                    style = FreshType.label,
                    color = if (gapDates.isEmpty()) palette.onSurfaceVariant else palette.overTarget
                )
            }
        }
    }
}

@Composable
private fun DiagnosticChannelTile(
    title: String,
    subtitle: String,
    badgeText: String,
    ok: Boolean,
    actionText: String?,
    onAction: (() -> Unit)?
) {
    val palette = LocalFreshPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(text = title, style = FreshType.body, color = palette.onSurface)
                Text(text = subtitle, style = FreshType.label, color = palette.onSurfaceVariant)
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (ok) palette.downSurface else palette.overTargetSurface)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = badgeText,
                    style = FreshType.label,
                    color = if (ok) palette.downOn else palette.overTarget
                )
            }
        }
        if (actionText != null && onAction != null) {
            SecondaryButton(
                text = actionText,
                onClick = onAction,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun DiagnosticMetricTile(
    label: String,
    value: String,
    accent: Boolean = false,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surfaceVariant.copy(alpha = 0.55f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(text = label, style = FreshType.label, color = palette.onSurfaceVariant)
        Text(
            text = value,
            style = FreshType.body,
            color = if (accent) palette.overTarget else palette.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ---------------------------------------------------------------- 关于（品牌卡片 + 折叠 FAQ）

@Composable
private fun AboutGroup(coverage: HistoryCoverage?, appVersion: String) {
    val palette = LocalFreshPalette.current
    var showPrivacyPolicy by remember { mutableStateOf(false) }

    // 品牌标识卡片
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(palette.surface)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = palette.onPrimaryContainer,
                    modifier = Modifier.size(24.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(text = "屏迹 ScreenTrace", style = FreshType.sectionTitle, color = palette.onSurface)
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(palette.chipSurface)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(text = "v$appVersion", style = FreshType.label, color = palette.chipOn)
                    }
                }
                Text(
                    text = "本地优先 · 开源透明的屏幕时间记录",
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
        ActionRow(
            label = "隐私政策与开源说明",
            value = "查看",
            onClick = { showPrivacyPolicy = true }
        )
    }

    // 口径与常见问题（折叠手风琴，告别大段灰字）
    SettingsGroup("口径与常见问题") {
        val faqs = listOf(
            "为什么和系统自带的数字有差别" to
                "屏迹以系统使用记录的屏幕会话为基础，按「亮屏且未锁屏」的并集计算；系统自带统计的切分口径不同，通常相差几分钟到十几分钟。",
            "解锁与通知的统计口径" to
                "「通知打扰」只统计会产生视觉或声音打扰的通知，静音与静默渠道不计入；「已查看」是点开通知的次数。",
            "事件明细从何时开始累积" to
                "系统事件缓冲区是滚动的，越早的解锁与通知事件越容易被系统清掉；事件明细从首次成功拉取起累积保存。",
            "数据隐私与存储位置" to
                "统计与明细全部保存在本机数据库，不自动上传；仅在你主动导出或开启 WebDAV 同步时才写出文件。"
        )
        faqs.forEachIndexed { index, (q, a) ->
            if (index > 0) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(palette.track))
            }
            ExpandableFaqRow(title = q, body = a)
        }
    }

    if (showPrivacyPolicy) {
        PrivacyPolicySheet(onDismiss = { showPrivacyPolicy = false })
    }
}

@Composable
private fun ExpandableFaqRow(title: String, body: String) {
    val palette = LocalFreshPalette.current
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { expanded = !expanded }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = FreshType.body,
                color = palette.onSurface,
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            )
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "收起" else "展开",
                tint = palette.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Text(
                text = body,
                style = FreshType.label,
                color = palette.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 10.dp)
            )
        }
    }
}

/**
 * 现代胶囊滑块（Fushi / Material 3 Expressive 风格）：
 * 粗胶囊轨 + 右上角数值徽章 + 快捷预设胶囊，替代传统细线 Android Slider。
 */
@Composable
internal fun ExpressivePillSlider(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    presets: List<Pair<Int, String>>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    val palette = LocalFreshPalette.current
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    var trackWidthPx by remember { mutableStateOf(1f) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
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

        // 粗胶囊交互轨（点击定位 + 水平拖拽）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .clip(CircleShape)
                .background(palette.track.copy(alpha = if (enabled) 1f else 0.5f))
                .onSizeChanged { size ->
                    if (size.width > 0) trackWidthPx = size.width.toFloat()
                }
                .then(
                    if (enabled) {
                        Modifier
                            .pointerInput(valueRange) {
                                detectTapGestures { offset ->
                                    val ratio = (offset.x / trackWidthPx).coerceIn(0f, 1f)
                                    onValueChange(valueRange.start + ratio * span)
                                    onValueChangeFinished()
                                }
                            }
                            .pointerInput(valueRange) {
                                detectHorizontalDragGestures(
                                    onDragEnd = { onValueChangeFinished() },
                                    onDragCancel = { onValueChangeFinished() }
                                ) { change, _ ->
                                    change.consume()
                                    val ratio = (change.position.x / trackWidthPx).coerceIn(0f, 1f)
                                    onValueChange(valueRange.start + ratio * span)
                                }
                            }
                    } else Modifier
                )
        ) {
            val fillFraction = fraction.coerceAtLeast(0.08f)
            Box(
                modifier = Modifier
                    .fillMaxWidth(fillFraction)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(if (enabled) palette.primary else palette.onSurfaceMuted.copy(alpha = 0.3f)),
                contentAlignment = Alignment.CenterEnd
            ) {
                // 右端微缩白条指示器
                Box(
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .width(3.dp)
                        .height(14.dp)
                        .clip(CircleShape)
                        .background(palette.onPrimary.copy(alpha = if (enabled) 0.9f else 0.4f))
                )
            }
        }

        if (presets.isNotEmpty() && enabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                presets.forEach { (presetVal, presetText) ->
                    val selected = kotlin.math.abs(value.toInt() - presetVal) <= 1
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

// ---------------------------------------------------------------- 通用小件

@Composable
internal fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalFreshPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(palette.surface)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(text = title, style = FreshType.sectionTitle, color = palette.onSurface)
        content()
    }
}

@Composable
private fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null
) {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .semantics(mergeDescendants = true) {
                stateDescription = if (checked) "已开启" else "已关闭"
            }
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = FreshType.body,
                color = palette.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            modifier = Modifier.clearAndSetSemantics {}
        )
    }
}

/** 「标签 + 当前值 →」的可点击行（≥48dp 点击区，§5.9）。 */
@Composable
internal fun ActionRow(label: String, value: String, onClick: () -> Unit) {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .semantics {
                role = Role.Button
                contentDescription = "$label，当前 $value"
            }
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = FreshType.body, color = palette.onSurface)
        Text(text = "$value ›", style = FreshType.label, color = palette.onSurfaceVariant)
    }
}

/** 状态行：圆点 + 文案（颜色只是辅助，文案本身说清状态，§5.9）。 */
@Composable
private fun StatusLine(text: String, ok: Boolean) {
    val palette = LocalFreshPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            Modifier
                .width(8.dp)
                .height(8.dp)
                .clip(CircleShape)
                .background(if (ok) palette.primary else palette.track)
        )
        Text(text = text, style = FreshType.label, color = palette.onSurfaceVariant)
    }
}

/** 三选一的胶囊按钮（拉取频率用；与 SegmentedControl 视觉一致但支持等宽均分）。 */
@Composable
internal fun ChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(CircleShape)
            .background(if (selected) palette.primary else palette.track)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick
            )
            // 真机反馈：无内边距时文字顶满胶囊、「每日」被裁——weight 布局时代
            // 宽度被撑开看不出来，自适应宽度后必须 padding 撑开背景
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = FreshType.label,
            color = if (selected) palette.onPrimary else palette.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}


/** v1.1.0：纯 Compose 三联迷你界面预览卡（跟随系统 / 浅色 / 深色）。 */
@Composable
private fun ThemeModePreviewRow(
    selected: com.screentrace.app.data.prefs.ThemeMode,
    onSelect: (com.screentrace.app.data.prefs.ThemeMode) -> Unit
) {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        com.screentrace.app.data.prefs.ThemeMode.entries.forEach { mode ->
            val isSelected = mode == selected
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .border(
                        width = if (isSelected) 2.dp else 1.dp,
                        color = if (isSelected) palette.primary else palette.track,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .background(if (isSelected) palette.primaryContainer.copy(alpha = 0.25f) else palette.track.copy(alpha = 0.45f))
                    .semantics {
                        role = Role.RadioButton
                        contentDescription = "${mode.label}模式"
                    }
                    .clickable { onSelect(mode) }
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ThemeModeMiniMock(mode = mode, accent = palette.primary)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (isSelected) {
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(palette.primary)
                        )
                    }
                    Text(
                        text = mode.label,
                        style = FreshType.label,
                        color = if (isSelected) palette.primary else palette.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun ThemeModeMiniMock(
    mode: com.screentrace.app.data.prefs.ThemeMode,
    accent: Color
) {
    val lightBg = Color(0xFFF3F7F4)
    val lightCard = Color(0xFFFFFFFF)
    val lightLine = Color(0xFFD5E1DA)
    val darkBg = Color(0xFF101714)
    val darkCard = Color(0xFF1B2621)
    val darkLine = Color(0xFF2E3D36)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(RoundedCornerShape(10.dp))
    ) {
        when (mode) {
            com.screentrace.app.data.prefs.ThemeMode.SYSTEM -> {
                Row(Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .background(lightBg)
                            .padding(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(Modifier.fillMaxWidth(0.75f).height(6.dp).clip(CircleShape).background(accent))
                        Box(Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(4.dp)).background(lightCard))
                        Box(Modifier.fillMaxWidth(0.6f).height(5.dp).clip(CircleShape).background(lightLine))
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .background(darkBg)
                            .padding(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(Modifier.fillMaxWidth(0.75f).height(6.dp).clip(CircleShape).background(accent))
                        Box(Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(4.dp)).background(darkCard))
                        Box(Modifier.fillMaxWidth(0.6f).height(5.dp).clip(CircleShape).background(darkLine))
                    }
                }
            }
            com.screentrace.app.data.prefs.ThemeMode.LIGHT -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .background(lightBg)
                        .padding(7.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(Modifier.fillMaxWidth(0.45f).height(6.dp).clip(CircleShape).background(accent))
                    Box(Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(5.dp)).background(lightCard))
                    Box(Modifier.fillMaxWidth(0.7f).height(5.dp).clip(CircleShape).background(lightLine))
                }
            }
            com.screentrace.app.data.prefs.ThemeMode.DARK -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .background(darkBg)
                        .padding(7.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(Modifier.fillMaxWidth(0.45f).height(6.dp).clip(CircleShape).background(accent))
                    Box(Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(5.dp)).background(darkCard))
                    Box(Modifier.fillMaxWidth(0.7f).height(5.dp).clip(CircleShape).background(darkLine))
                }
            }
        }
    }
}
