package com.screentrace.app.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import com.screentrace.app.R
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.data.prefs.AppLanguage
import com.screentrace.app.data.prefs.AppLocale
import com.screentrace.app.data.prefs.PullFrequency
import com.screentrace.app.data.prefs.SyncFrequency
import com.screentrace.app.data.prefs.ThemeMode
import com.screentrace.app.data.sync.SyncFailure
import com.screentrace.app.data.sync.userMessage
import com.screentrace.app.theme.ThemeVariant
import java.time.LocalDate
import java.time.YearMonth

/**
 * Phase 5（A3 / P1-2）：全树透传当前生效的 [AppLanguage]，
 * 供 Compose 层日期、星期、时长格式化显式传入 Locale，绝不依赖全局 `Locale.getDefault()`。
 */
val LocalAppLanguage = staticCompositionLocalOf { AppLanguage.SYSTEM }

@Composable
fun localizedDuration(minutes: Int): String =
    AppLocale.formatDuration(minutes, LocalAppLanguage.current)

@Composable
fun localizedMonthDay(date: LocalDate): String =
    AppLocale.formatMonthDay(date, LocalAppLanguage.current)

@Composable
fun localizedYearMonth(yearMonth: YearMonth): String =
    AppLocale.formatYearMonth(yearMonth.atDay(1), LocalAppLanguage.current)

@Composable
fun localizedDateWithWeekday(date: LocalDate): String {
    val lang = LocalAppLanguage.current
    return "${AppLocale.formatMonthDay(date, lang)} · ${AppLocale.formatWeekdayShort(date.dayOfWeek, lang)}"
}

@Composable
fun localizedCompareText(compare: UsageCalculator.CompareInfo): String {
    val lang = LocalAppLanguage.current
    if (!lang.isEnglish()) return compare.text
    val raw = compare.text
    if (raw.contains("暂无可比完整日")) return stringResource(R.string.compare_no_comparable_days)
    if (raw.contains("暂无")) return stringResource(R.string.compare_no_prev_data)
    if (raw.contains("持平")) return stringResource(R.string.compare_same_as_prev)
    if (compare.increase == null) return stringResource(R.string.compare_no_prev_data)
    val translated = raw
        .replace("较昨日增加 ", "+")
        .replace("较昨日减少 ", "-")
        .replace("较上一区间日均增加 ", "+")
        .replace("较上一区间日均减少 ", "-")
        .replace("较上一区间增加 ", "+")
        .replace("较上一区间减少 ", "-")
        .replace("较上周日均增加 ", "+")
        .replace("较上周日均减少 ", "-")
        .replace("较上月日均增加 ", "+")
        .replace("较上月日均减少 ", "-")
        .replace("较上年日均增加 ", "+")
        .replace("较上年日均减少 ", "-")
        .replace("小时", "h ")
        .replace("分钟", "m")
        .replace("分", "m")
        .trim()
    return "$translated vs prev"
}

@Composable
fun localizedOverTargetText(overMinutes: Int): String =
    stringResource(R.string.chip_over_target, localizedDuration(overMinutes))

@StringRes
fun AppCategory.labelRes(): Int = when (this) {
    AppCategory.VIDEO -> R.string.cat_video
    AppCategory.SOCIAL -> R.string.cat_social
    AppCategory.AI -> R.string.cat_ai
    AppCategory.TOOLS -> R.string.cat_tools
    AppCategory.GAME -> R.string.cat_game
    AppCategory.SHOPPING -> R.string.cat_shopping
    AppCategory.OTHER -> R.string.cat_other
}

@Composable
fun AppCategory.localizedLabel(): String = stringResource(labelRes())

@Composable
fun localizedCategoryLabel(rawLabel: String): String =
    AppCategory.entries.firstOrNull { it.label == rawLabel }?.localizedLabel() ?: rawLabel

@StringRes
fun ThemeVariant.labelRes(): Int = when (this) {
    ThemeVariant.MINT -> R.string.theme_mint
    ThemeVariant.MIST -> R.string.theme_mist
    ThemeVariant.INDIGO -> R.string.theme_indigo
    ThemeVariant.IRIS -> R.string.theme_iris
    ThemeVariant.SAKURA -> R.string.theme_sakura
    ThemeVariant.CORAL -> R.string.theme_coral
    ThemeVariant.AMBER -> R.string.theme_amber
    ThemeVariant.FOREST -> R.string.theme_forest
    ThemeVariant.SLATE -> R.string.theme_slate
}

