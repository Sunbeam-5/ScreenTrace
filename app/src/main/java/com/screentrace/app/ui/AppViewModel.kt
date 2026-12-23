package com.screentrace.app.ui

import android.net.Uri
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppCategoryRow
import com.screentrace.app.contract.AppDetailData
import com.screentrace.app.contract.CalendarLevel
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.DEFAULT_LOW_THRESHOLD_MIN
import com.screentrace.app.contract.EmptyUsageRepository
import com.screentrace.app.contract.MetricDetail
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.contract.QualifiedHourlyDistribution
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.data.backup.BackupCodec
import com.screentrace.app.data.backup.BackupFile
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.export.PngExportRange
import com.screentrace.app.data.export.PngPosterData
import com.screentrace.app.data.prefs.DeviceIds
import com.screentrace.app.data.prefs.PullFrequency
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.prefs.SyncFrequency
import com.screentrace.app.data.prefs.ThemeMode
import com.screentrace.app.data.pull.DataCollectionVerdict
import com.screentrace.app.data.pull.HistoryCoverage
import com.screentrace.app.data.pull.ProviderStatus
import com.screentrace.app.data.pull.PullChannel
import com.screentrace.app.data.pull.PullCoordinator
import com.screentrace.app.data.pull.PullDiagnosticSnapshot
import com.screentrace.app.data.reminder.ReminderConfig
import com.screentrace.app.data.sync.DeviceOperations
import com.screentrace.app.data.sync.SyncBackend
import com.screentrace.app.data.sync.SyncCredentials
import com.screentrace.app.data.sync.SyncManager
import com.screentrace.app.data.sync.SyncResult
import com.screentrace.app.data.wallpaper.WallpaperAnalysis
import com.screentrace.app.data.wallpaper.WallpaperColorScope
import com.screentrace.app.data.wallpaper.WallpaperConfig
import com.screentrace.app.data.wallpaper.WallpaperStore
import com.screentrace.app.theme.ThemeVariant
import com.screentrace.app.uikit.AppBreakdownMath
import com.screentrace.app.uikit.PerfProbe
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * §6 单向数据流：Repository -> ViewModel -> UiState -> Compose。
 * 四页共享同一 DateSelection（§5.6）：冷启动默认**近 7 天**（批 6g 真机反馈 #6）、
 * 切页/进排行/旋转保持、清除筛选恢复今天；「完全无记录」不应用新筛选、保留原视图并提示。
 *
 * TD-05：壁纸 / 提醒 / 备份云同步 / 分类排除 / 拉取诊断 / 海报组装已拆分为独立 `internal` 协作者，
 * 本类仅保留对外契约、导航路由、日期筛选与主数据流加载。
 */
