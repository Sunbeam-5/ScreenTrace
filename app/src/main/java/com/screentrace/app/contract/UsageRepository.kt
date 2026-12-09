package com.screentrace.app.contract

import java.time.LocalDate
import java.time.YearMonth

/**
 * 「低于 x 小时」的默认阈值（分钟）。
 *
 * 与 [SettingsStore] 的默认值保持一致：设置页可选 1/2/3/4 小时，默认 2 小时。
 * 放在契约层（而不是设置层）是因为仓库接口的默认参数与 UI 文案都要引用它，
 * 让「默认 2 小时」只有一处出处。
 */
const val DEFAULT_LOW_THRESHOLD_MIN = 120

data class Summary(
    val selection: DateSelection,
    val totalDays: Int,
    /** 有任意 day_summary 行的自然日数（还原原义，供「共 N 天有记录」展示）。 */
    val recordedDays: Int,
    val hasAnyRecord: Boolean,
    val totalScreenUnlockMin: Int,
    /** D-07 方案 C+（拍板 2）：仅完整日（date < today 且 EXACT/LEGACY）均值；无合格日时为 null（UI 显示 —）。 */
    val averageScreenUnlockMin: Int?,
    val averageUnlocks: Int,
    val longestSessionMin: Int,
    /** 合格完整日数（= 日均分母）。 */
    val completeDays: Int = recordedDays,
    /** 其中属于 LEGACY 历史兼容的天数（>0 时 UI 标注「含 N 天历史未标注数据」）。 */
    val legacyCompleteDays: Int = 0,
    /** 已过去但质量为 PARTIAL / UNKNOWN 的天数。 */
    val incompleteDays: Int = 0,
    /** 窗口内是否包含未结束的今日（0 或 1）。 */
    val inProgressDays: Int = 0,
    /** 最近一次成功采集时刻（毫秒，供拍板 4「使用时长（截止今天 HH:mm）」）。 */
    val lastUpdatedAtMs: Long? = null
)

/** 趋势图每个自然日一个点；无记录日 minutes = 0 且 recorded = false（§5.6 / §7-8）。 */
data class DailyPoint(
    val date: LocalDate,
    val minutes: Int,
    val recorded: Boolean,
    val quality: String? = null,
    val dayQuality: DayQuality? = quality?.let(DayQuality::fromSingleRowQuality),
    val isToday: Boolean = false
) {
    fun isEligibleForFullDayStats(today: LocalDate): Boolean =
        recorded && !isToday && date.isBefore(today) &&
            (dayQuality == null || dayQuality == DayQuality.EXACT || dayQuality == DayQuality.LEGACY)
}

data class HourBucket(val hour: Int, val minutes: Int)

/** D-07 Review 修复（P1-3）：经独立小时日质量仲裁后的时段分布与合格分母天数。 */
data class QualifiedHourlyDistribution(
    val buckets: List<HourBucket>,
    val eligibleDays: Int
)

/**
 * 日历色档点。minutes：该日真实时长（分钟），无记录为 null——
 * 供日历点击详情直接显示（返修 P1-4：不依赖筛选区间二次查询，§7-9）。
 */
data class CalendarLevel(
    val date: LocalDate,
    val level: Int,
    val recorded: Boolean,
    val minutes: Int? = null,
    val dayQuality: DayQuality? = null,
    val isToday: Boolean = false
)

data class PullResult(val ok: Boolean, val message: String)

/**
 * §5.7 日历「连续记录」卡的数据。§5.6：streak 以 `screen_unlock_min > 0` 的自然日连续段
 * 计算截至锚点的全量历史（不限筛选区间）。currentDays = 以锚点日为末端的连续 >0 天数，
 * 锚点日非 >0（真实 0 分钟或无记录）时为 0；longest* 为截至锚点全量历史中的最长连续段，
 * 并列时取更早的一段。卡片展示「连续记录天数（currentDays）· 最长 N 天 · 委于 X」。
 */
data class StreakInfo(
    val currentDays: Int,
    val longestDays: Int,
    val longestStart: LocalDate?
)

/**
 * §5.6/§5.7：「最久的一天 / 最少的一天 / 低于阈值的一天」只统计筛选区间内的有记录日；
 * 真实 0 分钟计入 [underThresholdDays] 并参与最短竞争，无记录日不计。并列时取更早日期。
 *
 * 阈值原本写死 2 小时（字段名 `under2hDays`），现在由设置页配置（默认仍是 120 分钟）：
 * 「低于几小时算少」跟个人作息强相关，写死之后卡片标题只能跟着写死，用户改不了。
 */
