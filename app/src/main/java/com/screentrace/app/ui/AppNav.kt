package com.screentrace.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshContainer
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.screentrace.app.ScreenTraceApp
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.EmptyUsageRepository
import android.os.Build
import com.screentrace.app.data.pull.PullScheduler
import com.screentrace.app.data.sync.SyncManager
import com.screentrace.app.data.wallpaper.WallpaperTuning
import com.screentrace.app.data.wallpaper.WallpaperBlur
import com.screentrace.app.ui.onboarding.OnboardingScreen
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.theme.ScreenTimeTheme
import com.screentrace.app.theme.WallpaperState
import com.screentrace.app.uikit.AppHeader
import com.screentrace.app.uikit.ContainerTransformOverlay
import com.screentrace.app.uikit.ContainerTransformState
import com.screentrace.app.uikit.FreshNavBar
import com.screentrace.app.uikit.LocalContainerTransformState
import com.screentrace.app.uikit.NavIconKind
import com.screentrace.app.uikit.NavItem
import com.screentrace.app.uikit.PageScaffold
import com.screentrace.app.uikit.ScrollablePage
import com.screentrace.app.uikit.TabMotion
import com.screentrace.app.uikit.recordTransformOrigin
import com.screentrace.app.uikit.rememberReduceMotion
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")

/** 三个主页面，顺序与底部导航一致；Pager 的页索引就是这个列表的下标。 */
private val MAIN_PAGES = listOf(AppPage.Today, AppPage.Stats, AppPage.Calendar)

