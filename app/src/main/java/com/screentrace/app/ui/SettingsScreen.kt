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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import com.screentrace.app.data.wallpaper.WallpaperCropMath
import com.screentrace.app.theme.LocalWallpaper
import com.screentrace.app.uikit.AssistantIcon
import com.screentrace.app.uikit.CloudBackupIcon
import com.screentrace.app.uikit.DangerButton
import com.screentrace.app.uikit.FreshChevron
import com.screentrace.app.uikit.FreshDivider
import com.screentrace.app.uikit.FreshSlider
import com.screentrace.app.uikit.FreshSwitch
import com.screentrace.app.uikit.HelpSheetTrigger
import com.screentrace.app.uikit.TargetGaugeIcon
import com.screentrace.app.uikit.ThemeDotsIcon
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
import androidx.compose.ui.tooling.preview.Preview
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
import com.screentrace.app.theme.ScreenTimeTheme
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
    appLanguage: com.screentrace.app.data.prefs.AppLanguage =
        com.screentrace.app.data.prefs.AppLanguage.SYSTEM,
    onAppLanguageChange: (com.screentrace.app.data.prefs.AppLanguage) -> Unit = {},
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
    cloudHealth: CloudBackupHealth = CloudBackupHealth.LOCAL_ONLY,
    onOpenCloudSync: () -> Unit = {},
    currentDeviceLabel: String = "本机",
    onOpenDevicePanel: () -> Unit = {},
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
    /** 批 14b / AI 2.0（§5.11）：AI 分析配置（默认关闭，全部给默认值兼容既有 Preview/单测）。 */
    aiEnabled: Boolean = false,
    onAiEnabledChange: (Boolean) -> Unit = {},
    aiActivePreset: com.screentrace.app.data.ai.AiProviderPreset =
        com.screentrace.app.data.ai.AiProviderPreset.DEEPSEEK,
    onSelectAiPreset: (com.screentrace.app.data.ai.AiProviderPreset) -> Unit = {},
    aiProtocol: com.screentrace.app.data.ai.AiApiProtocol =
        com.screentrace.app.data.ai.AiApiProtocol.OPENAI_COMPATIBLE,
    aiBaseUrl: String = "",
    aiModel: String = "",
    aiCustomInstruction: String = "",
    aiIncludeAppNames: Boolean = false,
    onAiIncludeAppNamesChange: (Boolean) -> Unit = {},
    aiApiKeySaved: Boolean = false,
    aiSavedPresetIds: Set<String> = emptySet(),
    aiConfigured: Boolean = false,
    aiTesting: Boolean = false,
    aiTestStatus: Pair<Boolean, String>? = null,
    aiFetchingModels: Boolean = false,
    aiFetchedModels: List<String> = emptyList(),
    aiFetchModelsError: String? = null,
    onSaveAiConfig: (
        String,
        String,
        String?,
        com.screentrace.app.data.ai.AiApiProtocol,
        String?
    ) -> Boolean = { _, _, _, _, _ -> true },
    onClearAiApiKey: () -> Unit = {},
    onTestAiConnection: () -> Unit = {},
    onFetchAiModels: (
        String,
        String?,
        com.screentrace.app.data.ai.AiApiProtocol
    ) -> Unit = { _, _, _ -> },
    /** F-02：轻量 GitHub Releases 检查更新（默认关闭自动检查）。 */
    autoCheckUpdate: Boolean = false,
    onAutoCheckUpdateChange: (Boolean) -> Unit = {},
    updateStatus: AppViewModel.UpdateUiStatus = AppViewModel.UpdateUiStatus.IDLE,
    onCheckForUpdates: () -> Unit = {}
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
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
    if (activeCategory == null) {
            SettingsCategoryHome(
                dailyGoalMin = dailyGoalMin,
                pullFrequency = pullFrequency,
                channelStatuses = channelStatuses,
                cloudHealth = cloudHealth,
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
                aiEnabled = aiEnabled,
                aiConfigured = aiConfigured,
                aiActivePreset = aiActivePreset,
                aiModel = aiModel,
                appVersion = appVersion,
                onOpenSharePoster = onOpenSharePoster,
                onSelectCategory = onSelectCategory
            )
    } else when (activeCategory) {
        SettingsCategory.DATA -> {
            PermissionHealthBanner(
                checkNotifications = false,
                checkBattery = true
            )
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
                currentDeviceLabel = currentDeviceLabel,
                onOpenDevicePanel = onOpenDevicePanel,
                onNotice = onNotice
            )
        }

        SettingsCategory.REMINDERS -> {
            PermissionHealthBanner(
                checkNotifications = true,
                checkBattery = true
            )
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
                activePreset = aiActivePreset,
                onSelectPreset = onSelectAiPreset,
                protocol = aiProtocol,
                baseUrl = aiBaseUrl,
                model = aiModel,
                customInstruction = aiCustomInstruction,
                includeAppNames = aiIncludeAppNames,
                onIncludeAppNamesChange = onAiIncludeAppNamesChange,
                apiKeySaved = aiApiKeySaved,
                savedPresetIds = aiSavedPresetIds,
                testing = aiTesting,
                testStatus = aiTestStatus,
                fetchingModels = aiFetchingModels,
                fetchedModels = aiFetchedModels,
                fetchModelsError = aiFetchModelsError,
                onSaveConfig = onSaveAiConfig,
                onClearApiKey = onClearAiApiKey,
                onTestConnection = onTestAiConnection,
                onFetchModels = onFetchAiModels
            )
        }

        SettingsCategory.APPEARANCE -> {
            LanguageGroup(
                appLanguage = appLanguage,
                onAppLanguageChange = onAppLanguageChange
            )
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
            AboutGroup(
                appVersion = appVersion,
                autoCheckUpdate = autoCheckUpdate,
                onAutoCheckUpdateChange = onAutoCheckUpdateChange,
                updateStatus = updateStatus,
                onCheckForUpdates = onCheckForUpdates
            )
        }
    }
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguageGroup(
    appLanguage: com.screentrace.app.data.prefs.AppLanguage,
    onAppLanguageChange: (com.screentrace.app.data.prefs.AppLanguage) -> Unit
) {
    val palette = LocalFreshPalette.current
    val title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_language_title)
    val subtitle = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_language_subtitle)
    val systemLabel = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.lang_system)
    val zhLabel = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.lang_zh_cn)
    val enLabel = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.lang_en)

    SettingsGroup(title) {
        Text(
            text = subtitle,
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChoiceChip(
                label = systemLabel,
                selected = appLanguage == com.screentrace.app.data.prefs.AppLanguage.SYSTEM,
                onClick = { onAppLanguageChange(com.screentrace.app.data.prefs.AppLanguage.SYSTEM) }
            )
            ChoiceChip(
                label = zhLabel,
                selected = appLanguage == com.screentrace.app.data.prefs.AppLanguage.ZH_CN,
                onClick = { onAppLanguageChange(com.screentrace.app.data.prefs.AppLanguage.ZH_CN) }
            )
            ChoiceChip(
                label = enLabel,
                selected = appLanguage == com.screentrace.app.data.prefs.AppLanguage.EN,
                onClick = { onAppLanguageChange(com.screentrace.app.data.prefs.AppLanguage.EN) }
            )
        }
    }
}

