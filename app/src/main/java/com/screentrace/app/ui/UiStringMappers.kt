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
