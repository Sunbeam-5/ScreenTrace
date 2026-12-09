package com.screentrace.app.uikit

import com.screentrace.app.contract.AppUsage

/**
 * CR-07 §4.4：应用构成卡的**纯数据部分**（色带与行式图例共用的同一份行模型）。
 *
 * 单独抽出来是为了能在 JVM 单测里钉死两件容易写错的事：
 * ① 颜色按「可见段顺序」分配 1→5，而不是让「其他」永远拿第 5 色（应用不足 4 个时会跳色，
 *    色带与列表的圆点就对不上了）；② 整数百分比用最大余数法，合计必须正好 100。
 */
data class BreakdownRow(
    val name: String,
    val pkg: String,
    val minutes: Int,
    val percent: Int,
    /** 对应 palette.chart1~5 的下标（0 基）。 */
    val colorIndex: Int
)

object AppBreakdownMath {

    /** 规格 §4.4：前 4 个应用 + 其他，最多 5 段。 */
    const val MAX_SEGMENTS = 5

    fun rows(topApps: List<AppUsage>, otherMinutes: Int): List<BreakdownRow> {
        val visible = buildList {
            topApps.forEach { app ->
                if (app.minutes > 0) add(Triple(app.name, app.pkg, app.minutes))
            }
            // 「其他」用固定伪包名，AppIcon 取不到图标时会回退首字母「其」。
            if (otherMinutes > 0) add(Triple("其他", "_other_", otherMinutes))
        }
        if (visible.isEmpty()) return emptyList()
        val total = visible.sumOf { it.third }
        if (total <= 0) return emptyList()

        // 与时段分布共用同一套最大余数法（PercentMath），避免两处各写一份、口径慢慢漂移。
        val percents = PercentMath.distribute(visible.map { it.third })

        return visible.mapIndexed { index, (name, pkg, minutes) ->
            BreakdownRow(
                name = name,
                pkg = pkg,
                minutes = minutes,
                percent = percents[index],
                colorIndex = index.coerceAtMost(MAX_SEGMENTS - 1)
            )
        }
    }

    /**
     * CR-30-R11 第 0 步（UI 诚实化）：日间占比纯计算。
     *
     * 分母（当日时段总分钟数）<= 0 时返回 `null` 而非 0——`Int` 无法区分「缺分母」与
     * 「真实全夜间 0%」，下游 `right = 100 - left` 会把缺分母伪造成「日间 0% / 夜间 100%」。
     */
    fun dayPercent(totalMinutes: Int, nightMinutes: Int): Int? {
        if (totalMinutes <= 0) return null
        val clampedNight = nightMinutes.coerceIn(0, totalMinutes)
        return ((totalMinutes - clampedNight) * 100 / totalMinutes).coerceIn(0, 100)
    }

    /** 日间 / 夜间双侧展示百分比；缺分母时返回 `null`，不得补出 0% / 100%。 */
    data class DayNightSplit(val dayPercent: Int, val nightPercent: Int)

    fun dayNightSplit(dayPercent: Int?): DayNightSplit? {
        if (dayPercent == null) return null
        val left = dayPercent.coerceIn(0, 100)
        return DayNightSplit(dayPercent = left, nightPercent = 100 - left)
    }

    /**
     * 将应用时长列表按比例对齐到当日亮屏解锁时长上限（最大余数法整数分配）：
     * 当分屏、画中画或单包四舍五入累加导致 `sum(apps.minutes) > capMinutes` 时，
     * 按原始占比等比缩放使总和严格等于 `capMinutes`，保证「使用时间」与「应用构成合计」
     * 口径一致，同时保持应用排序与相对占比不变。
     */
    fun reconcileToScreenCap(apps: List<AppUsage>, capMinutes: Int): List<AppUsage> {
        if (capMinutes <= 0 || apps.isEmpty()) return apps
        val positive = apps.filter { it.minutes > 0 }
        if (positive.isEmpty()) return apps
        val rawTotal = positive.sumOf { it.minutes }
        if (rawTotal <= capMinutes) return apps

        val exact = positive.map { it.minutes.toDouble() * capMinutes.toDouble() / rawTotal.toDouble() }
        val floors = exact.map { it.toInt() }.toMutableList()
        var remainder = capMinutes - floors.sum()
        if (remainder > 0) {
            val order = exact.indices.sortedWith(
                compareByDescending<Int> { exact[it] - floors[it] }.thenBy { it }
            )
            for (idx in order) {
                if (remainder <= 0) break
                floors[idx] += 1
                remainder -= 1
            }
        }
        return positive.mapIndexedNotNull { idx, app ->
            val m = floors[idx]
            if (m > 0) app.copy(minutes = m) else null
        }
    }

    /**
     * 对逐日全量应用列表按对应日期的亮屏上限做同口径收敛后再截取前 [limit] 名，
     * 保证「统计页趋势图点柱前 3 应用」与「今日页应用构成」分钟数严格一致。
     */
    fun reconcileTopAppsPerDay(
        allAppsByDay: Map<java.time.LocalDate, List<AppUsage>>,
        dailyTrend: List<com.screentrace.app.contract.DailyPoint>,
        limit: Int = 3
    ): Map<java.time.LocalDate, List<AppUsage>> {
        val capByDate = dailyTrend
            .filter { it.recorded && it.minutes > 0 }
            .associate { it.date to it.minutes }
        return allAppsByDay.mapValues { (date, apps) ->
            val cap = capByDate[date] ?: 0
            reconcileToScreenCap(apps, cap).take(limit)
        }
    }
}