@Composable
fun ThemeVariant.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun ThemeMode.labelRes(): Int = when (this) {
    ThemeMode.SYSTEM -> R.string.theme_mode_system
    ThemeMode.LIGHT -> R.string.theme_mode_light
    ThemeMode.DARK -> R.string.theme_mode_dark
}

@Composable
fun ThemeMode.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun PullFrequency.labelRes(): Int = when (this) {
    PullFrequency.DAILY -> R.string.pull_freq_daily
    PullFrequency.TWELVE_HOURS -> R.string.pull_freq_12h
    PullFrequency.SIX_HOURS -> R.string.pull_freq_6h
}

@Composable
fun PullFrequency.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun SyncFrequency.labelRes(): Int = when (this) {
    SyncFrequency.OFF -> R.string.sync_freq_off
    SyncFrequency.EVERY_PULL -> R.string.sync_freq_every_pull
    SyncFrequency.EVERY_1_DAY -> R.string.sync_freq_1d
    SyncFrequency.EVERY_3_DAYS -> R.string.sync_freq_3d
    SyncFrequency.EVERY_7_DAYS -> R.string.sync_freq_7d
}

@Composable
fun SyncFrequency.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun PeriodType.labelRes(): Int = when (this) {
    PeriodType.WEEK -> R.string.period_week
    PeriodType.MONTH -> R.string.period_month
    PeriodType.YEAR -> R.string.period_year
}

@Composable
fun PeriodType.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun SettingsCategory.titleRes(): Int = when (this) {
    SettingsCategory.DATA -> R.string.settings_cat_data_title
    SettingsCategory.BACKUP -> R.string.settings_cat_backup_title
    SettingsCategory.REMINDERS -> R.string.settings_cat_reminders_title
    SettingsCategory.AI -> R.string.settings_cat_ai_title
    SettingsCategory.APPEARANCE -> R.string.settings_cat_appearance_title
    SettingsCategory.ABOUT -> R.string.settings_cat_about_title
}

@StringRes
fun SettingsCategory.subtitleRes(): Int = when (this) {
    SettingsCategory.DATA -> R.string.settings_cat_data_subtitle
    SettingsCategory.BACKUP -> R.string.settings_cat_backup_subtitle
    SettingsCategory.REMINDERS -> R.string.settings_cat_reminders_subtitle
    SettingsCategory.AI -> R.string.settings_cat_ai_subtitle
    SettingsCategory.APPEARANCE -> R.string.settings_cat_appearance_subtitle
    SettingsCategory.ABOUT -> R.string.settings_cat_about_subtitle
}

@StringRes
fun SyncFailure.messageRes(): Int = when (this) {
    SyncFailure.NETWORK -> R.string.sync_err_network
    SyncFailure.AUTH -> R.string.sync_err_auth
    SyncFailure.NOT_FOUND -> R.string.sync_err_not_found
    SyncFailure.FORMAT -> R.string.sync_err_format
    SyncFailure.DECRYPT -> R.string.sync_err_decrypt
    SyncFailure.QUOTA -> R.string.sync_err_quota
    SyncFailure.UNKNOWN -> R.string.sync_err_unknown
}

fun SyncFailure.localizedMessage(context: Context): String =
    AppLocale.wrap(context).getString(messageRes())

@StringRes
fun com.screentrace.app.data.export.PngExportRange.labelRes(): Int = when (this) {
    com.screentrace.app.data.export.PngExportRange.TODAY -> R.string.poster_range_today
    com.screentrace.app.data.export.PngExportRange.LAST_7_DAYS -> R.string.poster_range_7d
    com.screentrace.app.data.export.PngExportRange.LAST_30_DAYS -> R.string.poster_range_30d
}

@StringRes
fun com.screentrace.app.data.export.PngBackgroundMode.labelRes(): Int = when (this) {
    com.screentrace.app.data.export.PngBackgroundMode.TOP_FADE -> R.string.poster_bg_top_fade
    com.screentrace.app.data.export.PngBackgroundMode.FULL_FILL -> R.string.poster_bg_full_fill
}

@StringRes
fun com.screentrace.app.data.export.PngExportModule.labelRes(): Int = when (this) {
    com.screentrace.app.data.export.PngExportModule.HERO_RING -> R.string.poster_mod_hero
    com.screentrace.app.data.export.PngExportModule.UNLOCK_NOTIFICATION -> R.string.poster_mod_unlock_notif
    com.screentrace.app.data.export.PngExportModule.APP_BREAKDOWN -> R.string.poster_mod_apps
    com.screentrace.app.data.export.PngExportModule.DAILY_TREND -> R.string.poster_mod_trend
    com.screentrace.app.data.export.PngExportModule.PERIOD_DISTRIBUTION -> R.string.poster_mod_periods
    com.screentrace.app.data.export.PngExportModule.MONTH_CALENDAR -> R.string.poster_mod_calendar
}