@Composable
private fun SettingsCategoryHome(
    dailyGoalMin: Int,
    pullFrequency: PullFrequency,
    channelStatuses: List<Pair<PullChannel, ProviderStatus>>,
    cloudHealth: CloudBackupHealth,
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
    aiEnabled: Boolean,
    aiConfigured: Boolean,
    aiActivePreset: com.screentrace.app.data.ai.AiProviderPreset =
        com.screentrace.app.data.ai.AiProviderPreset.DEEPSEEK,
    aiModel: String = "",
    appVersion: String,
    onOpenSharePoster: () -> Unit,
    onSelectCategory: (SettingsCategory) -> Unit
) {
    val palette = LocalFreshPalette.current
    val timeText = "%02d:%02d".format(reminderHour, reminderMinute)
    val reminderSummary = when {
        weeklyReminderEnabled || monthlyReminderEnabled -> timeText
        shizukuAlertEnabled -> androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_status_on)
        else -> androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_status_off)
    }
    val themeSource = com.screentrace.app.theme.WallpaperPalette.resolveThemeSource(
        wallpaperEnabled = wallpaperConfig.enabled,
        wallpaperScope = wallpaperConfig.colorScope,
        customSeedActive = customThemeEnabled,
        dynamicColorActive = dynamicColor && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    )
    val themeLabel = when (themeSource) {
        com.screentrace.app.theme.ThemeColorSource.WALLPAPER_FULL_THEME ->
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_theme_wallpaper)
        com.screentrace.app.theme.ThemeColorSource.CUSTOM_SEED ->
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_theme_custom)
        com.screentrace.app.theme.ThemeColorSource.DYNAMIC_COLOR ->
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_theme_dynamic)
        com.screentrace.app.theme.ThemeColorSource.PRESET -> themeVariant.localizedLabel()
    }
    val backupShort = when (cloudHealth) {
        CloudBackupHealth.SYNCED ->
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_backup_synced)
        CloudBackupHealth.NEEDS_ATTENTION ->
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_backup_check)
        CloudBackupHealth.LOCAL_ONLY ->
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_backup_local)
    }
    val summaries = mapOf(
        SettingsCategory.DATA to "${dailyGoalMin / 60}h · ${pullFrequency.localizedLabel()}",
        SettingsCategory.BACKUP to backupShort,
        SettingsCategory.REMINDERS to reminderSummary,
        SettingsCategory.AI to when {
            !aiEnabled -> androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_status_off)
            aiConfigured -> "${aiActivePreset.displayName}${aiModel.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()}"
            else -> androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_status_pending)
        },
        SettingsCategory.APPEARANCE to "$themeLabel · ${themeMode.localizedLabel()}",
        SettingsCategory.ABOUT to "v$appVersion"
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
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_channel_not_ready_title),
                    style = FreshType.body,
                    color = palette.error
                )
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_channel_not_ready_desc),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            FreshChevron(tint = palette.error.copy(alpha = 0.72f))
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
            SettingsIconBadge {
                Icon(
                    imageVector = Icons.Outlined.Share,
                    contentDescription = null,
                    tint = palette.primary,
                    modifier = Modifier.size(19.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_share_poster_title),
                    style = FreshType.body,
                    color = palette.onSurface
                )
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_share_poster_desc),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FreshChevron()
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
        summaries = summaries,
        onSelectCategory = onSelectCategory
    )

    // 卡片 3：外观与关于分组（外观与壁纸 / 关于与诊断）
    SettingsNavCard(
        categories = listOf(SettingsCategory.APPEARANCE, SettingsCategory.ABOUT),
        summaries = summaries,
        onSelectCategory = onSelectCategory
    )
}