data class ExtremesInfo(
    val longestDate: LocalDate?,
    val longestMinutes: Int,
    val shortestDate: LocalDate?,
    val shortestMinutes: Int,
    /** 屏幕时长低于当前阈值（默认 120 分钟）的有记录天数。 */
    val underThresholdDays: Int
)

/** CR-01（C04）：指标详情页的指标类型。 */
enum class MetricKind { UNLOCK, NOTIFICATION }

/**
 * CR-01（§4 事件覆盖范围）：数据点覆盖三态。
 * RECORDED = 事件累积窗口内（含真实 0 次的完整时段）；NO_RECORD = 窗口外无记录；
 * GAP = 拉取缺口。UI 不得把无记录画成真实的 0（§5.7）。
 */
enum class Coverage { RECORDED, NO_RECORD, GAP }

/**
 * CR-01：详情页数据点。单日逐小时（hour = 0..23）或区间逐日（hour = null）。
 * value 为主指标次数（UNLOCK=解锁数；NOTIFICATION=打扰数，与今日卡一致）。
 */
data class MetricPoint(
    val date: LocalDate,
    val hour: Int?,
    val value: Int,
    val coverage: Coverage
)

/** CR-01：通知应用归因行（解锁详情无可靠应用归因，返回空列表，§5.7 禁止伪造）。 */
data class MetricAppCount(
    val pkg: String,
    val name: String,
    val interruptions: Int,
    val seen: Int
)

/**
 * CR-01（C04）：解锁/通知详情共用的统一查询结果（§6：两个详情页共用同一
 * metricDetail 查询，禁止各写聚合逻辑；图表/数据表/卡片数字同源于此）。
 */
data class MetricDetail(
    val metric: MetricKind,
    val selection: DateSelection,
    /**
     * 本指标**有没有事件源**（事件表里至少有一条记录，即 [UsageCalculator] 的
     * `windowStart != null`）。
     *
     * 这是 `total == 0` 之外必须单独存在的第二位信息（6b-6d 评审 P1-1）：
     * - `hasEventSource = false` → 从来没抓到过这类事件（降级通道拿不到 `KEYGUARD_*`、
     *   或该机型根本不产生锁屏事件）→ UI 必须渲染「—」/「暂无…事件」；
     * - `hasEventSource = true && total == 0` → 事件源在，只是这段区间里恰好 0 次 →
     *   UI 渲染真实的 `0`。
     *
     * 少了这一位，UI 只能看到 `total = 0`，只能把「拿不到」画成「0 次」——§7-16 红线。
     */
    val hasEventSource: Boolean,
    /** 摘要：单日=当日合计；区间=区间合计（§5.7）。 */
    val total: Int,
    /** 区间态 = 有记录日日均（§5.6 AVG 分母只含记录日）；单日态为 null。 */
    val dailyAverage: Int?,
    /** 通知双指标（打扰 / 已查看）；UNLOCK 时为 null。 */
    val notification: NotificationCounts?,
    /** 数据点：单日 24 点逐小时；区间逐日。 */
    val points: List<MetricPoint>,
    /** 通知应用排行（打扰降序）；UNLOCK 恒为空列表。 */
    val appRanking: List<MetricAppCount>,
    // 解锁详情补充摘要（§5.7：最高频时段 / 每小时平均 / 最活跃日期）
    val peakHour: Int?,
    val hourlyAverage: Double?,
    val busiestDate: LocalDate?,
    /** CR-30 阶段 D（§7-66）：通知详情「已查看」维度的同源曲线/表格点集与区间日均。 */
    val secondaryPoints: List<MetricPoint> = emptyList(),
    val secondaryDailyAverage: Int? = null
) {
    /**
     * CR-30 阶段 D（§7-66）：通知详情在「打扰 / 已查看」之间切换时，
     * 返回同源的汇总、日均与逐时/逐日点集，保证图表、数据表与排行一致。
     */
    fun forNotificationSeen(bySeen: Boolean): MetricDetail {
        if (metric != MetricKind.NOTIFICATION || !bySeen) return this
        val targetPoints = if (secondaryPoints.isNotEmpty()) secondaryPoints else points
        val targetTotal = notification?.seen
            ?: targetPoints.filter { it.coverage == Coverage.RECORDED }.sumOf { it.value }
        return copy(
            total = targetTotal,
            dailyAverage = secondaryDailyAverage,
            points = targetPoints
        )
    }
}

