package com.screentrace.app.data.export

import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.HourBucket
import com.screentrace.app.contract.Summary
import com.screentrace.app.contract.UsageCalculator
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * §5.8 / §7-12：导出 HTML 报告所需的数据。
 *
 * 所有字段都由**仓库既有查询**产出（与页面同源，§7-12「导出内容与页内数字必须同源」），
 * 本类只负责排版，不做任何二次聚合——否则「页面 6h12m、报告 6h30m」的经典对不上又回来了。
 */
data class HtmlReportInput(
    /** 区间文案，例：`11月6日 – 11月12日 · 7天`。 */
    val rangeLabel: String,
    /** 导出时刻文案，例：`2026-11-12 08:10`。 */
    val exportedAt: String,
    val summary: Summary,
    val daily: List<DailyPoint>,
    val apps: List<AppUsage>,
    val hours: List<HourBucket>,
    val appVersion: String,
    /** 导出前可勾选「隐藏应用名称」：只留占比与颜色（§5.11 分享与导出）。 */
    val hideAppNames: Boolean = false,
    /** 每日目标（分钟），用于进度条与参考线；null 表示不展示。 */
    val dailyGoalMin: Int? = null,
    /** v1.1.0：设备名称标签（可选，用于 Hero 卡片展示）。 */
    val deviceLabel: String? = null
)

/**
 * 自包含 HTML 报告（v1.1.0 清新卡片风重设计，§7-12）。
 *
 * 硬约束——**不引用任何外部资源**：没有 CDN、没有在线字体、没有 `<script>`、
 * 没有 `<link>`、没有 `<img src="http...">`、CSS 无 `url()` / `@import`。
 * 断网打开与联网打开完全一致；自动适配深浅色模式与打印排版；动态文本一律过 [escape]。
 */
object HtmlReportExporter {

    /** SAF 建议文件名：`screen-time-report-YYYYMMDD-HHmm.html`。 */
    fun fileName(at: LocalDateTime): String =
        "screen-time-report-${at.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))}.html"

    /** 报告图表配色（与 App 清新薄荷系呼应，浅深色下均具清晰区分度）。 */
    private val CHART_COLORS = listOf(
        "#1B6B5A", "#2B6E8C", "#5E4388", "#8B3E62", "#9A4E33",
        "#8D6E2A", "#4A7A3A", "#4D5E6B", "#26828E", "#9C6631"
    )