@Composable
fun localizedSyncMessage(raw: String, lastOk: Boolean?): String {
    if (raw == "SYNC_OK" || raw == "成功") return stringResource(R.string.cloud_status_ok)
    if (raw.startsWith("SYNC_ERR:")) {
        val key = raw.removePrefix("SYNC_ERR:")
        val failure = SyncFailure.entries.firstOrNull { it.name == key }
        if (failure != null) return stringResource(failure.messageRes())
    }
    val matchedFailure = SyncFailure.entries.firstOrNull { it.userMessage() == raw }
    if (matchedFailure != null) return stringResource(matchedFailure.messageRes())
    if (raw.isEmpty()) {
        return stringResource(if (lastOk == true) R.string.cloud_status_ok else R.string.cloud_status_fail)
    }
    return raw
}

@Composable
fun localizedPullError(raw: String): String {
    if (!LocalAppLanguage.current.isEnglish()) return raw
    if (raw == "系统暂无可解析的使用记录（dump 为空），已保留原有数据") {
        return stringResource(R.string.pull_empty_dump_msg)
    }
    val keptSuffix = "（已保留原有数据）"
    val kept = raw.endsWith(keptSuffix)
    val body = raw
        .removePrefix("拉取失败：")
        .removeSuffix(keptSuffix)
    val translatedReason = when (body) {
        "Shizuku 未安装或未启动" -> stringResource(R.string.pull_reason_not_installed)
        "Shizuku 未授权" -> stringResource(R.string.pull_reason_perm_denied)
        "未授予「使用情况访问」权限" -> stringResource(R.string.pull_reason_usage_denied)
        else -> {
            if (body.endsWith("通道暂时不可用")) {
                stringResource(R.string.pull_reason_temp_unavail_fmt, body.removeSuffix("通道暂时不可用").trim())
            } else {
                body
            }
        }
    }
    return if (kept) {
        stringResource(R.string.pull_failed_kept_fmt, translatedReason)
    } else if (raw.startsWith("拉取失败：")) {
        stringResource(R.string.pull_failed_fmt, translatedReason)
    } else {
        raw
    }
}

@Composable
fun localizedNoticeText(raw: String): String {
    if (!LocalAppLanguage.current.isEnglish()) return raw
    return when (raw) {
        "Shizuku 已断开，已降级为系统使用情况访问（解锁与通知暂停采集）" ->
            stringResource(R.string.notice_shizuku_degraded)
        "Shizuku 服务已断开，当前无可用数据通道" ->
            stringResource(R.string.notice_shizuku_lost)
        "保存提醒设置失败，请重试" ->
            stringResource(R.string.notice_save_reminder_failed)
        else -> raw
    }
}

@Composable
fun localizedVerdictTitle(
    verdict: com.screentrace.app.data.pull.DataCollectionVerdict
): String {
    if (!LocalAppLanguage.current.isEnglish()) return verdict.title
    return when (verdict.state) {
        com.screentrace.app.data.pull.DataCollectionState.PULLING -> stringResource(R.string.collect_title_pulling)
        com.screentrace.app.data.pull.DataCollectionState.UNAUTHORIZED -> stringResource(R.string.collect_title_unauthorized)
        com.screentrace.app.data.pull.DataCollectionState.SERVICE_UNAVAILABLE -> stringResource(R.string.collect_title_unavailable)
        com.screentrace.app.data.pull.DataCollectionState.FAILED -> stringResource(R.string.collect_title_failed)
        com.screentrace.app.data.pull.DataCollectionState.NO_RECORD -> stringResource(R.string.collect_title_no_record)
        com.screentrace.app.data.pull.DataCollectionState.STALE -> stringResource(R.string.collect_title_stale)
        com.screentrace.app.data.pull.DataCollectionState.PARTIAL -> stringResource(R.string.collect_title_partial)
        com.screentrace.app.data.pull.DataCollectionState.NORMAL -> stringResource(R.string.collect_title_normal)
    }
}