/** CR-01：通知双指标（§5.7 详情页摘要「打扰 X 次 / 已查看 Y 次」）。 */
data class NotificationCounts(val interruptions: Int, val seen: Int)

/**
 * §5.8「权限与数据」组·应用分类管理的一行：库内出现过的包 + **当前生效**分类。
 *
 * category 已叠加用户覆盖（与排行页读到的同源），所以设置页改完再进来看到的就是新分类，
 * 不会出现「分类页显示社交、排行页显示其他」的双口径。
 */
data class AppCategoryRow(
    val pkg: String,
    val name: String,
    val category: AppCategory,
    val customCategoryName: String? = null
) {
    val categoryLabel: String get() = customCategoryName ?: category.label
}

/** 批 14d（1A）：单应用详情页逐日数据点（分钟与启动次数）。 */
data class AppDetailDay(
    val date: LocalDate,
    val minutes: Int,
    val launches: Int,
    val recorded: Boolean
)

/**
 * 批 14d（1A）：单应用详情页统一聚合结果（基于现有 `app_usage` / `notification_event` / `day_summary`，
 * 零数据库 schema 迁移，不编造单应用分小时分布）。
 */
data class AppDetailData(
    val pkg: String,
    val name: String,
    val category: AppCategory,
    val selection: DateSelection,
    val totalMinutes: Int,
    val activeDays: Int,
    val dailyAverageMin: Int?,
    val totalLaunches: Int,
    val peakDate: LocalDate?,
    val peakMinutes: Int,
    /** 占同期物理亮屏总时长（`screenMin`，不扣锁屏）百分比（>= 0，不静默截断 >100% 异常值）；无同期亮屏数据时为 null。 */
    val sharePercent: Int?,
    val dailyPoints: List<AppDetailDay>,
    /** 是否有通知事件源（false 时 UI 显示「暂无通知记录」，严禁画假 0）。 */
    val hasNotificationSource: Boolean,
    val notificationInterruptions: Int,
    val notificationSeen: Int,
    /** 当前是否位于统计排除列表（排除不影响详情页查看历史，仅隐藏于应用构成与排行）。 */
    val excluded: Boolean,
    /** v1.1.0：用户自定义分类名称（null 表示使用内置 [category]）。 */
    val customCategoryName: String? = null
) {
    val categoryLabel: String get() = customCategoryName ?: category.label
}

/**
 * 数据层契约（§6「定契约」第一步）。UI / ViewModel 只依赖这个接口，
 * 不直接执行 Room 查询、日期聚合或业务计算。
 *
 * 契约扩展 v0.2（Kimi 评审 S01）：补 streak / extremes / monthLevels，
 * calendarLevels 更名 yearLevels——均为 App 侧接口扩展，不触碰 §1–§4 数据口径。
 *
 * TODO(§6)：真实实现为 RoomUsageRepository（Room + Shizuku + WorkManager），
 * 查询按 §5.6 的设备本地自然日；所有聚合统一走 UsageCalculator。
 */
interface UsageRepository {
    /**
     * 「库里有东西吗」——`day_summary` / `app_usage` / `hour_usage` **任一非空**。
     *
     * 与 [Summary.hasAnyRecord] 是两个问题，**不能互相替代**（6b-6d 评审 P0-1）：
     * `hasAnyRecord` 只数 `day_summary`，而降级通道按设计不写 `day_summary`，
     * 于是「库里明明有 2 个应用的排行数据」会被判成「完全无数据」，四页统一盖空白。
     * 整页空态的入口判定必须用本方法。
     */
    suspend fun hasAnyData(): Boolean

    /** 同 [hasAnyData]，但只看 [selection] 区间（日期筛选的「该时段有无数据」拦截用）。 */
    suspend fun hasDataIn(selection: DateSelection): Boolean

    /** 当前库里最近一个有记录的自然日（用于切换远端设备后自动定位到有数据的日期）。 */
    suspend fun latestRecordedDate(): LocalDate? = null

    /** 指定月份内存在任意有效记录的自然日集合（day_summary / app_usage / hour_usage 任一有有效记录）。 */
    suspend fun recordedDatesInMonth(yearMonth: YearMonth): Set<LocalDate> = emptySet()

