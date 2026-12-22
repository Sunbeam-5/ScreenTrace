package com.screentrace.app.ui

import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.CalendarLevel
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.ExtremesInfo
import com.screentrace.app.contract.MetricDetail
import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.contract.StreakInfo
import com.screentrace.app.contract.Summary
import com.screentrace.app.contract.UsageCalculator
import java.time.LocalDate

/**
 * CR-17：纯确认类文案（不需用户采取行动、不需留存）走 2.5s 自绘短时条。
 * 白名单未命中一律常驻（安全默认）——失败/需引导类文案绝不能被几秒抹掉。
 */
private val TRANSIENT_NOTICE_PREFIXES = listOf(
    // 中文确认前缀
    "已导出", "已保存", "已恢复", "云端配置已保存", "云端配置与新加密口令已保存",
    "连接成功", "已上传", "刚刚已更新", "已复制", "已发送",
    "已新增", "已将", "已删除", "提醒时间已更新", "已清除", "已切回", "已切换", "已并入",
    "该时段尚无数据",
    "Google Drive Client ID 已保存", "Google Drive 连接成功", "Google Drive 加密口令已保存",
    "Google Drive 新加密口令已保存",
    // 英文确认前缀（Phase 5 P1-2）
    "Exported", "Saved", "Restored", "Cloud config", "Connected", "Connection successful",
    "Uploaded", "Updated", "Copied", "Sent", "Added", "Deleted", "Cleared",
    "Switched", "Merged", "Poster saved", "Test notification sent",
    "No data in this period",
    "Google Drive Client ID saved", "Google Drive connected", "Google Drive passphrase",
    "New Google Drive passphrase saved", "Cloud encryption passphrase cleared"
)

fun isTransientNotice(message: String): Boolean =
    TRANSIENT_NOTICE_PREFIXES.any { message.startsWith(it, ignoreCase = true) } &&
        !message.contains("失败") &&
        !message.contains("fail", ignoreCase = true) &&
        !message.contains("error", ignoreCase = true)

/** Phase 5（P1-2）：设置首页「导出与备份」卡片的结构化云同步健康态（不解析展示文案）。 */
enum class CloudBackupHealth {
    LOCAL_ONLY,
    SYNCED,
    NEEDS_ATTENTION
}

/** 短时提示带序号：连发同文案也要重启 2.5s 计时（`LaunchedEffect` 的 key 会变）。 */
data class TransientNotice(
    val text: String,
    val seq: Int,
    @androidx.annotation.StringRes val messageRes: Int? = null
)

/** CR-30 阶段 B（§7-64）：设置首页分类入口，点入对应三级子页。 */
enum class SettingsCategory(val title: String, val subtitle: String) {
    DATA("目标与采集", "每日目标、统计口径与权限"),
    BACKUP("导出与备份", "本地备份、导出、云同步与多设备"),
    REMINDERS("通知与提醒", "周期总结推送与掉线提醒"),
    AI("AI 分析", "模型接口配置与助手联网回答"),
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

    /** 屏迹助手（全屏对话页，支持本机离线问答与联网 BYOK 回答）。 */
    data class Assistant(val returnTo: AppPage = Today) : AppPage

    /** §5.8「权限与数据」组：应用分类管理（二级页）。 */
    data class AppCategories(val returnTo: AppPage = Today) : AppPage

    /** §5.10 云端同步配置（二级页，真机反馈 #3：配置不平铺在设置页）。 */
    data class CloudSync(val returnTo: AppPage = Today) : AppPage

    /** 批 14d（1A）：单应用详情页（可从今日页应用构成、排行页或排除列表进入）。 */
    data class AppDetail(
        val pkg: String,
        val name: String,
        val returnTo: AppPage = Today,
        val anchorDate: java.time.LocalDate? = null
    ) : AppPage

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
            is Assistant -> mainOf(page.returnTo)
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
    val topAppsPerDay: Map<LocalDate, List<AppUsage>> = emptyMap(),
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