class AppViewModel(
    private val repository: UsageRepository = EmptyUsageRepository(),
    /** 批 6b：真实拉取通道；为空时（预览/单测）不做任何拉取。 */
    private val pulls: PullCoordinator? = null,
    /** 批 6b：主题/目标持久化；为空时退回内存态。 */
    private val settings: SettingsStore? = null,
    /**
     * 批 7：拉取频率改动后立即重排 WorkManager（ViewModel 拿不到 Context，
     * 由 AppNav 用 LocalContext 注入；预览/单测不传，只改内存态）。
     */
    private val onPullFrequencyChanged: ((PullFrequency) -> Unit)? = null,
    /** 批 8：本地备份导出 / 恢复。 */
    private val backups: BackupRepository? = null,
    /** 批 8b：云同步编排（WebDAV）。 */
    private val sync: SyncManager? = null,
    /** CR-21 ②③：切换设备 / 跨设备合并的编排（两处 UI 入口共用同一份逻辑）。 */
    private val deviceOperations: DeviceOperations? = null,
    /** 批 8b：机密凭据（WebDAV 授权密码等，EncryptedSharedPreferences）。 */
    private val syncCredentials: SyncCredentials? = null,
    /** §5.4 批 E：壁纸文件读写；单测/预览不传，只走内存态。 */
    private val wallpaperStore: WallpaperStore? = null,
    /** CR-30 §7-30：周期总结提醒开关改动后同步 WorkManager 非精确调度。 */
    private val onReminderConfigChanged: ((ReminderConfig) -> Unit)? = null,
    /** 跨日自动推进与测试注入用日期时钟，默认系统本地自然日。 */
    private val todayProvider: () -> LocalDate = LocalDate::now,
    /** 批 12（§5.12）：每日目标或主题变更后刷新桌面小组件；单测/预览不传。 */
    private val onWidgetRefresh: (() -> Unit)? = null,
    /** Phase 5（A3 / P1-2）：应用内语言变更后同步写镜像并刷新小组件（绝不捕获 Activity）；单测/预览不传。 */
    private val onLanguageChanged: ((com.screentrace.app.data.prefs.AppLanguage) -> Unit)? = null,
    /** Phase 5（P2-2）：冷启动初始语言，与 attachBaseContext 读取的同步镜像保持首帧一致。 */
    initialLanguage: com.screentrace.app.data.prefs.AppLanguage = com.screentrace.app.data.prefs.AppLanguage.SYSTEM,
    /** 批 9 / 14f 收口（P2-1）：本地备份解密口令提供方，默认读取 syncCredentials，单测可注入。 */
    private val backupPassphrase: () -> String? = { syncCredentials?.encryptionPassphrase },
    /** Phase 1B / P1-1：按后端类型路由的多云同步管理器映射；默认由单一 [sync] 推导以保持向后兼容。 */
    private val syncManagers: Map<SyncBackend, SyncManager> =
        sync?.let { mapOf(SyncBackend.WEBDAV to it) } ?: emptyMap(),
    /** Phase 4：按后端隔离的设备切换与合并编排映射；默认由单一 [deviceOperations] 推导保持向后兼容。 */
    private val deviceOperationsMap: Map<SyncBackend, DeviceOperations> =
        deviceOperations?.let { mapOf(SyncBackend.WEBDAV to it) } ?: emptyMap(),
    /** Phase 4（批 8b-2）：Google Drive OAuth 令牌管理器（单测可不传）。 */
    private val googleDriveTokenManager: com.screentrace.app.data.sync.GoogleDriveTokenManager? = null,
    /** Phase 2（P1-3）：冷启动数据库维护协调器；当维护实际改写库数据时自动刷新界面。 */
    private val startupMaintenance: com.screentrace.app.data.StartupMaintenance? = null,
    /** 批 14b（§5.11）：AI API Key 凭据与多协议接口适配器（单测可注入假实现）。 */
    private val aiKeyStore: com.screentrace.app.data.ai.AiKeyStore? = null,
    private val aiProvider: com.screentrace.app.data.ai.AiProvider? = null,
    private val aiSummaryStore: com.screentrace.app.data.ai.AiSummaryStore? = null
) : ViewModel() {

    data class PendingWallpaperPick(
        val rawBitmap: android.graphics.Bitmap,
        val preview: ImageBitmap,
        val analysis: WallpaperAnalysis
    )

    private val resolvedSyncManagers: Map<SyncBackend, SyncManager> =
        if (sync != null && SyncBackend.WEBDAV !in syncManagers) {
            syncManagers + (SyncBackend.WEBDAV to sync)
        } else {
            syncManagers
        }

    private val resolvedDeviceOperationsMap: Map<SyncBackend, DeviceOperations> =
        if (deviceOperations != null && SyncBackend.WEBDAV !in deviceOperationsMap) {
            deviceOperationsMap + (SyncBackend.WEBDAV to deviceOperations)
        } else {
            deviceOperationsMap
        }

    private var lastObservedToday: LocalDate = todayProvider()

    // ---- 日期筛选（§5.6 / CR-15 B：两份互相独立的状态）----
    private val _todaySelection = mutableStateOf<DateSelection>(DateSelection.today(lastObservedToday))
    val todaySelection: State<DateSelection> = _todaySelection
    private val _statsSelection = mutableStateOf<DateSelection>(DateSelection.lastDays(7, lastObservedToday))
    val statsSelection: State<DateSelection> = _statsSelection

    /** 按归属取状态；null（日历 tab / 无日期入口页）回落到今日状态，仅供 UI 取值。 */
    fun selectionFor(scope: DateScope?): DateSelection = when (scope) {
        DateScope.STATS -> _statsSelection.value
        else -> _todaySelection.value
    }

    /** 当前页面（含二级页 `returnTo`）归属的状态：副标题、弹层、报告统一从这里取。 */
    fun currentSelection(): DateSelection = selectionFor(dateScopeFor(_page.value))

    private val _page = mutableStateOf<AppPage>(AppPage.Today)
    val page: State<AppPage> = _page

    /** CR-30 §7-64：设置页当前选中的三级分类；null 表示停留在设置分类首页。 */
    private val _settingsCategory = mutableStateOf<SettingsCategory?>(null)
    val settingsCategory: State<SettingsCategory?> = _settingsCategory

    private val _notice = mutableStateOf<String?>(null)
    val notice: State<String?> = _notice

    // CR-17：与常驻 `_notice` 并列的短时通道，2.5s 后由 UI 调用 consumeTransient 清空
    private val _transientNotice = mutableStateOf<TransientNotice?>(null)
    val transientNotice: State<TransientNotice?> = _transientNotice
    private var transientSeq = 0

    private val _todayState = mutableStateOf(LoadState<TodayData>(loading = true))
    val todayState: State<LoadState<TodayData>> = _todayState

    private val _statsState = mutableStateOf(LoadState<StatsData>(loading = true))
    val statsState: State<LoadState<StatsData>> = _statsState

    private val _calendarState = mutableStateOf(LoadState<CalendarData>(loading = true))
    val calendarState: State<LoadState<CalendarData>> = _calendarState

    private val _rankingState = mutableStateOf(LoadState<RankingData>(loading = true))
    val rankingState: State<LoadState<RankingData>> = _rankingState

    /**
     * 排行页的口径覆盖（§7-26）：null = 跟随今日页的单日口径；
     * 非 null = 从周期总结进来，按该周期统计（副标题由 `RankingData.summary.selection` 决定）。
     */
    private var rankingScope: DateSelection? = null

    /** §5.11 周期总结：当前选中的周期类型（页内 SegmentedControl 切换）。 */
    private val _periodType = mutableStateOf(PeriodType.WEEK)
    val periodType: State<PeriodType> = _periodType

    private val _periodState = mutableStateOf<LoadState<PeriodSummary>>(LoadState(loading = true))
    val periodState: State<LoadState<PeriodSummary>> = _periodState

    /**
     * CR-01 详情页数据（批 6d）：与今日页双卡、图表、数据表**同源于同一 `metricDetail`
     * 查询结果**（§7-16「三处数字必须一致」）。
     */
    private val _unlockDetail = mutableStateOf(LoadState<MetricDetail>(loading = true))
    val unlockDetail: State<LoadState<MetricDetail>> = _unlockDetail

    private val _notificationDetail = mutableStateOf(LoadState<MetricDetail>(loading = true))
    val notificationDetail: State<LoadState<MetricDetail>> = _notificationDetail

    /** 日历月视图当前月份（锚点 = 区间结束日所在月，可前后翻月，§5.7）。 */
    private val _calendarMonth = mutableStateOf(YearMonth.from(lastObservedToday))
    val calendarMonth: State<YearMonth> = _calendarMonth

    private val _monthLevelsState = mutableStateOf(LoadState<List<CalendarLevel>>(loading = true))
    val monthLevelsState: State<LoadState<List<CalendarLevel>>> = _monthLevelsState

    private val _themeVariant = mutableStateOf(ThemeVariant.MINT)
    val themeVariant: State<ThemeVariant> = _themeVariant

    private val initialAppLanguage = initialLanguage
    private val _appLanguage = mutableStateOf(initialLanguage)
    val appLanguage: State<com.screentrace.app.data.prefs.AppLanguage> = _appLanguage
    private var languageExplicitlySet = false

    private val _themeMode = mutableStateOf(ThemeMode.SYSTEM)
    val themeMode: State<ThemeMode> = _themeMode

    private val _darkTheme = mutableStateOf(false)
    val darkTheme: State<Boolean> = _darkTheme

    private val _dynamicColor = mutableStateOf(false)
    val dynamicColor: State<Boolean> = _dynamicColor

    /** §5.4 CR-04：自定义主题种子色（ARGB）。null = 走九套预设。 */
    private val _customThemeSeed = mutableStateOf<Long?>(null)
    val customThemeSeed: State<Long?> = _customThemeSeed

    /** 每日目标（分钟）。批 7 设置页可改、批 6a DataStore 持久化；此处为设置默认值。 */
    private val _dailyGoalMin = mutableStateOf(DEFAULT_GOAL_MIN)
    val dailyGoalMin: State<Int> = _dailyGoalMin

    /** 日历页「低于 x 小时」阈值（分钟），默认 2 小时，可在设置页改。 */
    private val _lowThresholdMin = mutableStateOf(DEFAULT_LOW_THRESHOLD_MIN)
    val lowThresholdMin: State<Int> = _lowThresholdMin

    /** 后台拉取频率（§5.8「目标与同步」）。 */
    private val _pullFrequency = mutableStateOf(PullFrequency.DAILY)
    val pullFrequency: State<PullFrequency> = _pullFrequency

    /**
     * §5.8 首启向导是否已完成。`null` = 还没从 DataStore 读出来——
     * 这一帧既不画向导也不画主界面（铺一层底色），否则冷启动会先闪一下主界面再被向导盖住。
     */
    private val _onboardingDone = mutableStateOf<Boolean?>(null)
    val onboardingDone: State<Boolean?> = _onboardingDone

    // F-02：轻量 GitHub Releases 检查更新状态（默认关闭自动检查）
    enum class UpdateUiStatus { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, ERROR }

    private val _autoCheckUpdate = mutableStateOf(false)
    val autoCheckUpdate: State<Boolean> = _autoCheckUpdate
    private val _updateStatus = mutableStateOf(UpdateUiStatus.IDLE)
    val updateStatus: State<UpdateUiStatus> = _updateStatus
    private val _availableUpdate = mutableStateOf<com.screentrace.app.data.update.ReleaseUpdate?>(null)
    val availableUpdate: State<com.screentrace.app.data.update.ReleaseUpdate?> = _availableUpdate
    private var lastUpdateCheckAtMs: Long = 0L
    private var ignoredUpdateTag: String = ""
    private var didAutoCheckThisSession = false

    private val recordedDatesCache = mutableMapOf<YearMonth, Set<LocalDate>>()
    private val _recordedDatesByMonth = mutableStateOf<Map<YearMonth, Set<LocalDate>>>(emptyMap())
    val recordedDatesByMonth: State<Map<YearMonth, Set<LocalDate>>> = _recordedDatesByMonth
    private var recordedDatesGeneration: Long = 0L
    private val recordedDatesJobs = mutableMapOf<YearMonth, Job>()
    private val periodCache = mutableMapOf<PeriodType, PeriodSummary>()

    private var loadJob: Job? = null
    private var rankingJob: Job? = null
    private var unlockDetailJob: Job? = null
    private var notificationDetailJob: Job? = null
    private var monthLevelsJob: Job? = null
    private var periodJob: Job? = null
    /** P2 状态写入代际号：确保局部刷新与全量刷新并发交错时，旧任务绝不覆盖新结果。 */
    private var rankingGeneration: Long = 0L
    private var unlockDetailGeneration: Long = 0L
    private var notificationDetailGeneration: Long = 0L

    // ---- TD-05 协作者实例：全部必须在 `init` 之前构造完成，防止首帧协程访问未初始化字段 ----

    private val wallpaper = WallpaperController(
        scope = viewModelScope,
        settings = settings,
        wallpaperStore = wallpaperStore,
        onWidgetRefresh = onWidgetRefresh
    )

    private val reminders = ReminderController(
        scope = viewModelScope,
        settings = settings,
        onReminderConfigChanged = onReminderConfigChanged,
        todayProvider = todayProvider,
        showNotice = ::showNotice,
        persist = ::persist
    )

    private val categoryExclusion = CategoryExclusionController(
        scope = viewModelScope,
        repository = repository,
        settings = settings,
        currentPage = { _page.value },
        showNotice = ::showNotice,
        persist = ::persist,
        onReloadAll = { loadAll() }
    )

    private val pullDiagnostics = PullDiagnosticsController(
        scope = viewModelScope,
        pulls = pulls,
        pullFrequency = { _pullFrequency.value },
        hasTodayData = { _todayState.value.data != null },
        hasStatsData = { _statsState.value.data != null },
        hasRankingData = { _rankingState.value.data != null },
        syncDateRolloverIfNeeded = ::syncDateRolloverIfNeeded,
        onReloadAll = { loadAll() },
        showNotice = ::showNotice
    )

    private val backupSync = BackupSyncController(
        scope = viewModelScope,
        settings = settings,
        backups = backups,
        syncManagers = resolvedSyncManagers,
        deviceOperationsMap = resolvedDeviceOperationsMap,
        syncCredentials = syncCredentials,
        googleDriveTokenManager = googleDriveTokenManager,
        backupPassphrase = backupPassphrase,
        pulls = pulls,
        onUpdateCoverage = { pullDiagnostics.updateCoverage(it) },
        onReloadAll = { loadAll() },
        onDeviceSwitched = ::handleDeviceSwitched,
        onNotice = ::showNotice
    )

    private val posterBuilder = PosterDataBuilder(
        repository = repository,
        todayProvider = todayProvider,
        dailyGoalMin = { _dailyGoalMin.value },
        language = { _appLanguage.value }
    )

    private val ai = AiAnalysisController(
        scope = viewModelScope,
        settings = settings,
        keyStore = aiKeyStore,
        provider = aiProvider,
        summaryStore = aiSummaryStore,
        dailyGoalMinProvider = { _dailyGoalMin.value },
        onNotice = ::showNotice
    )

    internal val assistant = AssistantController(
        scope = viewModelScope,
        repository = repository,
        ai = ai,
        provider = aiProvider,
        todayProvider = todayProvider,
        dailyGoalMinProvider = { _dailyGoalMin.value },
        appLanguageProvider = { _appLanguage.value }
    )

    // ---- 协作者状态转发（100% 保持既有公开 State 属性）----

    val weeklyReminderEnabled: State<Boolean> get() = reminders.weeklyReminderEnabled
    val monthlyReminderEnabled: State<Boolean> get() = reminders.monthlyReminderEnabled
    val shizukuAlertEnabled: State<Boolean> get() = reminders.shizukuAlertEnabled
    val reminderHour: State<Int> get() = reminders.reminderHour
    val reminderMinute: State<Int> get() = reminders.reminderMinute

    val channelStatuses: State<List<Pair<PullChannel, ProviderStatus>>> get() = pullDiagnostics.channelStatuses
    val pulling: State<Boolean> get() = pullDiagnostics.pulling
    val pullError: State<String?> get() = pullDiagnostics.pullError
    val coverage: State<HistoryCoverage?> get() = pullDiagnostics.coverage
    val lastPulledAt: State<Long?> get() = pullDiagnostics.lastPulledAt
    val diagnosticSnapshot: State<PullDiagnosticSnapshot?> get() = pullDiagnostics.diagnosticSnapshot
    val collectionVerdict: State<DataCollectionVerdict?> get() = pullDiagnostics.collectionVerdict

    val appCategories: State<LoadState<List<AppCategoryRow>>> get() = categoryExclusion.appCategories
    val customCategories: State<List<String>> get() = categoryExclusion.customCategories
    val excludedPackages: State<Set<String>> get() = categoryExclusion.excludedPackages
    val appDetailState: State<LoadState<AppDetailData>> get() = categoryExclusion.appDetailState
    val appDetailDays: State<Int> get() = categoryExclusion.appDetailDays

    val webdavUrl: State<String> get() = backupSync.webdavUrl
    val webdavUsername: State<String> get() = backupSync.webdavUsername
    val webdavRemoteDir: State<String> get() = backupSync.webdavRemoteDir
    val syncFrequency: State<SyncFrequency> get() = backupSync.syncFrequency
    val syncWifiOnly: State<Boolean> get() = backupSync.syncWifiOnly
    val syncLastAt: State<Long?> get() = backupSync.syncLastAt
    val syncLastOk: State<Boolean?> get() = backupSync.syncLastOk
    val syncLastMessage: State<String> get() = backupSync.syncLastMessage
    val webdavPasswordSaved: State<Boolean> get() = backupSync.webdavPasswordSaved
    val webdavPassphraseSaved: State<Boolean> get() = backupSync.webdavPassphraseSaved
    val googleDriveClientId: State<String> get() = backupSync.googleDriveClientId
    val googleDriveAccountEmail: State<String> get() = backupSync.googleDriveAccountEmail
    val googleDriveConnected: State<Boolean> get() = backupSync.googleDriveConnected
    val googleDrivePassphraseSaved: State<Boolean> get() = backupSync.googleDrivePassphraseSaved
    val googleDriveFrequency: State<SyncFrequency> get() = backupSync.googleDriveFrequency
    val googleDriveWifiOnly: State<Boolean> get() = backupSync.googleDriveWifiOnly
    val googleDriveLastAt: State<Long?> get() = backupSync.googleDriveLastAt
    val googleDriveLastOk: State<Boolean?> get() = backupSync.googleDriveLastOk
    val googleDriveLastMessage: State<String> get() = backupSync.googleDriveLastMessage
    val googleDriveAuthBusy: State<Boolean> get() = backupSync.googleDriveAuthBusy
    val deviceNickname: State<String> get() = backupSync.deviceNickname
    val deviceIdShort: State<String> get() = backupSync.deviceIdShort
    val currentDeviceId: State<String> get() = backupSync.currentDeviceId

    val wallpaperBitmap: State<ImageBitmap?> get() = wallpaper.wallpaperBitmap
    val wallpaperConfig: State<WallpaperConfig> get() = wallpaper.wallpaperConfig
    val pendingWallpaperPick: State<PendingWallpaperPick?> get() = wallpaper.pendingWallpaperPick
    val wallpaperMessage: State<String?> get() = wallpaper.wallpaperMessage

    val aiEnabled: State<Boolean> get() = ai.enabled
    val aiActivePreset: State<com.screentrace.app.data.ai.AiProviderPreset> get() = ai.activePreset
    val aiProtocol: State<com.screentrace.app.data.ai.AiApiProtocol> get() = ai.protocol
    val aiBaseUrl: State<String> get() = ai.baseUrl
    val aiModel: State<String> get() = ai.model
    val aiIncludeAppNames: State<Boolean> get() = ai.includeAppNames
    val aiAnalysisStyle: State<com.screentrace.app.data.ai.AiAnalysisStyle> get() = ai.analysisStyle
    val aiCustomInstruction: State<String> get() = ai.customInstruction
    val aiApiKeySaved: State<Boolean> get() = ai.apiKeySaved
    val aiSavedPresetIds: State<Set<String>> get() = ai.savedPresetIds
    val aiTesting: State<Boolean> get() = ai.testing
    val aiTestStatus: State<Pair<Boolean, String>?> get() = ai.testStatus
    val aiFetchingModels: State<Boolean> get() = ai.fetchingModels
    val aiFetchedModels: State<List<String>> get() = ai.fetchedModels
    val aiFetchModelsError: State<String?> get() = ai.fetchModelsError
    val aiPeriodStates: State<Map<com.screentrace.app.contract.PeriodRange, AiPeriodSummaryState>>
        get() = ai.periodStates
    val aiPendingPreview: State<AiPendingPreview?> get() = ai.pendingPreview
    val aiConfigured: Boolean get() = ai.isConfigured()

    val assistantMessages: State<List<AssistantChatMessage>> get() = assistant.messages
    val assistantPrivacyPreview: State<AssistantDataScopePreview?> get() = assistant.privacyPreview
    val assistantBusy: State<Boolean> get() = assistant.busy
    val assistantOnlineReady: Boolean get() = assistant.isOnlineReady()
    val assistantModeSubtitle: String get() = assistant.modeSubtitle()
    val assistantQuickPrompts: List<String> get() = assistant.quickPrompts()
    val assistantHasConversation: Boolean get() = assistant.hasUserConversation()

    init {
        observeSettings()
        wallpaper.loadWallpaper()
        backupSync.restoreInitialDeviceId()
        var lastMaintenanceVersion = startupMaintenance?.mutationVersion?.value ?: 0L
        loadAll()
        // 订阅后台拉取变更：WorkManager 完成后通知 UI 重载，避免停在首帧空态。
        viewModelScope.launch {
            pulls?.changes?.collect { loadAll() }
        }
        // Phase 2（P1-3）：冷启动维护仅在实际写库（归档/清洗）后自增 mutationVersion，通知 UI 重载。
        if (startupMaintenance != null) {
            viewModelScope.launch {
                startupMaintenance.mutationVersion.collect { version ->
                    if (version > lastMaintenanceVersion) {
                        lastMaintenanceVersion = version
                        loadAll()
                    }
                }
            }
        }
    }

    fun consumeWallpaperMessage() = wallpaper.consumeWallpaperMessage()

    private fun invalidateRecordedDatesCache() {
        recordedDatesGeneration++
        recordedDatesJobs.values.forEach { it.cancel() }
        recordedDatesJobs.clear()
        recordedDatesCache.clear()
        _recordedDatesByMonth.value = emptyMap()
    }

    /**
     * 日期选择器月度有记录日查询（按月缓存，拉取/恢复/切设备重载时清空）。
     * P2-3：记录代际号与设备 ID 防止切设备后旧查询回写；显式透传 `CancellationException` 且出错不写缓存。
     */
    suspend fun loadRecordedDates(yearMonth: YearMonth): Set<LocalDate> {
        recordedDatesCache[yearMonth]?.let { return it }
        val gen = recordedDatesGeneration
        val deviceId = backupSync.currentDeviceId.value
        val dates = try {
            repository.recordedDatesInMonth(yearMonth)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return emptySet()
        }
        if (gen != recordedDatesGeneration || backupSync.currentDeviceId.value != deviceId) {
            return recordedDatesCache[yearMonth] ?: emptySet()
        }
        recordedDatesCache[yearMonth] = dates
        _recordedDatesByMonth.value = _recordedDatesByMonth.value + (yearMonth to dates)
        return dates
    }

    fun ensureMonthRecordedDates(yearMonth: YearMonth) {
        if (_recordedDatesByMonth.value.containsKey(yearMonth)) return
        if (recordedDatesJobs[yearMonth]?.isActive == true) return
        var selfJob: Job? = null
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                loadRecordedDates(yearMonth)
            } finally {
                if (recordedDatesJobs[yearMonth] === selfJob) {
                    recordedDatesJobs.remove(yearMonth)
                }
            }
        }
        selfJob = job
        recordedDatesJobs[yearMonth] = job
        job.start()
    }

    // ---- 拉取 ----

    fun pullOnOpen() = pullDiagnostics.pullOnOpen()

    /** 设置页/内联错误条的「手动重试」：不节流。 */
    fun retryPull() = pullDiagnostics.retryPull()

    /** §7-19 下拉手势触发的强制拉取。 */
    suspend fun refreshFromPull() = pullDiagnostics.refreshFromPull()

    fun dismissPullError() = pullDiagnostics.dismissPullError()

    /**
     * CR-17 统一反馈入口：需行动 / 需留存的消息走常驻 `NoticeBar`（toast 前的原样），
     * 纯确认类走顶部自绘短时条（2.5s 自动消失）。默认常驻，避免漏掉失败信息。
     */
    fun showNotice(message: String) {
        if (isTransientNotice(message)) {
            _transientNotice.value = TransientNotice(message, ++transientSeq)
        } else {
            _notice.value = message
        }
    }

    fun consumeTransient() {
        _transientNotice.value = null
    }

    /** U-04：路由切换时清理非拉取错误类的页面级提示，避免跨页残留（保留 pullError）。 */
    fun clearPageScopedNotices() {
        _notice.value = null
        _transientNotice.value = null
    }

    /** §5.8 首启向导完成（含跳过）。 */
    fun completeOnboarding() {
        if (_onboardingDone.value == true) return
        _onboardingDone.value = true
        persist { it.setOnboardingDone(true) }
    }

    /** 主题/目标从 DataStore 同步到界面（批 6a 已持久化，6b 接上）。 */
    private fun observeSettings() {
        // 没有持久化层（预览/单测）时不盖向导：看不到真实授权状态，向导只会是假界面
        val store = settings ?: run {
            _onboardingDone.value = true
            return
        }
        viewModelScope.launch {
            _dailyGoalMin.value = runCatching { store.dailyGoalMin.first() }.getOrDefault(DEFAULT_GOAL_MIN)
        }
        viewModelScope.launch {
            runCatching {
                store.lowUsageThresholdMin.collect { value ->
                    if (value != _lowThresholdMin.value) {
                        _lowThresholdMin.value = value
                        loadAll()
                    }
                }
            }
        }
        viewModelScope.launch {
            runCatching { store.themeVariant.collect { _themeVariant.value = it } }
        }
        viewModelScope.launch {
            runCatching {
                var firstEmission = true
                store.appLanguage.collect { stored ->
                    val isFirst = firstEmission
                    firstEmission = false
                    if (languageExplicitlySet) return@collect
                    if (isFirst &&
                        stored == com.screentrace.app.data.prefs.AppLanguage.SYSTEM &&
                        initialAppLanguage != com.screentrace.app.data.prefs.AppLanguage.SYSTEM
                    ) {
                        persist { it.setAppLanguage(initialAppLanguage) }
                        return@collect
                    }
                    _appLanguage.value = stored
                    periodCache.clear()
                    assistant.refreshWelcomeIfEmpty()
                    if (_page.value is AppPage.Period) loadPeriod()
                }
            }
        }
        viewModelScope.launch {
            runCatching {
                store.themeMode.collect { mode ->
                    _themeMode.value = mode
                    _darkTheme.value = (mode == ThemeMode.DARK)
                }
            }
        }
        viewModelScope.launch {
            runCatching { store.dynamicColor.collect { _dynamicColor.value = it } }
        }
        viewModelScope.launch {
            runCatching { store.pullFrequency.collect { _pullFrequency.value = it } }
        }
        viewModelScope.launch {
            runCatching { store.onboardingDone.collect { _onboardingDone.value = it } }
                .onFailure {
                    // 评审 P1-4：DataStore 读失败（prefs 损坏/磁盘满）不能把用户
                    // 永远卡在「只铺底色」的纯色屏——兜底视为未完成，直接走向导
                    _onboardingDone.value = false
                }
        }
        viewModelScope.launch {
            runCatching { store.customThemeSeed.collect { _customThemeSeed.value = it } }
        }
        viewModelScope.launch {
            runCatching { store.autoCheckUpdate.collect { _autoCheckUpdate.value = it } }
        }
        viewModelScope.launch {
            runCatching { store.lastUpdateCheckAtMs.collect { lastUpdateCheckAtMs = it } }
        }
        viewModelScope.launch {
            runCatching { store.ignoredUpdateTag.collect { ignoredUpdateTag = it } }
        }

        categoryExclusion.observeSettings(store)
        backupSync.observeSettings(store)
        wallpaper.observeSettings(store)
        reminders.observeSettings(store)
        ai.observeSettings(store)
    }

    // ---- AI 分析（批 14b / AI 2.0）----

    fun setAiEnabled(enabled: Boolean) = ai.setEnabled(enabled)

    fun setAiIncludeAppNames(include: Boolean) = ai.setIncludeAppNames(include)

    fun selectAiPreset(preset: com.screentrace.app.data.ai.AiProviderPreset) = ai.selectPreset(preset)

    fun setAiAnalysisStyle(style: com.screentrace.app.data.ai.AiAnalysisStyle) = ai.setAnalysisStyle(style)

    fun saveAiConfig(baseUrl: String, model: String, apiKey: String?): Boolean =
        ai.saveConfig(baseUrl, model, apiKey)

    fun saveAiConfig(
        baseUrl: String,
        model: String,
        apiKey: String?,
        protocol: com.screentrace.app.data.ai.AiApiProtocol,
        customInstruction: String?
    ): Boolean = ai.saveConfig(baseUrl, model, apiKey, protocol, customInstruction)

    fun clearAiApiKey() = ai.clearApiKey()

    fun testAiConnection() = ai.testConnection()

    fun fetchAiModels(
        baseUrl: String = ai.baseUrl.value,
        apiKey: String? = null,
        protocol: com.screentrace.app.data.ai.AiApiProtocol = ai.protocol.value
    ) = ai.fetchModels(baseUrl, apiKey, protocol)

    fun requestAiPreview(period: PeriodSummary): Boolean = ai.requestPreview(period)

    fun dismissAiPreview() = ai.dismissPreview()

    fun confirmAiSummarize() = ai.confirmSummarize()

    fun cancelAiSummarize(range: com.screentrace.app.contract.PeriodRange) = ai.cancelSummarize(range)

    fun openAiSettings() {
        val cur = _page.value
        if (cur is AppPage.Assistant) {
            _settingsCategory.value = SettingsCategory.AI
            _page.value = AppPage.Settings(returnTo = cur)
            return
        }
        openSettings()
        _settingsCategory.value = SettingsCategory.AI
    }

    // ---- 屏迹助手 ----

    fun openAssistant() {
        assistant.setFocusPeriod(null)
        assistant.refreshWelcomeIfEmpty()
        _page.value = AppPage.Assistant(returnTo = AppPage.mainOf(_page.value))
    }

    fun openAssistantWithPeriod(period: PeriodSummary) {
        val cur = _page.value
        val backTarget = if (cur is AppPage.Period) cur else AppPage.mainOf(cur)
        _page.value = AppPage.Assistant(returnTo = backTarget)
        assistant.openWithPeriod(period)
    }

    fun sendAssistantMessage(text: String) = assistant.sendMessage(text)

    fun stopAssistantGenerating() = assistant.stopGenerating()

    fun clearAssistantConversation() = assistant.clearConversation()

    fun openAssistantDataScopePreview() = assistant.openDataScopePreview()

    fun confirmAssistantPrivacyAndSend() = assistant.confirmPrivacyAndSend()

    fun dismissAssistantPrivacyPreview() = assistant.dismissPrivacyPreview()

    fun setAssistantIncludeAppNames(include: Boolean) =
        assistant.setIncludeAppNamesInPreview(include)

    suspend fun buildOfflineAssistantPrompt(question: String): String =
        assistant.buildOfflineCopyPrompt(question)

    // ---- 提醒 ----

    fun setWeeklyReminderEnabled(enabled: Boolean) = reminders.setWeeklyReminderEnabled(enabled)

    fun setMonthlyReminderEnabled(enabled: Boolean) = reminders.setMonthlyReminderEnabled(enabled)

    /** 批 14e：切换 Shizuku 掉线主动提醒开关（在途写盘屏蔽旧回放 + 互斥串行落盘最新值）。 */
    fun setShizukuAlertEnabled(enabled: Boolean) = reminders.setShizukuAlertEnabled(enabled)

    /** 批 14e：点击 Shizuku 掉线提醒通知直达「设置 → 关于与诊断」。 */
    fun openDiagnosticsFromAlert() {
        openDiagnostics()
    }

    /** v1.1.0：修改周期总结推送时间并原子落盘后再重排 WorkManager 任务。 */
    fun setReminderTime(hour: Int, minute: Int) = reminders.setReminderTime(hour, minute)

    /** 日历「低于 x 小时」阈值。改完必须重算：卡片标题与计数都来自 extremes。 */
    fun setLowThresholdMin(value: Int) {
        if (value == _lowThresholdMin.value) return
        _lowThresholdMin.value = value
        settings?.let { store ->
            viewModelScope.launch { runCatching { store.setLowUsageThresholdMin(value) } }
        }
        loadAll()
    }

    // ---- 导航 ----

    fun selectMain(page: AppPage) {
        // CR-17 ②：幂等去重。Pager 的 currentPage 回写与二级页 mainOf 归位会重复
        // 写同一个主页面，去重可避免整棵 AppNav 无谓重组、放大双向抖动。
        if (AppPage.mainOf(_page.value) == page) return
        _page.value = page
    }

    /** 二级页内点击当前高亮底栏 Tab：强制退出二级页（含设置三级分类栈）回到对应主页面。 */
    fun returnToMain(page: AppPage) {
        _settingsCategory.value = null
        if (_page.value == page) return
        _page.value = page
    }

    fun openRanking() {
        rankingScope = null
        _page.value = AppPage.Ranking(returnTo = AppPage.mainOf(_page.value))
        // 质量加固 #4：仅局部刷新排行页，避免进入二级页时全量 loadAll 抢占转场动画帧
        loadRankingOnly()
    }

    /**
     * §7-26：从周期总结进入排行，按**周期**统计（不是单日、也不是无标识的区间累加）。
     * 排行页副标题由 `RankingData.summary.selection` 渲染，因此这里只需换数据窗口。
     */
    fun openRankingFor(period: PeriodSummary) {
        rankingScope = period.range.selection
        _page.value = AppPage.Ranking(returnTo = AppPage.mainOf(_page.value))
        loadRankingOnly()
    }

    /** §5.11 入口：从统计页 / 日历页进入周期总结，默认按传入的周期类型。 */
    fun openPeriod(type: PeriodType = _periodType.value) {
        _periodType.value = type
        periodCache[type]?.let { cached ->
            _periodState.value = LoadState(data = cached)
        }
        _page.value = AppPage.Period(returnTo = AppPage.mainOf(_page.value))
        loadPeriod()
    }

    /** 页内周/月/年切换。 */
    fun setPeriodType(type: PeriodType) {
        if (type == _periodType.value && _periodState.value.data != null) return
        _periodType.value = type
        periodCache[type]?.let { cached ->
            _periodState.value = LoadState(data = cached)
        }
        loadPeriod()
    }

    /** 打开云端同步二级页（§5.10，真机反馈 #3）。 */
    fun openCloudSync() {
        _page.value = AppPage.CloudSync(returnTo = _page.value)
    }

    fun openSettings() {
        _settingsCategory.value = null
        _page.value = AppPage.Settings(returnTo = AppPage.mainOf(_page.value))
    }

    fun openSettingsCategory(category: SettingsCategory) {
        _settingsCategory.value = category
    }

    /** CR-30 阶段 E（§7-67）：从主页面轻量状态条直达设置页「关于与诊断」。 */
    fun openDiagnostics() {
        openSettings()
        _settingsCategory.value = SettingsCategory.ABOUT
        refreshChannelStatuses()
    }

    /** CR-30 §7-30：从周期总结通知直进「日历 → 周期总结」对应周期。 */
    fun openPeriodFromReminder(type: PeriodType) {
        _periodType.value = type
        _page.value = AppPage.Period(returnTo = AppPage.Calendar)
        loadPeriod()
    }

    /** CR-01：详情路由入口（批 6d 给双卡接线时启用）。 */
    fun openUnlockDetail() {
        _page.value = AppPage.UnlockDetail(returnTo = AppPage.mainOf(_page.value))
        // 质量加固 #4：按归属窗口局部刷新解锁详情，不再触发全量 loadAll
        loadMetricDetailOnly(MetricKind.UNLOCK)
    }

    fun openNotificationDetail() {
        _page.value = AppPage.NotificationDetail(returnTo = AppPage.mainOf(_page.value))
        // 质量加固 #4：按归属窗口局部刷新通知详情，不再触发全量 loadAll
        loadMetricDetailOnly(MetricKind.NOTIFICATION)
    }

    fun goBack() {
        val current = _page.value
        if (current is AppPage.Settings && _settingsCategory.value != null) {
            if (current.returnTo is AppPage.Assistant && _settingsCategory.value == SettingsCategory.AI) {
                _settingsCategory.value = null
                _page.value = current.returnTo
                assistant.refreshWelcomeIfEmpty()
                return
            }
            _settingsCategory.value = null
            return
        }
        // 离开排行页时把口径恢复成默认的「今天」：否则下次从今日页点「查看全部」
        // 还会带着上一次的周期窗口（副标题写着「11月1日–11月12日」，数字却对不上卡片）。
        if (current is AppPage.Ranking && rankingScope != null) {
            rankingScope = null
            loadRankingOnly()
        }
        _page.value = when (current) {
            is AppPage.Ranking -> current.returnTo
            is AppPage.Settings -> current.returnTo.also { target ->
                if (target is AppPage.Assistant) assistant.refreshWelcomeIfEmpty()
            }
            is AppPage.UnlockDetail -> current.returnTo
            is AppPage.NotificationDetail -> current.returnTo
            is AppPage.Period -> current.returnTo
            is AppPage.Assistant -> current.returnTo
            is AppPage.AppCategories -> current.returnTo
            is AppPage.CloudSync -> current.returnTo
            is AppPage.AppDetail -> current.returnTo
            is AppPage.ExcludedApps -> current.returnTo
            else -> current
        }
    }

    // ---- 日期筛选（§5.6） ----

    /** 弹层/分段控件的统一入口：按当前页面归属写入对应状态（二级页看 `returnTo`）。 */
    fun applySelection(newSelection: DateSelection) {
        applySelection(dateScopeFor(_page.value) ?: DateScope.TODAY, newSelection)
    }

    /**
     * §5.6：完全无记录时**不应用**新筛选、保留原视图并提示；拦截只作用于即将写入的
     * 那一份状态，另一份不受牵连（CR-15 B「按页独立」）。清除筛选不做该拦截。
     * 判据用 `hasDataIn` 而不是 `summary.hasAnyRecord`（评审 P0-1）：降级通道没有
     * `day_summary`，用旧判据会让**每一次选日期都被拦**。
     */
    fun applySelection(scope: DateScope, newSelection: DateSelection) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (!repository.hasDataIn(newSelection)) {
                _transientNotice.value = TransientNotice(
                    text = "该时段尚无数据，请先拉取",
                    seq = ++transientSeq,
                    messageRes = com.screentrace.app.R.string.notice_no_data_in_range
                )
            } else {
                // CR-18：周期口径的排行上显式选日 → 退出周期窗口，按所选单日排行
                // （否则 rankingScope 优先，弹层选了页面没反应，重现「选了没反应」）
                if (_page.value is AppPage.Ranking) rankingScope = null
                when (scope) {
                    DateScope.TODAY -> _todaySelection.value = newSelection
                    DateScope.STATS -> _statsSelection.value = newSelection
                }
                _notice.value = null
                // 批 14c：在统计页切换近 7 天 / 近 30 天时只精准并行重查统计页，避免连带重查日历/今日导致卡顿
                if (scope == DateScope.STATS && _page.value === AppPage.Stats) {
                    loadStatsOnly()
                } else {
                    loadAll(cancelPrevious = false)
                }
            }
        }
    }

    fun clearFilter() {
        syncDateRolloverIfNeeded()
        val today = todayProvider()
        // 「清除筛选」= 该页状态回默认值（今日→今天，统计→近 7 天），另一份不动
        when (dateScopeFor(_page.value)) {
            DateScope.STATS -> _statsSelection.value = DateSelection.lastDays(7, today)
            else -> _todaySelection.value = DateSelection.today(today)
        }
        _notice.value = null
        loadAll()
    }

    fun consumeNotice() {
        _notice.value = null
    }

    /** 错误重试入口（ErrorRetry 按钮）。 */
    fun reload() {
        loadAll()
    }

    // ---- 日历月视图 ----

    fun setCalendarMonth(yearMonth: YearMonth) {
        _calendarMonth.value = yearMonth
        loadMonthLevels(yearMonth)
    }

    // ---- 主题与目标 ----

    fun setAppLanguage(language: com.screentrace.app.data.prefs.AppLanguage) {
        val changed = language != _appLanguage.value
        languageExplicitlySet = true
        _appLanguage.value = language
        if (changed) {
            periodCache.clear()
            assistant.refreshWelcomeIfEmpty()
            if (_page.value is AppPage.Period) loadPeriod()
        }
        persist { it.setAppLanguage(language) }
        onLanguageChanged?.invoke(language)
    }

    fun setThemeVariant(variant: ThemeVariant) {
        _themeVariant.value = variant
        persist(onDone = onWidgetRefresh) { it.setThemeVariant(variant) }
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        _darkTheme.value = (mode == ThemeMode.DARK)
        persist(onDone = onWidgetRefresh) { it.setThemeMode(mode) }
    }

    fun setDarkTheme(dark: Boolean) {
        setThemeMode(
            if (dark) ThemeMode.DARK
            else ThemeMode.LIGHT
        )
    }

    fun setDynamicColor(enabled: Boolean) {
        _dynamicColor.value = enabled
        persist(onDone = onWidgetRefresh) { it.setDynamicColor(enabled) }
    }

    /**
     * §5.4 自定义主题：null = 恢复九套预设。
     * 只替换调色板，不重拉数据、不改筛选、不重置滚动位置（与切预设主题同一待遇）。
     */
    fun setCustomThemeSeed(argb: Long?) {
        _customThemeSeed.value = argb
        persist(onDone = onWidgetRefresh) { it.setCustomThemeSeed(argb) }
    }

    /** 原子切换预设风格：先在同一帧同步更新全部内存状态，再单事务落盘，消除「壁纸→预设」瞬时闪回。 */
    fun selectThemePreset(variant: ThemeVariant) {
        val exitFull = wallpaper.exitFullThemeIfNeeded()
        _themeVariant.value = variant
        _customThemeSeed.value = null
        _dynamicColor.value = false
        persist(onDone = onWidgetRefresh) { it.applyThemePreset(variant, exitFull) }
    }

    /** 原子应用自定义种子色：同帧退出壁纸全套主题并单事务落盘，消除「壁纸→种子色」闪回。 */
    fun applyCustomThemeSeed(argb: Long) {
        val exitFull = wallpaper.exitFullThemeIfNeeded()
        _customThemeSeed.value = argb
        persist(onDone = onWidgetRefresh) { it.applyCustomThemeSeed(argb, exitFull) }
    }

    /** 同步切换至壁纸整套主题。 */
    fun selectWallpaperFullTheme() {
        val next = wallpaper.setFullTheme()
        persist(onDone = onWidgetRefresh) { it.setWallpaper(next) }
    }

    /** §5.8 每日目标：批 7 设置页滑块调用，落 DataStore。 */
    fun setDailyGoalMin(minutes: Int) {
        _dailyGoalMin.value = minutes
        persist(onDone = onWidgetRefresh) { it.setDailyGoalMin(minutes) }
    }

    /**
     * §5.8 拉取频率：写盘 + 立即重排后台任务。
     */
    fun setPullFrequency(frequency: PullFrequency) {
        if (frequency == _pullFrequency.value) return
        _pullFrequency.value = frequency
        persist { it.setPullFrequency(frequency) }
        onPullFrequencyChanged?.invoke(frequency)
    }

    /** 设置页可见/回到前台时重探两条通道与诊断快照（§5.8 / §7-67 授权状态必须真实）。 */
    fun refreshChannelStatuses() = pullDiagnostics.refreshChannelStatuses()

    /** CR-30 阶段 E（§7-67）：Shizuku binder 到达/断开或授权回调实时触发的状态回流。 */
    fun onChannelStateChanged() = pullDiagnostics.onChannelStateChanged()

    private fun syncDateRolloverIfNeeded(): Boolean {
        val nowToday = todayProvider()
        if (nowToday == lastObservedToday) return false
        val prevToday = lastObservedToday
        lastObservedToday = nowToday
        _todaySelection.value = rolloverTodaySelection(_todaySelection.value, prevToday, nowToday)
        _statsSelection.value = rolloverStatsSelection(_statsSelection.value, prevToday, nowToday)
        _calendarMonth.value = rolloverCalendarMonth(_calendarMonth.value, prevToday, nowToday)
        return true
    }

    /** 系统日期/时间/时区变化或跨午夜时推进跟随「今天」的窗口，并在空闲时触发一次拉取。 */
    fun onDateChanged() {
        if (!syncDateRolloverIfNeeded()) return
        loadAll()
        if (pulls != null && !pullDiagnostics.pulling.value) {
            retryPull()
        }
    }

    /** 阶段 E 审阅 P2 修复：前台恢复统一入口。 */
    fun onResumeForeground() = pullDiagnostics.onResumeForeground()

    // ---- 分类、单应用详情与排除列表 ----

    /** 打开应用分类管理（§5.8「权限与数据」组）。 */
    fun openAppCategories() {
        _page.value = AppPage.AppCategories(returnTo = _page.value)
        categoryExclusion.loadAppCategories()
    }

    fun loadAppCategories() = categoryExclusion.loadAppCategories()

    fun setAppCategory(pkg: String, category: AppCategory) =
        categoryExclusion.setAppCategory(pkg, category)

    fun setAppCustomCategory(pkg: String, customCategoryName: String) =
        categoryExclusion.setAppCustomCategory(pkg, customCategoryName)

    fun addCustomCategory(rawName: String) = categoryExclusion.addCustomCategory(rawName)

    fun renameCustomCategory(oldName: String, newRawName: String) =
        categoryExclusion.renameCustomCategory(oldName, newRawName)

    fun deleteCustomCategory(name: String) = categoryExclusion.deleteCustomCategory(name)

    /** 批 14d（1A）：打开单应用详情页（默认近 7 天），透传当前日期锚点（B-09）。 */
    fun openAppDetail(pkg: String, name: String) {
        if (pkg.isBlank()) return
        val anchor = currentSelection().endDate
        categoryExclusion.prepareOpenAppDetail(pkg)
        _page.value = AppPage.AppDetail(
            pkg = pkg,
            name = name,
            returnTo = _page.value,
            anchorDate = anchor
        )
        categoryExclusion.loadAppDetail(pkg, 7)
    }

    // ---- F-02：检查更新 ----

    fun setAutoCheckUpdate(enabled: Boolean) {
        _autoCheckUpdate.value = enabled
        persist { it.setAutoCheckUpdate(enabled) }
    }

    fun checkForUpdatesManual(currentVersion: String = com.screentrace.app.BuildConfig.VERSION_NAME) {
        if (_updateStatus.value == UpdateUiStatus.CHECKING) return
        viewModelScope.launch {
            _updateStatus.value = UpdateUiStatus.CHECKING
            val now = System.currentTimeMillis()
            val result = com.screentrace.app.data.update.UpdateChecker.checkLatest(
                currentVersion = currentVersion,
                ignoredTag = ignoredUpdateTag,
                ignoreFilter = true
            )
            lastUpdateCheckAtMs = now
            persist { it.setLastUpdateCheckAtMs(now) }
            when (result) {
                is com.screentrace.app.data.update.UpdateCheckResult.Available -> {
                    _availableUpdate.value = result.release
                    _updateStatus.value = UpdateUiStatus.AVAILABLE
                }
                is com.screentrace.app.data.update.UpdateCheckResult.UpToDate -> {
                    _updateStatus.value = UpdateUiStatus.UP_TO_DATE
                }
                is com.screentrace.app.data.update.UpdateCheckResult.Error -> {
                    _updateStatus.value = UpdateUiStatus.ERROR
                }
            }
        }
    }

    fun maybeAutoCheckUpdatesOnLaunch(currentVersion: String = com.screentrace.app.BuildConfig.VERSION_NAME) {
        if (didAutoCheckThisSession) return
        didAutoCheckThisSession = true
        val store = settings ?: return
        viewModelScope.launch {
            val enabled = runCatching { store.autoCheckUpdate.first() }.getOrDefault(false)
            val lastMs = runCatching { store.lastUpdateCheckAtMs.first() }.getOrDefault(0L)
            val ignored = runCatching { store.ignoredUpdateTag.first() }.getOrDefault("")
            val now = System.currentTimeMillis()
            if (!com.screentrace.app.data.update.UpdateChecker.shouldAutoCheck(enabled, lastMs, now)) {
                return@launch
            }
            val result = com.screentrace.app.data.update.UpdateChecker.checkLatest(
                currentVersion = currentVersion,
                ignoredTag = ignored,
                ignoreFilter = false
            )
            if (result !is com.screentrace.app.data.update.UpdateCheckResult.Error) {
                lastUpdateCheckAtMs = now
                runCatching { store.setLastUpdateCheckAtMs(now) }
            }
            if (result is com.screentrace.app.data.update.UpdateCheckResult.Available) {
                _availableUpdate.value = result.release
                _updateStatus.value = UpdateUiStatus.AVAILABLE
            }
        }
    }

    fun dismissAvailableUpdate() {
        _availableUpdate.value = null
    }

    fun ignoreAvailableUpdate() {
        val tag = _availableUpdate.value?.tagName ?: return
        ignoredUpdateTag = tag
        _availableUpdate.value = null
        _updateStatus.value = UpdateUiStatus.IDLE
        persist { it.setIgnoredUpdateTag(tag) }
    }

    fun setAppDetailDays(days: Int) = categoryExclusion.setAppDetailDays(days)

    fun loadAppDetail(pkg: String? = null, days: Int = appDetailDays.value) =
        categoryExclusion.loadAppDetail(pkg, days)

    /** 批 14d（2A）：打开统计排除列表页。 */
    fun openExcludedApps() {
        _page.value = AppPage.ExcludedApps(returnTo = _page.value)
        categoryExclusion.loadAppCategories()
    }

    fun setPackageExcluded(pkg: String, excluded: Boolean) =
        categoryExclusion.setPackageExcluded(pkg, excluded)

    // ---- 海报数据 ----

    suspend fun buildPngPosterData(
        range: PngExportRange,
        appVersion: String
    ): Pair<String, PngPosterData>? = posterBuilder.buildPngPosterData(range, appVersion)

    // ---- 批 8b：云同步（§5.10）----

    fun setWebdavConfig(url: String, username: String, remoteDir: String) =
        backupSync.setWebdavConfig(url, username, remoteDir)

    fun setWebdavPassword(password: String) = backupSync.setWebdavPassword(password)

    fun setWebdavPassphrase(passphrase: String) = backupSync.setWebdavPassphrase(passphrase)

    fun setSyncFrequency(frequency: SyncFrequency) =
        backupSync.setSyncFrequency(SyncBackend.WEBDAV, frequency)

    fun setSyncFrequency(backend: SyncBackend, frequency: SyncFrequency) =
        backupSync.setSyncFrequency(backend, frequency)

    fun setSyncWifiOnly(enabled: Boolean) =
        backupSync.setSyncWifiOnly(SyncBackend.WEBDAV, enabled)

    fun setSyncWifiOnly(backend: SyncBackend, enabled: Boolean) =
        backupSync.setSyncWifiOnly(backend, enabled)

    fun setGoogleDriveClientId(clientId: String) =
        backupSync.setGoogleDriveClientId(clientId)

    fun setGoogleDrivePassphrase(passphrase: String) =
        backupSync.setGoogleDrivePassphrase(passphrase)

    fun prepareGoogleDriveAuth(
        clientId: String
    ): com.screentrace.app.data.sync.GoogleDriveTokenManager.AuthStartResult =
        backupSync.prepareGoogleDriveAuth(clientId)

    suspend fun disconnectGoogleDrive() = backupSync.disconnectGoogleDrive()

    suspend fun testCloudConnection(): SyncResult =
        backupSync.testCloudConnection(SyncBackend.WEBDAV)

    suspend fun testCloudConnection(backend: SyncBackend): SyncResult =
        backupSync.testCloudConnection(backend)

    suspend fun uploadToCloud(): SyncResult =
        backupSync.uploadToCloud(SyncBackend.WEBDAV)

    suspend fun uploadToCloud(backend: SyncBackend): SyncResult =
        backupSync.uploadToCloud(backend)

    suspend fun downloadFromCloud(): SyncManager.DownloadedBackup =
        backupSync.downloadFromCloud(SyncBackend.WEBDAV)

    suspend fun downloadFromCloud(backend: SyncBackend): SyncManager.DownloadedBackup =
        backupSync.downloadFromCloud(backend)

    // ---- CR-15 ⑤ 批 E：壁纸操作 ----

    fun onWallpaperPicked(uri: Uri?) = wallpaper.onWallpaperPicked(uri)

    suspend fun confirmPendingWallpaper(scale: Float, offsetX: Float, offsetY: Float) =
        wallpaper.confirmPendingWallpaper(scale, offsetX, offsetY)

    fun cancelPendingWallpaper() = wallpaper.cancelPendingWallpaper()

    fun previewWallpaperDim(value: Int) = wallpaper.previewWallpaperDim(value)

    fun previewWallpaperBlur(value: Int) = wallpaper.previewWallpaperBlur(value)

    suspend fun setWallpaperDim(value: Int) = wallpaper.setWallpaperDim(value)

    suspend fun setWallpaperBlur(value: Int) = wallpaper.setWallpaperBlur(value)

    suspend fun setWallpaperColorScope(scope: WallpaperColorScope) =
        wallpaper.setWallpaperColorScope(scope)

    fun clearWallpaper() = wallpaper.clearWallpaper()

    suspend fun setWallpaperCrop(scale: Float, offsetX: Float, offsetY: Float) =
        wallpaper.setWallpaperCrop(scale, offsetX, offsetY)

    suspend fun resetWallpaperCrop() = wallpaper.resetWallpaperCrop()

    // ---- CR-15 ③ / CR-21：多设备与本地备份恢复 ----

    suspend fun setDeviceNickname(value: String) = backupSync.setDeviceNickname(value)

    suspend fun listCloudDevices(forceRefresh: Boolean = false): SyncManager.DevicesResult =
        backupSync.listCloudDevices(backend = SyncBackend.WEBDAV, forceRefresh = forceRefresh)

    suspend fun listCloudDevices(
        backend: SyncBackend,
        forceRefresh: Boolean = false
    ): SyncManager.DevicesResult =
        backupSync.listCloudDevices(backend = backend, forceRefresh = forceRefresh)

    suspend fun inspectCloudDevice(
        deviceId: String,
        forceRefresh: Boolean = false
    ): SyncManager.DownloadedBackup =
        backupSync.inspectCloudDevice(
            backend = SyncBackend.WEBDAV,
            deviceId = deviceId,
            forceRefresh = forceRefresh
        )

    suspend fun inspectCloudDevice(
        backend: SyncBackend,
        deviceId: String,
        forceRefresh: Boolean = false
    ): SyncManager.DownloadedBackup =
        backupSync.inspectCloudDevice(
            backend = backend,
            deviceId = deviceId,
            forceRefresh = forceRefresh
        )

    suspend fun switchToDevice(deviceId: String): String =
        backupSync.switchToDevice(deviceId, SyncBackend.WEBDAV)

    suspend fun switchToDevice(backend: SyncBackend, deviceId: String): String =
        backupSync.switchToDevice(deviceId, backend)

    private suspend fun handleDeviceSwitched(deviceId: String): String {
        val today = todayProvider()
        val localId = runCatching { settings?.getOrCreateDeviceId() }.getOrNull()
        val isLocal = localId != null && DeviceIds.safe(deviceId) == DeviceIds.safe(localId)
        ai.setDeviceScope(if (isLocal) "" else DeviceIds.safe(deviceId))
        assistant.onDeviceScopeChanged()
        var dateNote = ""
        if (isLocal) {
            _todaySelection.value = DateSelection.today(today)
            _statsSelection.value = DateSelection.lastDays(7, today)
            _calendarMonth.value = YearMonth.from(today)
        } else {
            val latest = runCatching { repository.latestRecordedDate() }.getOrNull()
            if (latest != null) {
                val hasTodayData = runCatching {
                    repository.hasDataIn(_todaySelection.value)
                }.getOrDefault(false)
                if (!hasTodayData) {
                    _todaySelection.value = DateSelection.Day(latest)
                    dateNote = "（已定位到最近记录 ${latest.monthValue}月${latest.dayOfMonth}日）"
                }
                val hasStatsData = runCatching {
                    repository.hasDataIn(_statsSelection.value)
                }.getOrDefault(false)
                if (!hasStatsData) {
                    _statsSelection.value = DateSelection.Range(latest.minusDays(6), latest)
                }
                _calendarMonth.value = YearMonth.from(latest)
            }
        }
        loadAll()
        return dateNote
    }

    suspend fun mergeDeviceIntoLocal(deviceId: String): String =
        backupSync.mergeDeviceIntoLocal(deviceId, SyncBackend.WEBDAV)

    suspend fun mergeDeviceIntoLocal(backend: SyncBackend, deviceId: String): String =
        backupSync.mergeDeviceIntoLocal(deviceId, backend)

    suspend fun buildBackupJson(
        appVersion: String,
        range: DateSelection.Range? = null
    ): Pair<String, String>? = backupSync.buildBackupJson(appVersion, range)

    suspend fun buildCsvZip(
        appVersion: String,
        range: DateSelection.Range? = null
    ): Pair<String, ByteArray>? = backupSync.buildCsvZip(appVersion, range)

    suspend fun backupCompatWarning(appVersion: String): String? =
        backupSync.backupCompatWarning(appVersion)

    suspend fun buildCsvFiles(appVersion: String): List<Pair<String, String>> =
        backupSync.buildCsvFiles(appVersion)

    suspend fun decodeBackup(text: String): BackupCodec.DecodeResult =
        backupSync.decodeBackup(text)

    suspend fun restoreBackup(
        file: BackupFile,
        overwrite: Boolean,
        importSettings: Boolean
    ): BackupRepository.RestoreResult? = backupSync.restoreBackup(file, overwrite, importSettings)

    /**
     * 设置写盘失败不阻塞交互（DataStore 极少失败，失败也能靠内存态继续用）。
     *
     * **显式传参而不是 `suspend SettingsStore.() -> Unit`**：避免与 ViewModel 方法同名导致递归歧义。
     */
    private fun persist(onDone: (() -> Unit)? = null, block: suspend (SettingsStore) -> Unit) {
        val store = settings ?: run {
            onDone?.invoke()
            return
        }
        viewModelScope.launch {
            runCatching { block(store) }
            onDone?.invoke()
        }
    }

    // ---- 数据加载 ----

    /** 统一排行窗口口径：供 `loadAll` 与 `loadRankingOnly` 共用，避免双份漂移。 */
    private fun resolveRankingWindow(today: LocalDate): DateSelection {
        val anchor = minOf(currentSelection().endDate, today)
        return rankingScope ?: DateSelection.Day(anchor)
    }

    /** 统一解锁/通知详情窗口口径：供 `loadAll` 与 `loadMetricDetailOnly` 共用。 */
    private fun resolveDetailWindow(
        today: LocalDate,
        page: AppPage = _page.value,
        todaySelection: DateSelection = _todaySelection.value,
        statsSelection: DateSelection = _statsSelection.value
    ): DateSelection {
        val todayEffective =
            if (todaySelection is DateSelection.Day) todaySelection else DateSelection.today(today)
        return if (dateScopeFor(page) == DateScope.STATS) statsSelection else todayEffective
    }

    /** 质量加固 #4：仅按当前排行窗口刷新排行页状态，不动今日/统计/日历主页。 */
    private fun loadRankingOnly() {
        rankingJob?.cancel()
        val gen = ++rankingGeneration
        rankingJob = viewModelScope.launch {
            syncDateRolloverIfNeeded()
            val today = todayProvider()
            if (gen == rankingGeneration) {
                _rankingState.value = LoadState(loading = true, data = _rankingState.value.data)
            }
            try {
                if (!repository.hasAnyData()) {
                    if (gen == rankingGeneration) {
                        _rankingState.value = LoadState(data = null, empty = EmptyReason.NO_DATA)
                    }
                    return@launch
                }
                val rankingWindow = resolveRankingWindow(today)
                val (rankingSummary, rankingApps) = coroutineScope {
                    val s = async { repository.summary(rankingWindow) }
                    val a = async { repository.appRanking(rankingWindow, limit = Int.MAX_VALUE) }
                    s.await() to a.await()
                }
                if (gen != rankingGeneration) return@launch
                _rankingState.value = if (rankingApps.isEmpty()) {
                    LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                } else {
                    LoadState(
                        data = RankingData(
                            summary = rankingSummary,
                            apps = rankingApps,
                            appsTotalMinutes = rankingApps.sumOf { it.minutes }
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == rankingGeneration) {
                    _rankingState.value = LoadState(error = e.message ?: "加载排行失败")
                }
            }
        }
    }

    /** 质量加固 #4 + 批 14f：解锁/通知详情独立 Job 刷新，互不取消对方 loading 状态。 */
    private fun loadMetricDetailOnly(kind: MetricKind) {
        if (kind == MetricKind.UNLOCK) unlockDetailJob?.cancel() else notificationDetailJob?.cancel()
        val gen = if (kind == MetricKind.UNLOCK) ++unlockDetailGeneration else ++notificationDetailGeneration
        fun isCurrent(): Boolean =
            if (kind == MetricKind.UNLOCK) gen == unlockDetailGeneration else gen == notificationDetailGeneration
        val job = viewModelScope.launch {
            syncDateRolloverIfNeeded()
            val today = todayProvider()
            val targetState = if (kind == MetricKind.UNLOCK) _unlockDetail else _notificationDetail
            if (isCurrent()) {
                targetState.value = LoadState(loading = true, data = targetState.value.data)
            }
            try {
                if (!repository.hasAnyData()) {
                    if (isCurrent()) {
                        targetState.value = LoadState(data = null, empty = EmptyReason.NO_DATA)
                    }
                    return@launch
                }
                val detailSel = resolveDetailWindow(today)
                val summary = repository.summary(detailSel)
                if (!isCurrent()) return@launch
                if (!summary.hasAnyRecord) {
                    targetState.value = LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                } else {
                    val detail = repository.metricDetail(kind, detailSel)
                    if (isCurrent()) {
                        targetState.value = LoadState(data = detail)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isCurrent()) {
                    targetState.value = LoadState(error = e.message ?: "加载详情失败")
                }
            }
        }
        if (kind == MetricKind.UNLOCK) unlockDetailJob = job else notificationDetailJob = job
    }

    private fun invalidatePeriodCache() {
        periodCache.clear()
        categoryExclusion.invalidateCache()
    }

    /**
     * [cancelPrevious] = false 供 [applySelection] 使用：它自己就是这个 job，
     * 若在这里再 cancel 一次就是「自己取消自己」（CR-15 评审 P2-5）。
     */
    private fun loadAll(cancelPrevious: Boolean = true) {
        invalidateRecordedDatesCache()
        invalidatePeriodCache()
        if (cancelPrevious) loadJob?.cancel()
        rankingJob?.cancel()
        unlockDetailJob?.cancel()
        notificationDetailJob?.cancel()
        val rankGen = ++rankingGeneration
        val unlockGen = ++unlockDetailGeneration
        val notifGen = ++notificationDetailGeneration
        loadJob = viewModelScope.launch {
            PerfProbe.measure("VM/loadAll") {
                syncDateRolloverIfNeeded()
                val today = todayProvider()
                val pageSnapshot = _page.value
                val todaySel = _todaySelection.value
                val statsSel = _statsSelection.value
                val scope = rankingScope
                val historySel = historySelection(today)
                val todayEffective =
                    if (todaySel is DateSelection.Day) todaySel else DateSelection.today(today)
                val threshold = _lowThresholdMin.value
                _todayState.value = LoadState(loading = true, data = _todayState.value.data)
                _statsState.value = LoadState(loading = true, data = _statsState.value.data)
                _calendarState.value = LoadState(loading = true, data = _calendarState.value.data)
                if (rankGen == rankingGeneration) {
                    _rankingState.value = LoadState(loading = true, data = _rankingState.value.data)
                }
                if (unlockGen == unlockDetailGeneration) {
                    _unlockDetail.value = LoadState(loading = true, data = _unlockDetail.value.data)
                }
                if (notifGen == notificationDetailGeneration) {
                    _notificationDetail.value = LoadState(loading = true, data = _notificationDetail.value.data)
                }
                try {
                    if (!repository.hasAnyData()) {
                        setAllEmpty(
                            reason = EmptyReason.NO_DATA,
                            rankGen = rankGen,
                            unlockGen = unlockGen,
                            notifGen = notifGen
                        )
                        return@launch
                    }

                    // ---- 统计页窗口（statsSelection）----
                    val statsSummary = repository.summary(statsSel)
                    val statsApps = repository.appRanking(statsSel, limit = Int.MAX_VALUE)
                    val statsCompare = UsageCalculator.compare(
                        statsSummary,
                        repository.summary(UsageCalculator.previousPeriod(statsSel)),
                        statsSel is DateSelection.Day
                    )

                    // ---- 今日页窗口（todaySelection）----
                    val sameWindow = todayEffective == statsSel
                    val todaySummary = if (sameWindow) statsSummary else repository.summary(todayEffective)
                    val todayApps =
                        if (sameWindow) statsApps else repository.appRanking(todayEffective, limit = Int.MAX_VALUE)
                    val todayHours = repository.hourlyDistribution(todayEffective)
                    val todayCompare = if (sameWindow) statsCompare else UsageCalculator.compare(
                        todaySummary,
                        repository.summary(UsageCalculator.previousPeriod(todayEffective)),
                        true
                    )

                    val rankingWindow = resolveRankingWindow(today)
                    val rankingSummary = when {
                        scope == null && rankingWindow == todayEffective -> todaySummary
                        scope == null && rankingWindow == statsSel -> statsSummary
                        else -> repository.summary(rankingWindow)
                    }
                    val rankingApps = when {
                        scope == null && rankingWindow == todayEffective -> todayApps
                        scope == null && rankingWindow == statsSel -> statsApps
                        else -> repository.appRanking(rankingWindow, limit = Int.MAX_VALUE)
                    }
                    if (rankGen == rankingGeneration) {
                        _rankingState.value =
                            if (rankingApps.isEmpty()) {
                                LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                            } else {
                                LoadState(
                                    data = RankingData(
                                        summary = rankingSummary,
                                        apps = rankingApps,
                                        appsTotalMinutes = rankingApps.sumOf { it.minutes }
                                    )
                                )
                            }
                    }

                    // ---- 日历页：固定今天锚点 + 全量历史（CR-15 B）----
                    val historySummary = repository.summary(historySel)
                    val calendarExtremes = repository.extremes(historySel, threshold)
                    if (!historySummary.hasAnyRecord) {
                        _calendarState.value = LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                        _monthLevelsState.value = LoadState(data = emptyList())
                    } else {
                        _calendarState.value = LoadState(
                            data = CalendarData(
                                streak = repository.streak(today),
                                extremes = calendarExtremes,
                                yearLevels = repository.yearLevels(today, lowThresholdMin = threshold)
                            )
                        )
                        loadMonthLevels(_calendarMonth.value)
                    }

                    // ---- 两个下钻详情（CR-18：取数跟随归属状态）----
                    val detailFromStats = dateScopeFor(pageSnapshot) == DateScope.STATS
                    val detailSel = resolveDetailWindow(
                        today = today,
                        page = pageSnapshot,
                        todaySelection = todayEffective,
                        statsSelection = statsSel
                    )
                    val detailSummary = if (detailFromStats) statsSummary else todaySummary
                    var detailNotification: MetricDetail? = null
                    var detailUnlock: MetricDetail? = null
                    if (!detailSummary.hasAnyRecord) {
                        if (unlockGen == unlockDetailGeneration) {
                            _unlockDetail.value = LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                        }
                        if (notifGen == notificationDetailGeneration) {
                            _notificationDetail.value = LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                        }
                    } else {
                        detailNotification = repository.metricDetail(MetricKind.NOTIFICATION, detailSel)
                        detailUnlock = repository.metricDetail(MetricKind.UNLOCK, detailSel)
                        if (notifGen == notificationDetailGeneration) {
                            _notificationDetail.value = LoadState(data = detailNotification)
                        }
                        if (unlockGen == unlockDetailGeneration) {
                            _unlockDetail.value = LoadState(data = detailUnlock)
                        }
                    }

                    // ---- 今日页（按今日窗口独立判空，CR-15 B）----
                    if (!todaySummary.hasAnyRecord) {
                        _todayState.value = LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                    } else {
                        val notification = if (detailFromStats) {
                            repository.metricDetail(MetricKind.NOTIFICATION, todayEffective)
                        } else {
                            detailNotification
                                ?: repository.metricDetail(MetricKind.NOTIFICATION, todayEffective)
                        }
                        val unlock = if (detailFromStats) {
                            repository.metricDetail(MetricKind.UNLOCK, todayEffective)
                        } else {
                            detailUnlock ?: repository.metricDetail(MetricKind.UNLOCK, todayEffective)
                        }

                        val reconciledTodayApps = AppBreakdownMath
                            .reconcileToScreenCap(todayApps, todaySummary.totalScreenUnlockMin)
                        val top = reconciledTodayApps.take(4)
                        val otherMinutes = reconciledTodayApps.drop(4).sumOf { it.minutes }
                        val todayTotalMinutes = todayHours.sumOf { it.minutes }
                        val todayNight = UsageCalculator.nightMinutes(todayHours)
                        val dayPercent = AppBreakdownMath.dayPercent(
                            totalMinutes = todayTotalMinutes,
                            nightMinutes = todayNight
                        )
                        _todayState.value = LoadState(
                            data = TodayData(
                                summary = todaySummary,
                                compare = todayCompare,
                                notification = notification,
                                unlock = unlock,
                                topApps = top,
                                otherMinutes = otherMinutes,
                                dayPercent = dayPercent
                            )
                        )
                    }

                    // ---- 统计：按统计窗口独立判空 ----
                    if (!statsSummary.hasAnyRecord) {
                        _statsState.value = LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                    } else {
                        val statsTrend = repository.dailyTrend(statsSel)
                        val eligibleDates = statsTrend
                            .filter { it.isEligibleForFullDayStats(today) }
                            .map { it.date }
                        val qualifiedHourly = if (eligibleDates.isEmpty()) {
                            QualifiedHourlyDistribution(emptyList(), 0)
                        } else {
                            repository.qualifiedHourlyDistribution(eligibleDates)
                        }
                        _statsState.value = LoadState(
                            data = StatsData(
                                summary = statsSummary,
                                compare = statsCompare,
                                trend = statsTrend,
                                periods = UsageCalculator.dailyAveragePeriods(
                                    UsageCalculator.periodBuckets(qualifiedHourly.buckets),
                                    qualifiedHourly.eligibleDays
                                ),
                                extremes = repository.extremes(statsSel, threshold),
                                topAppsPerDay = AppBreakdownMath.reconcileTopAppsPerDay(
                                    allAppsByDay = repository.topAppsPerDay(statsSel, limit = Int.MAX_VALUE),
                                    dailyTrend = statsTrend,
                                    limit = 3
                                ),
                                clockOccupiedMin = repository.clockOccupied(statsSel).values.sum()
                            )
                        )
                    }

                    if (_periodState.value.data != null) loadPeriod()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val message = e.message ?: "数据加载失败"
                    _todayState.value = LoadState(error = message, data = _todayState.value.data)
                    _statsState.value = LoadState(error = message, data = _statsState.value.data)
                    _calendarState.value = LoadState(error = message, data = _calendarState.value.data)
                    if (rankGen == rankingGeneration) {
                        _rankingState.value = LoadState(error = message, data = _rankingState.value.data)
                    }
                    if (unlockGen == unlockDetailGeneration) {
                        _unlockDetail.value = LoadState(error = message, data = _unlockDetail.value.data)
                    }
                    if (notifGen == notificationDetailGeneration) {
                        _notificationDetail.value =
                            LoadState(error = message, data = _notificationDetail.value.data)
                    }
                    _periodState.value =
                        LoadState(error = message, data = _periodState.value.data)
                }
            }
        }
    }

    /** 批 14c：仅精准并行刷新统计页状态（切近 7/30 天时零无关查库、零卡顿）。 */
    private suspend fun loadStatsOnly() {
        val today = todayProvider()
        val statsSel = _statsSelection.value
        val threshold = _lowThresholdMin.value
        _statsState.value = try {
            coroutineScope {
                val summaryDef = async { repository.summary(statsSel) }
                val prevDef = async { repository.summary(UsageCalculator.previousPeriod(statsSel)) }
                val trendDef = async { repository.dailyTrend(statsSel) }
                val extremesDef = async { repository.extremes(statsSel, threshold) }
                val topAppsDef = async { repository.topAppsPerDay(statsSel, limit = Int.MAX_VALUE) }
                val clockDef = async { repository.clockOccupied(statsSel) }

                val statsSummary = summaryDef.await()
                if (!statsSummary.hasAnyRecord) {
                    LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                } else {
                    val statsTrend = trendDef.await()
                    val eligibleDates = statsTrend
                        .filter { it.isEligibleForFullDayStats(today) }
                        .map { it.date }
                    val qualifiedHourly = if (eligibleDates.isEmpty()) {
                        QualifiedHourlyDistribution(emptyList(), 0)
                    } else {
                        repository.qualifiedHourlyDistribution(eligibleDates)
                    }
                    val statsCompare = UsageCalculator.compare(
                        statsSummary,
                        prevDef.await(),
                        statsSel is DateSelection.Day
                    )
                    LoadState(
                        data = StatsData(
                            summary = statsSummary,
                            compare = statsCompare,
                            trend = statsTrend,
                            periods = UsageCalculator.dailyAveragePeriods(
                                UsageCalculator.periodBuckets(qualifiedHourly.buckets),
                                qualifiedHourly.eligibleDays
                            ),
                            extremes = extremesDef.await(),
                            topAppsPerDay = AppBreakdownMath.reconcileTopAppsPerDay(
                                allAppsByDay = topAppsDef.await(),
                                dailyTrend = statsTrend,
                                limit = 3
                            ),
                            clockOccupiedMin = clockDef.await().values.sum()
                        )
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            LoadState(error = t.message ?: "统计加载失败", data = _statsState.value.data)
        }
    }

    private fun loadPeriod() {
        periodJob?.cancel()
        periodJob = viewModelScope.launch {
            val type = _periodType.value
            val today = todayProvider()
            val range = type.natural(today)
            if (_periodState.value.data == null) {
                _periodState.value = LoadState(loading = true)
            }
            _periodState.value = try {
                val (trend, previous, apps, qualifiedHourly) = coroutineScope {
                    val trendDef = async { repository.dailyTrend(range.selection) }
                    val prevDef = async { repository.summary(range.previousEqualLength().selection) }
                    val appsDef = async { repository.appRanking(range.selection, limit = Int.MAX_VALUE) }
                    val t = trendDef.await()
                    val eligibleDates = t
                        .filter { it.isEligibleForFullDayStats(today) }
                        .map { it.date }
                    val qh = if (eligibleDates.isEmpty()) {
                        QualifiedHourlyDistribution(emptyList(), 0)
                    } else {
                        repository.qualifiedHourlyDistribution(eligibleDates)
                    }
                    Quad(t, prevDef.await(), appsDef.await(), qh)
                }
                val latestPulledAt = repository.latestOkPulledAt()
                val period = PeriodSummaryCalculator.build(
                    type = type,
                    today = today,
                    trend = trend,
                    previousSummary = previous,
                    apps = apps,
                    hours = qualifiedHourly.buckets,
                    lastUpdatedAtMs = latestPulledAt,
                    hourEligibleDays = qualifiedHourly.eligibleDays,
                    isEnglish = _appLanguage.value.isEnglish()
                )
                if (!period.summary.hasAnyRecord) {
                    periodCache.remove(type)
                    LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                } else {
                    periodCache[type] = period
                    ai.bindCachedSummary(period.range)
                    LoadState(data = period)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LoadState(
                    error = e.message ?: "数据加载失败",
                    data = _periodState.value.data
                )
            }
        }
    }

    /** 整页空态的单一出处：六处状态一起清，避免「关了 5 个页忘了第 6 个」。 */
    private fun setAllEmpty(
        reason: EmptyReason,
        rankGen: Long? = null,
        unlockGen: Long? = null,
        notifGen: Long? = null
    ) {
        _todayState.value = LoadState(data = null, empty = reason)
        _statsState.value = LoadState(data = null, empty = reason)
        _calendarState.value = LoadState(data = null, empty = reason)
        if (rankGen == null || rankGen == rankingGeneration) {
            _rankingState.value = LoadState(data = null, empty = reason)
        }
        if (unlockGen == null || unlockGen == unlockDetailGeneration) {
            _unlockDetail.value = LoadState(data = null, empty = reason)
        }
        if (notifGen == null || notifGen == notificationDetailGeneration) {
            _notificationDetail.value = LoadState(data = null, empty = reason)
        }
        _periodState.value = LoadState(data = null, empty = reason)
        _monthLevelsState.value = LoadState(data = emptyList())
    }

    private fun loadMonthLevels(yearMonth: YearMonth) {
        monthLevelsJob?.cancel()
        monthLevelsJob = viewModelScope.launch {
            _monthLevelsState.value =
                LoadState(loading = true, data = _monthLevelsState.value.data)
            _monthLevelsState.value = try {
                LoadState(data = repository.monthLevels(yearMonth))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LoadState(error = e.message ?: "数据加载失败", data = _monthLevelsState.value.data)
            }
        }
    }

    companion object {
        /** 设置默认值：每日目标 240 分钟（批 7 设置页可改、批 6a 持久化）。 */
        const val DEFAULT_GOAL_MIN = SettingsStore.DEFAULT_GOAL_MIN

        /** §7-19 下拉刷新的轻冷却（毫秒）。 */
        const val PULL_REFRESH_COOLDOWN_MS = 60L * 1000

        /** 下拉刷新指示器最短展示时长（毫秒），确保转圈平滑转完约一圈再自然收起。 */
        const val PULL_REFRESH_MIN_SPIN_MS = 650L

        /** 分享长图里的应用排行条数上限。 */
        const val REPORT_APP_LIMIT = 20
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