/** U-03：设置首页统一 36dp 柔和圆角图标底托。 */
@Composable
private fun SettingsIconBadge(content: @Composable () -> Unit) {
    val palette = LocalFreshPalette.current
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.primary.copy(alpha = 0.10f)),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/** U-03：设置分类轻量化线性图标映射（修正语义错配，零新增图标依赖）。 */
@Composable
private fun SettingsCategoryIcon(category: SettingsCategory) {
    val palette = LocalFreshPalette.current
    SettingsIconBadge {
        when (category) {
            SettingsCategory.DATA -> TargetGaugeIcon(tint = palette.primary, size = 19.dp)
            SettingsCategory.BACKUP -> CloudBackupIcon(tint = palette.primary, size = 19.dp)
            SettingsCategory.REMINDERS -> Icon(
                imageVector = Icons.Outlined.Notifications,
                contentDescription = null,
                tint = palette.primary,
                modifier = Modifier.size(19.dp)
            )
            SettingsCategory.AI -> AssistantIcon(tint = palette.primary, size = 19.dp)
            SettingsCategory.APPEARANCE -> ThemeDotsIcon(size = 19.dp)
            SettingsCategory.ABOUT -> Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = palette.primary,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

@Composable
private fun SettingsNavCard(
    categories: List<SettingsCategory>,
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
            val catTitle = androidx.compose.ui.res.stringResource(cat.titleRes())
            val catSubtitle = androidx.compose.ui.res.stringResource(cat.subtitleRes())
            val catCd = androidx.compose.ui.res.stringResource(
                com.screentrace.app.R.string.settings_cat_row_cd,
                catTitle,
                summaries[cat].orEmpty()
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .semantics {
                        role = Role.Button
                        contentDescription = catCd
                    }
                    .clickable { onSelectCategory(cat) }
                    .padding(vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                SettingsCategoryIcon(cat)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(text = catTitle, style = FreshType.body, color = palette.onSurface)
                    Text(
                        text = catSubtitle,
                        style = FreshType.label,
                        color = palette.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = summaries[cat].orEmpty(),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                    FreshChevron()
                }
            }
            if (idx < categories.lastIndex) {
                FreshDivider(modifier = Modifier.padding(start = 50.dp))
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
    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_grp_goal)) {
        val goalLabel = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_daily_goal)
        val lowLabel = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_low_threshold)
        val goalHoursText = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_hours_val, goalHours)
        val lowHoursText = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_hours_val, lowHours)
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
                        contentDescription = "$goalLabel $goalHoursText"
                    }
                    .clickable { showGoalWheel = true }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(text = goalLabel, style = FreshType.label, color = palette.onSurfaceVariant)
                Text(text = goalHoursText, style = FreshType.sectionTitle, color = palette.primary)
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_goal_badge),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.surfaceVariant)
                    .semantics {
                        role = Role.Button
                        contentDescription = "$lowLabel $lowHoursText"
                    }
                    .clickable { showLowWheel = true }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(text = lowLabel, style = FreshType.label, color = palette.onSurfaceVariant)
                Text(text = lowHoursText, style = FreshType.sectionTitle, color = palette.primary)
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_low_badge),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
        }
        if (showGoalWheel) {
            com.screentrace.app.uikit.RulerGoalSheet(
                title = goalLabel,
                range = GOAL_HOURS.start.roundToInt()..GOAL_HOURS.endInclusive.roundToInt(),
                value = goalHours,
                unit = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_unit_hour),
                quickPresets = listOf(2, 4, 6, 8),
                hint = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_goal_hint),
                onConfirm = { onDailyGoalChange(it * 60) },
                onDismiss = { showGoalWheel = false }
            )
        }
        if (showLowWheel) {
            com.screentrace.app.uikit.RulerGoalSheet(
                title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_low_sheet_title),
                range = LowUsageThreshold.MIN_HOURS..LowUsageThreshold.MAX_HOURS,
                value = lowHours,
                unit = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_unit_hour),
                quickPresets = listOf(2, 4, 6, 8),
                hint = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_low_sheet_hint),
                onConfirm = { onLowThresholdChange(LowUsageThreshold.minutesOf(it)) },
                onDismiss = { showLowWheel = false }
            )
        }
    }

    // ② 后台采集与立即拉取
    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_grp_pull)) {
        Text(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_pull_freq),
            style = FreshType.body,
            color = palette.onSurface
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(PullFrequency.SIX_HOURS, PullFrequency.TWELVE_HOURS, PullFrequency.DAILY).forEach { frequency ->
                ChoiceChip(
                    label = frequency.localizedLabel(),
                    selected = frequency == pullFrequency,
                    onClick = { onPullFrequencyChange(frequency) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Text(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_pull_freq_hint),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )

        FreshDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_last_pull),
                    style = FreshType.body,
                    color = palette.onSurface
                )
                Text(
                    text = localizedPullTimeText(lastPulledAt),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            SecondaryButton(
                text = androidx.compose.ui.res.stringResource(
                    if (pulling) com.screentrace.app.R.string.settings_pulling
                    else com.screentrace.app.R.string.settings_pull_now
                ),
                onClick = onPullNow,
                enabled = !pulling
            )
        }
    }
}

