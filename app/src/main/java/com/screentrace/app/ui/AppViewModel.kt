package com.screentrace.app.ui

import android.net.Uri
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.AppCategoryRow
import com.screentrace.app.contract.AppDetailData
import com.screentrace.app.contract.CalendarLevel
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.DEFAULT_LOW_THRESHOLD_MIN
import com.screentrace.app.contract.EmptyUsageRepository
import com.screentrace.app.contract.ExtremesInfo
import com.screentrace.app.contract.MetricDetail
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.contract.PeriodSummaryCalculator
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.contract.StreakInfo
import com.screentrace.app.contract.Summary
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.data.prefs.DeviceIds
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.pull.HistoryCoverage
import com.screentrace.app.data.pull.PullChannel
import com.screentrace.app.data.pull.PullCoordinator
import com.screentrace.app.data.pull.PullOutcome
import com.screentrace.app.data.pull.ProviderStatus
import com.screentrace.app.data.wallpaper.WallpaperColorScope
import com.screentrace.app.data.wallpaper.WallpaperConfig
import com.screentrace.app.data.wallpaper.WallpaperTuning
import com.screentrace.app.data.wallpaper.WallpaperStore
import com.screentrace.app.theme.ThemeVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth

/**
 * CR-17：纯确认类文案（不需用户采取行动、不需留存）走 2.5s 自绘短时条。
 * 白名单未命中一律常驻（安全默认）——失败/需引导类文案绝不能被几秒抹掉。
 */
private val TRANSIENT_NOTICE_PREFIXES = listOf(
    "已导出", "已保存", "已恢复", "云端配置已保存", "云端配置与新加密口令已保存",
    "连接成功", "已上传", "刚刚已更新", "已复制", "已发送",
    "已新增", "已将", "已删除", "提醒时间已更新", "已清除", "已切回", "已切换", "已并入"
)

fun isTransientNotice(message: String): Boolean =
    TRANSIENT_NOTICE_PREFIXES.any { message.startsWith(it) } &&
        !message.contains("失败")

/** 短时提示带序号：连发同文案也要重启 2.5s 计时（`LaunchedEffect` 的 key 会变）。 */
data class TransientNotice(val text: String, val seq: Int)

/** CR-30 阶段 B（§7-64）：设置首页分类入口，点入对应三级子页。 */
enum class SettingsCategory(val title: String, val subtitle: String) {
    DATA("目标与采集", "每日目标、统计口径与权限"),
    BACKUP("导出与备份", "本地备份、导出 CSV 与云同步"),
    REMINDERS("通知与提醒", "周期总结推送与掉线提醒"),
    APPEARANCE("外观与壁纸", "主题风格、深浅模式与壁纸"),
    ABOUT("关于与诊断", "采集诊断、口径说明与版本")
}

/** 页面路由（不引入 navigation 库——§6 依赖白名单不含它，单层二级页用状态即可）。 */
sealed interface AppPage {
    object Today : AppPage
    object Stats : AppPage
    object Calendar : AppPage

    /** 二级页：返回 + 标题（§5.2）；returnTo = 进入前所在的主页面。 */
    data class Ranking(val returnTo: AppPage = Today) : AppPage
    data class Settings(val returnTo: AppPage = Today) : AppPage

    /** CR-01 详情页路由（批 6d 填充内容；批 4 只建路由与最小占位）。 */
    data class UnlockDetail(val returnTo: AppPage = Today) : AppPage
    data class NotificationDetail(val returnTo: AppPage = Today) : AppPage

    /** §5.11 周期总结（二级页）：周期类型存在 ViewModel 里，路由只带返回目标。 */
    data class Period(val returnTo: AppPage = Today) : AppPage

    /** §5.8「权限与数据」组：应用分类管理（二级页）。 */
    data class AppCategories(val returnTo: AppPage = Today) : AppPage

    /** §5.10 云端同步配置（二级页，真机反馈 #3：配置不平铺在设置页）。 */
    data class CloudSync(val returnTo: AppPage = Today) : AppPage

    /** 批 14d（1A）：单应用详情页（可从今日页应用构成、排行页或排除列表进入）。 */
    data class AppDetail(val pkg: String, val name: String, val returnTo: AppPage = Today) : AppPage

    /** 批 14d（2A）：统计排除列表管理页（从设置 -> 采集与数据进入）。 */
    data class ExcludedApps(val returnTo: AppPage = Settings()) : AppPage

    companion object {
        /** 底部导航选中态映射：二级页保持进入前主页面的选中（§5.5）。 */
        fun mainOf(page: AppPage): AppPage = when (page) {
            is Ranking -> page.returnTo
            is Settings -> page.returnTo
            is UnlockDetail -> page.returnTo
            is NotificationDetail -> page.returnTo
            is Period -> page.returnTo
            is AppCategories -> page.returnTo
            is CloudSync -> mainOf(page.returnTo)
            is AppDetail -> mainOf(page.returnTo)
            is ExcludedApps -> mainOf(page.returnTo)
            else -> page
        }
    }
}

/**
 * 整页空态的**原因**（6b-6d 评审 P0-1）。`data == null` 只说明「没东西可画」，
 * 但「从来没拉到过」和「拉到了、只是这条通道没有这类数据」是两件完全不同的事，
 * 给同一句文案就是在骗用户。
 */
enum class EmptyReason {
    /** 三张表全空：从未成功拉取，或系统确实没有任何可解析记录。 */
    NO_DATA,

    /**
     * 有数据，但只有应用级数据（降级通道）：`day_summary` 为空，
     * 所以屏幕时长 / 解锁 / 通知这些**没有事件源**的指标一律不渲染，
     * 应用排行照常出数据。
     */
    NO_EVENT_DATA
}

/** 通用加载态：加载 / 错误 / 数据 / 空态原因（§6 各页 UiState 的统一形状）。 */
data class LoadState<T>(
    val loading: Boolean = false,
    val error: String? = null,
    val data: T? = null,
    /** data == null 时说明为什么空；[EmptyReason] 决定页面用哪套文案。 */
    val empty: EmptyReason? = null
)

/** 今日页数据（hero / 双卡 / 应用构成，§5.7 CR-01）。 */
data class TodayData(
    val summary: Summary,
    val compare: UsageCalculator.CompareInfo,
    /** CR-01：卡片通知数字与详情页同源于 metricDetail（§7-16）。 */
    val notification: MetricDetail?,
    /** CR-01：卡片解锁数字同样与详情页同源，不用 Summary 另算一套（§7-16 三处一致）。 */
    val unlock: MetricDetail?,
    val topApps: List<AppUsage>,
    val otherMinutes: Int,
    /** 日间占比（%），与夜间互补；缺分母（小时分布合计 ≤ 0）时为 null（CR-30-R11 第 0 步）。 */
    val dayPercent: Int?
)

/** 统计页数据（趋势卡 / 时段分布 / 最久最少双卡）。 */
data class StatsData(
    val summary: Summary,
    val compare: UsageCalculator.CompareInfo,
    val trend: List<DailyPoint>,
    /** 06–12 / 12–18 / 18–22 / 22–06 四段分钟数（§5.7）。 */
    val periods: List<Int>,
    val extremes: ExtremesInfo,
    /**
     * 趋势图点柱浮层的数据源（§5.7-5）：每个自然日的 top3。
     * 默认空 Map —— 降级通道没有逐日应用数据时浮层只显示当日总时长，不画空行。
     */
    val topAppsPerDay: Map<java.time.LocalDate, List<AppUsage>> = emptyMap(),
    /**
     * CR-28：「占用时钟时长」（UNION）区间合计——独立副指标（§7-57），
     * 与日均亮屏（总使用时长 SUM）分开展示，双机同时用 1h 时两者不同（2h vs 1h）。
     */
    val clockOccupiedMin: Int = 0
)

/** 日历页数据（连续记录 / 年视图 / 双卡）。点击详情直接用 CalendarLevel.minutes（返修 P1-4）。 */
data class CalendarData(
    val streak: StreakInfo,
    val extremes: ExtremesInfo,
    val yearLevels: List<CalendarLevel>
)

/** 排行页数据（摘要 + 全量应用列表，页面自行切 top20 / 全部）。 */
data class RankingData(
    val summary: Summary,
    val apps: List<AppUsage>,
    /**
     * 应用级时长合计（分钟）。降级通道下 `summary.totalScreenUnlockMin` 必为 0
     * （没有 `day_summary`），摘要卡若照读它就是在屏幕上画一个假 0；
     * 这时改读本字段并换标题（评审 P0-1 连带项）。
     */
    val appsTotalMinutes: Int
)