/**
 * 应用根组合：主题包裹 + 主页面 Pager + 二级页覆盖层 + 底部胶囊导航 + 日期/风格弹层。
 *
 * ### 批 6g：为什么从「淡入 hack」改成 Pager
 *
 * 上一版用一个 `Animatable(1f)` + `LaunchedEffect(page)` 里 `snapTo(0f)` 再淡入来做转场，
 * 真机表现是「切 tab 先闪一下完整内容，再淡进来」。原因很明确：
 * `LaunchedEffect` 在**首帧提交之后**才跑，新页面第一帧是以 alpha=1 完整画出来的，
 * 第二帧才被按到 0 —— 那一帧就是用户看到的「闪现」。
 * 而且三个页面共用同一个 `ScrollState`：从滚了一半的今日切到统计，统计页直接从
 * 同样的偏移开始画，看起来也像「内容突然冒出来」。
 *
 * 现在的做法对齐 nsh07/Tomato 的思路（它用 NavDisplay 的 `fadeIn togetherWith fadeOut`，
 * 新旧两页**同时在场**做交叉过渡，任何时刻都没有「先完整显示再消失」的中间帧）：
 * 1. 三个主页面交给 `HorizontalPager`，`beyondBoundsPageCount = 2` 让三页**常驻**——
 *    切换时目标页早已组合、布局完成，落帧就是最终内容，不存在补画。
 * 2. 每页各自一份 `ScrollState`（在 `ScrollablePage` 内部 `remember`），互不串位。
 * 3. 点 tab 用 `animateScrollToPage`（默认 spring），也能直接横滑，跟手且有惯性。
 * 4. 二级页是覆盖在主页面之上的独立图层，右侧小幅滑入 + 交叉淡出；底部导航画在
 *    最外层，所以二级页里导航条依然在（§5.2/§5.5）。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun remainingPages(target: Int, pagerState: androidx.compose.foundation.pager.PagerState): Int {
    val here = pagerState.currentPage + pagerState.currentPageOffsetFraction
    return kotlin.math.abs(target - here).let { kotlin.math.ceil(it) }.toInt().coerceAtLeast(1)
}

@OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class
)
@Composable
fun AppNav(
    launchPeriodType: com.screentrace.app.contract.PeriodType? = null,
    onConsumeLaunchPeriod: () -> Unit = {},
    launchOpenDiagnostics: Boolean = false,
    onConsumeLaunchDiagnostics: () -> Unit = {},
    launchDebugRoute: DebugLaunchRoute? = null,
    onConsumeLaunchDebugRoute: () -> Unit = {},
    launchDebugLanguage: com.screentrace.app.data.prefs.AppLanguage? = null,
    onConsumeLaunchDebugLanguage: () -> Unit = {},
    launchDebugSeedMock: Boolean = false,
    onConsumeLaunchDebugSeedMock: () -> Unit = {}
) {
    com.screentrace.app.uikit.PerfProbe.tick("Compose/AppNav")
    val context = LocalContext.current
    val container = (context.applicationContext as? ScreenTraceApp)?.container
    val viewModel: AppViewModel = viewModel(factory = viewModelFactory {
        initializer {
            if (container != null) {
                AppViewModel(
                    repository = container.repository,
                    pulls = container.pullCoordinator,
                    settings = container.settings,
                    backups = container.backup,
                    syncManagers = container.syncManagers,
                    // Phase 4 / CR-21 ②③：按后端隔离的切换设备与跨设备合并编排
                    deviceOperationsMap = container.deviceOperationsMap,
                    syncCredentials = container.syncCredentials,
                    googleDriveTokenManager = container.googleDriveTokenManager,
                    wallpaperStore = container.wallpaperStore,
                    // 改拉取频率后立即重排后台任务（§5.8）：等下次冷启动才生效
                    // 在用户看来就是「改了没用」。
                    onPullFrequencyChanged = { frequency ->
                        PullScheduler.ensureScheduled(context.applicationContext, frequency)
                    },
                    onReminderConfigChanged = { cfg ->
                        com.screentrace.app.data.reminder.PeriodReminderScheduler.enqueueSyncFromStore(
                            context.applicationContext,
                            cfg,
                            container.settings
                        )
                    },
                    onWidgetRefresh = {
                        com.screentrace.app.widget.ScreenTraceWidgetUpdater.refreshAllAsync(
                            context.applicationContext
                        )
                    },
                    initialLanguage = com.screentrace.app.data.prefs.AppLocale.readSaved(
                        context.applicationContext
                    ),
                    onLanguageChanged = { language ->
                        val appCtx = context.applicationContext
                        com.screentrace.app.data.prefs.AppLocale.saveSync(appCtx, language)
                        com.screentrace.app.widget.ScreenTraceWidgetUpdater.refreshAllAsync(appCtx)
                    },
                    startupMaintenance = container.startupMaintenance,
                    aiKeyStore = container.aiCredentials,
                    aiProvider = container.aiProvider,
                    aiSummaryStore = container.aiSummaryStore
                )
            } else {
                AppViewModel(EmptyUsageRepository())
            }
        }
    })
    val variant by viewModel.themeVariant
    val themeMode by viewModel.themeMode
    val appLanguage by viewModel.appLanguage
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val darkTheme = themeMode.resolveDark(systemDark)
    // §5.4 批 E：壁纸参数只有一份，位图由 ScreenTimeTheme 以 CompositionLocal 下发
    val wallpaperBitmap by viewModel.wallpaperBitmap
    val wallpaperConfig by viewModel.wallpaperConfig
    val wallpaperMessage by viewModel.wallpaperMessage
    // CR-24 + CR-30 §7-65：模糊位图缓存独立按 (wallpaperBitmap, enabled, effectiveBlurDp, density) 失效，
    // 拖动暗化滑杆、切深浅色、调裁切或切配色范围不再重复分配/重算模糊位图。
    val wallpaperDensity = LocalDensity.current.density
    val effectiveBlurDp = remember(wallpaperConfig.blurDp) {
        WallpaperTuning.effectiveBlurDp(wallpaperConfig.blurDp)
    }
    // 质量加固 #5：三趟盒式模糊移出主线程，在 Dispatchers.Default 异步计算，避免拖动/重组掉帧
    val blurredWallpaper by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = null,
        wallpaperBitmap,
        wallpaperConfig.enabled,
        effectiveBlurDp,
        wallpaperDensity
    ) {
        val bmp = wallpaperBitmap?.takeIf { wallpaperConfig.enabled }
        value = if (bmp == null) {
            null
        } else {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                WallpaperBlur.blurredImage(bmp, effectiveBlurDp.toInt(), wallpaperDensity)
            }
        }
    }
    val wallpaperState = remember(wallpaperBitmap, blurredWallpaper, wallpaperConfig, darkTheme, effectiveBlurDp) {
        val bmp = wallpaperBitmap?.takeIf { wallpaperConfig.enabled } ?: return@remember null
        val blurred = blurredWallpaper ?: bmp
        WallpaperState(
            bitmap = bmp,
            dimAlpha = WallpaperTuning.dimAlpha(wallpaperConfig.dimPercent),
            // CR-19 ②：壁纸启用即卡片半透明，遮罩按 cardTranslucent 加深
            themeScrimAlpha = WallpaperTuning.themeScrimAlpha(
                wallpaperConfig.brightness, darkTheme, cardTranslucent = true
            ),
            blurDp = effectiveBlurDp,
            blurred = blurred,
            cropScale = wallpaperConfig.cropScale,
            cropOffsetX = wallpaperConfig.cropOffsetX,
            cropOffsetY = wallpaperConfig.cropOffsetY,
            // CR-20 ②：壁纸主色（卡片配色派生）与配色范围两套方案
            seedColor = wallpaperConfig.seedColor,
            colorScope = wallpaperConfig.colorScope
        )
    }
    val dynamicColor by viewModel.dynamicColor
    val page by viewModel.page
    val settingsCategory by viewModel.settingsCategory
    val weeklyReminderEnabled by viewModel.weeklyReminderEnabled
    val monthlyReminderEnabled by viewModel.monthlyReminderEnabled
    val shizukuAlertEnabled by viewModel.shizukuAlertEnabled
    val reminderHour by viewModel.reminderHour
    val reminderMinute by viewModel.reminderMinute

    // CR-30 §7-30：点击周期总结通知直达「日历 → 周期总结」对应周期
    LaunchedEffect(launchPeriodType) {
        if (launchPeriodType != null) {
            viewModel.openPeriodFromReminder(launchPeriodType)
            onConsumeLaunchPeriod()
        }
    }
    // 批 14e：点击 Shizuku 掉线提醒通知直达「设置 → 关于与诊断」
    LaunchedEffect(launchOpenDiagnostics) {
        if (launchOpenDiagnostics) {
            viewModel.openDiagnosticsFromAlert()
            onConsumeLaunchDiagnostics()
        }
    }
    // 仅 Debug：同步调试 Intent 指定的语言到 DataStore（Release 恒为 null）
    LaunchedEffect(launchDebugLanguage) {
        if (com.screentrace.app.BuildConfig.DEBUG && launchDebugLanguage != null) {
            viewModel.setAppLanguage(launchDebugLanguage)
            onConsumeLaunchDebugLanguage()
        }
    }
    // CR-15 B：今日页与统计页各自持有日期状态，互不影响
    val todaySelection by viewModel.todaySelection
    val statsSelection by viewModel.statsSelection
    val todayState by viewModel.todayState
    val statsState by viewModel.statsState
    val calendarState by viewModel.calendarState
    val rankingState by viewModel.rankingState
    val periodState by viewModel.periodState
    val unlockDetail by viewModel.unlockDetail
    val notificationDetail by viewModel.notificationDetail
    val monthLevelsState by viewModel.monthLevelsState
    val calendarMonth by viewModel.calendarMonth
    val dailyGoalMin by viewModel.dailyGoalMin
    val notice by viewModel.notice
    val transientNotice by viewModel.transientNotice
    val pullError by viewModel.pullError
    val pulling by viewModel.pulling
    val lowThresholdMin by viewModel.lowThresholdMin
    val coverage by viewModel.coverage
    val lastPulledAt by viewModel.lastPulledAt
    val pullFrequency by viewModel.pullFrequency
    val channelStatuses by viewModel.channelStatuses
    val collectionVerdict by viewModel.collectionVerdict
    val diagnosticSnapshot by viewModel.diagnosticSnapshot
    val appCategories by viewModel.appCategories
    val customCategories by viewModel.customCategories
    val excludedPackages by viewModel.excludedPackages
    val appDetailState by viewModel.appDetailState
    val appDetailDays by viewModel.appDetailDays
    val onboardingDone by viewModel.onboardingDone
    val customThemeSeed by viewModel.customThemeSeed
    val webdavUrl by viewModel.webdavUrl
    val webdavUsername by viewModel.webdavUsername
    val webdavRemoteDir by viewModel.webdavRemoteDir
    val webdavPasswordSaved by viewModel.webdavPasswordSaved
    val webdavPassphraseSaved by viewModel.webdavPassphraseSaved
    val syncFrequency by viewModel.syncFrequency
    val syncWifiOnly by viewModel.syncWifiOnly
    val syncLastAt by viewModel.syncLastAt
    // CR-15 ③ 批 C：云同步页设备卡片
    val deviceNickname by viewModel.deviceNickname
    val deviceIdShort by viewModel.deviceIdShort
    // CR-21 ③：当前正在查看哪台设备（设备列表标「· 当前」）
    val currentDeviceId by viewModel.currentDeviceId
    val syncLastOk by viewModel.syncLastOk
    val syncLastMessage by viewModel.syncLastMessage
    val googleDriveClientId by viewModel.googleDriveClientId
    val googleDriveAccountEmail by viewModel.googleDriveAccountEmail
    val googleDriveConnected by viewModel.googleDriveConnected
    val googleDriveAuthBusy by viewModel.googleDriveAuthBusy
    val googleDrivePassphraseSaved by viewModel.googleDrivePassphraseSaved
    val googleDriveFrequency by viewModel.googleDriveFrequency
    val googleDriveWifiOnly by viewModel.googleDriveWifiOnly
    val googleDriveLastAt by viewModel.googleDriveLastAt
    val googleDriveLastOk by viewModel.googleDriveLastOk
    val googleDriveLastMessage by viewModel.googleDriveLastMessage
    val aiEnabled by viewModel.aiEnabled
    val aiActivePreset by viewModel.aiActivePreset
    val aiProtocol by viewModel.aiProtocol
    val aiBaseUrl by viewModel.aiBaseUrl
    val aiModel by viewModel.aiModel
    val aiIncludeAppNames by viewModel.aiIncludeAppNames
    val aiCustomInstruction by viewModel.aiCustomInstruction
    val aiApiKeySaved by viewModel.aiApiKeySaved
    val aiSavedPresetIds by viewModel.aiSavedPresetIds
    val aiTesting by viewModel.aiTesting
    val aiTestStatus by viewModel.aiTestStatus
    val aiFetchingModels by viewModel.aiFetchingModels
    val aiFetchedModels by viewModel.aiFetchedModels
    val aiFetchModelsError by viewModel.aiFetchModelsError
    val aiConfigured = viewModel.aiConfigured

    val assistantMessages by viewModel.assistantMessages
    val assistantPrivacyPreview by viewModel.assistantPrivacyPreview
    val assistantBusy by viewModel.assistantBusy
    val assistantOnlineReady = viewModel.assistantOnlineReady
    val assistantModeSubtitle = viewModel.assistantModeSubtitle
    val assistantQuickPrompts = viewModel.assistantQuickPrompts
    val assistantHasConversation = viewModel.assistantHasConversation
    val autoCheckUpdate by viewModel.autoCheckUpdate
    val updateStatus by viewModel.updateStatus
    val availableUpdate by viewModel.availableUpdate

    // 云端恢复流在 CloudSyncScreen 二级页内（复用同一个 RestoreSheet）

    /** §5.8 设置页「关于」与 HTML 报告用的版本号（BuildConfig 未开启，直接问 PackageManager）。 */
    val appVersion = remember(context) {
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "—"
    }

    // §5.8：进设置页时重探一次两条通道的授权状态——用户常是「去 Shizuku 里点完授权再切回来」，
    // 只在冷启动时探一次会一直显示「未授权」。分类页每次进入重读，改完立刻能看到新分类。
    LaunchedEffect(page, pulling) {
        when (val p = page) {
            is AppPage.Settings -> viewModel.refreshChannelStatuses()
            is AppPage.AppCategories -> viewModel.loadAppCategories()
            is AppPage.ExcludedApps -> viewModel.loadAppCategories()
            is AppPage.AppDetail -> viewModel.loadAppDetail(p.pkg, appDetailDays)
            else -> Unit
        }
    }

    // 向导第 2 步要显示真实授权状态，进向导时就探一次
    LaunchedEffect(onboardingDone) {
        if (onboardingDone == false) viewModel.refreshChannelStatuses()
    }

    // F-02：冷启动检查更新（严格默认关闭，开启后 24h 冷却静默检测一次）
    LaunchedEffect(Unit) {
        viewModel.maybeAutoCheckUpdatesOnLaunch()
    }

    // U-04：切换页面时自动清理非拉取错误类的页面级提示，杜绝跨页残留
    LaunchedEffect(page) {
        viewModel.clearPageScopedNotices()
    }

    // CR-17：短时提示 2.5s 后自动消失；key 用 seq，连发同文案也重启计时
    LaunchedEffect(transientNotice?.seq) {
        if (transientNotice != null) {
            kotlinx.coroutines.delay(2_500L)
            viewModel.consumeTransient()
        }
    }

    var showDateSheet by rememberSaveable { mutableStateOf(false) }
    // CR-14：弹层选项集按打开时的入口页裁剪（存 enum name，进程重建也能恢复）。
    // 主页面顶栏打开时记当前主页面；二级页顶栏打开时强制回 FULL。
    var dateSheetMode by rememberSaveable { mutableStateOf(DateSheetMode.FULL.name) }
    var showStyleSheet by rememberSaveable { mutableStateOf(false) }
    // 自定义主题取色器不存实例状态：进程重建后滑杆位置无所谓，种子本身已落 DataStore
    var showCustomThemeSheet by remember { mutableStateOf(false) }
    // §5.2 CR-20 ①：设备列表面板是 AppNav 的局部状态，不写路由 / ViewModel / Pager。
    var showDevicePanel by rememberSaveable { mutableStateOf(false) }
    /** 主页面 AppHeader 底边的窗口 y，用来把面板贴在顶栏正下方。 */
    var headerBottomPx by remember { mutableStateOf(0f) }
    // §5.4 CR-19 ②：壁纸裁切编辑浮层（从设置页壁纸卡片进入）
    var showWallpaperEditor by rememberSaveable { mutableStateOf(false) }
    // 14a 余项（v4）：设置首页独立「分享长图」实时预览页
    var showSharePoster by rememberSaveable { mutableStateOf(false) }
    // 仅 Debug：通过 debug_route=onboarding 预览首启五步向导而不清空 DataStore
    var debugForceOnboarding by rememberSaveable { mutableStateOf(false) }
    // 仅 Debug：灌入演示 mock 数据时隐藏无权限条/拉取错误浮条，确保展示截图干净
    var debugHideBannerForMock by rememberSaveable { mutableStateOf(false) }

    // 仅 Debug：冷启动/热启动灌入演示假数据（独立 key，避免 onboardingDone 切换取消事务）
    LaunchedEffect(launchDebugSeedMock) {
        if (!com.screentrace.app.BuildConfig.DEBUG || !launchDebugSeedMock || container == null) {
            return@LaunchedEffect
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            DebugMockSeeder.seed(container)
        }
        debugHideBannerForMock = true
        viewModel.completeOnboarding()
        viewModel.reload()
        onConsumeLaunchDebugSeedMock()
    }

    // 仅 Debug：直达指定页面（供模拟器自动截屏自检，Release 恒忽略）
    LaunchedEffect(launchDebugRoute, onboardingDone, launchDebugSeedMock) {
        if (!com.screentrace.app.BuildConfig.DEBUG || launchDebugRoute == null || launchDebugSeedMock) {
            return@LaunchedEffect
        }
        when (onboardingDone) {
            null -> return@LaunchedEffect
            false -> {
                viewModel.completeOnboarding()
                return@LaunchedEffect
            }
            true -> Unit
        }
        showDateSheet = false
        showStyleSheet = false
        showDevicePanel = false
        showSharePoster = false
        debugForceOnboarding = false
        when (launchDebugRoute) {
            DebugLaunchRoute.TODAY -> viewModel.returnToMain(AppPage.Today)
            DebugLaunchRoute.ONBOARDING -> {
                debugForceOnboarding = true
            }
            DebugLaunchRoute.STATS -> viewModel.returnToMain(AppPage.Stats)
            DebugLaunchRoute.CALENDAR -> viewModel.returnToMain(AppPage.Calendar)
            DebugLaunchRoute.SETTINGS_HOME -> viewModel.openSettings()
            DebugLaunchRoute.SETTINGS_DATA -> {
                viewModel.openSettings()
                viewModel.openSettingsCategory(SettingsCategory.DATA)
            }
            DebugLaunchRoute.SETTINGS_APPEARANCE -> {
                viewModel.openSettings()
                viewModel.openSettingsCategory(SettingsCategory.APPEARANCE)
            }
            DebugLaunchRoute.SETTINGS_BACKUP -> {
                viewModel.openSettings()
                viewModel.openSettingsCategory(SettingsCategory.BACKUP)
            }
            DebugLaunchRoute.SETTINGS_REMINDERS -> {
                viewModel.openSettings()
                viewModel.openSettingsCategory(SettingsCategory.REMINDERS)
            }
            DebugLaunchRoute.SETTINGS_AI -> {
                viewModel.openSettings()
                viewModel.openSettingsCategory(SettingsCategory.AI)
            }
            DebugLaunchRoute.SETTINGS_ABOUT -> {
                viewModel.openSettings()
                viewModel.openSettingsCategory(SettingsCategory.ABOUT)
            }
            DebugLaunchRoute.SETTINGS_SYNC -> {
                viewModel.openSettings()
                viewModel.openSettingsCategory(SettingsCategory.BACKUP)
                viewModel.openCloudSync()
            }
            DebugLaunchRoute.ASSISTANT -> viewModel.openAssistant()
            DebugLaunchRoute.SHARE_POSTER -> {
                viewModel.openSettings()
                showSharePoster = true
            }
            DebugLaunchRoute.DATE_SHEET -> {
                viewModel.returnToMain(AppPage.Stats)
                kotlinx.coroutines.delay(150L)
                dateSheetMode = DateSheetMode.RANGE.name
                showDateSheet = true
            }
            DebugLaunchRoute.DATE_SHEET_DAY -> {
                viewModel.returnToMain(AppPage.Today)
                kotlinx.coroutines.delay(150L)
                dateSheetMode = DateSheetMode.DAY.name
                showDateSheet = true
            }
        }
        onConsumeLaunchDebugRoute()
    }

    // §5.5 / §7-22：二级页容器变换的起点（最近一次在主页面层按下的位置）。
    // 进入与退出共用同一起点，所以「返回手势」和「返回按钮」缩回的是同一个地方。
    val transformState = remember { ContainerTransformState() }

    // §2.1「App 打开时拉取」的真实落点：挂在 ON_RESUME 上而不是 ViewModel.init。
    // init 只在进程内首次建 VM 时跑一次——用户退到后台再回来（尤其是去 Shizuku 里
    // 授权完切回来）时不会重新拉，界面就永远停在旧数据。ON_RESUME 覆盖冷启动
    // （START→RESUME）与「从授权页返回」（PAUSE→RESUME）两种情况；
    // 重复调用由协调器的节流 + 互斥兜住，这里不需要自己去重。
    val lifecycleOwner = LocalLifecycleOwner.current
    val skipPullForDebugSeed by rememberUpdatedState(
        com.screentrace.app.BuildConfig.DEBUG && launchDebugSeedMock
    )
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && !skipPullForDebugSeed) {
                viewModel.onResumeForeground()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        // LifecycleEventObserver 只接收**之后**发生的事件。首次组合如果发生在 onResume
        // 之后（Compose 的首帧可能晚于 Activity 生命周期回调），这一次 ON_RESUME 就永远
        // 收不到，表现为「打开 App 压根不拉取」——真机就踩到了：装完新包反复冷启动，
        // pull_log 一条新记录都没有，应用构成一直是空的。所以这里补一次当前状态检查。
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            !skipPullForDebugSeed
        ) {
            viewModel.onResumeForeground()
        }
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(Unit) {
        val dispose = com.screentrace.app.data.pull.ShizukuAuth.observeEvents {
            viewModel.onChannelStateChanged()
        }
        onDispose(dispose)
    }
    DisposableEffect(context, viewModel) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: android.content.Context?, intent: android.content.Intent?) {
                viewModel.onDateChanged()
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_DATE_CHANGED)
            addAction(android.content.Intent.ACTION_TIME_CHANGED)
            addAction(android.content.Intent.ACTION_TIMEZONE_CHANGED)
        }
        androidx.core.content.ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    CompositionLocalProvider(LocalAppLanguage provides appLanguage) {
    ScreenTimeTheme(
        variant = variant,
        darkTheme = darkTheme,
        dynamicColor = dynamicColor,
        // §5.4 CR-04：自定义种子优先于预设；派生结果已含对比度校正
        customSeed = customThemeSeed?.let { androidx.compose.ui.graphics.Color(it) },
        wallpaper = wallpaperState
    ) {
        val palette = LocalFreshPalette.current

        // §5.8 首启向导：没看过就先盖向导。
        // `null` 是「DataStore 还没读出来」，这一帧只铺底色——否则会先完整画一遍主界面
        // （连带触发一次拉取与四页加载），再被向导盖住，视觉上就是一次白闪。
        if (onboardingDone != true || debugForceOnboarding) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(palette.background)
            ) {
                if (onboardingDone == false || debugForceOnboarding) {
                    OnboardingScreen(
                        themeVariant = variant,
                        onThemeVariantChange = viewModel::setThemeVariant,
                        darkTheme = darkTheme,
                        onDarkThemeChange = viewModel::setDarkTheme,
                        dailyGoalMin = dailyGoalMin,
                        onDailyGoalChange = viewModel::setDailyGoalMin,
                        pullFrequency = pullFrequency,
                        onPullFrequencyChange = viewModel::setPullFrequency,
                        channelStatuses = channelStatuses,
                        onRefreshStatuses = viewModel::refreshChannelStatuses,
                        onFinish = {
                            debugForceOnboarding = false
                            viewModel.completeOnboarding()
                        },
                        appLanguage = appLanguage,
                        onAppLanguageChange = { lang ->
                            viewModel.setAppLanguage(lang)
                            context.findActivity()?.recreate()
                        }
                    )
                }
            }
            return@ScreenTimeTheme
        }

        val reduceMotion = rememberReduceMotion()
        // §7-19：三个主页面共享一份下拉状态（手势挂在主内容层，Pager 横滑不走这条链）。
        // 覆盖层自带 pointerInput 命中层，打开二级页时下拉不会穿透过来。
        val pullState = rememberPullToRefreshState()
        val mainPage = AppPage.mainOf(page)
        val detailPage = detailOf(page)
        // CR-15 B：当前页（含二级页 returnTo）归属哪份日期状态；日历 tab = null（无日期按钮）。
        // active 供弹层/报告按当前页取值，header 供主页面层副标题按主页面取值。
        val activeSelection =
            if (dateScopeFor(page) == DateScope.STATS) statsSelection else todaySelection
        val headerSelection =
            if (dateScopeFor(mainPage) == DateScope.STATS) statsSelection else todaySelection

        // 退出动画期间 `detailPage` 已经变成 null，但覆盖层还得继续画**旧内容**才能缩回去。
        // 所以缓存最后一次非空的二级页。这里的写入只在值真正变化时发生一次（写完就相等），
        // 不会自激重组；换成 LaunchedEffect 反而会让首帧没有内容可画。
        var lastDetail by remember { mutableStateOf<AppPage?>(null) }
        if (detailPage != null && lastDetail != detailPage) lastDetail = detailPage
        // 覆盖层实际渲染的页面：退出动画期间 detailPage 已为 null，退回缓存的最后一个
        val layerDetail = detailPage ?: lastDetail

        val pagerState = rememberPagerState(
            initialPage = MAIN_PAGES.indexOf(mainPage).coerceAtLeast(0)
        ) { MAIN_PAGES.size }
        // CR-17 ②：连续页位置（currentPage + 手指偏移）作为 State 传给导航条。
        // 只在 FreshNavBar 内部读取 .value，避免整棵 AppNav 每帧重组。
        val navProgress = remember(pagerState) {
            derivedStateOf { pagerState.currentPage + pagerState.currentPageOffsetFraction }
        }
        val tabScope = rememberCoroutineScope()
        // CR-22 ①：程序化滚动守卫（点 tab 触发的滚动期间不接受 Pager 的中间页回写）
        val tabGuard = remember { TabScrollGuard() }
        // CR-30-R10-OBS2（F-09 已验证可用）：观测 Pager 用户拖动状态，作为手势信号与代际推进点 ②
        val pagerDraggedState = pagerState.interactionSource.collectIsDraggedAsState()
        val routeCoordinator = remember(pagerState, tabGuard, viewModel, tabScope) {
            val adapter = object : TabPagerAdapter {
                override val currentPage: Int get() = pagerState.currentPage
                override val settledPage: Int get() = pagerState.settledPage
                override val isScrollInProgress: Boolean get() = pagerState.isScrollInProgress
                override val isUserDragging: Boolean get() = pagerDraggedState.value
                override suspend fun scrollToPage(index: Int) {
                    pagerState.scrollToPage(index)
                }
                override suspend fun animateScrollToPage(index: Int) {
                    pagerState.animateScrollToPage(
                        index,
                        animationSpec = TabMotion.scrollSpecFor(
                            TabMotion.remainingPages(
                                index,
                                pagerState.currentPage,
                                pagerState.currentPageOffsetFraction
                            )
                        )
                    )
                }
                override suspend fun awaitSettled() {
                    snapshotFlow {
                        Triple(pagerState.isScrollInProgress, pagerState.currentPage, pagerState.settledPage)
                    }.first { (scrolling, current, settled) -> !scrolling && current == settled }
                }
            }
            TabRouteCoordinator(
                mainPages = MAIN_PAGES,
                tabGuard = tabGuard,
                pager = adapter,
                currentRoute = { viewModel.page.value },
                writeRoute = { viewModel.selectMain(it) },
                scope = tabScope
            )
        }
        LaunchedEffect(pagerDraggedState.value) {
            routeCoordinator.onUserDraggingChanged(pagerDraggedState.value)
        }

        // ① 路由 → Pager：只在「路由变化不是 Pager 回写引起」时才滚（二级页返回、
        //    goBack 回到另一主页面）。CR-17 起点 tab 直接在这里之外发滚动、不写路由，
        //    所以由 currentPage 回写触发的 mainPage 变化满足 currentPage == target，
        //    不会再反过来滚一次——双向环路就此断开。
        LaunchedEffect(mainPage) {
            // 切主页面时收起打开中的弹层（真机反馈 #7）：弹层属于某一个页面的上下文，
            // 页面都换了还挂着一张旧弹层只会让人困惑。返回二级页不受影响（mainPage 未变）。
            showDateSheet = false
            showStyleSheet = false
            // CR-20 ①：切 tab 时设备面板属于旧页面上下文，必须先收起。
            showDevicePanel = false
            val target = MAIN_PAGES.indexOf(mainPage)
            if (target !in MAIN_PAGES.indices) return@LaunchedEffect
            if (pagerState.currentPage != target) {
                // CR-22 ① + OBS-2：统一经 TabRouteCoordinator 执行程序化滚动与收尾对齐
                val seq = com.screentrace.app.uikit.PerfProbe.nextSeq()
                com.screentrace.app.uikit.PerfProbe.a5("routeScroll", target, seq)
                routeCoordinator.runProgrammaticScroll(
                    target = target,
                    reduceMotion = reduceMotion,
                    seq = seq
                )
            }
        }
        // ② Pager → 路由（单向）：`currentPage` 过半即翻，经 TabRouteCoordinator 唯一写入口提交。
        LaunchedEffect(pagerState) {
            snapshotFlow { pagerState.currentPage }.distinctUntilChanged().collect { index ->
                routeCoordinator.onSnapshotPage(index)
            }
        }

        // 系统栏图标明暗必须跟**用户选的**深浅色走，而不是跟系统：
        // enableEdgeToEdge 只在启动时按系统深浅设一次，用户在 App 内切深色后
        // 状态栏图标会变成「深色图标压深色背景」，几乎看不见。
        val view = LocalView.current
        val activity = LocalContext.current as? android.app.Activity
        SideEffect {
            if (activity != null) {
                val controller = androidx.core.view.WindowCompat.getInsetsController(activity.window, view)
                // §5.4 批 E：启用壁纸时按「遮罩后实际背景亮度」判图标明暗；
                // 无壁纸时维持原口径（跟用户选的深浅色，不跟系统）。
                val lightIcons = if (wallpaperState != null) {
                    WallpaperTuning.lightStatusIcons(
                        WallpaperTuning.effectiveBrightness(
                            wallpaperConfig.brightness,
                            WallpaperTuning.dimAlpha(wallpaperConfig.dimPercent),
                            WallpaperTuning.themeScrimAlpha(wallpaperConfig.brightness, darkTheme, cardTranslucent = true),
                            darkTheme
                        )
                    )
                } else !darkTheme
                controller.isAppearanceLightStatusBars = lightIcons
                controller.isAppearanceLightNavigationBars = lightIcons
            }
        }

        // 系统返回键 / 全面屏返回手势：二级页必须回到上一层，而不是直接退到桌面。
        // 主页面（今日/统计/日历）不拦截，保持系统默认的「退出应用」。
        BackHandler(enabled = !isRootPage(page)) { viewModel.goBack() }
        // CR-20 ①：设备面板打开时系统返回先收面板，不直接退到桌面。
        BackHandler(enabled = showDevicePanel) { showDevicePanel = false }
        BackHandler(enabled = showWallpaperEditor || viewModel.pendingWallpaperPick.value != null) {
            if (viewModel.pendingWallpaperPick.value != null) {
                viewModel.cancelPendingWallpaper()
            } else {
                showWallpaperEditor = false
            }
        }
        BackHandler(enabled = showSharePoster) { showSharePoster = false }

        Box(
            Modifier
                .fillMaxSize()
                .background(palette.background)
                // 只在主页面层记录起点：覆盖层打开后若还记录，点「返回」会把起点改成
                // 返回按钮的位置，退出就缩错地方了（真正想要的是缩回进入时的那个点）。
                .recordTransformOrigin(transformState, enabled = detailPage == null)
        ) {
            // ---- 主页面层（常驻：三页都在场，切回来时滚动位置与内容都是现成的）----
            // 只有这一层登记转场起点：覆盖层在 provider 之外，读到 null，里面的日期/返回
            // 按钮不会把自己记成新起点（否则从设置页返回会缩到返回按钮上）。
            CompositionLocalProvider(LocalContainerTransformState provides transformState) {
                val mainLayerCovered = detailPage != null || showSharePoster ||
                    showWallpaperEditor || viewModel.pendingWallpaperPick.value != null
                PageScaffold(
                    modifier = if (mainLayerCovered) {
                        Modifier.clearAndSetSemantics {}
                    } else {
                        Modifier
                    },
                    header = {
                    AppHeader(
                        title = titleOf(mainPage),
                        // 批 D：拿到 header 底边（窗口坐标），面板据此贴在设置按钮下方；
                        // 首帧未布局时为 0，面板会等这个值就绪再画，不会闪到屏幕顶。
                        modifier = Modifier.onGloballyPositioned {
                            headerBottomPx = it.boundsInWindow().bottom
                        },
                        // 今日页（CR-09 验收 40）：单日筛选时副标题跟随该单日（如「昨天 · 11月12日」），
                        // 区间筛选时首页回落到今天。
                        subtitle = if (mainPage == AppPage.Calendar) {
                            val days = calendarState.data?.yearLevels?.count { lv -> lv.recorded }
                            if (days != null) {
                                androidx.compose.ui.res.stringResource(
                                    com.screentrace.app.R.string.subtitle_recorded_days,
                                    days
                                )
                            } else {
                                androidx.compose.ui.res.stringResource(
                                    com.screentrace.app.R.string.subtitle_all_history
                                )
                            }
                        } else {
                            localizedSelectionSubtitle(
                                if (mainPage == AppPage.Today && headerSelection is DateSelection.Range) {
                                    DateSelection.today()
                                } else {
                                    headerSelection
                                }
                            )
                        },
                        // CR-23 ② 标题跟随运动：位移按「程序化滚动的目标页 − 连续进度」算，
                        // 落定自然归 0，于是标题不再「内容到位后才翻」。只在**程序化滚动**
                        // （点 tab / 二级页返回的回滚）期间生效——横滑时路由是过半即翻的，
                        // 套同一条式子会让位移在翻页瞬间跳变（§5.2 CR-23 ②）。
                        // 「目标页」取 `tabGuard.target`（点 tab 当下就知道）而不是路由当前值：
                        // 路由要到七成才翻（CR-22），用它会算出反方向的位移。
                        // lambda 在绘制期求值、读 `navProgress.value`，不引起整棵 AppNav 重组。
                        tabProgress = navProgress,
                        titleShiftDp = { progress ->
                            if (reduceMotion || !tabGuard.programmatic) {
                                0f
                            } else {
                                TabMotion.titleShiftDp(
                                    target = tabGuard.target.toFloat(),
                                    progress = progress
                                )
                            }
                        },
                        // §5.2 CR-20 ①：四枚动作**拆回顶栏直出**，各接一个真实动作。
                        // 「选择日期」按 dateScopeFor 判据给（CR-15 B：日历 tab 不参与日期筛选，
                        // 就不给这枚按钮），与 headerActionsFor 同源。
                        onAssistantClick = viewModel::openAssistant,
                        onDateClick = if (dateScopeFor(mainPage) != null) {
                            {
                                dateSheetMode = dateSheetModeFor(mainPage).name
                                showDateSheet = true
                            }
                        } else {
                            null
                        },
                        onStyleClick = { showStyleSheet = true },
                        // 设置页走容器变换：这枚按钮自身的 transformSource 就是起点（§5.5）
                        onSettingsClick = { viewModel.openSettings() }
                    )
                }
            ) {
                Box(Modifier.fillMaxSize()) {
                    // 下拉刷新物理偏移：跟手阶段 1:1 跟随，刷新态悬停 72dp，结束时弹簧平滑回顶
                    // （M3 1.2 的 pullState.endRefresh() 会把 verticalOffset 一帧归零导致硬切）。
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    val refreshHoldPx = with(density) { 72.dp.toPx() }
                    val pullGapPx = (pullState.verticalOffset * 1.25f).coerceAtLeast(0f)
                    val pageOffsetAnim = remember { androidx.compose.animation.core.Animatable(0f) }
                    LaunchedEffect(pullState.isRefreshing, pullGapPx, reduceMotion) {
                        when {
                            pullState.isRefreshing -> {
                                if (reduceMotion) {
                                    pageOffsetAnim.snapTo(refreshHoldPx)
                                } else {
                                    pageOffsetAnim.animateTo(
                                        targetValue = refreshHoldPx,
                                        animationSpec = androidx.compose.animation.core.spring(
                                            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
                                            stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow
                                        )
                                    )
                                }
                            }
                            pullGapPx > 0.5f -> {
                                pageOffsetAnim.snapTo(pullGapPx)
                            }
                            else -> {
                                if (reduceMotion) {
                                    pageOffsetAnim.snapTo(0f)
                                } else {
                                    pageOffsetAnim.animateTo(
                                        targetValue = 0f,
                                        animationSpec = androidx.compose.animation.core.spring(
                                            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
                                            stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow
                                        )
                                    )
                                }
                            }
                        }
                    }

                    Column(
                        Modifier
                            .fillMaxSize()
                            .nestedScroll(pullState.nestedScrollConnection)
                    ) {
                    // 提示条 / 拉取错误 / 拉取中共用一份，不跟着页面横滑（它们是全局状态，
                    // 三页各放一份既重复又会各自播一遍展开动画）。
                    // 底部固定留 12dp：没有提示条时就是标题与首卡之间的呼吸位，
                    // 有提示条时它随展开动画把内容整体下推，不会出现「啪地跳一格」。
                    val stripVerdict = if (com.screentrace.app.BuildConfig.DEBUG && debugHideBannerForMock) null else collectionVerdict
                    val showStrip = stripVerdict?.showOnMainScreen == true ||
                        (stripVerdict == null && pulling && !(com.screentrace.app.BuildConfig.DEBUG && debugHideBannerForMock))
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                                .padding(horizontal = 20.dp)
                                .padding(bottom = if (showStrip) 12.dp else 0.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AnimatedVisibility(
                                visible = showStrip,
                                enter = expandVertically(tween(140)) + fadeIn(tween(140)),
                                exit = shrinkVertically(tween(140)) + fadeOut(tween(100))
                            ) {
                                if (stripVerdict != null) {
                                    DataStatusStrip(
                                        verdict = stripVerdict,
                                        onAction = { action ->
                                            when (action) {
                                                com.screentrace.app.data.pull.CollectionQuickAction.RETRY_PULL ->
                                                    viewModel.retryPull()
                                                com.screentrace.app.data.pull.CollectionQuickAction.REQUEST_AUTHORIZATION,
                                                com.screentrace.app.data.pull.CollectionQuickAction.OPEN_DIAGNOSTICS ->
                                                    viewModel.openDiagnostics()
                                                com.screentrace.app.data.pull.CollectionQuickAction.NONE -> Unit
                                            }
                                        },
                                        onOpenDiagnostics = viewModel::openDiagnostics
                                    )
                                } else {
                                    PullingBar()
                                }
                            }
                        }
                    }

                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .graphicsLayer {
                                translationY = pageOffsetAnim.value
                            },
                        // 三页全部常驻：切 tab 时目标页已组合 + 已布局，落帧即终态，
                        // 不会出现「先空一帧再补内容」的闪烁（只有 3 页，代价可忽略）。
                        beyondBoundsPageCount = MAIN_PAGES.size,
                        // 二级页盖在上面时禁止横滑，避免在覆盖层底下偷偷翻页
                        userScrollEnabled = detailPage == null
                    ) { index ->
                        ScrollablePage(
                            // CR-23 ① 页面景深：按偏移给整页内容轻微缩放 + 淡化，
                            // 居中页完全清晰、滑出页渐暗渐小——横滑与点 tab 一视同仁，
                            // 消除「一整块刚性平面」的机械感。
                            // 红线例外（需求 CR-23 登记）：`graphicsLayer` 是绘制期变换，
                            // 不重建子树、不重播 `remember { Animatable(0f) }`，不触发
                            // CR-15 A1-④ / CR-17 ③ 的「闪一帧」立论。
                            // 进度在绘制期读取，不引起整棵 AppNav 每帧重组。
                            modifier = Modifier.graphicsLayer {
                                val offset =
                                    pagerState.currentPage + pagerState.currentPageOffsetFraction - index
                                alpha = TabMotion.alphaFor(offset)
                                val s = TabMotion.scaleFor(offset)
                                scaleX = s
                                scaleY = s
                            }
                        ) {
                            when (MAIN_PAGES[index]) {
                                AppPage.Today -> TodayScreen(
                                    state = todayState,
                                    dailyGoalMin = dailyGoalMin,
                                    // 首次 dump 要十几秒：这期间显示「正在读取」，而不是「尚无使用记录」
                                    pulling = pulling,
                                    onOpenRanking = viewModel::openRanking,
                                    onOpenAppDetail = viewModel::openAppDetail,
                                    onRetry = viewModel::reload,
                                    onOpenUnlock = viewModel::openUnlockDetail,
                                    onOpenNotification = viewModel::openNotificationDetail
                                )
                                AppPage.Stats -> StatsScreen(
                                    state = statsState,
                                    // 统计页只认自己的状态；分段控件写回也只改它
                                    selection = statsSelection,
                                    onApplySelection = { viewModel.applySelection(it) },
                                    onRetry = viewModel::reload,
                                    // 离开统计页时收起前三名浮层
                                    resetKey = mainPage
                                )
                                else -> CalendarScreen(
                                    state = calendarState,
                                    monthLevelsState = monthLevelsState,
                                    calendarMonth = calendarMonth,
                                    onMonthChange = viewModel::setCalendarMonth,
                                    onRetry = viewModel::reload,
                                    // CR-07 §4.8：月历四档按「使用/目标」比值，读用户实际每日目标
                                    goalMinutes = dailyGoalMin,
                                    lowThresholdMin = lowThresholdMin,
                                    // §5.11：日历页顶部同一入口
                                    onOpenPeriod = viewModel::openPeriod
                                )
                            }
                        }
                    }
                }
                        com.screentrace.app.uikit.PerfProbe.tick("AppNav/PullToRefreshCallsite") // R2 更名：AppNav 内调用点，非独立组件探针
                        // 50% 死区（约 40dp）：轻触微滑只做页面跟手弹性、绝不冒圆圈；
                        // 拉过半程后再平滑淡入缩放，到达阈值松手即触发刷新。
                        var latchedSpinning by remember { mutableStateOf(false) }
                        if (pullState.isRefreshing) {
                            latchedSpinning = true
                        } else if (pageOffsetAnim.value <= 1f && pullState.verticalOffset <= 1f) {
                            latchedSpinning = false
                        }
                        val visualProgress = ((pullState.progress - 0.50f) / 0.50f).coerceIn(0f, 1f)
                        val indicatorAlpha by androidx.compose.animation.core.animateFloatAsState(
                            targetValue = when {
                                pullState.isRefreshing -> 1f
                                latchedSpinning -> 0f
                                else -> visualProgress
                            },
                            animationSpec = tween(if (reduceMotion) 0 else 200),
                            label = "pullIndicatorAlpha"
                        )
                        val indicatorScale by androidx.compose.animation.core.animateFloatAsState(
                            targetValue = when {
                                pullState.isRefreshing -> 1f
                                latchedSpinning -> 0.68f
                                else -> 0.68f + 0.32f * visualProgress
                            },
                            animationSpec = tween(if (reduceMotion) 0 else 200),
                            label = "pullIndicatorScale"
                        )
                        if (indicatorAlpha > 0.01f && pageOffsetAnim.value > 1f) {
                            val indicatorBoxSize = 40.dp
                            val boxPx = with(density) { indicatorBoxSize.toPx() }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .size(indicatorBoxSize)
                                    .graphicsLayer {
                                        translationY = ((pageOffsetAnim.value - boxPx) / 2f).coerceAtLeast(0f)
                                        alpha = indicatorAlpha
                                        scaleX = indicatorScale
                                        scaleY = indicatorScale
                                    }
                                    .clip(androidx.compose.foundation.shape.CircleShape)
                                    .background(LocalFreshPalette.current.panelSurface),
                                contentAlignment = Alignment.Center
                            ) {
                                if (latchedSpinning) {
                                    androidx.compose.material3.CircularProgressIndicator(
                                        modifier = Modifier.size(22.dp),
                                        color = LocalFreshPalette.current.primary,
                                        strokeWidth = 2.6.dp
                                    )
                                } else {
                                    androidx.compose.material3.CircularProgressIndicator(
                                        progress = { visualProgress },
                                        modifier = Modifier.size(22.dp),
                                        color = LocalFreshPalette.current.primary,
                                        strokeWidth = 2.6.dp
                                    )
                                }
                            }
                        }
                        if (pullState.isRefreshing) {
                            LaunchedEffect(Unit) {
                                // 等真正拉完再收起转圈，指示器不会一闪就没。
                                // **必须 finally**：拉取里任何一条异常/协程取消路径
                                // （DB 查询失败、通道崩、页面被销毁）如果跳过 endRefresh，
                                // isRefreshing 就永远停在 true，指示器永久转圈——
                                // 这是「状态机未复位」（stuck refreshing state）的典型形态，
                                // 比一次可见的失败更难查，因为界面看着还在「努力」。
                                try {
                                    viewModel.refreshFromPull()
                                } finally {
                                    pullState.endRefresh()
                                }
                            }
                        }
                    }
                }
            }

            // ---- 二级页覆盖层：自带顶部栏，盖住主页面层（含它的标题栏），但让出底部导航 ----
            // 转场用容器变换（§5.5 / §7-22）：从进入时按下的位置放大到全屏、返回缩回原处，
            // 与系统「打开 App：从图标展开」是同一套隐喻；全程不透明，不会出现两层叠影。
            ContainerTransformOverlay(
                visible = detailPage != null,
                state = transformState,
                reduceMotion = reduceMotion
            ) {
                val activeDetail = layerDetail
                if (activeDetail != null) {
                    // 保留设置页与排行页的滚动位置：从子页（应用分类/统计排除/应用详情）返回时不回顶
                    val settingsScrollState = androidx.compose.foundation.rememberScrollState()
                    val rankingScrollState = androidx.compose.foundation.rememberScrollState()
                    PageScaffold(
                        // 覆盖层的不透明背景挡住了主页面，但**触摸**并不会被挡住：
                        // 空白处的点击会穿透到下层标题栏的「日期 / 设置」按钮上。
                        // 这个 pointerInput 只接收不消费，作用是让本层成为命中目标，
                        // 从而把下层兄弟节点排除在命中链之外（子节点仍先收到事件）。
                        modifier = Modifier.pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent()
                            }
                        },
                        header = {
                            when (val detail = activeDetail) {
                                is AppPage.Ranking -> com.screentrace.app.uikit.SubPageHeader(
                                    title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.page_all_apps),
                                    subtitle = rankingState.data?.summary?.selection
                                        ?.let { localizedSelectionSubtitle(it) },
                                    onBack = viewModel::goBack,
                                    actions = {
                                        com.screentrace.app.uikit.HeaderActionButton(
                                            contentDescription = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.header_action_date_cd),
                                            onClick = {
                                                dateSheetMode = dateSheetModeFor(detail).name
                                                showDateSheet = true
                                            }
                                        ) {
                                            com.screentrace.app.uikit.HeaderActionIcon(
                                                com.screentrace.app.uikit.HeaderAction.Date
                                            )
                                        }
                                    }
                                )
                                is AppPage.Settings -> com.screentrace.app.uikit.SubPageHeader(
                                    title = settingsCategory?.let {
                                        androidx.compose.ui.res.stringResource(it.titleRes())
                                    } ?: androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.page_settings),
                                    onBack = viewModel::goBack
                                )
                                is AppPage.CloudSync -> com.screentrace.app.uikit.SubPageHeader(
                                    title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.page_cloud_sync),
                                    onBack = viewModel::goBack
                                )
                                is AppPage.AppCategories -> com.screentrace.app.uikit.SubPageHeader(
                                    title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.page_app_categories),
                                    onBack = viewModel::goBack
                                )
                                is AppPage.ExcludedApps -> com.screentrace.app.uikit.SubPageHeader(
                                    title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.page_excluded_apps),
                                    onBack = viewModel::goBack
                                )
                                is AppPage.AppDetail -> com.screentrace.app.uikit.SubPageHeader(
                                    title = detail.name.ifBlank { detail.pkg },
                                    subtitle = androidx.compose.ui.res.stringResource(
                                        com.screentrace.app.R.string.app_detail_subtitle_days,
                                        appDetailDays
                                    ),
                                    onBack = viewModel::goBack
                                )
                                is AppPage.UnlockDetail -> com.screentrace.app.uikit.SubPageHeader(
                                    title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.page_unlock_detail),
                                    onBack = viewModel::goBack,
                                    actions = {
                                        com.screentrace.app.uikit.HeaderActionButton(
                                            contentDescription = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.header_action_date_cd),
                                            onClick = {
                                                dateSheetMode = dateSheetModeFor(detail).name
                                                showDateSheet = true
                                            }
                                        ) {
                                            com.screentrace.app.uikit.HeaderActionIcon(
                                                com.screentrace.app.uikit.HeaderAction.Date
                                            )
                                        }
                                    }
                                )
                                is AppPage.Period -> com.screentrace.app.uikit.SubPageHeader(
                                    title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.page_period),
                                    subtitle = periodState.data?.subtitle,
                                    onBack = viewModel::goBack
                                )
                                is AppPage.Assistant -> AssistantTopBar(
                                    subtitle = assistantModeSubtitle,
                                    onlineReady = assistantOnlineReady,
                                    hasConversation = assistantHasConversation,
                                    onBack = viewModel::goBack,
                                    onOpenDataScope = viewModel::openAssistantDataScopePreview,
                                    onClear = viewModel::clearAssistantConversation,
                                    onOpenAiSettings = viewModel::openAiSettings
                                )
                                else -> com.screentrace.app.uikit.SubPageHeader(
                                    title = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.page_notification_detail),
                                    onBack = viewModel::goBack,
                                    actions = {
                                        com.screentrace.app.uikit.HeaderActionButton(
                                            contentDescription = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.header_action_date_cd),
                                            onClick = {
                                                dateSheetMode = dateSheetModeFor(detail).name
                                                showDateSheet = true
                                            }
                                        ) {
                                            com.screentrace.app.uikit.HeaderActionIcon(
                                                com.screentrace.app.uikit.HeaderAction.Date
                                            )
                                        }
                                    }
                                )
                            }
                        }
                    ) {
                        // 与设置页一二级同款丝滑内容转场：背景与顶栏固定不动（零闪烁、不重绘壁纸），
                        // 仅内容区按层级方向滑入滑出，同时保留设置页/排行页滚动位置。
                        AnimatedContent(
                            targetState = activeDetail,
                            contentKey = { pageKey ->
                                pageKey::class to (pageKey as? AppPage.AppDetail)?.pkg
                            },
                            transitionSpec = {
                                if (reduceMotion) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else if (secondaryPageDepth(targetState) >= secondaryPageDepth(initialState)) {
                                    (slideInHorizontally(tween(220)) { it / 3 } + fadeIn(tween(200))) togetherWith
                                        (slideOutHorizontally(tween(180)) { -it / 6 } + fadeOut(tween(160)))
                                } else {
                                    (slideInHorizontally(tween(220)) { -it / 4 } + fadeIn(tween(200))) togetherWith
                                        (slideOutHorizontally(tween(200)) { it / 3 } + fadeOut(tween(160)))
                                }
                            },
                            label = "secondaryPageContentTransition"
                        ) { detail ->
                        if (detail is AppPage.Assistant) {
                            AssistantChatBody(
                                messages = assistantMessages,
                                onlineReady = assistantOnlineReady,
                                busy = assistantBusy,
                                quickPrompts = assistantQuickPrompts,
                                includeAppNames = aiIncludeAppNames,
                                privacyPreview = assistantPrivacyPreview,
                                onSend = viewModel::sendAssistantMessage,
                                onStop = viewModel::stopAssistantGenerating,
                                onConfirmPrivacy = viewModel::confirmAssistantPrivacyAndSend,
                                onDismissPrivacy = viewModel::dismissAssistantPrivacyPreview,
                                onIncludeAppNamesChange = viewModel::setAssistantIncludeAppNames,
                                onOpenAiSettings = viewModel::openAiSettings,
                                onBuildOfflinePrompt = viewModel::buildOfflineAssistantPrompt,
                                onNotice = viewModel::showNotice
                            )
                        } else {
                        val pageScrollState = when (detail) {
                            is AppPage.Settings -> settingsScrollState
                            is AppPage.Ranking -> rankingScrollState
                            else -> androidx.compose.foundation.rememberScrollState()
                        }
                        ScrollablePage(scrollState = pageScrollState, hasBottomNavBar = false) {
                            when (detail) {
                                is AppPage.Ranking -> RankingScreen(
                                    state = rankingState,
                                    onRetry = viewModel::reload,
                                    onAppClick = viewModel::openAppDetail
                                )
                                is AppPage.Settings -> SettingsScreen(
                                    dailyGoalMin = dailyGoalMin,
                                    onDailyGoalChange = viewModel::setDailyGoalMin,
                                    pullFrequency = pullFrequency,
                                    onPullFrequencyChange = viewModel::setPullFrequency,
                                    lastPulledAt = lastPulledAt,
                                    pulling = pulling,
                                    onPullNow = viewModel::retryPull,
                                    channelStatuses = channelStatuses,
                                    onRefreshStatuses = viewModel::refreshChannelStatuses,
                                    coverage = coverage,
                                    onOpenAppCategories = viewModel::openAppCategories,
                                    excludedAppsCount = excludedPackages.size,
                                    onOpenExcludedApps = viewModel::openExcludedApps,
                                    themeVariant = variant,
                                    onOpenStyleSheet = { showStyleSheet = true },
                                    customThemeEnabled = customThemeSeed != null,
                                    onOpenCustomTheme = { showCustomThemeSheet = true },
                                    darkTheme = darkTheme,
                                    onDarkThemeChange = viewModel::setDarkTheme,
                                    themeMode = themeMode,
                                    onThemeModeChange = viewModel::setThemeMode,
                                    appLanguage = appLanguage,
                                    onAppLanguageChange = { lang ->
                                        if (lang != appLanguage) {
                                            viewModel.setAppLanguage(lang)
                                            context.findActivity()?.recreate()
                                        }
                                    },
                                    dynamicColor = dynamicColor,
                                    onDynamicColorChange = viewModel::setDynamicColor,
                                    wallpaperBitmap = wallpaperBitmap,
                                    wallpaperConfig = wallpaperConfig,
                                    wallpaperMessage = wallpaperMessage,
                                    onOpenWallpaperEditor = { showWallpaperEditor = true },
                                    blurSupported = WallpaperTuning.blurSupported(),
                                    onWallpaperPicked = viewModel::onWallpaperPicked,
                                    onWallpaperDimPreview = viewModel::previewWallpaperDim,
                                    onWallpaperDimChange = { v -> viewModel.setWallpaperDim(v) },
                                    onWallpaperBlurPreview = viewModel::previewWallpaperBlur,
                                    onWallpaperBlurChange = { v -> viewModel.setWallpaperBlur(v) },
                                    onWallpaperColorScopeChange = { s -> viewModel.setWallpaperColorScope(s) },
                                    onClearWallpaper = viewModel::clearWallpaper,
                                    onConsumeWallpaperMessage = viewModel::consumeWallpaperMessage,
                                    lowThresholdMin = lowThresholdMin,
                                    onLowThresholdChange = viewModel::setLowThresholdMin,
                                    appVersion = appVersion,
                                    onOpenSharePoster = { showSharePoster = true },
                                    onBuildBackupJson = { range -> viewModel.buildBackupJson(appVersion, range) },
                                    onBackupCompatWarning = { viewModel.backupCompatWarning(appVersion) },
                                    onBuildCsvZip = { range -> viewModel.buildCsvZip(appVersion, range) },
                                    recordedDatesByMonth = viewModel.recordedDatesByMonth.value,
                                    onMonthVisible = viewModel::ensureMonthRecordedDates,
                                    onDecodeBackup = { text -> viewModel.decodeBackup(text) },
                                    onRestoreBackup = { file, overwrite, importSettings ->
                                        viewModel.restoreBackup(file, overwrite, importSettings)
                                    },
                                    cloudSummary = buildCloudSummary(
                                        webdavLastAt = syncLastAt,
                                        webdavLastOk = syncLastOk,
                                        webdavLastMessage = syncLastMessage,
                                        googleDriveConnected = googleDriveConnected,
                                        googleDriveLastAt = googleDriveLastAt,
                                        googleDriveLastOk = googleDriveLastOk,
                                        googleDriveLastMessage = googleDriveLastMessage
                                    ),
                                    cloudHealth = computeCloudBackupHealth(
                                        webdavLastAt = syncLastAt,
                                        webdavLastOk = syncLastOk,
                                        googleDriveConnected = googleDriveConnected,
                                        googleDriveLastAt = googleDriveLastAt,
                                        googleDriveLastOk = googleDriveLastOk
                                    ),
                                    onOpenCloudSync = viewModel::openCloudSync,
                                    currentDeviceLabel = deviceNickname.ifBlank {
                                        androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.device_local_short)
                                    },
                                    onOpenDevicePanel = { showDevicePanel = true },
                                    onNotice = viewModel::showNotice,
                                    selectedCategory = settingsCategory,
                                    onSelectCategory = viewModel::openSettingsCategory,
                                    collectionVerdict = collectionVerdict,
                                    diagnosticSnapshot = diagnosticSnapshot,
                                    weeklyReminderEnabled = weeklyReminderEnabled,
                                    onWeeklyReminderChange = viewModel::setWeeklyReminderEnabled,
                                    monthlyReminderEnabled = monthlyReminderEnabled,
                                    onMonthlyReminderChange = viewModel::setMonthlyReminderEnabled,
                                    shizukuAlertEnabled = shizukuAlertEnabled,
                                    onShizukuAlertChange = { enabled ->
                                        viewModel.setShizukuAlertEnabled(enabled)
                                        if (!enabled) {
                                            com.screentrace.app.data.reminder.ShizukuDisconnectAlertNotifier
                                                .cancelNotification(context)
                                        }
                                    },
                                    reminderHour = reminderHour,
                                    reminderMinute = reminderMinute,
                                    onReminderTimeChange = viewModel::setReminderTime,
                                    aiEnabled = aiEnabled,
                                    onAiEnabledChange = viewModel::setAiEnabled,
                                    aiActivePreset = aiActivePreset,
                                    onSelectAiPreset = viewModel::selectAiPreset,
                                    aiProtocol = aiProtocol,
                                    aiBaseUrl = aiBaseUrl,
                                    aiModel = aiModel,
                                    aiCustomInstruction = aiCustomInstruction,
                                    aiIncludeAppNames = aiIncludeAppNames,
                                    onAiIncludeAppNamesChange = viewModel::setAiIncludeAppNames,
                                    aiApiKeySaved = aiApiKeySaved,
                                    aiSavedPresetIds = aiSavedPresetIds,
                                    aiConfigured = aiConfigured,
                                    aiTesting = aiTesting,
                                    aiTestStatus = aiTestStatus,
                                    aiFetchingModels = aiFetchingModels,
                                    aiFetchedModels = aiFetchedModels,
                                    aiFetchModelsError = aiFetchModelsError,
                                    onSaveAiConfig = viewModel::saveAiConfig,
                                    onClearAiApiKey = viewModel::clearAiApiKey,
                                    onTestAiConnection = viewModel::testAiConnection,
                                    onFetchAiModels = viewModel::fetchAiModels,
                                    autoCheckUpdate = autoCheckUpdate,
                                    onAutoCheckUpdateChange = viewModel::setAutoCheckUpdate,
                                    updateStatus = updateStatus,
                                    onCheckForUpdates = { viewModel.checkForUpdatesManual(appVersion) }
                                )
                                is AppPage.CloudSync -> CloudSyncScreen(
                                    webdavUrl = webdavUrl,
                                    webdavUsername = webdavUsername,
                                    webdavRemoteDir = webdavRemoteDir,
                                    passwordSaved = webdavPasswordSaved,
                                    passphraseSaved = webdavPassphraseSaved,
                                    syncFrequency = syncFrequency,
                                    syncWifiOnly = syncWifiOnly,
                                    lastAt = syncLastAt,
                                    lastOk = syncLastOk,
                                    lastMessage = syncLastMessage,
                                    googleDriveClientId = googleDriveClientId,
                                    googleDriveAccountEmail = googleDriveAccountEmail,
                                    googleDriveConnected = googleDriveConnected,
                                    googleDriveAuthBusy = googleDriveAuthBusy,
                                    googleDrivePassphraseSaved = googleDrivePassphraseSaved,
                                    googleDriveFrequency = googleDriveFrequency,
                                    googleDriveWifiOnly = googleDriveWifiOnly,
                                    googleDriveLastAt = googleDriveLastAt,
                                    googleDriveLastOk = googleDriveLastOk,
                                    googleDriveLastMessage = googleDriveLastMessage,
                                    onGoogleDriveClientIdSave = viewModel::setGoogleDriveClientId,
                                    onPrepareGoogleDriveAuth = viewModel::prepareGoogleDriveAuth,
                                    onDisconnectGoogleDrive = viewModel::disconnectGoogleDrive,
                                    onGoogleDrivePassphraseSet = viewModel::setGoogleDrivePassphrase,
                                    onGoogleDriveFrequencyChange = {
                                        viewModel.setSyncFrequency(
                                            com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE,
                                            it
                                        )
                                    },
                                    onGoogleDriveWifiOnlyChange = {
                                        viewModel.setSyncWifiOnly(
                                            com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE,
                                            it
                                        )
                                    },
                                    onTestGoogleDriveConnection = {
                                        viewModel.testCloudConnection(
                                            com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE
                                        )
                                    },
                                    onUploadGoogleDrive = {
                                        viewModel.uploadToCloud(
                                            com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE
                                        )
                                    },
                                    onDownloadGoogleDrive = {
                                        viewModel.downloadFromCloud(
                                            com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE
                                        )
                                    },
                                    onListGoogleDriveDevices = {
                                        viewModel.listCloudDevices(
                                            com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE
                                        )
                                    },
                                    onInspectGoogleDriveDevice = { id ->
                                        viewModel.inspectCloudDevice(
                                            com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE,
                                            id
                                        )
                                    },
                                    onSwitchGoogleDriveDevice = { id ->
                                        viewModel.switchToDevice(
                                            com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE,
                                            id
                                        )
                                    },
                                    onMergeGoogleDriveDevice = { id ->
                                        viewModel.mergeDeviceIntoLocal(
                                            com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE,
                                            id
                                        )
                                    },
                                    appVersion = appVersion,
                                    onConfigChange = viewModel::setWebdavConfig,
                                    onPasswordSet = viewModel::setWebdavPassword,
                                    onPassphraseSet = viewModel::setWebdavPassphrase,
                                    onFrequencyChange = viewModel::setSyncFrequency,
                                    onWifiOnlyChange = viewModel::setSyncWifiOnly,
                                    onTestConnection = { viewModel.testCloudConnection() },
                                    onUpload = { viewModel.uploadToCloud() },
                                    onDownload = { viewModel.downloadFromCloud() },
                                    onRestore = { file, overwrite, importSettings ->
                                        viewModel.restoreBackup(file, overwrite, importSettings)
                                    },
                                    deviceNickname = deviceNickname,
                                    deviceIdShort = deviceIdShort,
                                    onDeviceNicknameChange = { name -> viewModel.setDeviceNickname(name) },
                                    onListDevices = { viewModel.listCloudDevices() },
                                    onInspectDevice = { id -> viewModel.inspectCloudDevice(id) },
                                    // CR-21 ②③：切换设备 / 合并到本机
                                    currentDeviceId = currentDeviceId,
                                    onSwitchDevice = { id -> viewModel.switchToDevice(id) },
                                    onMergeDevice = { id -> viewModel.mergeDeviceIntoLocal(id) },
                                    onNotice = viewModel::showNotice
                                )
                                is AppPage.AppCategories -> AppCategoryScreen(
                                    state = appCategories,
                                    customCategories = customCategories,
                                    onSetCategory = viewModel::setAppCategory,
                                    onSetCustomCategory = viewModel::setAppCustomCategory,
                                    onAddCustomCategory = viewModel::addCustomCategory,
                                    onRenameCustomCategory = viewModel::renameCustomCategory,
                                    onDeleteCustomCategory = viewModel::deleteCustomCategory,
                                    onRetry = viewModel::loadAppCategories
                                )
                                is AppPage.ExcludedApps -> ExcludedAppsScreen(
                                    state = appCategories,
                                    excludedPackages = excludedPackages,
                                    onToggleExcluded = viewModel::setPackageExcluded,
                                    onOpenAppDetail = viewModel::openAppDetail,
                                    onRetry = viewModel::loadAppCategories
                                )
                                is AppPage.AppDetail -> AppDetailScreen(
                                    state = appDetailState,
                                    days = appDetailDays,
                                    customCategories = customCategories,
                                    onDaysChange = viewModel::setAppDetailDays,
                                    onSetCategory = viewModel::setAppCategory,
                                    onSetCustomCategory = viewModel::setAppCustomCategory,
                                    onSetExcluded = viewModel::setPackageExcluded,
                                    onRetry = { viewModel.loadAppDetail(detail.pkg, appDetailDays) },
                                    anchorDate = detail.anchorDate
                                )
                                is AppPage.UnlockDetail -> UnlockDetailScreen(
                                    state = unlockDetail,
                                    onRetry = viewModel::reload
                                )
                                is AppPage.Period -> PeriodScreen(
                                    state = periodState,
                                    onTypeChange = viewModel::setPeriodType,
                                    onOpenAllApps = viewModel::openRankingFor,
                                    onRetry = viewModel::reload,
                                    resetKey = page,
                                    onAskAssistant = viewModel::openAssistantWithPeriod
                                )
                                else -> NotificationDetailScreen(
                                    state = notificationDetail,
                                    onRetry = viewModel::reload
                                )
                            }
                        }
                        }
                    }
                    }
                }
            }

            // ---- 全局提示条：CR-30 阶段 D 单槽优先级替换（ERROR > INFO > SUCCESS），绝不叠放 ----
            val suppressPullErrorBanner = (com.screentrace.app.BuildConfig.DEBUG && debugHideBannerForMock) ||
                (isRootPage(page) &&
                    collectionVerdict?.showOnMainScreen == true &&
                    collectionVerdict?.state == com.screentrace.app.data.pull.DataCollectionState.FAILED)
            val retryLabel = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.action_retry)
            val localizedPullErr = pullError?.let { localizedPullError(it) }
            val localizedNotice = notice?.let { localizedNoticeText(it) }
            val localizedTransient = transientNotice?.let {
                it.copy(text = localizedNoticeText(it.text))
            }
            val activeFeedback = resolveActiveFeedback(
                pullError = if (suppressPullErrorBanner) null else localizedPullErr,
                persistentNotice = localizedNotice,
                transientNotice = localizedTransient,
                retryActionText = retryLabel
            )
            // U-04：需行动/错误提示贴合状态栏安全区上方悬浮，绝不压住首页/详情页第一张大数字卡
            val topFeedback = activeFeedback?.takeIf { it.channel != FeedbackChannel.TRANSIENT }
            var lastTopFeedback by remember { mutableStateOf(topFeedback) }
            if (topFeedback != null) lastTopFeedback = topFeedback
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = 600.dp)
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(top = 8.dp)
            ) {
                AnimatedVisibility(
                    visible = topFeedback != null,
                    enter = expandVertically(tween(160)) + fadeIn(tween(160)),
                    exit = shrinkVertically(tween(200)) + fadeOut(tween(200))
                ) {
                    lastTopFeedback?.let { fb ->
                        when (fb.channel) {
                            FeedbackChannel.PULL_ERROR -> NoticeBar(
                                text = fb.text,
                                isError = true,
                                onDismiss = viewModel::dismissPullError,
                                actionText = fb.actionText,
                                onAction = viewModel::retryPull
                            )
                            FeedbackChannel.PERSISTENT -> NoticeBar(
                                text = fb.text,
                                isError = false,
                                onDismiss = viewModel::consumeNotice
                            )
                            FeedbackChannel.TRANSIENT -> Unit
                        }
                    }
                }
            }

            // ---- U-01：仅主页面展示悬浮底栏，二级/三级页隐藏避免层级割裂与底部遮挡 ----
            val showNavBar = detailPage == null
            AnimatedVisibility(
                visible = showNavBar,
                enter = if (reduceMotion) EnterTransition.None
                else fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
                exit = if (reduceMotion) ExitTransition.None
                else fadeOut(tween(140)) + slideOutVertically(tween(180)) { it / 2 },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    // 全面屏手势条会压住悬浮导航：垫起 navigationBars 高度，
                    // 再留 20dp 视觉间距（§5.2）
                    .navigationBarsPadding()
                    .padding(bottom = 20.dp)
            ) {
                FreshNavBar(
                    items = listOf(
                        NavItem(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.nav_today), NavIconKind.TODAY),
                        NavItem(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.nav_stats), NavIconKind.STATS),
                        NavItem(androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.nav_calendar), NavIconKind.CALENDAR)
                    ),
                    selectedIndex = MAIN_PAGES.indexOf(mainPage).coerceAtLeast(0),
                    onSelect = { index ->
                        // CR-17 ② + CR-22 ① + OBS-2：点 tab 只滚 Pager，不直接写路由；
                        // 统一由 TabRouteCoordinator 管理守卫、代际、取消补偿与路由唯一写入口。
                        val seq = com.screentrace.app.uikit.PerfProbe.nextSeq()
                        com.screentrace.app.uikit.PerfProbe.a5("tabClick", index, seq)
                        tabScope.launch {
                            routeCoordinator.runProgrammaticScroll(
                                target = index,
                                reduceMotion = reduceMotion,
                                seq = seq
                            )
                        }
                    },
                    progress = navProgress
                )
            }

            // 批 14c：缓存最近一次短时提示，确保 AnimatedVisibility 退场淡出滑下而不是瞬间闪没
            val bottomFeedback = activeFeedback?.takeIf { it.channel == FeedbackChannel.TRANSIENT }
            var lastBottomFeedback by remember { mutableStateOf(bottomFeedback) }
            if (bottomFeedback != null) lastBottomFeedback = bottomFeedback
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = 600.dp)
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = if (showNavBar) 88.dp else 24.dp)
            ) {
                AnimatedVisibility(
                    visible = bottomFeedback != null,
                    enter = fadeIn(tween(180)) +
                        androidx.compose.animation.slideInVertically(tween(200)) { it / 2 },
                    exit = fadeOut(tween(240)) +
                        androidx.compose.animation.slideOutVertically(tween(240)) { it / 2 }
                ) {
                    lastBottomFeedback?.let { fb ->
                        val resolvedText = fb.messageRes?.let {
                            androidx.compose.ui.res.stringResource(it)
                        } ?: fb.text
                        NoticeBar(
                            text = resolvedText,
                            isError = false,
                            onDismiss = viewModel::consumeTransient
                        )
                    }
                }
            }

            // ---- §5.2 CR-20 ①：设备列表面板浮层（最上层，盖住导航胶囊与提示条）----
            var devicePanelBackend by rememberSaveable {
                mutableStateOf("")
            }
            val defaultPanelBackend =
                if (googleDriveConnected && webdavUsername.isBlank() && !webdavPasswordSaved) {
                    com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE
                } else {
                    com.screentrace.app.data.sync.SyncBackend.WEBDAV
                }
            val activePanelBackend =
                if (googleDriveConnected) {
                    com.screentrace.app.data.sync.SyncBackend.entries
                        .firstOrNull { it.name == devicePanelBackend }
                        ?: defaultPanelBackend
                } else {
                    com.screentrace.app.data.sync.SyncBackend.WEBDAV
                }
            DevicePanelOverlay(
                visible = showDevicePanel,
                headerBottomPx = headerBottomPx,
                reduceMotion = reduceMotion,
                onDismiss = { showDevicePanel = false },
                googleDriveConnected = googleDriveConnected,
                selectedBackend = activePanelBackend,
                onSelectBackend = { devicePanelBackend = it.name },
                onListDevices = { viewModel.listCloudDevices(activePanelBackend, forceRefresh = false) },
                onRefreshDevices = { viewModel.listCloudDevices(activePanelBackend, forceRefresh = true) },
                onInspectDevice = { id -> viewModel.inspectCloudDevice(activePanelBackend, id) },
                // CR-21 ②③：切换设备 / 合并到本机（与云同步页同一套逻辑）
                currentDeviceId = currentDeviceId,
                onSwitchDevice = { id -> viewModel.switchToDevice(activePanelBackend, id) },
                onMergeDevice = { id -> viewModel.mergeDeviceIntoLocal(activePanelBackend, id) }
            )

            // ---- 14a 余项（v4）：分享长图实时预览页（全屏，盖住底栏，带柔和滑入/淡出过渡消除硬切闪烁）----
            AnimatedVisibility(
                visible = showSharePoster,
                enter = if (reduceMotion) androidx.compose.animation.EnterTransition.None
                else androidx.compose.animation.slideInVertically(tween(240)) { it / 8 } + fadeIn(tween(180)),
                exit = if (reduceMotion) androidx.compose.animation.ExitTransition.None
                else androidx.compose.animation.slideOutVertically(tween(180)) { it / 10 } + fadeOut(tween(140))
            ) {
                SharePosterScreen(
                    loadPosterData = { range ->
                        viewModel.buildPngPosterData(range, appVersion)
                    },
                    onDismiss = { showSharePoster = false },
                    onNotice = viewModel::showNotice
                )
            }

            // ---- §5.4 CR-19 ②：壁纸裁切编辑（支持选新图先裁切再应用，或调整现有壁纸裁切）----
            val pendingPick = viewModel.pendingWallpaperPick.value
            if (pendingPick != null) {
                WallpaperEditorScreen(
                    bitmap = pendingPick.preview,
                    initialScale = 1f,
                    initialOffsetX = 0f,
                    initialOffsetY = 0f,
                    onApply = { zoom, tx, ty ->
                        tabScope.launch { viewModel.confirmPendingWallpaper(zoom, tx, ty) }
                    },
                    onReset = {
                        tabScope.launch { viewModel.confirmPendingWallpaper(1f, 0f, 0f) }
                    },
                    onDismiss = { viewModel.cancelPendingWallpaper() }
                )
            } else if (showWallpaperEditor && wallpaperState != null) {
                WallpaperEditorScreen(
                    bitmap = wallpaperState.bitmap,
                    initialScale = wallpaperConfig.cropScale,
                    initialOffsetX = wallpaperConfig.cropOffsetX,
                    initialOffsetY = wallpaperConfig.cropOffsetY,
                    onApply = { zoom, tx, ty ->
                        tabScope.launch { viewModel.setWallpaperCrop(zoom, tx, ty) }
                        showWallpaperEditor = false
                    },
                    onReset = {
                        tabScope.launch { viewModel.resetWallpaperCrop() }
                        showWallpaperEditor = false
                    },
                    onDismiss = { showWallpaperEditor = false }
                )
            }
        }

        availableUpdate?.let { release ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = viewModel::dismissAvailableUpdate,
                containerColor = palette.panelSurface,
                title = {
                    Text(
                        text = androidx.compose.ui.res.stringResource(
                            com.screentrace.app.R.string.update_dialog_title,
                            release.tagName
                        ),
                        style = com.screentrace.app.theme.FreshType.sectionTitle,
                        color = palette.onSurface
                    )
                },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = release.releaseNotes.ifBlank {
                                androidx.compose.ui.res.stringResource(
                                    com.screentrace.app.R.string.update_dialog_no_notes
                                )
                            },
                            style = com.screentrace.app.theme.FreshType.bodySmall,
                            color = palette.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            runCatching {
                                val intent = android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(release.downloadUrl)
                                ).apply {
                                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            }
                            viewModel.dismissAvailableUpdate()
                        }
                    ) {
                        Text(
                            text = androidx.compose.ui.res.stringResource(
                                com.screentrace.app.R.string.update_dialog_download
                            ),
                            color = palette.primary
                        )
                    }
                },
                dismissButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        androidx.compose.material3.TextButton(onClick = viewModel::ignoreAvailableUpdate) {
                            Text(
                                text = androidx.compose.ui.res.stringResource(
                                    com.screentrace.app.R.string.update_dialog_ignore
                                ),
                                color = palette.onSurfaceVariant
                            )
                        }
                        androidx.compose.material3.TextButton(onClick = viewModel::dismissAvailableUpdate) {
                            Text(
                                text = androidx.compose.ui.res.stringResource(
                                    com.screentrace.app.R.string.update_dialog_later
                                ),
                                color = palette.onSurfaceVariant
                            )
                        }
                    }
                }
            )
        }

        if (showDateSheet) {
            DateSheet(
                // 二级页弹层显示的是「进入它的主页面」那份状态，applySelection 同口径写回；
                // CR-16 起 mode 也由同一条 returnTo 判据得出（今日→DAY / 统计→RANGE），
                // 弹层可以给出的选项与写回目标永远同量纲。
                current = activeSelection,
                mode = DateSheetMode.valueOf(dateSheetMode),
                loadRecordedDates = { viewModel.loadRecordedDates(it) },
                onApply = {
                    viewModel.applySelection(it)
                    showDateSheet = false
                },
                onDismiss = { showDateSheet = false }
            )
        }
        if (showStyleSheet) {
            val wallpaperDriven = com.screentrace.app.theme.WallpaperPalette.isWallpaperDrivenTheme(
                wallpaperEnabled = wallpaperConfig.enabled,
                scope = wallpaperConfig.colorScope
            )
            StyleSheet(
                current = variant,
                customSeedActive = customThemeSeed != null,
                wallpaperEnabled = wallpaperConfig.enabled,
                wallpaperDrivenTheme = wallpaperDriven,
                dynamicColorActive = dynamicColor && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S,
                onSelect = { selected ->
                    viewModel.selectThemePreset(selected)
                },
                onSelectWallpaperTheme = {
                    viewModel.selectWallpaperFullTheme()
                },
                onDismiss = { showStyleSheet = false }
            )
        }
        if (showCustomThemeSheet) {
            ThemeSeedSheet(
                currentSeed = customThemeSeed,
                onApply = { argb ->
                    viewModel.applyCustomThemeSeed(argb)
                    showCustomThemeSheet = false
                },
                onReset = {
                    viewModel.setCustomThemeSeed(null)
                    showCustomThemeSheet = false
                },
                onDismiss = { showCustomThemeSheet = false }
            )
        }
    }
    }
}