@Composable
private fun localizedPullTimeText(atMs: Long?): String {
    if (atMs == null || atMs <= 0L) {
        return androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_pull_never)
    }
    val zone = ZoneId.systemDefault()
    val time = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDateTime()
    val date = time.toLocalDate()
    val today = LocalDate.now()
    val hhmm = time.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when {
        date == today -> androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_pull_today, hhmm)
        date == today.minusDays(1) -> androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_pull_yesterday, hhmm)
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

    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_grp_permissions)) {
        val shizukuOk = shizuku == ProviderStatus.AVAILABLE
        DiagnosticChannelTile(
            title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_shizuku_title),
            subtitle = androidx.compose.ui.res.stringResource(
                when (shizuku) {
                    ProviderStatus.AVAILABLE -> com.screentrace.app.R.string.settings_shizuku_ok
                    ProviderStatus.NOT_INSTALLED -> com.screentrace.app.R.string.settings_shizuku_not_installed
                    ProviderStatus.PERMISSION_DENIED -> com.screentrace.app.R.string.settings_shizuku_denied
                    ProviderStatus.TEMPORARILY_UNAVAILABLE, null -> com.screentrace.app.R.string.settings_shizuku_unavailable
                    ProviderStatus.USAGE_ACCESS_DENIED -> com.screentrace.app.R.string.onboarding_shizuku_usage_denied
                }
            ),
            badgeText = androidx.compose.ui.res.stringResource(
                if (shizukuOk) com.screentrace.app.R.string.settings_badge_connected
                else com.screentrace.app.R.string.settings_badge_pending
            ),
            ok = shizukuOk,
            actionText = if (shizukuOk) null else androidx.compose.ui.res.stringResource(
                if (shizuku == ProviderStatus.NOT_INSTALLED) com.screentrace.app.R.string.settings_open_shizuku
                else com.screentrace.app.R.string.onboarding_request_auth
            ),
            onAction = if (shizukuOk) null else {
                {
                    val requested = ShizukuAuth.request()
                    if (!requested && !ShizukuAuth.launchShizukuApp(context)) {
                        onNotice(context.getString(com.screentrace.app.R.string.settings_shizuku_not_running))
                    }
                }
            }
        )

        FreshDivider()

        val usageOk = usageStats == ProviderStatus.AVAILABLE
        DiagnosticChannelTile(
            title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_usage_title),
            subtitle = androidx.compose.ui.res.stringResource(
                when (usageStats) {
                    ProviderStatus.AVAILABLE -> com.screentrace.app.R.string.settings_usage_ok
                    ProviderStatus.USAGE_ACCESS_DENIED, ProviderStatus.PERMISSION_DENIED ->
                        com.screentrace.app.R.string.settings_usage_denied
                    ProviderStatus.NOT_INSTALLED -> com.screentrace.app.R.string.settings_usage_not_installed
                    ProviderStatus.TEMPORARILY_UNAVAILABLE, null -> com.screentrace.app.R.string.settings_usage_unavailable
                }
            ),
            badgeText = androidx.compose.ui.res.stringResource(
                if (usageOk) com.screentrace.app.R.string.settings_badge_granted
                else com.screentrace.app.R.string.settings_badge_off
            ),
            ok = usageOk,
            actionText = if (usageOk) null else androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_go_enable),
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
                    if (!launched) onNotice(context.getString(com.screentrace.app.R.string.settings_usage_page_missing))
                }
            }
        )

        SecondaryButton(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_recheck_channels),
            onClick = onRefreshStatuses,
            modifier = Modifier.fillMaxWidth()
        )

        FreshDivider()

        ActionRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_app_categories),
            value = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_app_categories_val),
            onClick = onOpenAppCategories
        )

        FreshDivider()

        ActionRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_excluded_apps),
            value = if (excludedAppsCount > 0) {
                androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_excluded_count, excludedAppsCount)
            } else {
                androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_excluded_none)
            },
            onClick = onOpenExcludedApps
        )

        FreshDivider()

        Text(
            text = localizedCoverageText(coverage),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }
}

@Composable
private fun localizedCoverageText(coverage: HistoryCoverage?): String {
    if (coverage == null || !coverage.hasAny) {
        return androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_coverage_empty)
    }
    val first = coverage.firstDate
    val last = coverage.lastDate
    if (first == null || last == null) {
        return androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_coverage_empty)
    }
    return androidx.compose.ui.res.stringResource(
        com.screentrace.app.R.string.settings_coverage_fmt,
        localizedMonthDay(first),
        localizedMonthDay(last),
        coverage.dayCount
    )
}

@Composable
private fun localizedCoverageSummary(coverage: HistoryCoverage?): String {
    val first = coverage?.firstDate
    val last = coverage?.lastDate
    if (coverage == null || !coverage.hasAny || first == null || last == null) {
        return androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_coverage_empty)
    }
    return androidx.compose.ui.res.stringResource(
        com.screentrace.app.R.string.diag_coverage_summary_fmt,
        localizedMonthDay(first),
        localizedMonthDay(last),
        coverage.dayCount
    )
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
    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_grp_metrics)) {
        // §5.8（CR-05 修订）：入口是一行状态，点开底部弹层的**滚轮选择器**。
        // 以前是「滑杆 + 数字输入框」并列：24 档均摊到屏宽后每档约 12dp，
        // 拖到 6 小时要靠看数字确认，指下没有刻度感；改成滚轮后中间一格即当前值，
        // 吸附（snap）保证停下必然对齐整小时，也不需要再维护「滑杆↔输入框」两份草稿。
        ActionRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_threshold_row),
            value = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_hours_val, hours),
            onClick = { showWheel = true }
        )
        Text(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_threshold_desc),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        if (showWheel) {
            com.screentrace.app.uikit.RulerGoalSheet(
                title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_low_sheet_title),
                range = LowUsageThreshold.MIN_HOURS..LowUsageThreshold.MAX_HOURS,
                value = hours,
                unit = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_unit_hour),
                quickPresets = listOf(2, 4, 6, 8),
                hint = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_low_sheet_hint),
                onConfirm = { onLowThresholdChange(LowUsageThreshold.minutesOf(it)) },
                onDismiss = { showWheel = false }
            )
        }
    }
}