    fun build(input: HtmlReportInput): String {
        val s = input.summary
        val appsTotal = input.apps.sumOf { it.minutes }
        val maxDaily = input.daily.maxOfOrNull { if (it.recorded) it.minutes else 0 } ?: 0
        val maxHour = input.hours.maxOfOrNull { it.minutes } ?: 0

        return buildString {
            appendLine("<!DOCTYPE html>")
            appendLine("<html lang=\"zh-CN\">")
            appendLine("<head>")
            appendLine("<meta charset=\"utf-8\">")
            appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            appendLine("<title>屏迹 · 使用报告</title>")
            appendLine("<style>")
            appendLine(CSS)
            appendLine("</style>")
            appendLine("</head>")
            appendLine("<body>")
            appendLine("<main>")

            // ---- Hero 头部卡片 ----
            appendLine("<header class=\"hero\">")
            appendLine("<div class=\"hero-top\">")
            appendLine("<span class=\"brand\">屏迹 ScreenTrace</span>")
            input.deviceLabel?.takeIf { it.isNotBlank() }?.let { dev ->
                appendLine("<span class=\"pill\">${escape(dev)}</span>")
            }
            appendLine("</div>")
            appendLine("<h1>屏迹 · 使用报告</h1>")
            appendLine("<div class=\"hero-meta\">")
            appendLine("<span class=\"range-pill\">${escape(input.rangeLabel)}</span>")
            appendLine("<span class=\"meta-text\">导出时间 ${escape(input.exportedAt)} · v${escape(input.appVersion)}</span>")
            appendLine("</div>")
            appendLine("</header>")

            if (!s.hasAnyRecord && appsTotal == 0) {
                appendLine("<section class=\"card-block\"><p class=\"empty\">该区间没有可用记录。可能是尚未授权拉取，或系统未保留这段时间的数据。</p></section>")
                appendLine("</main></body></html>")
                return@buildString
            }

            // ---- 核心概览 2x2 Bento ----
            appendLine("<section class=\"card-block\">")
            appendLine("<div class=\"sec-head\"><h2>核心概览</h2><span class=\"sec-sub\">同源统计口径</span></div>")
            appendLine("<div class=\"kpi-grid\">")
            appendLine(kpiCard("屏幕使用合计", UsageCalculator.formatDuration(s.totalScreenUnlockMin), accent = true))
            appendLine(kpiCard("完整日日均", s.averageScreenUnlockMin?.let { UsageCalculator.formatDuration(it) } ?: "—"))
            appendLine(kpiCard("日均解锁", if (s.averageUnlocks > 0) "${s.averageUnlocks} 次" else "—"))
            appendLine(kpiCard("有记录天数", "${s.recordedDays} / ${s.totalDays} 天"))
            appendLine("</div>")
            input.dailyGoalMin?.takeIf { it > 0 }?.let { goal ->
                val goalText = UsageCalculator.formatDuration(goal)
                val avg = s.averageScreenUnlockMin
                appendLine("<div class=\"goal-box\">")
                if (avg != null) {
                    val pct = (avg * 100 / goal).coerceAtLeast(0)
                    val barPct = pct.coerceIn(0, 100)
                    val overClass = if (avg > goal) " over" else ""
                    appendLine("<div class=\"goal-head\"><span>每日目标进度</span><span class=\"num\">日均 ${escape(UsageCalculator.formatDuration(avg))} / ${escape(goalText)}（$pct%）</span></div>")
                    appendLine("<div class=\"track\"><span class=\"fill$overClass\" style=\"width:$barPct%\"></span></div>")
                } else {
                    appendLine("<div class=\"goal-head\"><span>每日目标</span><span class=\"num\">日均 — / ${escape(goalText)}</span></div>")
                }
                appendLine("</div>")
            }
            appendLine("</section>")

            // ---- 每日使用趋势与明细 ----
            if (input.daily.isNotEmpty()) {
                val goalRef = input.dailyGoalMin?.takeIf { it > 0 }
                val chartMax = maxOf(maxDaily, goalRef ?: 0, 1)
                appendLine("<section class=\"card-block\">")
                appendLine("<div class=\"sec-head\"><h2>每日使用</h2><span class=\"sec-sub\">共 ${input.daily.size} 天</span></div>")
                if (input.daily.size <= 31) {
                    appendLine("<div class=\"daily-chart\">")
                    if (goalRef != null && goalRef <= chartMax) {
                        val goalBottom = (goalRef * 100 / chartMax).coerceIn(4, 96)
                        appendLine("<div class=\"goal-line\" style=\"bottom:$goalBottom%\"><span>目标 ${escape(UsageCalculator.formatDuration(goalRef))}</span></div>")
                    }
                    appendLine("<div class=\"daily-bars\">")
                    input.daily.forEach { point ->
                        val minutes = if (point.recorded) point.minutes else 0
                        val height = if (point.recorded) (minutes * 100 / chartMax).coerceIn(4, 100) else 0
                        val over = goalRef != null && point.recorded && minutes > goalRef
                        val barClass = when {
                            !point.recorded -> "dbar empty-bar"
                            over -> "dbar over"
                            else -> "dbar"
                        }
                        val label = "${point.date.dayOfMonth}"
                        appendLine(
                            "<div class=\"dcol\">" +
                                "<span class=\"dtrack\"><span class=\"$barClass\" style=\"height:$height%\"></span></span>" +
                                "<span class=\"dlabel\">${escape(label)}</span>" +
                                "</div>"
                        )
                    }
                    appendLine("</div></div>")
                }
                appendLine("<table class=\"data-table\">")
                appendLine("<thead><tr><th>日期</th><th>时长</th><th class=\"bar-col\">占比</th></tr></thead>")
                appendLine("<tbody>")
                input.daily.forEach { point ->
                    val minutes = if (point.recorded) point.minutes else 0
                    val width = if (maxDaily > 0 && point.recorded) {
                        (minutes * 100 / maxDaily).coerceIn(0, 100)
                    } else 0
                    val overClass = if (goalRef != null && point.recorded && minutes > goalRef) " over" else ""
                    appendLine(
                        "<tr><td class=\"num\">${escape(dayLabel(point))}</td>" +
                            "<td class=\"num\">${if (point.recorded) escape(UsageCalculator.formatDuration(minutes)) else "<span class=\"muted\">无记录</span>"}</td>" +
                            "<td class=\"bar-col\">" +
                            "<span class=\"track\"><span class=\"fill$overClass\" style=\"width:$width%\"></span></span>" +
                            "</td></tr>"
                    )
                }
                appendLine("</tbody></table>")
                appendLine("</section>")
            }

            // ---- 应用排行 ----
            if (input.apps.isNotEmpty()) {
                appendLine("<section class=\"card-block\">")
                appendLine("<div class=\"sec-head\"><h2>应用排行</h2><span class=\"sec-sub\">共 ${input.apps.size} 款</span></div>")
                if (input.hideAppNames) {
                    appendLine("<p class=\"sub\">已隐藏应用名称，仅显示占比与颜色。</p>")
                }
                appendLine("<table class=\"data-table app-table\">")
                appendLine("<thead><tr><th>应用</th><th>分类</th><th>时长</th><th>占比</th></tr></thead>")
                appendLine("<tbody>")
                input.apps.forEachIndexed { index, app ->
                    val percent = if (appsTotal > 0) app.minutes * 100 / appsTotal else 0
                    val color = CHART_COLORS[index % CHART_COLORS.size]
                    val label = if (input.hideAppNames) "应用 ${index + 1}" else app.name
                    val catText = if (input.hideAppNames && app.categoryLabel != app.category.label) {
                        "自定义分类"
                    } else {
                        app.categoryLabel
                    }
                    appendLine(
                        "<tr>" +
                            "<td><div class=\"app-cell\"><span class=\"dot\" style=\"background:$color\"></span>" +
                            "<span class=\"app-name\">${escape(label)}</span></div>" +
                            "<span class=\"mini-track\"><span class=\"mini-fill\" style=\"width:${percent.coerceIn(0, 100)}%;background:$color\"></span></span></td>" +
                            "<td><span class=\"cat-pill\">${escape(catText)}</span></td>" +
                            "<td class=\"num\">${escape(UsageCalculator.formatDuration(app.minutes))}</td>" +
                            "<td>$percent%</td>" +
                            "</tr>"
                    )
                }
                appendLine("</tbody></table>")
                appendLine(
                    "<p class=\"footnote\">应用时长合计 ${escape(UsageCalculator.formatDuration(appsTotal))}；" +
                        "各应用相加可能大于屏幕使用合计（同一时段多个应用并行时各自计数）。</p>"
                )
                appendLine("</section>")
            }

            // ---- 时段分布（四段概览 + 24h 胶囊柱图）----
            if (input.hours.any { it.minutes > 0 }) {
                val sortedHours = input.hours.sortedBy { it.hour }
                val hourTotal = sortedHours.sumOf { it.minutes }.coerceAtLeast(1)
                val periods = listOf(
                    "凌晨" to sortedHours.filter { it.hour in 0..5 }.sumOf { it.minutes },
                    "上午" to sortedHours.filter { it.hour in 6..11 }.sumOf { it.minutes },
                    "下午" to sortedHours.filter { it.hour in 12..17 }.sumOf { it.minutes },
                    "晚间" to sortedHours.filter { it.hour in 18..23 }.sumOf { it.minutes }
                )
                val peakHour = sortedHours.maxByOrNull { it.minutes }?.hour
                appendLine("<section class=\"card-block\">")
                appendLine(
                    "<div class=\"sec-head\"><h2>时段分布</h2>" +
                        (if (peakHour != null) "<span class=\"sec-sub\">高峰 %02d:00</span>".format(peakHour) else "") +
                        "</div>"
                )
                appendLine("<div class=\"period-grid\">")
                periods.forEach { (name, min) ->
                    val pct = min * 100 / hourTotal
                    appendLine(
                        "<div class=\"period-card\">" +
                            "<span class=\"pk\">${escape(name)}</span>" +
                            "<span class=\"pv num\">$pct%</span>" +
                            "<span class=\"ps num\">${escape(UsageCalculator.formatDuration(min))}</span>" +
                            "</div>"
                    )
                }
                appendLine("</div>")
                appendLine("<div class=\"hours\">")
                val byHour = sortedHours.associateBy { it.hour }
                for (h in 0..23) {
                    val bucketMin = byHour[h]?.minutes ?: 0
                    val height = if (maxHour > 0 && bucketMin > 0) {
                        (bucketMin * 100 / maxHour).coerceIn(6, 100)
                    } else 0
                    val peakClass = if (h == peakHour && bucketMin > 0) " peak" else ""
                    appendLine(
                        "<div class=\"hour\">" +
                            "<span class=\"hbar\"><span class=\"hfill$peakClass\" style=\"height:$height%\"></span></span>" +
                            "<span class=\"hlabel num\">${if (h % 3 == 0) "$h" else ""}</span>" +
                            "</div>"
                    )
                }
                appendLine("</div>")
                appendLine("</section>")
            }

            // ---- 口径说明 ----
            appendLine("<section class=\"card-block notes-card\">")
            appendLine("<h2>口径说明</h2>")
            appendLine("<ul class=\"notes\">")
            appendLine("<li>时长取系统使用记录的屏幕会话，与应用自身统计存在分钟级差异。</li>")
            appendLine("<li>日均只除以有记录的自然日；无记录日不按 0 参与平均。</li>")
            appendLine("<li>本报告为离线单文件，不含任何外部资源与脚本，断网与打印均可正常阅读。</li>")
            appendLine("</ul>")
            appendLine("</section>")

            appendLine("</main>")
            appendLine("</body>")
            appendLine("</html>")
        }
    }

    /**
     * v1.1.0：分享长图的离线 HTML 版本，复用同一份 [PngPosterData] 与勾选的 6 大模块。
     * 硬约束同 [build]：零脚本、零外链、支持深浅色与打印，勾选隐藏应用名时同步脱敏自定义分类名。
     */
    fun buildFromPoster(data: PngPosterData, deviceLabel: String? = null): String {
        val s = data.summary
        val appsTotal = data.apps.sumOf { it.minutes }
        val maxDaily = data.trendDaily.maxOfOrNull { if (it.recorded) it.minutes else 0 } ?: 0
        val maxHour = data.hours.maxOfOrNull { it.minutes } ?: 0
        val modules = data.modules

        return buildString {
            appendLine("<!DOCTYPE html>")
            appendLine("<html lang=\"zh-CN\">")
            appendLine("<head>")
            appendLine("<meta charset=\"utf-8\">")
            appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            appendLine("<title>屏迹 · 使用报告</title>")
            appendLine("<style>")
            appendLine(CSS)
            appendLine("</style>")
            appendLine("</head>")
            appendLine("<body>")
            appendLine("<main>")

            // ---- Hero 头部卡片 ----
            appendLine("<header class=\"hero\">")
            appendLine("<div class=\"hero-top\">")
            appendLine("<span class=\"brand\">屏迹 ScreenTrace</span>")
            deviceLabel?.takeIf { it.isNotBlank() }?.let { dev ->
                appendLine("<span class=\"pill\">${escape(dev)}</span>")
            }
            appendLine("</div>")
            appendLine("<h1>屏迹 · ${escape(data.range.label)}使用报告</h1>")
            appendLine("<div class=\"hero-meta\">")
            appendLine("<span class=\"range-pill\">${escape(data.rangeLabel)}</span>")
            appendLine("<span class=\"meta-text\">导出时间 ${escape(data.exportedAt)} · v${escape(data.appVersion)}</span>")
            appendLine("</div>")
            appendLine("</header>")

            if (!data.hasAnyContent) {
                appendLine("<section class=\"card-block\"><p class=\"empty\">该区间没有可用记录。</p></section>")
                appendLine("</main></body></html>")
                return@buildString
            }

            // ---- 模块 1：目标圆环（核心概览 + 目标进度）----
            if (PngExportModule.HERO_RING in modules) {
                val isSingleDay = data.range == PngExportRange.TODAY
                val mainMinutes = if (isSingleDay) s.totalScreenUnlockMin else s.averageScreenUnlockMin
                val mainLabel = if (isSingleDay) "今日屏幕使用" else "完整日日均"
                val mainValueText = mainMinutes?.let { UsageCalculator.formatDuration(it) } ?: "—"
                appendLine("<section class=\"card-block\">")
                appendLine("<div class=\"sec-head\"><h2>使用概览</h2><span class=\"sec-sub\">有记录 ${s.recordedDays} / ${s.totalDays} 天</span></div>")
                appendLine("<div class=\"kpi-grid\">")
                appendLine(kpiCard(mainLabel, mainValueText, accent = true))
                if (!isSingleDay) {
                    appendLine(kpiCard("区间合计", UsageCalculator.formatDuration(s.totalScreenUnlockMin)))
                } else {
                    val dayPct = data.dayPercent?.let { "$it%" } ?: "—"
                    appendLine(kpiCard("日间占比 (06–22时)", dayPct))
                }
                appendLine("</div>")
                if (data.dailyGoalMin > 0 && mainMinutes != null) {
                    val pct = (mainMinutes * 100 / data.dailyGoalMin).coerceAtLeast(0)
                    val over = mainMinutes > data.dailyGoalMin
                    val fillClass = if (over) "fill over" else "fill"
                    appendLine("<div class=\"goal-box\">")
                    appendLine(
                        "<div class=\"goal-head\"><span>每日目标进度</span>" +
                            "<span class=\"num\">${escape(UsageCalculator.formatDuration(mainMinutes))} / " +
                            "${escape(UsageCalculator.formatDuration(data.dailyGoalMin))}（$pct%）</span></div>"
                    )
                    appendLine("<span class=\"track\"><span class=\"$fillClass\" style=\"width:${pct.coerceAtMost(100)}%\"></span></span>")
                    appendLine("</div>")
                }
                appendLine("</section>")
            }

            // ---- 模块 2：解锁与通知 ----
            if (PngExportModule.UNLOCK_NOTIFICATION in modules) {
                val unlockText = data.unlock?.total?.let { "$it 次" }
                    ?: if (s.averageUnlocks > 0) "日均 ${s.averageUnlocks} 次" else "—"
                val notifText = data.notification?.total?.let { "$it 条" } ?: "—"
                appendLine("<section class=\"card-block\">")
                appendLine("<div class=\"sec-head\"><h2>解锁与通知</h2><span class=\"sec-sub\">${escape(data.range.label)}</span></div>")
                appendLine("<div class=\"kpi-grid\">")
                appendLine(kpiCard("解锁次数", unlockText))
                appendLine(kpiCard("通知数量", notifText))
                appendLine("</div>")
                appendLine("</section>")
            }

            // ---- 模块 3：应用构成 ----
            if (PngExportModule.APP_BREAKDOWN in modules && data.apps.isNotEmpty()) {
                appendLine("<section class=\"card-block\">")
                appendLine("<div class=\"sec-head\"><h2>应用构成</h2><span class=\"sec-sub\">共 ${data.apps.size} 款</span></div>")
                if (data.hideAppNames) {
                    appendLine("<p class=\"sub\">已隐藏应用名称与自定义分类名，仅显示占比与颜色。</p>")
                }
                appendLine("<table class=\"data-table app-table\">")
                appendLine("<thead><tr><th>应用</th><th>分类</th><th>时长</th><th>占比</th></tr></thead>")
                appendLine("<tbody>")
                data.apps.forEachIndexed { index, app ->
                    val percent = if (appsTotal > 0) app.minutes * 100 / appsTotal else 0
                    val color = CHART_COLORS[index % CHART_COLORS.size]
                    val label = if (data.hideAppNames) "应用 ${index + 1}" else app.name
                    val catText = if (data.hideAppNames && app.categoryLabel != app.category.label) {
                        "自定义分类"
                    } else {
                        app.categoryLabel
                    }
                    appendLine(
                        "<tr>" +
                            "<td><div class=\"app-cell\"><span class=\"dot\" style=\"background:$color\"></span>" +
                            "<span class=\"app-name\">${escape(label)}</span></div>" +
                            "<span class=\"mini-track\"><span class=\"mini-fill\" style=\"width:${percent.coerceIn(0, 100)}%;background:$color\"></span></span></td>" +
                            "<td><span class=\"cat-pill\">${escape(catText)}</span></td>" +
                            "<td class=\"num\">${escape(UsageCalculator.formatDuration(app.minutes))}</td>" +
                            "<td>$percent%</td>" +
                            "</tr>"
                    )
                }
                appendLine("</tbody></table>")
                appendLine(
                    "<p class=\"footnote\">应用时长合计 ${escape(UsageCalculator.formatDuration(appsTotal))}；" +
                        "各应用相加可能大于屏幕使用合计（同一时段多个应用并行时各自计数）。</p>"
                )
                appendLine("</section>")
            }

            // ---- 模块 4：每日趋势 ----
            if (PngExportModule.DAILY_TREND in modules && data.trendDaily.isNotEmpty()) {
                val goalRef = data.dailyGoalMin.takeIf { it > 0 }
                val chartMax = maxOf(maxDaily, goalRef ?: 0).coerceAtLeast(1)
                val avgSub = data.trendAverageMin?.let { "日均 ${UsageCalculator.formatDuration(it)}" }
                    ?: "共 ${data.trendDaily.count { it.recorded }} 天有记录"
                appendLine("<section class=\"card-block\">")
                appendLine("<div class=\"sec-head\"><h2>${escape(data.trendTitle)}</h2><span class=\"sec-sub\">${escape(avgSub)}</span></div>")
                if (data.trendDaily.size > 1) {
                    appendLine("<div class=\"daily-chart\">")
                    if (goalRef != null) {
                        val goalBottom = (goalRef * 100 / chartMax).coerceIn(5, 96)
                        appendLine(
                            "<div class=\"goal-line\" style=\"bottom:$goalBottom%\">" +
                                "<span>目标 ${escape(UsageCalculator.formatDuration(goalRef))}</span></div>"
                        )
                    }
                    appendLine("<div class=\"daily-bars\">")
                    data.trendDaily.forEach { point ->
                        val minutes = if (point.recorded) point.minutes else 0
                        val height = if (point.recorded && minutes > 0) {
                            (minutes * 100 / chartMax).coerceIn(4, 100)
                        } else 0
                        val over = goalRef != null && point.recorded && minutes > goalRef
                        val barClass = when {
                            !point.recorded || minutes == 0 -> "dbar empty-bar"
                            over -> "dbar over"
                            else -> "dbar"
                        }
                        appendLine(
                            "<div class=\"dcol\">" +
                                "<span class=\"dtrack\"><span class=\"$barClass\" style=\"height:$height%\"></span></span>" +
                                "<span class=\"dlabel\">${point.date.dayOfMonth}</span>" +
                                "</div>"
                        )
                    }
                    appendLine("</div></div>")
                }
                appendLine("<table class=\"data-table\">")
                appendLine("<thead><tr><th>日期</th><th>时长</th><th class=\"bar-col\">占比</th></tr></thead>")
                appendLine("<tbody>")
                data.trendDaily.forEach { point ->
                    val minutes = if (point.recorded) point.minutes else 0
                    val width = if (maxDaily > 0 && point.recorded) (minutes * 100 / maxDaily).coerceIn(0, 100) else 0
                    val overClass = if (goalRef != null && point.recorded && minutes > goalRef) " over" else ""
                    appendLine(
                        "<tr><td class=\"num\">${escape(dayLabel(point))}</td>" +
                            "<td class=\"num\">${if (point.recorded) escape(UsageCalculator.formatDuration(minutes)) else "<span class=\"muted\">无记录</span>"}</td>" +
                            "<td class=\"bar-col\"><span class=\"track\"><span class=\"fill$overClass\" style=\"width:$width%\"></span></span></td></tr>"
                    )
                }
                appendLine("</tbody></table>")
                appendLine("</section>")
            }

            // ---- 模块 5：时段分布 ----
            if (PngExportModule.PERIOD_DISTRIBUTION in modules &&
                (data.periods.any { it > 0 } || data.hours.any { it.minutes > 0 })
            ) {
                val periodNames = listOf("凌晨", "上午", "下午", "晚间")
                val periodTotal = data.periods.sum().coerceAtLeast(1)
                appendLine("<section class=\"card-block\">")
                appendLine("<div class=\"sec-head\"><h2>时段分布</h2><span class=\"sec-sub\">${escape(data.periodSubtitle)}</span></div>")
                if (data.periods.size == 4) {
                    appendLine("<div class=\"period-grid\">")
                    periodNames.forEachIndexed { idx, name ->
                        val min = data.periods[idx]
                        val pct = min * 100 / periodTotal
                        appendLine(
                            "<div class=\"period-card\">" +
                                "<span class=\"pk\">${escape(name)}</span>" +
                                "<span class=\"pv num\">$pct%</span>" +
                                "<span class=\"ps num\">${escape(UsageCalculator.formatDuration(min))}</span>" +
                                "</div>"
                        )
                    }
                    appendLine("</div>")
                }
                if (data.hours.any { it.minutes > 0 }) {
                    val byHour = data.hours.associateBy { it.hour }
                    val peakHour = data.hours.maxByOrNull { it.minutes }?.hour
                    appendLine("<div class=\"hours\">")
                    for (h in 0..23) {
                        val bucketMin = byHour[h]?.minutes ?: 0
                        val height = if (maxHour > 0 && bucketMin > 0) (bucketMin * 100 / maxHour).coerceIn(6, 100) else 0
                        val peakClass = if (h == peakHour && bucketMin > 0) " peak" else ""
                        appendLine(
                            "<div class=\"hour\">" +
                                "<span class=\"hbar\"><span class=\"hfill$peakClass\" style=\"height:$height%\"></span></span>" +
                                "<span class=\"hlabel num\">${if (h % 3 == 0) "$h" else ""}</span>" +
                                "</div>"
                        )
                    }
                    appendLine("</div>")
                }
                appendLine("</section>")
            }

            // ---- 模块 6：月度日历 ----
            if (PngExportModule.MONTH_CALENDAR in modules && data.monthLevels.isNotEmpty()) {
                val ym = data.yearMonth
                val byDay = data.monthLevels.associateBy { it.date.dayOfMonth }
                val firstDayOffset = ym.atDay(1).dayOfWeek.value - 1 // 周一=0 .. 周日=6
                appendLine("<section class=\"card-block\">")
                appendLine("<div class=\"sec-head\"><h2>月度日历</h2><span class=\"sec-sub\">${ym.year}年${ym.monthValue}月</span></div>")
                appendLine("<div class=\"cal-grid\">")
                listOf("一", "二", "三", "四", "五", "六", "日").forEach { w ->
                    appendLine("<span class=\"cal-wk\">$w</span>")
                }
                repeat(firstDayOffset) { appendLine("<span class=\"cal-cell empty\"></span>") }
                for (day in 1..ym.lengthOfMonth()) {
                    val lv = byDay[day]
                    val levelClass = if (lv != null && lv.recorded) "lv-${lv.level.coerceIn(0, 4)}" else "lv-none"
                    appendLine("<span class=\"cal-cell $levelClass num\">$day</span>")
                }
                appendLine("</div>")
                appendLine("</section>")
            }

            if (data.showWatermark) {
                appendLine("<section class=\"card-block notes-card\">")
                appendLine("<ul class=\"notes\">")
                appendLine("<li>由 屏迹 ScreenTrace v${escape(data.appVersion)} 生成 · 离线单文件，不含任何外部资源与脚本。</li>")
                appendLine("</ul>")
                appendLine("</section>")
            }

            appendLine("</main>")
            appendLine("</body>")
            appendLine("</html>")
        }
    }

    private fun kpiCard(label: String, value: String, accent: Boolean = false): String {
        val cls = if (accent) "kpi kpi-accent" else "kpi"
        return "<div class=\"$cls\"><span class=\"k\">${escape(label)}</span>" +
            "<span class=\"v num\">${escape(value)}</span></div>"
    }

    private fun dayLabel(point: DailyPoint): String =
        "${point.date.monthValue}月${point.date.dayOfMonth}日"

    /** HTML 文本转义。报告里的每个动态字符串都必须过这里。 */
    fun escape(raw: String): String = buildString(raw.length) {
        raw.forEach { ch ->
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private val CSS = """
        :root {
            color-scheme: light dark;
            --bg: #F3F7F4;
            --surface: #FFFFFF;
            --surface-soft: #EEF4F0;
            --hero-bg: linear-gradient(135deg, #E2F1EA 0%, #F4F9F6 100%);
            --primary: #1B6B5A;
            --primary-soft: #D9EFE6;
            --warn: #C66A2B;
            --ink: #16241E;
            --muted: #5C6B63;
            --line: #E6EDE8;
            --shadow: 0 2px 10px rgba(22, 36, 30, 0.04);
        }
        @media (prefers-color-scheme: dark) {
            :root {
                --bg: #0E1512;
                --surface: #16201B;
                --surface-soft: #1D2A24;
                --hero-bg: linear-gradient(135deg, #173028 0%, #16201B 100%);
                --primary: #5ED0B4;
                --primary-soft: #1D3D34;
                --warn: #E28F52;
                --ink: #E7F0EB;
                --muted: #93A69C;
                --line: #25342D;
                --shadow: none;
            }
        }
        * { box-sizing: border-box; }
        body {
            margin: 0; padding: 20px 16px 44px;
            font-family: -apple-system, BlinkMacSystemFont, "Noto Sans SC", "PingFang SC", "Microsoft YaHei", sans-serif;
            background: var(--bg); color: var(--ink); line-height: 1.5;
            -webkit-font-smoothing: antialiased;
        }
        main { max-width: 740px; margin: 0 auto; }
        .num { font-variant-numeric: tabular-nums; }
        .muted { color: var(--muted); }
        .hero {
            background: var(--hero-bg);
            border: 1px solid var(--line);
            border-radius: 22px; padding: 20px; margin-bottom: 14px;
            box-shadow: var(--shadow);
        }
        .hero-top { display: flex; justify-content: space-between; align-items: center; gap: 8px; margin-bottom: 8px; }
        .brand { font-size: 12px; font-weight: 600; color: var(--primary); letter-spacing: 0.04em; }
        .pill, .range-pill {
            display: inline-block; font-size: 12px; font-weight: 500;
            background: var(--primary-soft); color: var(--primary);
            padding: 3px 10px; border-radius: 99px;
        }
        .hero h1 { font-size: 22px; margin: 0 0 10px; letter-spacing: -0.01em; }
        .hero-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 12px; }
        .meta-text { font-size: 12px; color: var(--muted); }
        .card-block {
            background: var(--surface); border: 1px solid var(--line);
            border-radius: 20px; padding: 18px; margin-bottom: 14px;
            box-shadow: var(--shadow);
        }
        .sec-head { display: flex; justify-content: space-between; align-items: baseline; margin-bottom: 12px; }
        h2 { font-size: 15px; font-weight: 600; margin: 0; color: var(--ink); }
        .sec-sub { font-size: 12px; color: var(--muted); }
        .sub, .footnote { margin: 8px 0 0; font-size: 12px; color: var(--muted); }
        .empty { margin: 0; font-size: 13px; color: var(--muted); }
        .kpi-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
        .kpi {
            background: var(--surface-soft); border-radius: 14px; padding: 12px 14px;
            display: flex; flex-direction: column; gap: 4px;
        }
        .kpi-accent { background: var(--primary-soft); }
        .kpi .k { font-size: 12px; color: var(--muted); }
        .kpi .v { font-size: 20px; font-weight: 700; color: var(--ink); }
        .kpi-accent .v { color: var(--primary); }
        .goal-box { margin-top: 12px; padding-top: 12px; border-top: 1px solid var(--line); }
        .goal-head { display: flex; justify-content: space-between; font-size: 12px; color: var(--muted); margin-bottom: 6px; gap: 8px; }
        .track {
            display: block; height: 8px; border-radius: 99px; background: var(--surface-soft);
            overflow: hidden;
        }
        .fill { display: block; height: 8px; border-radius: 99px; background: var(--primary); }
        .fill.over { background: var(--warn); }
        .daily-chart { position: relative; margin-bottom: 14px; padding-top: 8px; }
        .goal-line {
            position: absolute; left: 0; right: 0; border-top: 1px dashed var(--warn);
            pointer-events: none; z-index: 1;
        }
        .goal-line span {
            position: absolute; right: 0; top: -16px; font-size: 10px; color: var(--warn);
            background: var(--surface); padding: 0 4px; border-radius: 4px;
        }
        .daily-bars { display: flex; align-items: flex-end; gap: 4px; height: 108px; }
        .dcol { flex: 1; display: flex; flex-direction: column; align-items: center; height: 100%; }
        .dtrack {
            flex: 1; width: 100%; max-width: 14px; background: var(--surface-soft);
            border-radius: 99px; display: flex; align-items: flex-end; overflow: hidden;
        }
        .dbar { display: block; width: 100%; background: var(--primary); border-radius: 99px; }
        .dbar.over { background: var(--warn); }
        .dbar.empty-bar { background: transparent; }
        .dlabel { font-size: 10px; color: var(--muted); margin-top: 4px; }
        .data-table { width: 100%; border-collapse: collapse; font-size: 13px; }
        .data-table th { text-align: left; font-weight: 500; font-size: 12px; color: var(--muted); padding: 6px 4px; }
        .data-table td { padding: 8px 4px; border-top: 1px solid var(--line); vertical-align: middle; }
        .bar-col { width: 32%; }
        .app-cell { display: flex; align-items: center; gap: 6px; }
        .app-name { font-weight: 500; }
        .dot { display: inline-block; width: 8px; height: 8px; border-radius: 50%; flex-shrink: 0; }
        .mini-track { display: block; height: 4px; border-radius: 99px; background: var(--surface-soft); margin-top: 5px; overflow: hidden; max-width: 180px; }
        .mini-fill { display: block; height: 4px; border-radius: 99px; }
        .cat-pill {
            display: inline-block; font-size: 11px; color: var(--muted);
            background: var(--surface-soft); padding: 2px 8px; border-radius: 99px; white-space: nowrap;
        }
        .period-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; margin-bottom: 14px; }
        .period-card {
            background: var(--surface-soft); border-radius: 12px; padding: 10px 8px;
            display: flex; flex-direction: column; align-items: center; gap: 2px;
        }
        .period-card .pk { font-size: 11px; color: var(--muted); }
        .period-card .pv { font-size: 15px; font-weight: 700; color: var(--primary); }
        .period-card .ps { font-size: 11px; color: var(--muted); }
        .hours { display: flex; align-items: flex-end; gap: 3px; height: 92px; padding-top: 4px; }
        .hour { flex: 1; display: flex; flex-direction: column; align-items: center; height: 100%; }
        .hbar {
            flex: 1; width: 100%; max-width: 10px; background: var(--surface-soft);
            border-radius: 99px; display: flex; align-items: flex-end; overflow: hidden;
        }
        .hfill { display: block; width: 100%; background: var(--primary); opacity: 0.72; border-radius: 99px; }
        .hfill.peak { opacity: 1; }
        .hlabel { font-size: 10px; color: var(--muted); margin-top: 4px; min-height: 14px; }
        .notes { margin: 8px 0 0; padding-left: 18px; font-size: 12px; color: var(--muted); }
        .notes li { margin: 4px 0; }
        .cal-grid { display: grid; grid-template-columns: repeat(7, minmax(0, 1fr)); gap: 6px; }
        .cal-wk { text-align: center; font-size: 11px; color: var(--muted); padding-bottom: 4px; }
        .cal-cell {
            aspect-ratio: 1 / 1; border-radius: 10px; display: flex; align-items: center; justify-content: center;
            font-size: 12px; font-weight: 500; background: var(--surface-soft); color: var(--muted);
        }
        .cal-cell.empty { background: transparent; }
        .cal-cell.lv-0 { background: var(--surface-soft); color: var(--ink); }
        .cal-cell.lv-1 { background: rgba(27, 107, 90, 0.22); color: var(--ink); }
        .cal-cell.lv-2 { background: rgba(27, 107, 90, 0.45); color: var(--ink); }
        .cal-cell.lv-3 { background: rgba(27, 107, 90, 0.72); color: #FFFFFF; }
        .cal-cell.lv-4 { background: var(--primary); color: #FFFFFF; }
        @media (max-width: 480px) {
            .period-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
        }
        @media print {
            body { background: #FFFFFF; color: #16241E; padding: 0; }
            .hero, .card-block { box-shadow: none; break-inside: avoid; }
        }
    """.trimIndent()
}