/** 主页面标题：与底部导航一一对应。 */
@Composable
private fun titleOf(mainPage: AppPage): String = when (mainPage) {
    AppPage.Stats -> androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.nav_stats)
    AppPage.Calendar -> androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.nav_calendar)
    else -> androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.nav_today)
}

@Composable
private fun localizedSelectionSubtitle(selection: DateSelection): String = when (selection) {
    is DateSelection.Day ->
        if (selection.date == LocalDate.now()) {
            androidx.compose.ui.res.stringResource(
                com.screentrace.app.R.string.subtitle_today_with_date,
                localizedMonthDay(selection.date)
            )
        } else {
            localizedMonthDay(selection.date)
        }
    is DateSelection.Range ->
        "${localizedMonthDay(selection.start)} – ${localizedMonthDay(selection.end)}"
}

/** 二级页（覆盖层）：需要自己的顶部栏与返回。返回 null 表示当前在主页面层。 */
private fun detailOf(page: AppPage): AppPage? = when (page) {
    is AppPage.Ranking -> page
    is AppPage.Settings -> page
    is AppPage.UnlockDetail -> page
    is AppPage.NotificationDetail -> page
    is AppPage.Period -> page
    is AppPage.Assistant -> page
    is AppPage.AppCategories -> page
    is AppPage.CloudSync -> page
    is AppPage.AppDetail -> page
    is AppPage.ExcludedApps -> page
    AppPage.Today, AppPage.Stats, AppPage.Calendar -> null
}