// ---------------------------------------------------------------- 外观

// AiAnalysisGroup 已抽离至 AiSettingsSection.kt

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
        com.screentrace.app.theme.ThemeColorSource.WALLPAPER_FULL_THEME ->
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_style_wallpaper)
        com.screentrace.app.theme.ThemeColorSource.CUSTOM_SEED ->
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_style_custom)
        com.screentrace.app.theme.ThemeColorSource.DYNAMIC_COLOR ->
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_style_dynamic)
        com.screentrace.app.theme.ThemeColorSource.PRESET -> themeVariant.localizedLabel()
    }
    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_grp_appearance)) {
        ActionRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_style_row),
            value = styleValue,
            onClick = onOpenStyleSheet
        )
        FreshDivider()
        ActionRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_custom_theme),
            value = androidx.compose.ui.res.stringResource(
                when {
                    themeSource == com.screentrace.app.theme.ThemeColorSource.WALLPAPER_FULL_THEME ->
                        com.screentrace.app.R.string.settings_custom_theme_wallpaper
                    customThemeEnabled -> com.screentrace.app.R.string.settings_status_enabled
                    else -> com.screentrace.app.R.string.settings_status_disabled
                }
            ),
            onClick = onOpenCustomTheme
        )
        FreshDivider()
        Text(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_theme_mode),
            style = FreshType.body,
            color = palette.onSurface
        )
        ThemeModePreviewRow(
            selected = themeMode,
            onSelect = onThemeModeChange
        )
        FreshDivider()
        SettingSwitchRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_dynamic_color),
            subtitle = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_dynamic_color_desc),
            checked = dynamicColor,
            onCheckedChange = onDynamicColorChange
        )
    }

    // U-07 / U-10 / U-11：自定义壁纸拆为独立分组卡片 + 轻量实时预览卡 + `?` 帮助说明
    SettingsGroup(
        title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_group_title),
        helpTitle = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_help_title),
        helpBody = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_help_body)
    ) {
        Text(
            text = androidx.compose.ui.res.stringResource(
                if (wallpaperConfig.enabled) com.screentrace.app.R.string.settings_wallpaper_on
                else com.screentrace.app.R.string.settings_wallpaper_off
            ),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        val pickWallpaper = rememberLauncherForActivityResult(
            ActivityResultContracts.PickVisualMedia()
        ) { uri -> onWallpaperPicked(uri) }
        var dimSlider by remember(wallpaperConfig.dimPercent) {
            mutableFloatStateOf(wallpaperConfig.dimPercent.toFloat())
        }
        var blurSlider by remember(wallpaperConfig.blurDp) {
            mutableFloatStateOf(wallpaperConfig.blurDp.toFloat())
        }

        // U-07：壁纸轻量静态实时预览卡（所见即所得）
        if (wallpaperBitmap != null && wallpaperConfig.enabled) {
            WallpaperLivePreviewCard(
                fallbackBitmap = wallpaperBitmap,
                dimPercent = dimSlider.toInt(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_pick),
                    onClick = {
                        pickWallpaper.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
                SecondaryButton(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_crop),
                    onClick = onOpenWallpaperEditor,
                    modifier = Modifier.weight(1f)
                )
            }
            DangerButton(
                text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_reset),
                onClick = onClearWallpaper,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            PrimaryButton(
                text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_pick),
                onClick = {
                    pickWallpaper.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                modifier = Modifier.fillMaxWidth()
            )
        }

        FreshSlider(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_dim_short),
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
        FreshSlider(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_blur_short),
            valueLabel = if (blurSupported) "${blurSlider.toInt()}dp" else androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_need_android_12),
            value = blurSlider,
            valueRange = WallpaperTuning.BLUR_MIN.toFloat()..WallpaperTuning.BLUR_MAX.toFloat(),
            enabled = wallpaperConfig.enabled && blurSupported,
            presets = if (blurSupported) listOf(
                0 to androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_blur_off),
                4 to androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_blur_soft),
                10 to androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_blur_medium),
                16 to androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_blur_strong)
            ) else emptyList(),
            onValueChange = { value ->
                blurSlider = value
                onWallpaperBlurPreview(value.toInt())
            },
            onValueChangeFinished = {
                scope.launch { onWallpaperBlurChange(blurSlider.toInt()) }
            }
        )
        // §5.4 CR-20 ②：壁纸配色范围两套方案（详细说明收进卡片右上角 `?` 弹窗）
        if (wallpaperConfig.enabled) {
            FreshDivider()
            Text(
                text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_scope),
                style = FreshType.body,
                color = palette.onSurface
            )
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