@Composable
fun localizedVerdictBanner(
    verdict: com.screentrace.app.data.pull.DataCollectionVerdict
): String {
    if (!LocalAppLanguage.current.isEnglish()) return verdict.bannerText
    val raw = verdict.bannerText
    return when (verdict.state) {
        com.screentrace.app.data.pull.DataCollectionState.PULLING -> stringResource(R.string.collect_banner_pulling)
        com.screentrace.app.data.pull.DataCollectionState.UNAUTHORIZED -> stringResource(R.string.collect_banner_unauthorized)
        com.screentrace.app.data.pull.DataCollectionState.SERVICE_UNAVAILABLE -> stringResource(R.string.collect_banner_unavailable)
        com.screentrace.app.data.pull.DataCollectionState.FAILED ->
            if (raw.contains("已保留历史数据")) stringResource(R.string.collect_banner_failed_kept)
            else stringResource(R.string.collect_banner_failed)
        com.screentrace.app.data.pull.DataCollectionState.NO_RECORD -> stringResource(R.string.collect_banner_no_record)
        com.screentrace.app.data.pull.DataCollectionState.STALE -> {
            val hours = Regex("\\d+").find(raw)?.value?.toIntOrNull() ?: 1
            stringResource(R.string.collect_banner_stale_fmt, hours)
        }
        com.screentrace.app.data.pull.DataCollectionState.PARTIAL -> when {
            raw.contains("降级") -> stringResource(R.string.collect_banner_partial_degraded)
            raw.contains("缺口") -> {
                val days = Regex("存在\\s*(\\d+)").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
                stringResource(R.string.collect_banner_partial_gaps_fmt, days)
            }
            raw.contains("不完整") -> stringResource(R.string.collect_banner_partial_incomplete)
            else -> stringResource(R.string.collect_banner_partial_building)
        }
        com.screentrace.app.data.pull.DataCollectionState.NORMAL -> stringResource(R.string.collect_banner_normal)
    }
}

@Composable
fun localizedVerdictActionLabel(
    verdict: com.screentrace.app.data.pull.DataCollectionVerdict
): String? {
    val raw = verdict.quickActionLabel ?: return null
    if (!LocalAppLanguage.current.isEnglish()) return raw
    return when (verdict.quickAction) {
        com.screentrace.app.data.pull.CollectionQuickAction.REQUEST_AUTHORIZATION ->
            stringResource(R.string.collect_action_authorize)
        com.screentrace.app.data.pull.CollectionQuickAction.OPEN_DIAGNOSTICS ->
            stringResource(R.string.collect_action_diagnostics)
        com.screentrace.app.data.pull.CollectionQuickAction.RETRY_PULL ->
            if (raw.contains("立即")) stringResource(R.string.collect_action_pull_now)
            else stringResource(R.string.collect_action_retry)
        com.screentrace.app.data.pull.CollectionQuickAction.NONE -> raw
    }
}

@Composable
fun localizedVerdictDetailReason(
    verdict: com.screentrace.app.data.pull.DataCollectionVerdict
): String {
    if (!LocalAppLanguage.current.isEnglish()) return verdict.detailReason
    val rawBanner = verdict.bannerText
    val rawReason = verdict.detailReason
    return when (verdict.state) {
        com.screentrace.app.data.pull.DataCollectionState.PULLING ->
            stringResource(R.string.collect_reason_pulling)
        com.screentrace.app.data.pull.DataCollectionState.UNAUTHORIZED ->
            stringResource(R.string.collect_reason_unauthorized)
        com.screentrace.app.data.pull.DataCollectionState.SERVICE_UNAVAILABLE ->
            stringResource(R.string.collect_reason_unavailable)
        com.screentrace.app.data.pull.DataCollectionState.FAILED ->
            if (rawBanner.contains("已保留历史数据") || rawReason.contains("历史数据未受影响")) {
                stringResource(R.string.collect_reason_failed_kept)
            } else {
                stringResource(R.string.collect_reason_failed)
            }
        com.screentrace.app.data.pull.DataCollectionState.NO_RECORD ->
            stringResource(R.string.collect_reason_no_record)
        com.screentrace.app.data.pull.DataCollectionState.STALE -> {
            val hours = Regex("\\d+").find(rawReason)?.value?.toIntOrNull()
                ?: Regex("\\d+").find(rawBanner)?.value?.toIntOrNull()
                ?: 1
            stringResource(R.string.collect_reason_stale_fmt, hours)
        }
        com.screentrace.app.data.pull.DataCollectionState.PARTIAL -> when {
            rawBanner.contains("降级") || rawReason.contains("降级") ->
                stringResource(R.string.collect_reason_partial_degraded)
            rawBanner.contains("缺口") || rawReason.contains("缺口") ->
                stringResource(R.string.collect_reason_partial_gaps)
            rawBanner.contains("不完整") || rawReason.contains("不完整") ->
                stringResource(R.string.collect_reason_partial_incomplete)
            else ->
                stringResource(R.string.collect_reason_partial_building)
        }
        com.screentrace.app.data.pull.DataCollectionState.NORMAL ->
            stringResource(R.string.collect_reason_normal)
    }
}