/**
 * 日历 tab 专属副标题：CR-15 评审 P2-3。`null` = 加载中 / 无数据，用「全量历史」
 * 占位而不是回落到 `selectionSubtitle(todaySelection)`（那样会在一个不参与筛选的
 * 页面上显示「今天 · X月X日」）。
 */
internal fun calendarSubtitle(recordedDays: Int?): String =
    recordedDays?.let { "已记录 $it 天" } ?: "全量历史"

/** §5.2 AppHeader 副标题：今天 / 指定单日 / 区间。 */
private fun selectionSubtitle(selection: DateSelection): String = when (selection) {
    is DateSelection.Day ->
        if (selection.date == LocalDate.now()) "今天 · ${selection.date.format(DAY_FORMAT)}"
        else selection.date.format(DAY_FORMAT)
    is DateSelection.Range ->
        "${selection.start.format(DAY_FORMAT)} – ${selection.end.format(DAY_FORMAT)}"
}

/** 三个主页面（底部导航所在层）。其余都是二级页，需要拦截系统返回。 */
private fun isRootPage(page: AppPage): Boolean =
    page === AppPage.Today || page === AppPage.Stats || page === AppPage.Calendar

/** §5.6「完全无记录」提示条 / §5.8 拉取内联错误：内联展示、可关闭，不用 Toast（§5.5）。 */
@Composable
private fun NoticeBar(
    text: String,
    /** 操作反馈为中性样式，只有错误用红色（真机反馈：成功提示红得像报错）。 */
    isError: Boolean = true,
    onDismiss: () -> Unit,
    actionText: String? = null,
    onAction: (() -> Unit)? = null
) {
    val palette = LocalFreshPalette.current
    val dismissCd = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.notice_dismiss_cd)
    val actionCd = actionText?.let {
        androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.notice_action_cd, it, text)
    }
    Surface(
        shape = CircleShape,
        color = palette.panelSurface,
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = text,
                style = FreshType.label,
                // 真机反馈：操作反馈（成功/提示）不应用错误红——红色只留给真错误
                color = if (isError) palette.error else palette.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (actionText != null && onAction != null) {
                Text(
                    text = actionText,
                    style = FreshType.label,
                    color = palette.primary,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(onClick = onAction)
                        .semantics {
                            contentDescription = actionCd ?: actionText
                            role = Role.Button
                        }
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                )
            }
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .semantics {
                        contentDescription = dismissCd
                        role = Role.Button
                    }
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    tint = palette.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/** §5.8「拉取中」：一行中性提示，不用遮罩（拉取期间不许锁死界面）。 */
@Composable
private fun PullingBar() {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            // CR-20 ③：提示条叠在内容之上，底色保持不透明
            .background(palette.panelSurface)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "正在拉取使用记录…",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }
}