/** U-07：外观页轻量静态实时预览卡（复用当前壁纸、遮罩、U-05 顶栏渐变与微缩毛玻璃卡）。 */
@Composable
private fun WallpaperLivePreviewCard(
    fallbackBitmap: androidx.compose.ui.graphics.ImageBitmap,
    dimPercent: Int,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    val liveWallpaper = LocalWallpaper.current
    val previewBmp = liveWallpaper?.blurred ?: fallbackBitmap
    val dimAlpha = liveWallpaper?.dimAlpha ?: (dimPercent.coerceIn(0, 100) / 100f)
    val themeScrimAlpha = liveWallpaper?.themeScrimAlpha ?: 0f

    Box(
        modifier = modifier
            .height(128.dp)
            .clip(RoundedCornerShape(20.dp))
    ) {
        Image(
            bitmap = previewBmp,
            contentDescription = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_title),
            contentScale = if (liveWallpaper != null) ContentScale.Fit else ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .then(
                    if (liveWallpaper != null) {
                        val bmpW = previewBmp.width.toFloat()
                        val bmpH = previewBmp.height.toFloat()
                        Modifier.graphicsLayer {
                            val geo = WallpaperCropMath.geometry(bmpW, bmpH, size.width, size.height)
                            val zoom = if (geo != null) maxOf(liveWallpaper.cropScale, geo.minZoom) else liveWallpaper.cropScale
                            scaleX = zoom
                            scaleY = zoom
                            translationX = liveWallpaper.cropOffsetX * size.width
                            translationY = liveWallpaper.cropOffsetY * size.height
                        }
                    } else Modifier
                )
        )
        if (dimAlpha > 0f) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .background(palette.scrim.copy(alpha = dimAlpha))
            )
        }
        if (themeScrimAlpha > 0f) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .background(palette.background.copy(alpha = themeScrimAlpha))
            )
        }
        // U-05 同款顶栏渐变保护
        Box(
            Modifier
                .fillMaxWidth()
                .height(64.dp)
                .background(
                    Brush.verticalGradient(
                        0f to palette.background.copy(alpha = 0.55f),
                        0.7f to palette.background.copy(alpha = 0.20f),
                        1f to Color.Transparent
                    )
                )
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.app_name),
                    style = FreshType.sectionTitle,
                    color = palette.onSurface,
                    maxLines = 1
                )
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_preview_sub),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant,
                    maxLines = 1
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surface)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_wallpaper_preview_card),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant,
                    maxLines = 1
                )
                Text(
                    text = "3h 24m",
                    style = FreshType.numberSection,
                    color = palette.primary,
                    maxLines = 1
                )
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
                    onNotice(
                        context.getString(
                            if (ok) com.screentrace.app.R.string.settings_test_notif_ok
                            else com.screentrace.app.R.string.settings_test_notif_fail
                        )
                    )
                }
            }
        } else {
            onNotice(context.getString(com.screentrace.app.R.string.settings_notif_denied_notice))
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

    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_grp_period)) {
        SettingSwitchRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_weekly_summary),
            subtitle = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_weekly_summary_sub),
            checked = weeklyEnabled,
            onCheckedChange = { toggleWithPermission("WEEK", it, onWeeklyChange) }
        )
        FreshDivider()
        SettingSwitchRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_monthly_summary),
            subtitle = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_monthly_summary_sub),
            checked = monthlyEnabled,
            onCheckedChange = { toggleWithPermission("MONTH", it, onMonthlyChange) }
        )
        FreshDivider()
        ActionRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_reminder_time),
            value = timeLabel,
            onClick = { showTimePicker = true }
        )
        Text(
            text = androidx.compose.ui.res.stringResource(
                if (weeklyEnabled || monthlyEnabled) com.screentrace.app.R.string.settings_reminder_active_desc
                else com.screentrace.app.R.string.settings_reminder_idle_desc,
                timeLabel
            ),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }

    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_grp_channel_status)) {
        SettingSwitchRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_shizuku_alert),
            subtitle = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_shizuku_alert_sub),
            checked = shizukuAlertEnabled,
            onCheckedChange = { toggleWithPermission("SHIZUKU", it, onShizukuAlertChange) }
        )
    }

    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_grp_notif_test)) {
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
                    text = androidx.compose.ui.res.stringResource(
                        if (hasPermission) com.screentrace.app.R.string.settings_notif_perm_on
                        else com.screentrace.app.R.string.settings_notif_perm_off
                    ),
                    style = FreshType.body,
                    color = if (hasPermission) palette.downOn else palette.overTarget
                )
                Text(
                    text = androidx.compose.ui.res.stringResource(
                        if (hasPermission) com.screentrace.app.R.string.settings_notif_perm_on_sub
                        else com.screentrace.app.R.string.settings_notif_perm_off_sub
                    ),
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
                text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_send_test_notif),
                onClick = {
                    val granted = com.screentrace.app.data.reminder.PeriodReminderScheduler
                        .hasNotificationPermission(context)
                    hasPermission = granted
                    if (granted) {
                        val ok = com.screentrace.app.data.reminder.PeriodReminderScheduler
                            .sendTestNotification(context)
                        onNotice(
                            context.getString(
                                if (ok) com.screentrace.app.R.string.settings_test_notif_ok
                                else com.screentrace.app.R.string.settings_test_notif_fail
                            )
                        )
                    } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        pendingEnableTarget = "TEST"
                        permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        onNotice(context.getString(com.screentrace.app.R.string.settings_notif_enable_first))
                    }
                },
                modifier = Modifier.weight(1f)
            )
            if (!hasPermission) {
                SecondaryButton(
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_open_sys_settings),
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
            title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_reminder_time),
            hour = reminderHour,
            minute = reminderMinute,
            hint = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_reminder_picker_hint),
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

    val stateTitle = verdict?.let { localizedVerdictTitle(it) }
        ?: androidx.compose.ui.res.stringResource(
            if (pulling) com.screentrace.app.R.string.diag_collecting
            else com.screentrace.app.R.string.diag_checking_channels
        )
    val stateOk = verdict?.state == com.screentrace.app.data.pull.DataCollectionState.NORMAL
    val isEnglish = LocalAppLanguage.current.isEnglish()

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
                verdict?.let {
                    Text(
                        text = localizedVerdictDetailReason(it),
                        style = FreshType.label,
                        color = (if (stateOk) palette.downOn else palette.overTarget).copy(alpha = 0.85f)
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PrimaryButton(
                text = androidx.compose.ui.res.stringResource(
                    if (pulling) com.screentrace.app.R.string.settings_pulling
                    else com.screentrace.app.R.string.settings_pull_now
                ),
                enabled = !pulling,
                onClick = onPullNow,
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
            SecondaryButton(
                text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_recheck_channels),
                onClick = onRefreshStatuses,
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
        }
    }

    // ② 采集通道分组卡片（徽标 + 状态胶囊）
    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_grp_channels)) {
        val shizukuOk = shizuku == ProviderStatus.AVAILABLE
        DiagnosticChannelTile(
            title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_shizuku_title),
            subtitle = androidx.compose.ui.res.stringResource(
                when (shizuku) {
                    ProviderStatus.AVAILABLE -> com.screentrace.app.R.string.settings_shizuku_ok
                    ProviderStatus.NOT_INSTALLED -> com.screentrace.app.R.string.settings_shizuku_not_installed
                    ProviderStatus.PERMISSION_DENIED -> com.screentrace.app.R.string.settings_shizuku_denied
                    ProviderStatus.TEMPORARILY_UNAVAILABLE, null -> com.screentrace.app.R.string.settings_shizuku_unavailable
                    ProviderStatus.USAGE_ACCESS_DENIED -> com.screentrace.app.R.string.onboarding_shizuku_usage_denied
                }
            ),
            badgeText = androidx.compose.ui.res.stringResource(
                if (shizukuOk) com.screentrace.app.R.string.settings_badge_connected
                else com.screentrace.app.R.string.settings_badge_pending
            ),
            ok = shizukuOk,
            actionText = if (shizukuOk) null else androidx.compose.ui.res.stringResource(
                if (shizuku == ProviderStatus.NOT_INSTALLED) com.screentrace.app.R.string.settings_open_shizuku
                else com.screentrace.app.R.string.onboarding_request_auth
            ),
            onAction = if (shizukuOk) null else {
                {
                    val requested = ShizukuAuth.request()
                    if (!requested && !ShizukuAuth.launchShizukuApp(context)) {
                        onNotice(context.getString(com.screentrace.app.R.string.settings_shizuku_not_running))
                    }
                }
            }
        )

        FreshDivider()

        val usageOk = usageStats == ProviderStatus.AVAILABLE
        DiagnosticChannelTile(
            title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_usage_title),
            subtitle = androidx.compose.ui.res.stringResource(
                when (usageStats) {
                    ProviderStatus.AVAILABLE -> com.screentrace.app.R.string.settings_usage_ok
                    ProviderStatus.USAGE_ACCESS_DENIED, ProviderStatus.PERMISSION_DENIED ->
                        com.screentrace.app.R.string.settings_usage_denied
                    ProviderStatus.NOT_INSTALLED -> com.screentrace.app.R.string.settings_usage_not_installed
                    ProviderStatus.TEMPORARILY_UNAVAILABLE, null -> com.screentrace.app.R.string.settings_usage_unavailable
                }
            ),
            badgeText = androidx.compose.ui.res.stringResource(
                if (usageOk) com.screentrace.app.R.string.settings_badge_granted
                else com.screentrace.app.R.string.settings_badge_off
            ),
            ok = usageOk,
            actionText = if (usageOk) null else androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_go_enable),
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
                    if (!launched) onNotice(context.getString(com.screentrace.app.R.string.settings_usage_page_missing))
                }
            }
        )
    }

    // ③ 采集概览双列瓷砖 + 可折叠技术明细
    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_grp_completeness)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            DiagnosticMetricTile(
                label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.diag_last_pull),
                value = localizedPullTimeText(effectiveLastOk),
                modifier = Modifier.weight(1f)
            )
            DiagnosticMetricTile(
                label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.diag_gaps_7d),
                value = if (gapDates.isEmpty()) {
                    androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.diag_no_gaps)
                } else {
                    androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.diag_gaps_days_fmt, gapDates.size)
                },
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
                text = localizedCoverageSummary(activeCoverage),
                style = FreshType.label,
                color = palette.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (showTechDetails) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = androidx.compose.ui.res.stringResource(
                    if (showTechDetails) com.screentrace.app.R.string.diag_collapse_details
                    else com.screentrace.app.R.string.diag_expand_details
                ),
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
                        text = androidx.compose.ui.res.stringResource(
                            com.screentrace.app.R.string.diag_latest_log_fmt,
                            "${latestLog.source} · $statusTag$noteSuffix"
                        ),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                }
                val gapText = if (gapDates.isEmpty()) {
                    androidx.compose.ui.res.stringResource(
                        com.screentrace.app.R.string.diag_recent_fails_7d_fmt,
                        snapshot?.recentFailedCount7d ?: 0
                    )
                } else {
                    val sep = if (isEnglish) ", " else "、"
                    val formatted = gapDates.joinToString(sep) { "${it.monthValue}/${it.dayOfMonth}" }
                    androidx.compose.ui.res.stringResource(
                        com.screentrace.app.R.string.diag_gap_dates_fmt,
                        formatted,
                        snapshot?.recentFailedCount7d ?: 0
                    )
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
private fun AboutGroup(
    appVersion: String,
    autoCheckUpdate: Boolean = false,
    onAutoCheckUpdateChange: (Boolean) -> Unit = {},
    updateStatus: AppViewModel.UpdateUiStatus = AppViewModel.UpdateUiStatus.IDLE,
    onCheckForUpdates: () -> Unit = {}
) {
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
                    Text(
                        text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.about_brand_title),
                        style = FreshType.sectionTitle,
                        color = palette.onSurface
                    )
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
                    text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.about_brand_subtitle),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
        }
        FreshDivider()
        val updateValue = when (updateStatus) {
            AppViewModel.UpdateUiStatus.CHECKING ->
                androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.update_status_checking)
            AppViewModel.UpdateUiStatus.UP_TO_DATE ->
                androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.update_status_up_to_date)
            AppViewModel.UpdateUiStatus.AVAILABLE ->
                androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.update_status_available)
            AppViewModel.UpdateUiStatus.ERROR ->
                androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.update_status_error)
            AppViewModel.UpdateUiStatus.IDLE -> "v$appVersion"
        }
        ActionRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.update_check_row_title),
            value = updateValue,
            onClick = { if (updateStatus != AppViewModel.UpdateUiStatus.CHECKING) onCheckForUpdates() }
        )
        FreshDivider()
        SettingSwitchRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.update_auto_check_title),
            subtitle = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.update_auto_check_desc),
            checked = autoCheckUpdate,
            onCheckedChange = onAutoCheckUpdateChange
        )
        FreshDivider()
        ActionRow(
            label = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.about_privacy_row_title),
            value = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.about_privacy_row_value),
            onClick = { showPrivacyPolicy = true }
        )
    }

    // 口径与常见问题（折叠手风琴，告别大段灰字）
    SettingsGroup(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_grp_faq)) {
        val faqs = listOf(
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_faq_q1) to
                androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_faq_a1),
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_faq_q2) to
                androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_faq_a2),
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_faq_q3) to
                androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_faq_a3),
            androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_faq_q4) to
                androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_faq_a4)
        )
        faqs.forEachIndexed { index, (q, a) ->
            if (index > 0) {
                FreshDivider()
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
                contentDescription = androidx.compose.ui.res.stringResource(
                    if (expanded) com.screentrace.app.R.string.diag_collapse
                    else com.screentrace.app.R.string.diag_expand
                ),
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

/** U-12：细轨道轻量化滑块代理（保持内部调用方零改动）。 */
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
    FreshSlider(
        label = label,
        valueLabel = valueLabel,
        value = value,
        valueRange = valueRange,
        enabled = enabled,
        presets = presets,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished
    )
}

// ---------------------------------------------------------------- 通用小件

@Composable
internal fun SettingsGroup(
    title: String,
    helpTitle: String? = null,
    helpBody: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalFreshPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(palette.surface)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = FreshType.sectionTitle,
                color = palette.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (!helpTitle.isNullOrBlank() && !helpBody.isNullOrBlank()) {
                HelpSheetTrigger(title = helpTitle, body = helpBody)
            }
        }
        content()
    }
}