/**
 * §6 单向数据流：Repository -> ViewModel -> UiState -> Compose。
 * 四页共享同一 DateSelection（§5.6）：冷启动默认**近 7 天**（批 6g 真机反馈 #6）、
 * 切页/进排行/旋转保持、清除筛选恢复今天；「完全无记录」不应用新筛选、保留原视图并提示。
 * 主题与每日目标先内存承载（旋转保持），DataStore 持久化在批 6a 接入。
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
    private val onPullFrequencyChanged: ((com.screentrace.app.data.prefs.PullFrequency) -> Unit)? = null,
    /** 批 8：本地备份导出 / 恢复。 */
    private val backups: com.screentrace.app.data.backup.BackupRepository? = null,
    /** 批 8b：云同步编排（WebDAV）。 */
    private val sync: com.screentrace.app.data.sync.SyncManager? = null,
    /** CR-21 ②③：切换设备 / 跨设备合并的编排（两处 UI 入口共用同一份逻辑）。 */
    private val deviceOperations: com.screentrace.app.data.sync.DeviceOperations? = null,
    /** 批 8b：机密凭据（WebDAV 授权密码等，EncryptedSharedPreferences）。 */
    private val syncCredentials: com.screentrace.app.data.sync.SyncCredentials? = null,
    /** §5.4 批 E：壁纸文件读写；单测/预览不传，只走内存态。 */
    private val wallpaperStore: WallpaperStore? = null,
    /** CR-30 §7-30：周期总结提醒开关改动后同步 WorkManager 非精确调度。 */
    private val onReminderConfigChanged: ((com.screentrace.app.data.reminder.ReminderConfig) -> Unit)? = null,
    /** 跨日自动推进与测试注入用日期时钟，默认系统本地自然日。 */
    private val todayProvider: () -> LocalDate = LocalDate::now,
    /** 批 12（§5.12）：每日目标或主题变更后刷新桌面小组件；单测/预览不传。 */
    private val onWidgetRefresh: (() -> Unit)? = null,
    /** 批 9 / 14f 收口（P2-1）：本地备份解密口令提供方，默认读取 syncCredentials，单测可注入。 */
    private val backupPassphrase: () -> String? = { syncCredentials?.encryptionPassphrase }
) : ViewModel() {

    private var lastObservedToday: LocalDate = todayProvider()

    // ---- 日期筛选（§5.6 / CR-15 B：两份互相独立的状态）----
    // 负责人真机反馈「今日 tab 与统计 tab 各自单独生效、互不影响」：
    // 今日页默认今天（单日量纲），统计页默认近 7 天（趋势需要多根柱）。
    // 两份状态都不持久化，进程重建各自回默认；日历页不参与筛选（固定今天 + 全量历史）。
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

    private val _weeklyReminderEnabled = mutableStateOf(false)
    val weeklyReminderEnabled: State<Boolean> = _weeklyReminderEnabled

    private val _monthlyReminderEnabled = mutableStateOf(false)
    val monthlyReminderEnabled: State<Boolean> = _monthlyReminderEnabled
    /** 批 14e：Shizuku 掉线 / 重启主动提醒开关（默认关闭）。 */
    private val _shizukuAlertEnabled = mutableStateOf(false)
    val shizukuAlertEnabled: State<Boolean> = _shizukuAlertEnabled
    /** 在途写盘计数 + 串行锁：防 DataStore 旧值回放覆盖乐观态，并保证连续切换最终落盘与 UI 一致。 */
    private var shizukuAlertInFlightWrites: Int = 0
    private val shizukuAlertWriteMutex = Mutex()
    private var reminderInFlightWrites: Int = 0
    private val reminderWriteMutex = Mutex()

    private val _reminderHour = mutableStateOf(com.screentrace.app.data.reminder.ReminderConfig.DEFAULT_HOUR)
    val reminderHour: State<Int> = _reminderHour
    private val _reminderMinute = mutableStateOf(com.screentrace.app.data.reminder.ReminderConfig.DEFAULT_MINUTE)
    val reminderMinute: State<Int> = _reminderMinute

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
     * 查询结果**（§7-16「三处数字必须一致」），因此这里直接复用 [loadAll] 里那次调用，
     * 不为详情页另发一次查询——另发一次就可能因为拉取/写入时点不同而对不上。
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

    private val _themeMode = mutableStateOf(com.screentrace.app.data.prefs.ThemeMode.SYSTEM)
    val themeMode: State<com.screentrace.app.data.prefs.ThemeMode> = _themeMode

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

    // ---- 批 7：设置页（§5.8） ----

    /** 后台拉取频率（§5.8「目标与同步」）。 */
    private val _pullFrequency =
        mutableStateOf(com.screentrace.app.data.prefs.PullFrequency.DAILY)
    val pullFrequency: State<com.screentrace.app.data.prefs.PullFrequency> = _pullFrequency

    /**
     * 两条通道的授权状态（Shizuku / 使用情况访问）。
     *
     * 每次进设置页重探一次而不是缓存：用户常是「去 Shizuku 里点完授权再切回来」，
     * 缓存会让设置页一直显示「未授权」——这类假状态比没有状态更糟（§6）。
     */
    private val _channelStatuses =
        mutableStateOf<List<Pair<PullChannel, ProviderStatus>>>(emptyList())
    val channelStatuses: State<List<Pair<PullChannel, ProviderStatus>>> = _channelStatuses

    /** 应用分类管理列表（§5.8「权限与数据」组）。 */
    private val _appCategories =
        mutableStateOf(LoadState<List<AppCategoryRow>>(loading = true))
    val appCategories: State<LoadState<List<AppCategoryRow>>> = _appCategories

    /** v1.1.0：用户自定义应用分类名称列表。 */
    private val _customCategories = mutableStateOf<List<String>>(emptyList())
    val customCategories: State<List<String>> = _customCategories

    /** 批 14d（2A）：统计排除包名集合。 */
    private val _excludedPackages = mutableStateOf<Set<String>>(emptySet())
    val excludedPackages: State<Set<String>> = _excludedPackages

    /** 批 14d（1A）：单应用详情页状态与周期（7 / 30 天）。 */
    private val _appDetailState = mutableStateOf<LoadState<AppDetailData>>(LoadState())
    val appDetailState: State<LoadState<AppDetailData>> = _appDetailState
    private val _appDetailDays = mutableStateOf(7)
    val appDetailDays: State<Int> = _appDetailDays
    private var appDetailJob: Job? = null

    /**
     * §5.8 首启向导是否已完成。`null` = 还没从 DataStore 读出来——
     * 这一帧既不画向导也不画主界面（铺一层底色），否则冷启动会先闪一下主界面再被向导盖住。
     */
    private val _onboardingDone = mutableStateOf<Boolean?>(null)
    val onboardingDone: State<Boolean?> = _onboardingDone

    // ---- 批 8b：云同步 UI 状态（非机密配置在 DataStore，机密在 SyncCredentials）----

    private val _webdavUrl = mutableStateOf(com.screentrace.app.data.sync.WebDavProvider.JIANGUOYUN_URL)
    val webdavUrl: State<String> = _webdavUrl

    private val _webdavUsername = mutableStateOf("")
    val webdavUsername: State<String> = _webdavUsername

    private val _webdavRemoteDir = mutableStateOf("/screen-time/")
    val webdavRemoteDir: State<String> = _webdavRemoteDir

    private val _syncFrequency = mutableStateOf(com.screentrace.app.data.prefs.SyncFrequency.OFF)
    val syncFrequency: State<com.screentrace.app.data.prefs.SyncFrequency> = _syncFrequency

    private val _syncWifiOnly = mutableStateOf(true)
    val syncWifiOnly: State<Boolean> = _syncWifiOnly

    private val _syncLastAt = mutableStateOf<Long?>(null)
    val syncLastAt: State<Long?> = _syncLastAt

    private val _syncLastOk = mutableStateOf<Boolean?>(null)
    val syncLastOk: State<Boolean?> = _syncLastOk

    private val _syncLastMessage = mutableStateOf("")
    val syncLastMessage: State<String> = _syncLastMessage

    /** WebDAV 密码是否已保存（只暴露布尔，密码本体不出 ViewModel，§5.10）。 */
    private val _webdavPasswordSaved = mutableStateOf(false)
    val webdavPasswordSaved: State<Boolean> = _webdavPasswordSaved

    /** 批 14f：WebDAV 可选端到端加密口令是否已设置（只暴露布尔）。 */
    private val _webdavPassphraseSaved = mutableStateOf(false)
    val webdavPassphraseSaved: State<Boolean> = _webdavPassphraseSaved

    // ---- CR-15 ③ 批 C：本机设备身份（昵称可改，ID 只展示短码）----

    private val _deviceNickname = mutableStateOf("本机设备")
    val deviceNickname: State<String> = _deviceNickname

    private val _deviceIdShort = mutableStateOf("")
    val deviceIdShort: State<String> = _deviceIdShort

    // ---- CR-15 ⑤ 批 E：自定义壁纸（单份位图 + 一份参数）----

    private val _wallpaperBitmap = mutableStateOf<ImageBitmap?>(null)
    val wallpaperBitmap: State<ImageBitmap?> = _wallpaperBitmap

    private val _wallpaperConfig = mutableStateOf(WallpaperConfig())
    val wallpaperConfig: State<WallpaperConfig> = _wallpaperConfig

    data class PendingWallpaperPick(
        val rawBitmap: android.graphics.Bitmap,
        val preview: ImageBitmap,
        val analysis: com.screentrace.app.data.wallpaper.WallpaperAnalysis
    )

    private val _pendingWallpaperPick = mutableStateOf<PendingWallpaperPick?>(null)
    val pendingWallpaperPick: State<PendingWallpaperPick?> = _pendingWallpaperPick

    /** 设置页卡片内的就地反馈（成功/失败都不弹全局横幅）。 */
    private val _wallpaperMessage = mutableStateOf<String?>(null)
    val wallpaperMessage: State<String?> = _wallpaperMessage
    fun consumeWallpaperMessage() { _wallpaperMessage.value = null }

    private val recordedDatesCache = mutableMapOf<YearMonth, Set<LocalDate>>()
    private val _recordedDatesByMonth = mutableStateOf<Map<YearMonth, Set<LocalDate>>>(emptyMap())
    val recordedDatesByMonth: State<Map<YearMonth, Set<LocalDate>>> = _recordedDatesByMonth
    private var recordedDatesGeneration: Long = 0L
    private val recordedDatesJobs = mutableMapOf<YearMonth, Job>()
    private val periodCache = mutableMapOf<PeriodType, PeriodSummary>()
    private val appDetailCache = mutableMapOf<Pair<String, Int>, AppDetailData>()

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
        val deviceId = _currentDeviceId.value
        val dates = try {
            repository.recordedDatesInMonth(yearMonth)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return emptySet()
        }
        if (gen != recordedDatesGeneration || _currentDeviceId.value != deviceId) {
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
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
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

    private var loadJob: Job? = null
    private var rankingJob: Job? = null
    private var unlockDetailJob: Job? = null
    private var notificationDetailJob: Job? = null
    private var monthLevelsJob: Job? = null
    /** P2 状态写入代际号：确保局部刷新与全量刷新并发交错时，旧任务绝不覆盖新结果。 */
    private var rankingGeneration: Long = 0L
    private var unlockDetailGeneration: Long = 0L
    private var notificationDetailGeneration: Long = 0L

    // ---- 批 6b：拉取状态（§5.8 未启动/未授权/拉取中/失败/空 dump） ----

    private val _pulling = mutableStateOf(false)
    val pulling: State<Boolean> = _pulling

    /** 已有历史时拉取失败的内联错误（§5.8：保留旧数据 + 顶部内联错误，不整页报错）。 */
    private val _pullError = mutableStateOf<String?>(null)
    val pullError: State<String?> = _pullError

    /** 库里已有数据的覆盖范围（「部分历史 / 完全无数据」两态判定）。 */
    private val _coverage = mutableStateOf<HistoryCoverage?>(null)
    val coverage: State<HistoryCoverage?> = _coverage

    private val _lastPulledAt = mutableStateOf<Long?>(null)
    val lastPulledAt: State<Long?> = _lastPulledAt

    /** CR-30 阶段 E（§7-67）：数据采集八态仲裁结论与详细诊断快照。 */
    private val _diagnosticSnapshot =
        mutableStateOf<com.screentrace.app.data.pull.PullDiagnosticSnapshot?>(null)
    val diagnosticSnapshot: State<com.screentrace.app.data.pull.PullDiagnosticSnapshot?> =
        _diagnosticSnapshot

    private val _collectionVerdict =
        mutableStateOf<com.screentrace.app.data.pull.DataCollectionVerdict?>(null)
    val collectionVerdict: State<com.screentrace.app.data.pull.DataCollectionVerdict?> =
        _collectionVerdict

    /**
     * 当前正在查看哪台设备（空串 = 本机）。设备列表用它标「· 当前」。
     * 必须声明在 `init` 之前，避免 `viewModelScope.launch` 在同步主线程调度器上抢先写入时 NPE。
     */
    private val _currentDeviceId = mutableStateOf("")
    val currentDeviceId: State<String> = _currentDeviceId

    init {
        observeSettings()
        loadWallpaper()
        // CR-21 ③：恢复上次查看的设备（指针在 DataStore），设备列表据此标「· 当前」
        viewModelScope.launch {
            val store = settings
            val localId = runCatching { store?.getOrCreateDeviceId() }.getOrNull().orEmpty()
            val saved = runCatching { store?.currentDeviceId?.first() }.getOrNull().orEmpty()
            _currentDeviceId.value = saved.ifEmpty { localId }
        }
        loadAll()
        // 拉取**不放在 init**：由 AppNav 挂在 ON_RESUME 上（§2.1「App 打开时拉取」），
        // 否则「退到后台再回来」与「去 Shizuku 授权完切回来」都不会触发拉取。
        // init 里再拉一次会和 ON_RESUME 首帧撞成两次调用（虽被节流/互斥兜住，但没必要）。

        // 但要订阅「后台已经拉完」这件事：WorkManager 的 Worker 与界面是两条独立路径，
        // 冷启动时它常常先把 dump 拉完入库，界面随后的 pullOnOpen 会被 30 分钟节流挡成
        // Throttled——不重读就停在首帧空态（真机必现「数据在库里，界面说尚无记录」）。
        viewModelScope.launch {
            pulls?.changes?.collect { loadAll() }
        }
    }

    // ---- 拉取 ----

    /**
     * §2.1：App 打开时拉取，30 分钟内不重复（节流在 [PullCoordinator] 里，
     * 以 `pull_log` 为准，进程重启也不会重复拉）。
     */
    fun pullOnOpen() {
        val coordinator = pulls ?: return
        viewModelScope.launch {
            _pulling.value = true
            recomputeCollectionVerdict()
            // `finally` 不是洁癖：applyPullOutcome 里的 historyCoverage()/loadAll() 都在
            // runCatching 之外，一旦抛异常（或协程被取消）`_pulling` 会永久停在 true，
            // 顶部「正在拉取使用记录」条与今日页的读取中状态就再也不消失。
            try {
                val outcome = runCatching { coordinator.pullIfStale() }
                    .getOrElse { PullOutcome.Failure(com.screentrace.app.data.pull.ProviderStatus.TEMPORARILY_UNAVAILABLE, it.message ?: "拉取失败", false) }
                applyPullOutcome(outcome, coordinator)
            } finally {
                _pulling.value = false
                recomputeCollectionVerdict()
            }
        }
    }

    /** 设置页/内联错误条的「手动重试」：不节流。 */
    fun retryPull() {
        val coordinator = pulls ?: return
        viewModelScope.launch {
            _pulling.value = true
            recomputeCollectionVerdict()
            try {
                val outcome = runCatching { coordinator.pull() }
                    .getOrElse { PullOutcome.Failure(com.screentrace.app.data.pull.ProviderStatus.TEMPORARILY_UNAVAILABLE, it.message ?: "拉取失败", false) }
                applyPullOutcome(outcome, coordinator)
            } finally {
                _pulling.value = false
                recomputeCollectionVerdict()
            }
        }
    }

    /**
     * §7-19 下拉手势触发的强制拉取：绕过 [PullCoordinator.pullIfStale] 的 10 分钟节流。
     *
     * 60 秒轻冷却：用户连着拉两次时不再跑一遍 2–4MB 的 dump（对 Shizuku 和解析都是
     * 纯浪费），只重读本地库（后台 Worker 可能刚写完）并给一句「刚刚已更新」。
     * 冷却以**上次成功拉取**为准，失败不计时（失败后应该允许立刻重试）。
     *
     * 声明为 suspend：调用方（下拉指示器）等它结束再收起转圈，指示器不会一闪就没。
     * 自动同步联动（批 8b-2）不在这接——所有拉取成功路径共用 PullCoordinator.onSuccess
     * 钩子（AppContainer 接线），下拉成功触发上传（CR-04）由那里统一覆盖。
     */
    suspend fun refreshFromPull() {
        val dateRolled = syncDateRolloverIfNeeded()
        val coordinator = pulls ?: return
        if (_pulling.value) return
        val startedAt = System.currentTimeMillis()
        val last = _lastPulledAt.value ?: 0L
        if (last > 0 && startedAt - last in 0 until PULL_REFRESH_COOLDOWN_MS) {
            loadAll()
            // 保证下拉转圈至少完成一次平滑旋转（~420ms），避免 5ms 闪没；
            // 业内主流做法：冷却命中与常规刷新成功由转圈自然收起反馈，不再弹底部提示条打扰。
            val elapsed = System.currentTimeMillis() - startedAt
            if (elapsed < PULL_REFRESH_MIN_SPIN_MS) {
                kotlinx.coroutines.delay(PULL_REFRESH_MIN_SPIN_MS - elapsed)
            }
            return
        }
        val outcome = runCatching { coordinator.pull() }
            .getOrElse {
                PullOutcome.Failure(
                    com.screentrace.app.data.pull.ProviderStatus.TEMPORARILY_UNAVAILABLE,
                    it.message ?: "拉取失败",
                    false
                )
            }
        if (dateRolled && outcome !is PullOutcome.Success) {
            loadAll()
        }
        applyPullOutcome(outcome, coordinator)
        val elapsed = System.currentTimeMillis() - startedAt
        if (elapsed < PULL_REFRESH_MIN_SPIN_MS) {
            kotlinx.coroutines.delay(PULL_REFRESH_MIN_SPIN_MS - elapsed)
        }
    }

    fun dismissPullError() {
        _pullError.value = null
    }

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

    /** §5.8 首启向导完成（含跳过）。 */
    fun completeOnboarding() {
        if (_onboardingDone.value == true) return
        _onboardingDone.value = true
        persist { it.setOnboardingDone(true) }
    }

    private suspend fun applyPullOutcome(outcome: PullOutcome, coordinator: PullCoordinator) {
        when (outcome) {
            is PullOutcome.Success -> {
                _pullError.value = null
                _lastPulledAt.value = outcome.pulledAtMs
                _coverage.value = coordinator.historyCoverage()
                loadAll()
            }

            PullOutcome.Throttled, PullOutcome.AlreadyRunning -> {
                // 节流/并发：只刷新覆盖范围与最近拉取时间
                _coverage.value = coordinator.historyCoverage()
                // 但「这次没拉」不等于「库里没有新数据」：后台 Worker 可能刚写完，
                // 而界面还停在启动时那次空查询的结果上。只在当前没有数据时补读一次，
                // 免得每次回前台都把已有画面重算一遍（§5.7 不闪骨架）。
                if (_todayState.value.data == null) loadAll()
            }

            PullOutcome.EmptyDump -> {
                _pullError.value = "系统暂无可解析的使用记录（dump 为空），已保留原有数据"
                _coverage.value = coordinator.historyCoverage()
            }

            is PullOutcome.Failure -> {
                _pullError.value = if (outcome.keptOldData) {
                    "拉取失败：${outcome.message}（已保留原有数据）"
                } else {
                    "拉取失败：${outcome.message}"
                }
                _coverage.value = coordinator.historyCoverage()
                loadAll()
            }
        }
        refreshDiagnosticsInternal(coordinator, triggerAutoRecovery = false)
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
            runCatching {
                store.excludedPackages.collect { pkgs ->
                    if (pkgs != _excludedPackages.value) {
                        _excludedPackages.value = pkgs
                        loadAll()
                    }
                }
            }
        }
        viewModelScope.launch {
            runCatching {
                store.customCategories.collect { list ->
                    if (list != _customCategories.value) {
                        _customCategories.value = list
                    }
                }
            }
        }
        viewModelScope.launch {
            runCatching {
                store.themeVariant.collect { _themeVariant.value = it }
            }
        }
        viewModelScope.launch {
            runCatching {
                store.themeMode.collect { mode ->
                    _themeMode.value = mode
                    _darkTheme.value = (mode == com.screentrace.app.data.prefs.ThemeMode.DARK)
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
            runCatching { store.webdavUrl.collect { _webdavUrl.value = it } }
        }
        viewModelScope.launch {
            runCatching { store.webdavUsername.collect { _webdavUsername.value = it } }
        }
        viewModelScope.launch {
            runCatching { store.webdavRemoteDir.collect { _webdavRemoteDir.value = it } }
        }
        viewModelScope.launch {
            runCatching { store.syncFrequency.collect { _syncFrequency.value = it } }
        }
        viewModelScope.launch {
            runCatching { store.syncWifiOnly.collect { _syncWifiOnly.value = it } }
        }
        viewModelScope.launch {
            runCatching {
                store.syncLastAt.collect { at ->
                    _syncLastAt.value = at
                    _syncLastOk.value = store.syncLastOk.first()
                    _syncLastMessage.value = store.syncLastMessage.first()
                }
            }
        }
        _webdavPasswordSaved.value = (syncCredentials?.webdavPassword?.isNotEmpty() == true)
        _webdavPassphraseSaved.value = (syncCredentials?.encryptionPassphrase?.isNotEmpty() == true)
        viewModelScope.launch {
            runCatching { store.customThemeSeed.collect { _customThemeSeed.value = it } }
        }
        // 批 C：昵称随 DataStore 变，deviceId 首启生成一次后只展示短码（不进备份 settings）
        viewModelScope.launch {
            runCatching { store.deviceNickname.collect { _deviceNickname.value = it } }
        }
        viewModelScope.launch {
            runCatching { _deviceIdShort.value = DeviceIds.short(store.getOrCreateDeviceId()) }
        }
        // 批 E：壁纸参数走 DataStore，图片本体只存私有 no_backup 目录
        viewModelScope.launch {
            runCatching { store.wallpaper.collect { _wallpaperConfig.value = it } }
        }
        // CR-30 §7-30：周期总结提醒（默认关闭；在途写盘屏蔽旧回放，避免快速切换回弹）
        viewModelScope.launch {
            runCatching {
                store.weeklyReminderEnabled.collect { value ->
                    if (reminderInFlightWrites == 0) _weeklyReminderEnabled.value = value
                }
            }
        }
        viewModelScope.launch {
            runCatching {
                store.monthlyReminderEnabled.collect { value ->
                    if (reminderInFlightWrites == 0) _monthlyReminderEnabled.value = value
                }
            }
        }
        viewModelScope.launch {
            runCatching {
                store.shizukuDisconnectAlertEnabled.collect { value ->
                    if (shizukuAlertInFlightWrites == 0) {
                        _shizukuAlertEnabled.value = value
                    }
                }
            }
        }
        viewModelScope.launch {
            runCatching {
                store.reminderHour.collect { value ->
                    if (reminderInFlightWrites == 0) _reminderHour.value = value
                }
            }
        }
        viewModelScope.launch {
            runCatching {
                store.reminderMinute.collect { value ->
                    if (reminderInFlightWrites == 0) _reminderMinute.value = value
                }
            }
        }
    }

    /**
     * 原子持久化周期提醒配置并在写入成功后同步 WorkManager：
     * - 调用瞬间即通知协调器标记权威变更在途，阻止并发中的旧 Worker 发出过期通知；
     * - 使用单次 `store.setReminderConfig(...)` 原子落盘；写入失败时回滚 UI 状态并提示失败，绝不提交假排程；
     * - 开启周/月开关时预置当前已到期周期的去重键，避免下次冷启动突兀补发开启前的旧周期。
     */
    private fun persistReminderConfigAndSchedule(
        seedWeeklyKey: String? = null,
        seedMonthlyKey: String? = null,
        successNotice: String? = null
    ) {
        val store = settings
        if (store == null) {
            onReminderConfigChanged?.invoke(currentReminderConfig())
            successNotice?.let { showNotice(it) }
            return
        }
        com.screentrace.app.data.reminder.PeriodReminderScheduler.markAuthoritativeWriteStarted()
        reminderInFlightWrites++
        viewModelScope.launch {
            try {
                reminderWriteMutex.withLock {
                    val latest = currentReminderConfig()
                    val saveResult = runCatching {
                        store.setReminderConfig(
                            weeklyEnabled = latest.weeklyEnabled,
                            monthlyEnabled = latest.monthlyEnabled,
                            hour = latest.hour,
                            minute = latest.minute,
                            seedLastWeeklyKey = seedWeeklyKey,
                            seedLastMonthlyKey = seedMonthlyKey
                        )
                    }
                    if (saveResult.isSuccess) {
                        onReminderConfigChanged?.invoke(latest)
                        successNotice?.let { showNotice(it) }
                    } else {
                        // 落盘失败：从 DataStore 恢复真实持久化状态，不提交 WorkManager 也不宣称成功
                        runCatching {
                            _weeklyReminderEnabled.value = store.weeklyReminderEnabled.first()
                            _monthlyReminderEnabled.value = store.monthlyReminderEnabled.first()
                            _reminderHour.value = store.reminderHour.first()
                            _reminderMinute.value = store.reminderMinute.first()
                        }
                        showNotice("保存提醒设置失败，请重试")
                    }
                }
            } finally {
                com.screentrace.app.data.reminder.PeriodReminderScheduler.markAuthoritativeWriteFinished()
                reminderInFlightWrites = (reminderInFlightWrites - 1).coerceAtLeast(0)
            }
        }
    }

    fun setWeeklyReminderEnabled(enabled: Boolean) {
        if (enabled == _weeklyReminderEnabled.value) return
        _weeklyReminderEnabled.value = enabled
        val seedKey = if (enabled) {
            val now = java.time.LocalDateTime.of(todayProvider(), java.time.LocalTime.now())
            com.screentrace.app.data.reminder.PeriodReminderPolicy.evaluateDueReminders(
                now = now,
                config = currentReminderConfig().copy(weeklyEnabled = true, monthlyEnabled = false)
            ).firstOrNull()?.periodKey
        } else {
            null
        }
        persistReminderConfigAndSchedule(seedWeeklyKey = seedKey)
    }

    fun setMonthlyReminderEnabled(enabled: Boolean) {
        if (enabled == _monthlyReminderEnabled.value) return
        _monthlyReminderEnabled.value = enabled
        val seedKey = if (enabled) {
            val now = java.time.LocalDateTime.of(todayProvider(), java.time.LocalTime.now())
            com.screentrace.app.data.reminder.PeriodReminderPolicy.evaluateDueReminders(
                now = now,
                config = currentReminderConfig().copy(weeklyEnabled = false, monthlyEnabled = true)
            ).firstOrNull()?.periodKey
        } else {
            null
        }
        persistReminderConfigAndSchedule(seedMonthlyKey = seedKey)
    }

    /** 批 14e：切换 Shizuku 掉线主动提醒开关（在途写盘屏蔽旧回放 + 互斥串行落盘最新值）。 */
    fun setShizukuAlertEnabled(enabled: Boolean) {
        if (enabled == _shizukuAlertEnabled.value) return
        _shizukuAlertEnabled.value = enabled
        shizukuAlertInFlightWrites++
        persist(onDone = {
            shizukuAlertInFlightWrites = (shizukuAlertInFlightWrites - 1).coerceAtLeast(0)
        }) { store ->
            shizukuAlertWriteMutex.withLock {
                val latest = _shizukuAlertEnabled.value
                store.setShizukuDisconnectAlertEnabled(latest)
                if (!latest) store.setLastShizukuDisconnectAlertMs(null)
            }
        }
    }

    /** 批 14e：点击 Shizuku 掉线提醒通知直达「设置 → 关于与诊断」。 */
    fun openDiagnosticsFromAlert() {
        openDiagnostics()
    }

    /** v1.1.0：修改周期总结推送时间并原子落盘后再重排 WorkManager 任务。 */
    fun setReminderTime(hour: Int, minute: Int) {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        _reminderHour.value = h
        _reminderMinute.value = m
        persistReminderConfigAndSchedule(
            successNotice = "提醒时间已更新为 %02d:%02d".format(h, m)
        )
    }

    private fun currentReminderConfig() = com.screentrace.app.data.reminder.ReminderConfig(
        weeklyEnabled = _weeklyReminderEnabled.value,
        monthlyEnabled = _monthlyReminderEnabled.value,
        hour = _reminderHour.value,
        minute = _reminderMinute.value
    )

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
            is AppPage.Settings -> current.returnTo
            is AppPage.UnlockDetail -> current.returnTo
            is AppPage.NotificationDetail -> current.returnTo
            is AppPage.Period -> current.returnTo
            is AppPage.AppCategories -> current.returnTo
            is AppPage.CloudSync -> current.returnTo
            is AppPage.AppDetail -> current.returnTo
            is AppPage.ExcludedApps -> current.returnTo
            else -> current
        }
    }

    // ---- 日期筛选（§5.6） ----

    /**
     * §5.6：单日/区间完全无记录时**不应用**新筛选，保留原视图并提示；
     * 部分有记录时正常应用。清除筛选（[clearFilter]）恢复今天，不做该拦截。
     *
     * 判据用 `hasDataIn` 而不是 `summary.hasAnyRecord`（评审 P0-1）：降级通道没有
     * `day_summary`，用旧判据会让**每一次选日期都被拦**，用户永远只能看今天。
     */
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
                _notice.value = "该时段尚无数据，请先拉取"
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

    fun setThemeVariant(variant: ThemeVariant) {
        _themeVariant.value = variant
        persist(onDone = onWidgetRefresh) { it.setThemeVariant(variant) }
    }

    fun setThemeMode(mode: com.screentrace.app.data.prefs.ThemeMode) {
        _themeMode.value = mode
        _darkTheme.value = (mode == com.screentrace.app.data.prefs.ThemeMode.DARK)
        persist(onDone = onWidgetRefresh) { it.setThemeMode(mode) }
    }

    fun setDarkTheme(dark: Boolean) {
        setThemeMode(
            if (dark) com.screentrace.app.data.prefs.ThemeMode.DARK
            else com.screentrace.app.data.prefs.ThemeMode.LIGHT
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
        val currentWp = _wallpaperConfig.value
        val exitFull = currentWp.enabled &&
            currentWp.colorScope == com.screentrace.app.data.wallpaper.WallpaperColorScope.FULL_THEME
        if (exitFull) {
            _wallpaperConfig.value = currentWp.copy(
                colorScope = com.screentrace.app.data.wallpaper.WallpaperColorScope.CARDS_ONLY
            )
        }
        _themeVariant.value = variant
        _customThemeSeed.value = null
        _dynamicColor.value = false
        persist(onDone = onWidgetRefresh) { it.applyThemePreset(variant, exitFull) }
    }

    /** 原子应用自定义种子色：同帧退出壁纸全套主题并单事务落盘，消除「壁纸→种子色」闪回。 */
    fun applyCustomThemeSeed(argb: Long) {
        val currentWp = _wallpaperConfig.value
        val exitFull = currentWp.enabled &&
            currentWp.colorScope == com.screentrace.app.data.wallpaper.WallpaperColorScope.FULL_THEME
        if (exitFull) {
            _wallpaperConfig.value = currentWp.copy(
                colorScope = com.screentrace.app.data.wallpaper.WallpaperColorScope.CARDS_ONLY
            )
        }
        _customThemeSeed.value = argb
        persist(onDone = onWidgetRefresh) { it.applyCustomThemeSeed(argb, exitFull) }
    }

    /** 同步切换至壁纸整套主题。 */
    fun selectWallpaperFullTheme() {
        val next = _wallpaperConfig.value.copy(
            colorScope = com.screentrace.app.data.wallpaper.WallpaperColorScope.FULL_THEME
        )
        _wallpaperConfig.value = next
        persist(onDone = onWidgetRefresh) { it.setWallpaper(next) }
    }

    /** §5.8 每日目标：批 7 设置页滑块调用，落 DataStore。 */
    fun setDailyGoalMin(minutes: Int) {
        _dailyGoalMin.value = minutes
        persist(onDone = onWidgetRefresh) { it.setDailyGoalMin(minutes) }
    }

    /**
     * §5.8 拉取频率：写盘 + 立即重排后台任务。
     *
     * 只写 DataStore 是不够的——WorkManager 里排着的还是旧周期的任务，
     * 用户改成「每 6 小时」后要等到下次冷启动才生效，看起来就是「改了没用」。
     */
    fun setPullFrequency(frequency: com.screentrace.app.data.prefs.PullFrequency) {
        if (frequency == _pullFrequency.value) return
        _pullFrequency.value = frequency
        persist { it.setPullFrequency(frequency) }
        onPullFrequencyChanged?.invoke(frequency)
    }

    /** 设置页可见/回到前台时重探两条通道与诊断快照（§5.8 / §7-67 授权状态必须真实）。 */
    fun refreshChannelStatuses() {
        val coordinator = pulls ?: return
        viewModelScope.launch {
            refreshDiagnosticsInternal(coordinator, triggerAutoRecovery = true)
        }
    }

    /** CR-30 阶段 E（§7-67）：Shizuku binder 到达/断开或授权回调实时触发的状态回流。 */
    fun onChannelStateChanged() {
        refreshChannelStatuses()
    }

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
        if (pulls != null && !_pulling.value) {
            retryPull()
        }
    }

    /**
     * 阶段 E 审阅 P2 修复：前台恢复统一入口。
     * 先完成通道状态探测与恢复判定；若已因授权恢复触发自动补拉，则不再重复调用 `pullOnOpen()`，
     * 防止在 60 秒失败冷却期内出现并发竞态吞掉自动补拉。
     */
    fun onResumeForeground() {
        val dateRolled = syncDateRolloverIfNeeded()
        val coordinator = pulls
        if (coordinator == null) {
            if (dateRolled) loadAll()
            return
        }
        viewModelScope.launch {
            val autoPulled = refreshDiagnosticsInternal(coordinator, triggerAutoRecovery = true)
            if (!autoPulled) {
                if (dateRolled) loadAll()
                pullOnOpen()
            }
        }
    }

    private suspend fun refreshDiagnosticsInternal(
        coordinator: PullCoordinator,
        triggerAutoRecovery: Boolean
    ): Boolean {
        val prevStatuses = _channelStatuses.value
        val prevState = _collectionVerdict.value?.state
        val snapshot = runCatching { coordinator.diagnosticSnapshot() }.getOrNull()
        val currStatuses = snapshot?.channelStatuses
            ?: runCatching { coordinator.channelStatuses() }.getOrDefault(emptyList())
        _channelStatuses.value = currStatuses
        if (snapshot != null) {
            _diagnosticSnapshot.value = snapshot
            _coverage.value = snapshot.coverage
            if (snapshot.lastOkAtMs != null) {
                _lastPulledAt.value = snapshot.lastOkAtMs
            }
        }
        recomputeCollectionVerdict()
        if (triggerAutoRecovery && prevStatuses.isNotEmpty()) {
            val transition = com.screentrace.app.data.pull.evaluateChannelTransition(
                previous = prevStatuses,
                current = currStatuses,
                previousState = prevState
            )
            transition.noticeMessage?.let { showNotice(it) }
            if (transition.recoveredForAutoPull && !_pulling.value) {
                retryPull()
                return true
            }
        }
        return false
    }

    private fun recomputeCollectionVerdict() {
        val snapshot = _diagnosticSnapshot.value
        val statuses = snapshot?.channelStatuses ?: _channelStatuses.value
        val shizuku = statuses.firstOrNull { it.first == PullChannel.SHIZUKU }?.second
        val usageStats = statuses.firstOrNull { it.first == PullChannel.USAGE_STATS }?.second
        val latest = snapshot?.latestLog
        val hasAny = snapshot?.hasAnyData ?: (
            _todayState.value.data != null ||
                _statsState.value.data != null ||
                _rankingState.value.data != null
            )
        val hasDaySummary = snapshot?.hasDaySummary ?: (_todayState.value.data != null)
        val signal = com.screentrace.app.data.pull.DataCollectionSignal(
            pulling = _pulling.value,
            shizukuStatus = shizuku,
            usageStatsStatus = usageStats,
            hasAnyData = hasAny,
            hasDaySummary = hasDaySummary,
            latestPullOk = latest?.ok,
            latestCollectionStatus = latest?.collectionStatus,
            latestPullNote = latest?.note ?: _pullError.value,
            lastOkPullAtMs = snapshot?.lastOkAtMs ?: _lastPulledAt.value,
            nowMs = System.currentTimeMillis(),
            staleThresholdMs = com.screentrace.app.data.pull.staleThresholdMsFor(_pullFrequency.value),
            isPartialHistory = snapshot?.isPartialHistory ?: false,
            recentGapDays = snapshot?.recentGapDates?.size ?: 0
        )
        _collectionVerdict.value = com.screentrace.app.data.pull.resolveDataCollectionState(signal)
    }

    /** 打开应用分类管理（§5.8「权限与数据」组）。 */
    fun openAppCategories() {
        _page.value = AppPage.AppCategories(returnTo = _page.value)
        loadAppCategories()
    }

    fun loadAppCategories() {
        viewModelScope.launch {
            val rows = runCatching { repository.appCategories() }.getOrDefault(emptyList())
            _appCategories.value = LoadState(data = rows)
        }
    }

    /**
     * 改分类：写覆盖 + 重读列表 + 重算四页。
     *
     * 为什么要 loadAll：排行页与详情页的分类标签直接来自读库时的覆盖叠加（§4），
     * 不重算就会出现「分类页已经改了、排行页还是旧标签」。
     */
    fun setAppCategory(pkg: String, category: com.screentrace.app.contract.AppCategory) {
        persist(
            onDone = {
                loadAppCategories()
                val cur = _page.value
                if (cur is AppPage.AppDetail && cur.pkg == pkg) {
                    loadAppDetail(pkg, _appDetailDays.value)
                }
                loadAll()
            }
        ) { it.setCategoryOverride(pkg, category) }
    }

    /** v1.1.0：为应用指定自定义分类。 */
    fun setAppCustomCategory(pkg: String, customCategoryName: String) {
        persist(
            onDone = {
                loadAppCategories()
                val cur = _page.value
                if (cur is AppPage.AppDetail && cur.pkg == pkg) {
                    loadAppDetail(pkg, _appDetailDays.value)
                }
                loadAll()
            }
        ) { it.setCustomCategoryOverride(pkg, customCategoryName) }
    }

    /** v1.1.0：新增自定义分类（校验名称长度、去重与上限）。 */
    fun addCustomCategory(rawName: String) {
        val store = settings ?: return
        viewModelScope.launch {
            val err = runCatching { store.addCustomCategory(rawName) }
                .getOrElse { "分类新增失败：${it.message ?: "未知错误"}" }
            if (err != null) {
                showNotice(err)
            } else {
                val clean = com.screentrace.app.data.prefs.CustomCategoryRules.normalize(rawName)
                showNotice("已新增分类「$clean」")
                loadAppCategories()
            }
        }
    }

    /** v1.1.0：重命名自定义分类，并联动更新已分配应用的分类标签。 */
    fun renameCustomCategory(oldName: String, newRawName: String) {
        val store = settings ?: return
        viewModelScope.launch {
            val err = runCatching { store.renameCustomCategory(oldName, newRawName) }
                .getOrElse { "重命名失败：${it.message ?: "未知错误"}" }
            if (err != null) {
                showNotice(err)
            } else {
                val clean = com.screentrace.app.data.prefs.CustomCategoryRules.normalize(newRawName)
                showNotice("已将「$oldName」重命名为「$clean」")
                loadAppCategories()
                val cur = _page.value
                if (cur is AppPage.AppDetail) {
                    loadAppDetail(cur.pkg, _appDetailDays.value)
                }
                loadAll()
            }
        }
    }

    /** v1.1.0：删除自定义分类，原归属应用回退至内置分类。 */
    fun deleteCustomCategory(name: String) {
        val store = settings ?: return
        viewModelScope.launch {
            runCatching { store.deleteCustomCategory(name) }
                .onSuccess {
                    showNotice("已删除分类「$name」，相关应用已恢复默认分类")
                    loadAppCategories()
                    val cur = _page.value
                    if (cur is AppPage.AppDetail) {
                        loadAppDetail(cur.pkg, _appDetailDays.value)
                    }
                    loadAll()
                }
                .onFailure {
                    showNotice("删除分类失败：${it.message ?: "未知错误"}")
                }
        }
    }

    /** 批 14d（1A）：打开单应用详情页（默认近 7 天）。 */
    fun openAppDetail(pkg: String, name: String) {
        if (pkg.isBlank()) return
        _appDetailDays.value = 7
        appDetailCache[pkg to 7]?.let { cached ->
            _appDetailState.value = LoadState(data = cached)
        }
        _page.value = AppPage.AppDetail(pkg = pkg, name = name, returnTo = _page.value)
        loadAppDetail(pkg, 7)
    }

    fun setAppDetailDays(days: Int) {
        val target = if (days == 30) 30 else 7
        _appDetailDays.value = target
        val cur = _page.value as? AppPage.AppDetail ?: return
        appDetailCache[cur.pkg to target]?.let { cached ->
            _appDetailState.value = LoadState(data = cached)
        }
        loadAppDetail(cur.pkg, target)
    }

    fun loadAppDetail(pkg: String? = null, days: Int = _appDetailDays.value) {
        val targetPkg = pkg ?: (_page.value as? AppPage.AppDetail)?.pkg ?: return
        val selection = DateSelection.lastDays(days)
        val cached = appDetailCache[targetPkg to days]
        val hasExisting = _appDetailState.value.data?.pkg == targetPkg || cached != null
        if (cached != null) {
            _appDetailState.value = LoadState(data = cached)
        } else if (!hasExisting) {
            _appDetailState.value = LoadState(loading = true)
        }
        appDetailJob?.cancel()
        appDetailJob = viewModelScope.launch {
            try {
                val detail = withContext(Dispatchers.IO) {
                    repository.appDetail(targetPkg, selection)
                }
                if (detail != null) {
                    appDetailCache[targetPkg to days] = detail
                }
                _appDetailState.value = LoadState(data = detail)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _appDetailState.value = LoadState(error = e.message ?: "加载应用详情失败")
            }
        }
    }

    /** 批 14d（2A）：打开统计排除列表页。 */
    fun openExcludedApps() {
        _page.value = AppPage.ExcludedApps(returnTo = _page.value)
        loadAppCategories()
    }

    fun setPackageExcluded(pkg: String, excluded: Boolean) {
        val clean = pkg.trim()
        if (clean.isEmpty()) return
        _excludedPackages.value = if (excluded) {
            _excludedPackages.value + clean
        } else {
            _excludedPackages.value - clean
        }
        persist(
            onDone = {
                val cur = _page.value
                if (cur is AppPage.AppDetail && cur.pkg == clean) {
                    loadAppDetail(clean, _appDetailDays.value)
                }
                loadAll()
            }
        ) { it.setPackageExcluded(clean, excluded) }
        showNotice(if (excluded) "已保存 · 已从统计展示中排除" else "已保存 · 已恢复计入统计展示")
    }

    /**
     * 14a 余项（v4）：按预览页选中的周期（今日 / 近7天 / 近30天）一次性查齐同源数据快照。
     *
     * - 选「今日」时：时段分布展示今日累计（副标题「今日」），避免单日无完整日导致空态；
     *   每日趋势自动补取含今日在内的近 7 天数据，用户勾选趋势卡时直接展示完整 7 天柱图与日均。
     * - 选「近7天 / 近30天」时：时段分布严格走 D-07 合格日质量仲裁算「日均」。
     */
    suspend fun buildPngPosterData(
        range: com.screentrace.app.data.export.PngExportRange,
        appVersion: String
    ): Pair<String, com.screentrace.app.data.export.PngPosterData>? = withContext(Dispatchers.IO) {
        try {
            val today = todayProvider()
            val now = java.time.LocalDateTime.now()
            val selection = range.toDateSelection(today)
            val trendSelection = if (range == com.screentrace.app.data.export.PngExportRange.TODAY) {
                DateSelection.Range(today.minusDays(6), today)
            } else {
                selection
            }
            val yearMonth = YearMonth.from(selection.endDate)

            // 全部独立查询切至 IO 并发执行，彻底消除 7 天 / 30 天串行查库卡顿
            val (
                summary,
                daily,
                apps,
                hours,
                unlock,
                notification,
                trendDaily,
                trendSummary,
                topAppsPerDay,
                monthLevels
            ) = coroutineScope {
                val summaryDef = async { repository.summary(selection) }
                val dailyDef = async { repository.dailyTrend(selection) }
                val appsDef = async { repository.appRanking(selection, limit = REPORT_APP_LIMIT) }
                val hoursDef = async { repository.hourlyDistribution(selection) }
                val unlockDef = async { repository.metricDetail(MetricKind.UNLOCK, selection) }
                val notifDef = async { repository.metricDetail(MetricKind.NOTIFICATION, selection) }
                val trendDailyDef = if (trendSelection == selection) dailyDef else async { repository.dailyTrend(trendSelection) }
                val trendSummaryDef = if (trendSelection == selection) summaryDef else async { repository.summary(trendSelection) }
                val topAppsPerDayDef = async { repository.topAppsPerDay(trendSelection, limit = Int.MAX_VALUE) }
                val monthLevelsDef = async { repository.monthLevels(yearMonth) }

                PosterQueryBundle(
                    summary = summaryDef.await(),
                    daily = dailyDef.await(),
                    apps = appsDef.await(),
                    hours = hoursDef.await(),
                    unlock = unlockDef.await(),
                    notification = notifDef.await(),
                    trendDaily = trendDailyDef.await(),
                    trendSummary = trendSummaryDef.await(),
                    topAppsPerDay = topAppsPerDayDef.await(),
                    monthLevels = monthLevelsDef.await()
                )
            }
            val trendTitle = if (range == com.screentrace.app.data.export.PngExportRange.TODAY) {
                "近 7 天日均亮屏"
            } else {
                "日均亮屏"
            }

            // 时段分布：今日看当日累计，多日看 D-07 合格完整日日均
            val (periods, periodSubtitle) = if (range == com.screentrace.app.data.export.PngExportRange.TODAY) {
                UsageCalculator.periodBuckets(hours) to "今日"
            } else {
                val eligibleDates = daily
                    .filter { it.isEligibleForFullDayStats(today) }
                    .map { it.date }
                val qualifiedHourly = if (eligibleDates.isEmpty()) {
                    com.screentrace.app.contract.QualifiedHourlyDistribution(emptyList(), 0)
                } else {
                    repository.qualifiedHourlyDistribution(eligibleDates)
                }
                UsageCalculator.dailyAveragePeriods(
                    UsageCalculator.periodBuckets(qualifiedHourly.buckets),
                    qualifiedHourly.eligibleDays
                ) to "日均"
            }

            val reconciledPosterApps = if (range == com.screentrace.app.data.export.PngExportRange.TODAY) {
                com.screentrace.app.uikit.AppBreakdownMath
                    .reconcileToScreenCap(apps, summary.totalScreenUnlockMin)
            } else {
                apps
            }
            val reconciledPosterTopApps = com.screentrace.app.uikit.AppBreakdownMath
                .reconcileTopAppsPerDay(topAppsPerDay, trendDaily, limit = 3)

            val data = com.screentrace.app.data.export.PngPosterData(
                range = range,
                selection = selection,
                rangeLabel = reportRangeLabel(selection),
                exportedAt = now.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")),
                appVersion = appVersion,
                summary = summary,
                dailyGoalMin = _dailyGoalMin.value,
                trendDaily = trendDaily,
                trendTitle = trendTitle,
                trendAverageMin = trendSummary.averageScreenUnlockMin,
                apps = reconciledPosterApps,
                topAppsPerDay = reconciledPosterTopApps,
                hours = hours,
                periods = periods,
                periodSubtitle = periodSubtitle,
                unlock = unlock,
                notification = notification,
                yearMonth = yearMonth,
                monthLevels = monthLevels,
                today = today,
                modules = range.defaultModules()
            )
            com.screentrace.app.data.export.PngReportExporter.fileName(now) to data
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    // ---- 批 8b：云同步（§5.10）----

    /** 保存 WebDAV 非机密配置（地址/账号/远端目录）。 */
    fun setWebdavConfig(url: String, username: String, remoteDir: String) {
        _webdavUrl.value = url
        _webdavUsername.value = username
        _webdavRemoteDir.value = remoteDir
        viewModelScope.launch {
            val store = settings ?: return@launch
            store.setWebdavUrl(url)
            store.setWebdavUsername(username)
            store.setWebdavRemoteDir(remoteDir)
        }
    }

    /** 保存 WebDAV 授权密码（机密 → EncryptedSharedPreferences，不进日志/备份）。 */
    fun setWebdavPassword(password: String) {
        syncCredentials?.webdavPassword = password
        _webdavPasswordSaved.value = password.isNotEmpty()
    }

    /** 批 14f：保存或清除 WebDAV 可选端到端加密口令（传空串清除）。 */
    fun setWebdavPassphrase(passphrase: String) {
        syncCredentials?.encryptionPassphrase = passphrase
        _webdavPassphraseSaved.value = passphrase.isNotEmpty()
    }

    fun setSyncFrequency(frequency: com.screentrace.app.data.prefs.SyncFrequency) {
        _syncFrequency.value = frequency
        viewModelScope.launch { settings?.setSyncFrequency(frequency) }
    }

    fun setSyncWifiOnly(enabled: Boolean) {
        _syncWifiOnly.value = enabled
        viewModelScope.launch { settings?.setSyncWifiOnly(enabled) }
    }

    suspend fun testCloudConnection(): com.screentrace.app.data.sync.SyncResult {
        val manager = sync ?: return com.screentrace.app.data.sync.SyncResult.Err(
            com.screentrace.app.data.sync.SyncFailure.UNKNOWN, "同步模块未装配"
        )
        val result = manager.testConnection()
        refreshSyncStatus()
        return result
    }

    /** 手动上传：完整备份覆盖远端固定文件 screen-time-backup.json（§5.10）。 */
    suspend fun uploadToCloud(): com.screentrace.app.data.sync.SyncResult {
        val manager = sync ?: return com.screentrace.app.data.sync.SyncResult.Err(
            com.screentrace.app.data.sync.SyncFailure.UNKNOWN, "同步模块未装配"
        )
        val result = manager.uploadManual(appVersion = "app")
        refreshSyncStatus()
        return result
    }

    /** 从云端下载固定文件并解码（恢复策略二选一在 UI 层，执行仍走统一入口）。 */
    suspend fun downloadFromCloud(): com.screentrace.app.data.sync.SyncManager.DownloadedBackup {
        val manager = sync ?: return com.screentrace.app.data.sync.SyncManager.DownloadedBackup(
            error = com.screentrace.app.data.sync.SyncResult.Err(
                com.screentrace.app.data.sync.SyncFailure.UNKNOWN, "同步模块未装配"
            )
        )
        val downloaded = manager.downloadManual()
        refreshSyncStatus()
        return downloaded
    }

    // ---- CR-15 ⑤ 批 E：壁纸操作 ----

    /** 冷启动只解码一次，之后整棵 Compose 树共用这一份 ImageBitmap。 */
    private fun loadWallpaper() {
        val store = wallpaperStore ?: return
        viewModelScope.launch {
            val current = _wallpaperConfig.value
            val loaded = withContext(Dispatchers.IO) {
                if (!store.exists()) return@withContext null
                val raw = store.loadBitmap() ?: return@withContext null
                // CR-30 §7-65：复用同一次解码的 Bitmap 补算缺失主色，避免二次解码与临时大图驻留
                val seed = if (current.enabled && current.seedColor == 0) {
                    store.analyze(raw).seedColor
                } else {
                    0
                }
                raw.asImageBitmap() to seed
            }
            _wallpaperBitmap.value = loaded?.first
            val seed = loaded?.second ?: 0
            if (loaded != null && current.enabled && current.seedColor == 0 && seed != 0) {
                val next = current.copy(seedColor = seed)
                _wallpaperConfig.value = next
                runCatching { settings?.setWallpaper(next) }
            }
        }
    }

    /** 选图回调：先解码预览进入裁切页，取消或失败都保留原壁纸与参数（§5.4 失败处理）。 */
    fun onWallpaperPicked(uri: Uri?) {
        // 取消选择先返回：这个分支不该依赖 store 是否装配，测试也能直接打靶
        if (uri == null) return
        val store = wallpaperStore ?: return
        viewModelScope.launch {
            val decoded = withContext(Dispatchers.IO) { store.decodeForPreview(uri) }
            if (decoded == null) {
                _wallpaperMessage.value = "图片读取失败，已保留原壁纸"
                return@launch
            }
            val (bmp, analysis) = decoded
            _pendingWallpaperPick.value = PendingWallpaperPick(
                rawBitmap = bmp,
                preview = bmp.asImageBitmap(),
                analysis = analysis
            )
        }
    }

    /** 裁切页点「应用」后正式落盘并启用新壁纸。 */
    suspend fun confirmPendingWallpaper(scale: Float, offsetX: Float, offsetY: Float) {
        val pending = _pendingWallpaperPick.value ?: return
        val store = wallpaperStore ?: return
        val ok = withContext(Dispatchers.IO) { store.writeBitmap(pending.rawBitmap) }
        _pendingWallpaperPick.value = null
        if (!ok) {
            _wallpaperMessage.value = "壁纸保存失败，已保留原壁纸"
            return
        }
        _wallpaperBitmap.value = pending.preview
        val next = _wallpaperConfig.value.copy(
            enabled = true,
            brightness = pending.analysis.brightness,
            seedColor = pending.analysis.seedColor,
            cropScale = WallpaperTuning.clampCropScale(scale),
            cropOffsetX = WallpaperTuning.clampCropOffset(offsetX),
            cropOffsetY = WallpaperTuning.clampCropOffset(offsetY)
        )
        _wallpaperConfig.value = next
        runCatching { settings?.setWallpaper(next) }
        onWidgetRefresh?.invoke()
        _wallpaperMessage.value = "壁纸已应用"
    }

    /** 裁切页取消新选壁纸：丢弃临时预览，保持原壁纸不变。 */
    fun cancelPendingWallpaper() {
        _pendingWallpaperPick.value = null
    }

    /** 质量加固 #5：滑杆拖动期间仅更新内存态预览，松手后再落盘与刷新小组件。 */
    fun previewWallpaperDim(value: Int) {
        _wallpaperConfig.value = _wallpaperConfig.value.copy(dimPercent = value)
    }

    fun previewWallpaperBlur(value: Int) {
        _wallpaperConfig.value = _wallpaperConfig.value.copy(blurDp = value)
    }

    /** 挂起写盘：滑杆松手时在协程里调用，落盘并刷新小组件。 */
    suspend fun setWallpaperDim(value: Int) = updateWallpaper { it.copy(dimPercent = value) }

    suspend fun setWallpaperBlur(value: Int) = updateWallpaper { it.copy(blurDp = value) }

    /**
     * §5.4 CR-20 ②：壁纸配色范围两套方案（仅卡片 / 整套主题）。
     * 切这个只换色板，不重新拉取数据、不改筛选、不重置滚动位置。
     */
    suspend fun setWallpaperColorScope(scope: WallpaperColorScope) =
        updateWallpaper { it.copy(colorScope = scope) }

    private suspend fun updateWallpaper(change: (WallpaperConfig) -> WallpaperConfig) {
        val next = change(_wallpaperConfig.value)
        _wallpaperConfig.value = next
        runCatching { settings?.setWallpaper(next) }
        onWidgetRefresh?.invoke()
    }

    fun clearWallpaper() {
        viewModelScope.launch {
            // 状态先乐观复位：删文件 / 写 DataStore 都在后面，且可能挂到真实 IO，
            // 不能让「恢复默认」看起来没反应（A1-④ 同类时序坑）。
            _wallpaperBitmap.value = null
            _wallpaperConfig.value = WallpaperConfig()
            _wallpaperMessage.value = "已恢复默认背景"
            runCatching { wallpaperStore?.clear() } // 只是删一个私有小文件，同步即可
            runCatching { settings?.clearWallpaper() }
            onWidgetRefresh?.invoke()
        }
    }

    /** §5.4 CR-19 ③：保存裁切（归一化偏移），挂起写盘。 */
    suspend fun setWallpaperCrop(scale: Float, offsetX: Float, offsetY: Float) {
        val next = _wallpaperConfig.value.copy(
            cropScale = WallpaperTuning.clampCropScale(scale),
            cropOffsetX = WallpaperTuning.clampCropOffset(offsetX),
            cropOffsetY = WallpaperTuning.clampCropOffset(offsetY)
        )
        _wallpaperConfig.value = next
        runCatching { settings?.setWallpaper(next) }
    }

    /** 还原默认裁切：等比盖满居中（绘制端对 1.0 自动抬升，与旧数据观感一致）。 */
    suspend fun resetWallpaperCrop() {
        val next = _wallpaperConfig.value.copy(cropScale = 1f, cropOffsetX = 0f, cropOffsetY = 0f)
        _wallpaperConfig.value = next
        runCatching { settings?.setWallpaper(next) }
    }

    /** §5.10 批 C：昵称只存本机 DataStore；空串回落机型默认值。挂起写盘，调用方等得到结果。 */
    suspend fun setDeviceNickname(value: String) {
        _deviceNickname.value = value.trim().ifEmpty { "本机设备" }
        runCatching { settings?.setDeviceNickname(value) }
    }

    private var cachedCloudDevices: com.screentrace.app.data.sync.SyncManager.DevicesResult? = null
    private val cachedInspectedBackups =
        mutableMapOf<String, com.screentrace.app.data.sync.SyncManager.DownloadedBackup>()

    /**
     * 列举所有设备备份（只读；不写库、不自动合并）。
     *
     * 默认命中本会话内存缓存，避免每次打开「切换设备」面板都重复请求坚果云 WebDAV 配额；
     * 传 `forceRefresh = true`（或点击面板右上角刷新按钮）时才重新访问远端。
     */
    suspend fun listCloudDevices(
        forceRefresh: Boolean = false
    ): com.screentrace.app.data.sync.SyncManager.DevicesResult {
        if (!forceRefresh) {
            cachedCloudDevices?.takeIf { it.error == null }?.let { return it }
        } else {
            cachedInspectedBackups.clear()
        }
        val manager = sync ?: return com.screentrace.app.data.sync.SyncManager.DevicesResult(
            devices = emptyList(),
            error = com.screentrace.app.data.sync.SyncResult.Err(
                com.screentrace.app.data.sync.SyncFailure.UNKNOWN, "同步模块未装配"
            )
        )
        val result = manager.listDevices()
        if (result.error == null) {
            cachedCloudDevices = result
        }
        return result
    }

    /** 只读查看指定设备的备份摘要：只下载+解码，绝不调 restore；同会话内按设备缓存避免重复下载。 */
    suspend fun inspectCloudDevice(
        deviceId: String,
        forceRefresh: Boolean = false
    ): com.screentrace.app.data.sync.SyncManager.DownloadedBackup {
        if (!forceRefresh) {
            cachedInspectedBackups[deviceId]?.takeIf { it.error == null }?.let { return it }
        }
        val manager = sync ?: return com.screentrace.app.data.sync.SyncManager.DownloadedBackup(
            error = com.screentrace.app.data.sync.SyncResult.Err(
                com.screentrace.app.data.sync.SyncFailure.UNKNOWN, "同步模块未装配"
            )
        )
        val result = manager.inspectDevice(deviceId)
        if (result.error == null) {
            cachedInspectedBackups[deviceId] = result
        }
        return result
    }

    // ---- CR-21：切换设备 / 跨设备合并 ----

    /**
     * CR-21 ③：切到某台设备。
     *
     * 成功后**四页全部重载**——数据源换了，界面必须跟着换；切到历史远端设备时若当前选中日期
     * 在该设备库里无数据，自动定位到该设备最近有记录的日期，避免切过去四页全空。
     */
    suspend fun switchToDevice(deviceId: String): String {
        val ops = deviceOperations ?: return "切换设备功能未装配"
        return when (val result = ops.switchToDevice(deviceId)) {
            is com.screentrace.app.data.sync.DeviceOperations.SwitchResult.Ok -> {
                _currentDeviceId.value = result.deviceId
                val today = LocalDate.now()
                val localId = runCatching { settings?.getOrCreateDeviceId() }.getOrNull()
                val isLocal = localId != null &&
                    com.screentrace.app.data.prefs.DeviceIds.safe(result.deviceId) ==
                    com.screentrace.app.data.prefs.DeviceIds.safe(localId)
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
                result.message + dateNote
            }
            is com.screentrace.app.data.sync.DeviceOperations.SwitchResult.Failed -> result.message
        }
    }

    /**
     * CR-21 ②：把某台设备的数据**累加**并入本机采集库。
     *
     * 成功后重载四页（本机数据变了；如果当前正看着别的设备，那台设备的数据没变，
     * 重载也无害）。
     */
    suspend fun mergeDeviceIntoLocal(deviceId: String): String {
        val ops = deviceOperations ?: return "合并功能未装配"
        return when (val result = ops.mergeIntoLocal(deviceId)) {
            is com.screentrace.app.data.sync.DeviceOperations.MergeResult.Ok -> {
                loadAll()
                // 诚实提示：合并写的是**本机采集库**；当前若正看着别的设备，屏幕不会变
                val localId = runCatching { settings?.getOrCreateDeviceId() }.getOrNull()
                val viewingRemote = localId != null &&
                    _currentDeviceId.value.isNotEmpty() &&
                    _currentDeviceId.value != localId
                result.message + if (viewingRemote) {
                    "（当前显示的是另一台设备的数据；本机数据已更新）"
                } else {
                    ""
                }
            }
            is com.screentrace.app.data.sync.DeviceOperations.MergeResult.Skipped -> result.message
            is com.screentrace.app.data.sync.DeviceOperations.MergeResult.Failed -> result.message
        }
    }

    private suspend fun refreshSyncStatus() {
        val store = settings ?: return
        _syncLastAt.value = store.syncLastAt.first()
        _syncLastOk.value = store.syncLastOk.first()
        _syncLastMessage.value = store.syncLastMessage.first()
    }

    // ---- 批 8：备份与恢复 ----

    /** 生成 JSON 备份（支持全量或自定义日期范围）：（建议文件名, 全文）。 */
    suspend fun buildBackupJson(
        appVersion: String,
        range: DateSelection.Range? = null
    ): Pair<String, String>? {
        val repo = backups ?: return null
        return runCatching { repo.exportJson(appVersion, range = range) }.getOrNull()
    }

    /** v1.1.0：生成单文件 ZIP 打包的 CSV（含 overview.csv + 6 张明细表，支持日期范围）。 */
    suspend fun buildCsvZip(
        appVersion: String,
        range: DateSelection.Range? = null
    ): Pair<String, ByteArray>? {
        val repo = backups ?: return null
        return runCatching { repo.exportCsvZip(appVersion, range = range) }.getOrNull()
    }

    /**
     * CR-28 三层兼容：导出含多来源分量（`sources[]`）时的旧版本兼容警告；
     * 无分量时 null（无需提示）。
     */
    suspend fun backupCompatWarning(appVersion: String): String? {
        val repo = backups ?: return null
        return runCatching { repo.legacyCompatWarning(repo.buildFile(appVersion)) }.getOrNull()
    }

    /** 生成七张明细表的 CSV：（文件名, 内容）列表。 */
    suspend fun buildCsvFiles(appVersion: String): List<Pair<String, String>> {
        val repo = backups ?: return emptyList()
        return runCatching { repo.exportCsv(appVersion) }.getOrDefault(emptyList())
    }

    /** 批 9 / 14f 收口（P2-1）：本地恢复自动识别明文或加密备份，KDF/解密在 Default 线程执行。 */
    suspend fun decodeBackup(text: String): com.screentrace.app.data.backup.BackupCodec.DecodeResult =
        withContext(Dispatchers.Default) {
            val rawBytes = text.toByteArray(Charsets.UTF_8)
            val plainText = when (val dec = com.screentrace.app.data.sync.BackupCrypto.decrypt(rawBytes, backupPassphrase())) {
                is com.screentrace.app.data.sync.BackupCrypto.DecryptResult.Plaintext -> text
                is com.screentrace.app.data.sync.BackupCrypto.DecryptResult.Decrypted -> dec.bytes.decodeToString()
                com.screentrace.app.data.sync.BackupCrypto.DecryptResult.MissingPassphrase ->
                    return@withContext com.screentrace.app.data.backup.BackupCodec.DecodeResult.Invalid(
                        "此备份已加密，请先在「云端同步」设置正确的加密口令后再恢复"
                    )
                is com.screentrace.app.data.sync.BackupCrypto.DecryptResult.Failed ->
                    return@withContext com.screentrace.app.data.backup.BackupCodec.DecodeResult.Invalid(dec.reason)
            }
            com.screentrace.app.data.backup.BackupCodec.decode(plainText)
        }

    /**
     * 执行恢复（单事务）。成功后重算四页——恢复的数据与当前界面必然不一致，
     * 不重算就会出现「提示导入 8 天，今日页还是空的」。
     */
    suspend fun restoreBackup(
        file: com.screentrace.app.data.backup.BackupFile,
        overwrite: Boolean,
        importSettings: Boolean
    ): com.screentrace.app.data.backup.BackupRepository.RestoreResult? {
        val repo = backups ?: return null
        val result = runCatching {
            repo.restore(
                file = file,
                strategy = if (overwrite) {
                    com.screentrace.app.data.backup.BackupRepository.Strategy.OVERWRITE
                } else {
                    com.screentrace.app.data.backup.BackupRepository.Strategy.MERGE
                },
                importSettings = importSettings
            )
        }.getOrNull() ?: return null
        _coverage.value = pulls?.historyCoverage()
        loadAll()
        return result
    }

    /** 报告标题里的区间文案（与页面副标题同一口径，单日不带「天」）。 */
    private fun reportRangeLabel(selection: DateSelection): String = when (selection) {
        is DateSelection.Day -> "${selection.date.monthValue}月${selection.date.dayOfMonth}日 · 1天"
        is DateSelection.Range ->
            "${selection.start.monthValue}月${selection.start.dayOfMonth}日 – " +
                "${selection.end.monthValue}月${selection.end.dayOfMonth}日 · ${selection.days}天"
    }

    /**
     * 设置写盘失败不阻塞交互（DataStore 极少失败，失败也能靠内存态继续用）。
     *
     * **显式传参而不是 `suspend SettingsStore.() -> Unit`**：后者与 AppViewModel 自身的
     * `setThemeVariant` 同名，lambda 里的无接收者调用会解析到「最近的作用域」——写成
     * 接收者 lambda 时极易误调 `this@AppViewModel.setThemeVariant` 造成无限递归
     * （编译能过，运行时栈溢出）。这里用 `(SettingsStore) -> Unit` + `it.` 把歧义彻底消灭。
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
        appDetailCache.clear()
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
            com.screentrace.app.uikit.PerfProbe.measure("VM/loadAll") {
            syncDateRolloverIfNeeded()
            // CR-15 B：三份互不干扰的窗口。今日/统计各自记忆，日历固定今天 + 全量历史。
            val today = todayProvider()
            val pageSnapshot = _page.value
            val todaySel = _todaySelection.value
            val statsSel = _statsSelection.value
            val scope = rankingScope
            val historySel = historySelection(today)
            // 今日状态若被二级页完整弹层写成区间，按 CR-09 兼容规则回落今天。
            val todayEffective =
                if (todaySel is DateSelection.Day) todaySel else DateSelection.today(today)
            // 「低于几小时算少」的来源。变化时由 setLowThresholdMin 触发整页重算。
            val threshold = _lowThresholdMin.value
            // §5.7「已有缓存直接渲染」：重算期间**四个主页面也保留上一条结果**——
            // 之前只有详情页这样做，四个主页被直接清成 loading=true（data=null），
            // 换个日期/点一下「近 7 天」整页就闪一次骨架（真机反馈 #2/#3/#5 的根因）。
            // data 保留后，页面渲染旧内容直到新数据落地，无骨架、无入场重播。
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
                // 评审 P0-1：整页空态的入口判定必须看**三张表**，不能只看 day_summary。
                // 降级通道（普通用户的唯一通道）按设计不写 day_summary，用旧判据会把
                // 「库里有应用数据」判成「完全无数据」，四页一起盖空白——拉取成功却像坏了。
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
                // 与统计窗口同源时复用查询结果，避免重复查库；不同源时各查各的，
                // 两份数据同时就绪，切 tab 不需要重新加载、也不会互相覆盖。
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

                // 排行只依赖 app_usage，与日聚合无关：降级通道下它是唯一还能用的页面。
                // §7-26：从周期总结进来时按该周期统计；否则按「进入页归属状态的结束日」
                // 单日（§5.7 排行-2 不跟区间累计）。未来日（如「本月」的月末）回落今天，
                // 避免锚到还没发生的日期导致排行空白。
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
                                    // §5.7 排行-2：入口在今日页的「应用构成」卡上，卡片是**今天**
                                    // 的构成，点进去却按区间累计，两处数字对不上。
                                    // 排行默认按锚点单日，标题会自动显示「当日累计」；
                                    // 从周期总结进入时按周期窗口，标题写明周期（§7-26）。
                                    summary = rankingSummary,
                                    apps = rankingApps,
                                    appsTotalMinutes = rankingApps.sumOf { it.minutes }
                                )
                            )
                        }
                }

                // ---- 日历页：固定今天锚点 + 全量历史，与两份筛选都无关（CR-15 B）----
                // extremes 内部按 historySel 取全部 day_summary；longestDate == null
                // 等价于「整个历史都没有日聚合」，正是日历页该显示 NO_EVENT_DATA 的条件。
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
                // 归属今日 → todayEffective（与今日页双卡同源 §7-16）；归属统计 →
                // statsSel 原窗口（单日逐小时 / 区间逐日，口径随量纲）。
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
                    // 昨天/历史有聚合但今天没有（例如今天还没拉取）→ 只空今日页
                    _todayState.value = LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                } else {
                    // 卡片数字与详情页同源（§7-16）：窗口一致时直接复用上面的查询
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

                    val reconciledTodayApps = com.screentrace.app.uikit.AppBreakdownMath
                        .reconcileToScreenCap(todayApps, todaySummary.totalScreenUnlockMin)
                    val top = reconciledTodayApps.take(4)
                    val otherMinutes = reconciledTodayApps.drop(4).sumOf { it.minutes }
                    val todayTotalMinutes = todayHours.sumOf { it.minutes }
                    val todayNight = UsageCalculator.nightMinutes(todayHours)
                    val dayPercent = com.screentrace.app.uikit.AppBreakdownMath.dayPercent(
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
                    // D-07 Review 修复（P1-3）：严禁 .ifEmpty 回退全区间，统一走独立小时日质量仲裁
                    val qualifiedHourly = if (eligibleDates.isEmpty()) {
                        com.screentrace.app.contract.QualifiedHourlyDistribution(emptyList(), 0)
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
                            topAppsPerDay = com.screentrace.app.uikit.AppBreakdownMath.reconcileTopAppsPerDay(
                                allAppsByDay = repository.topAppsPerDay(statsSel, limit = Int.MAX_VALUE),
                                dailyTrend = statsTrend,
                                limit = 3
                            ),
                            clockOccupiedMin = repository.clockOccupied(statsSel).values.sum()
                        )
                    )
                }

                // §5.11：周期总结页已经打开过 → 跟随本次刷新重算（首次进入由 openPeriod 触发）。
                // 不加这个，改完日期/拉完新数据再回周期页看到的还是旧数字。
                if (_periodState.value.data != null) loadPeriod()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "数据加载失败"
                // 失败同样保留旧数据（§5.8）：页面分支是 data 优先，旧内容还在就继续展示，
                // error 只在真的什么都没有时才以 ErrorRetry 呈现。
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

    /**
     * §5.11：加载当前周期类型的总结。
     *
     * 只复用仓库已有的四个查询（dailyTrend / summary / appRanking / hourlyDistribution），
     * 不新增 DAO：换周期只是换一个 DateSelection 窗口，聚合规则全在
     * [PeriodSummaryCalculator] 里（纯函数，已有 JVM 单测）。
     * `previous` 取**上一等长窗口**的摘要（未结束时截断到相同天数），与页面上的
     * 「较上周日均」严格同源。
     */
    private var periodJob: Job? = null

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
                        com.screentrace.app.contract.QualifiedHourlyDistribution(emptyList(), 0)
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
                            topAppsPerDay = com.screentrace.app.uikit.AppBreakdownMath.reconcileTopAppsPerDay(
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
            // 若尚无任何数据才显 loading，已有数据时后台并行算完原地切换，零闪帧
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
                    // D-07 Review 修复（P1-3）：严禁 .ifEmpty 回退全区间，统一走独立小时日质量仲裁
                    val qh = if (eligibleDates.isEmpty()) {
                        com.screentrace.app.contract.QualifiedHourlyDistribution(emptyList(), 0)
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
                    hourEligibleDays = qualifiedHourly.eligibleDays
                )
                if (!period.summary.hasAnyRecord) {
                    periodCache.remove(type)
                    LoadState(data = null, empty = EmptyReason.NO_EVENT_DATA)
                } else {
                    periodCache[type] = period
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
            // 同 loadAll：翻月重算期间保留上个月的热力图，不闪骨架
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
        /** 设置默认值：每日目标 240 分钟（批 7 设置页可改、批 6a 持久化）。
         *  P2-5：单一出处 = SettingsStore，避免 UI 与持久化层各写一份 240。 */
        const val DEFAULT_GOAL_MIN = com.screentrace.app.data.prefs.SettingsStore.DEFAULT_GOAL_MIN

        /** §7-19 下拉刷新的轻冷却（毫秒）。 */
        const val PULL_REFRESH_COOLDOWN_MS = 60L * 1000

        /** 下拉刷新指示器最短展示时长（毫秒），确保转圈平滑转完约一圈再自然收起。 */
        const val PULL_REFRESH_MIN_SPIN_MS = 650L

        /** HTML 报告里的应用排行条数：报告是概览，不铺几百行（页面里另有「全部应用」）。 */
        const val REPORT_APP_LIMIT = 20
    }
}

private data class PosterQueryBundle(
    val summary: com.screentrace.app.contract.Summary,
    val daily: List<com.screentrace.app.contract.DailyPoint>,
    val apps: List<com.screentrace.app.contract.AppUsage>,
    val hours: List<com.screentrace.app.contract.HourBucket>,
    val unlock: com.screentrace.app.contract.MetricDetail,
    val notification: com.screentrace.app.contract.MetricDetail,
    val trendDaily: List<com.screentrace.app.contract.DailyPoint>,
    val trendSummary: com.screentrace.app.contract.Summary,
    val topAppsPerDay: Map<LocalDate, List<com.screentrace.app.contract.AppUsage>>,
    val monthLevels: List<com.screentrace.app.contract.CalendarLevel>
)

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