/**
 * §5.2 CR-20 ①：顶栏「切换设备」点开的**设备列表面板浮层**。
 *
 * 作为最上层浮层渲染：全屏透明点击层负责「点外部收起」，面板右对齐贴在
 * [headerBottomPx]（AppHeader 底边窗口坐标）下方 4dp，不推挤任何内容。
 *
 * **不下发 `LocalContainerTransformState`**：批 D 时期面板内按钮要登记容器变换起点，
 * CR-20 把动作拆回顶栏后不再需要——面板里的控件不得被记成转场起点。
 *
 * `headerBottomPx == 0f`（首帧尚未布局）时不画面板，避免闪到屏幕顶部。
 */
@Composable
private fun DevicePanelOverlay(
    visible: Boolean,
    headerBottomPx: Float,
    reduceMotion: Boolean,
    onDismiss: () -> Unit,
    googleDriveConnected: Boolean,
    selectedBackend: com.screentrace.app.data.sync.SyncBackend,
    onSelectBackend: (com.screentrace.app.data.sync.SyncBackend) -> Unit,
    onListDevices: suspend () -> SyncManager.DevicesResult,
    onRefreshDevices: suspend () -> SyncManager.DevicesResult,
    onInspectDevice: suspend (String) -> SyncManager.DownloadedBackup,
    // CR-21 ②③
    currentDeviceId: String,
    onSwitchDevice: suspend (String) -> String,
    onMergeDevice: suspend (String) -> String
) {
    com.screentrace.app.uikit.PerfProbe.tick("Compose/DPO")
    Box(Modifier.fillMaxSize()) {
        // 点外部收起：不加 ripple，避免整屏出现按压水波；透明层无动画，随 visible 立即出现/消失
        if (visible) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = onDismiss
                    )
            )
        }
        // CR-19 ①：面板纵向展开 + 淡入（负责人反馈纯淡入太快「看不到过渡」）。
        // 展开动画只作用在面板自身；收起动画期间点击层已移除，不再拦截点击。
        val density = LocalDensity.current
        val panelTopPx = if (headerBottomPx > 0f) {
            (headerBottomPx - with(density) { 4.dp.toPx() }).toInt()
        } else {
            with(density) { 88.dp.toPx() }.toInt()
        }
        AnimatedVisibility(
            visible = visible,
            enter = if (reduceMotion) EnterTransition.None
            else expandVertically(tween(200), expandFrom = Alignment.Top) + fadeIn(tween(200)),
            exit = if (reduceMotion) ExitTransition.None
            else shrinkVertically(tween(160), shrinkTowards = Alignment.Top) + fadeOut(tween(120)),
            modifier = Modifier.align(Alignment.TopEnd)
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(0, panelTopPx) }
                    .padding(horizontal = 20.dp)
            ) {
                DevicePanel(
                    onClose = onDismiss,
                    onListDevices = onListDevices,
                    onRefreshDevices = onRefreshDevices,
                    onInspectDevice = onInspectDevice,
                    currentDeviceId = currentDeviceId,
                    onSwitchDevice = onSwitchDevice,
                    onMergeDevice = onMergeDevice,
                    googleDriveConnected = googleDriveConnected,
                    selectedBackend = selectedBackend,
                    onSelectBackend = onSelectBackend
                )
            }
        }
    }
}