@Composable
internal fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null
) {
    val palette = LocalFreshPalette.current
    val stateOn = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_switch_on)
    val stateOff = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.settings_switch_off)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .semantics(mergeDescendants = true) {
                stateDescription = if (checked) stateOn else stateOff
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
        FreshSwitch(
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
    val actionCd = androidx.compose.ui.res.stringResource(
        com.screentrace.app.R.string.settings_action_row_cd,
        label,
        value
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .semantics {
                role = Role.Button
                contentDescription = actionCd
            }
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = label,
            style = FreshType.body,
            color = palette.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = value,
                style = FreshType.label,
                color = palette.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp)
            )
            FreshChevron()
        }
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
            val modeLabel = mode.localizedLabel()
            val modeCd = androidx.compose.ui.res.stringResource(
                com.screentrace.app.R.string.theme_mode_option_cd,
                modeLabel
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .border(
                        width = if (isSelected) 2.dp else 0.dp,
                        color = if (isSelected) palette.primary else Color.Transparent,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .background(if (isSelected) palette.primaryContainer.copy(alpha = 0.25f) else palette.track.copy(alpha = 0.45f))
                    .semantics {
                        role = Role.RadioButton
                        contentDescription = modeCd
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
                        text = modeLabel,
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

@Preview(widthDp = 360, showBackground = true, name = "WallpaperPreview Light")
@Composable
private fun WallpaperLivePreviewCardLightPreview() {
    ScreenTimeTheme(darkTheme = false) {
        val sample = remember {
            androidx.compose.ui.graphics.ImageBitmap(width = 4, height = 4)
        }
        Box(modifier = Modifier.padding(16.dp)) {
            WallpaperLivePreviewCard(
                fallbackBitmap = sample,
                dimPercent = 30,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Preview(widthDp = 360, showBackground = true, name = "WallpaperPreview Dark")
@Composable
private fun WallpaperLivePreviewCardDarkPreview() {
    ScreenTimeTheme(darkTheme = true) {
        val sample = remember {
            androidx.compose.ui.graphics.ImageBitmap(width = 4, height = 4)
        }
        Box(modifier = Modifier.padding(16.dp)) {
            WallpaperLivePreviewCard(
                fallbackBitmap = sample,
                dimPercent = 30,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