    suspend fun summary(selection: DateSelection): Summary
    suspend fun dailyTrend(selection: DateSelection): List<DailyPoint>
    suspend fun appRanking(selection: DateSelection, limit: Int = 20): List<AppUsage>
    suspend fun hourlyDistribution(selection: DateSelection): List<HourBucket>

    /** D-07 方案 C+（P1-3 收紧）：按指定合格日期集合汇总时段分布（仅汇总 EXACT/LEGACY 小时日）。 */
    suspend fun hourlyDistributionForDates(dates: List<LocalDate>): List<HourBucket> = emptyList()

    /**
     * D-07 Review 修复（P1-3）：对候选完整日执行四类小时日资格仲裁，返回合格小时桶与实际分母天数。
     * 默认实现兼容测试 Fake。
     */
    suspend fun qualifiedHourlyDistribution(dates: List<LocalDate>): QualifiedHourlyDistribution {
        if (dates.isEmpty()) return QualifiedHourlyDistribution(emptyList(), 0)
        return QualifiedHourlyDistribution(
            buckets = hourlyDistributionForDates(dates),
            eligibleDays = dates.size
        )
    }

    /** D-07 方案 C+（拍板 4）：最近一次成功拉取的本地时间戳（用于「使用时长（截止今天 HH:mm）」）。 */
    suspend fun latestOkPulledAt(): Long? = null

    /**
     * 趋势图「点柱看详情」（§5.7-5）：区间内**每个自然日**的 top N 应用（按 minutes 降序）。
     *
     * 为什么要按日而不是区间聚合：浮层回答的是「这一天时间花在哪了」，与区间排行是两个问题。
     * 默认实现返回空 Map（降级通道没有逐日应用数据时，浮层退化为只显示当日总时长）。
     */
    suspend fun topAppsPerDay(
        selection: DateSelection,
        limit: Int = 3
    ): Map<LocalDate, List<AppUsage>> = emptyMap()

    /** 月视图：任意月份整月的色档（§5.6 锚点决定初始月份，允许前后翻月）。 */
    suspend fun monthLevels(yearMonth: YearMonth): List<CalendarLevel>

    /** 年视图：截至锚点的过去 weeks 周（默认 20 周，§5.6/§5.7）。 */
    suspend fun yearLevels(
        anchor: LocalDate,
        weeks: Int = 20,
        lowThresholdMin: Int = DEFAULT_LOW_THRESHOLD_MIN
    ): List<CalendarLevel>

    /** 连续记录卡：截至锚点的全量历史 streak（§5.6，筛选区间之外的历史也计入）。 */
    suspend fun streak(anchor: LocalDate): StreakInfo

    /**
     * 统计/日历双卡：筛选区间内有记录日的极值（§5.6/§5.7）。
     *
     * [lowThresholdMin] 是「低于多少分钟算少」的阈值，来自设置页（默认 120）。
     * 放在参数里而不是让实现去读 DataStore：仓库层保持纯查询，配置由 ViewModel 注入，
     * 单测才能直接钉不同阈值的边界行为。
     */
    suspend fun extremes(
        selection: DateSelection,
        lowThresholdMin: Int = DEFAULT_LOW_THRESHOLD_MIN
    ): ExtremesInfo

    /**
     * CR-01（C04）：解锁/通知详情统一查询。两详情页、卡片数字、图表与数据表
     * 必须同源于此（§7-16），禁止各写聚合逻辑。
     */
    /**
     * CR-28：「占用时钟时长」（会话区间跨来源 UNION）——区间内逐日会话并集分钟
     * （跨午夜按自然日裁剪、只计 SCREEN）。**独立副指标**，与总使用时长（SUM）
     * 不得混为一谈（双机同时用 1h：SUM=2h、UNION=1h）。默认空实现＝无会话数据。
     */
    suspend fun clockOccupied(selection: DateSelection): Map<LocalDate, Int> = emptyMap()

    suspend fun metricDetail(metric: MetricKind, selection: DateSelection): MetricDetail

    /**
     * §5.8「权限与数据」组：分类管理列表（全库出现过的包）。
     *
     * 默认实现返回空列表——降级/预览环境没有库时设置页显示「暂无应用记录」，
     * 而不是画一个空壳列表（§6 不画假界面）。
     */
    suspend fun appCategories(): List<AppCategoryRow> = emptyList()

    /** 批 14d（1A）：单应用详情查询（默认 null 兼容既有测试 Fake）。 */
    suspend fun appDetail(pkg: String, selection: DateSelection): AppDetailData? = null

    suspend fun pullLatest(): PullResult
}