internal fun computeCloudBackupHealth(
    webdavLastAt: Long?,
    webdavLastOk: Boolean?,
    googleDriveConnected: Boolean,
    googleDriveLastAt: Long?,
    googleDriveLastOk: Boolean?
): CloudBackupHealth {
    val anyFailed = (webdavLastAt != null && webdavLastOk == false) ||
        (googleDriveLastAt != null && googleDriveLastOk == false)
    val anySynced = (webdavLastAt != null && webdavLastOk == true) ||
        (googleDriveLastAt != null && googleDriveLastOk == true) ||
        googleDriveConnected
    return when {
        anyFailed -> CloudBackupHealth.NEEDS_ATTENTION
        anySynced -> CloudBackupHealth.SYNCED
        else -> CloudBackupHealth.LOCAL_ONLY
    }
}

@Composable
private fun buildCloudSummary(
    webdavLastAt: Long?,
    webdavLastOk: Boolean?,
    webdavLastMessage: String,
    googleDriveConnected: Boolean,
    googleDriveLastAt: Long?,
    googleDriveLastOk: Boolean?,
    googleDriveLastMessage: String
): String {
    val connectedLabel = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.cloud_status_connected)
    val disconnectedLabel = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.cloud_status_disconnected)
    val unconfiguredLabel = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.cloud_status_unconfigured)
    val parts = mutableListOf<String>()
    if (webdavLastAt != null) {
        val st = localizedSyncMessage(webdavLastMessage, webdavLastOk)
        parts += "WebDAV: $st"
    }
    if (googleDriveConnected || googleDriveLastAt != null) {
        val st = when {
            googleDriveLastAt != null ->
                localizedSyncMessage(googleDriveLastMessage, googleDriveLastOk)
            googleDriveConnected -> connectedLabel
            else -> disconnectedLabel
        }
        parts += "Google Drive: $st"
    }
    return if (parts.isEmpty()) unconfiguredLabel else parts.joinToString(" · ")
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** 二级页层级深度：用于二级页互切（如 全部应用→应用详情、设置→应用分类/统计排除）判定推入还是返回方向。 */
private fun secondaryPageDepth(page: AppPage): Int = when (page) {
    is AppPage.AppDetail -> 4
    is AppPage.AppCategories, is AppPage.ExcludedApps, is AppPage.CloudSync -> 3
    is AppPage.Settings -> if (page.returnTo is AppPage.Assistant) 3 else 1
    is AppPage.Assistant -> if (page.returnTo is AppPage.Period) 2 else 1
    else -> 1
}
