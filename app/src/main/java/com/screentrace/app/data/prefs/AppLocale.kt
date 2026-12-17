package com.screentrace.app.data.prefs

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Phase 5（A3 / P1-2）：应用内语言选项。
 *
 * - [SYSTEM]：跟随系统语言（系统为英文走 `values-en/`，其余走默认 `values/` 简体中文）。
 * - [ZH_CN]：强制简体中文。
 * - [EN]：强制 English。
 */
enum class AppLanguage(val storageKey: String) {
    SYSTEM("system"),
    ZH_CN("zh_CN"),
    EN("en");

    /** 结合系统语言解析当前生效的精确 [Locale]，与 Android 资源回落口径保持一致。 */
    fun resolveLocale(systemLocale: Locale = Locale.getDefault()): Locale = when (this) {
        ZH_CN -> Locale.SIMPLIFIED_CHINESE
        EN -> Locale.ENGLISH
        SYSTEM -> if (systemLocale.language.equals("en", ignoreCase = true)) {
            Locale.ENGLISH
        } else {
            Locale.SIMPLIFIED_CHINESE
        }
    }

    fun isEnglish(systemLocale: Locale = Locale.getDefault()): Boolean =
        resolveLocale(systemLocale).language.equals("en", ignoreCase = true)

    companion object {
        fun of(raw: String?): AppLanguage =
            entries.firstOrNull { it.storageKey.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: SYSTEM
    }
}

/**
 * Phase 5（P1-2）：统一零依赖 `LocaleContextWrapper` 与显式 Locale 格式化工具。
 *
 * - 零 `androidx.appcompat` 依赖，在 API 26–36 全版本统一覆盖：
 *   1. `MainActivity.attachBaseContext`（冷启动同步读取镜像 SharedPreferences，首帧零闪烁）
 *   2. `PeriodReminderWorker` / `ShizukuDisconnectAlertNotifier`（后台通知）
 *   3. `ScreenTraceWidget`（Glance 桌面小组件）
 *   4. ViewModel / 导出 / 同步提示（统一经 [wrap] 或交由 UI 解析）
 * - 日期、星期与时长格式化均按当前 [AppLanguage] 显式传入 [Locale]，不依赖全局 `Locale.getDefault()`。
 */
object AppLocale {

    private const val PREFS_NAME = "app_locale_prefs"
    private const val KEY_LANGUAGE = "app_language"

    private val EN_MONTH_DAY: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)

    private val EN_YEAR_MONTH: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)

    /** 同步读取当前持久化语言（供 `attachBaseContext`、Worker 与 Glance 小组件使用）。 */
    fun readSaved(context: Context): AppLanguage {
        val raw = runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LANGUAGE, null)
        }.getOrNull()
        return AppLanguage.of(raw)
    }

    /** 同步落盘语言镜像（使用 commit 确保紧随其后的 Activity.recreate / Widget 刷新立即可见）。 */
    fun saveSync(context: Context, language: AppLanguage) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LANGUAGE, language.storageKey)
                .commit()
        }
    }

    /**
     * 包装 [Context] 以强制应用 [language] 对应资源目录（`values/` 或 `values-en/`）。
     * `SYSTEM` 档直接返回原 [context]，自然跟随系统配置。
     */
    fun wrap(context: Context, language: AppLanguage = readSaved(context)): Context {
        if (language == AppLanguage.SYSTEM) return context
        val target = language.resolveLocale()
        val config = Configuration(context.resources.configuration)
        config.setLocale(target)
        config.setLocales(LocaleList(target))
        return context.createConfigurationContext(config)
    }

    /** 显式 Locale 时长格式化（中：`2小时15分` / `45分`，英：`2h 15m` / `45m`）。 */
    fun formatDuration(
        minutes: Int,
        language: AppLanguage,
        systemLocale: Locale = Locale.getDefault()
    ): String {
        val safe = minutes.coerceAtLeast(0)
        val hours = safe / 60
        val rem = safe % 60
        return if (language.isEnglish(systemLocale)) {
            when {
                hours > 0 && rem > 0 -> "${hours}h ${rem}m"
                hours > 0 -> "${hours}h"
                else -> "${rem}m"
            }
        } else {
            when {
                hours > 0 && rem > 0 -> "${hours}小时${rem}分"
                hours > 0 -> "${hours}小时"
                else -> "${rem}分"
            }
        }
    }

    /** 显式 Locale 月日格式化（中：`12月17日`，英：`Dec 17`）。 */
    fun formatMonthDay(
        date: LocalDate,
        language: AppLanguage,
        systemLocale: Locale = Locale.getDefault()
    ): String = if (language.isEnglish(systemLocale)) {
        date.format(EN_MONTH_DAY)
    } else {
        "${date.monthValue}月${date.dayOfMonth}日"
    }

    /** 显式 Locale 日期区间格式化（中：`12月10日–12月17日`，英：`Dec 10–Dec 17`）。 */
    fun formatDateRange(
        start: LocalDate,
        end: LocalDate,
        language: AppLanguage,
        systemLocale: Locale = Locale.getDefault()
    ): String = "${formatMonthDay(start, language, systemLocale)}–${formatMonthDay(end, language, systemLocale)}"

    /** 显式 Locale 年月格式化（中：`2026年12月`，英：`Dec 2026`）。 */
    fun formatYearMonth(
        date: LocalDate,
        language: AppLanguage,
        systemLocale: Locale = Locale.getDefault()
    ): String = if (language.isEnglish(systemLocale)) {
        date.format(EN_YEAR_MONTH)
    } else {
        "${date.year}年${date.monthValue}月"
    }

    /** 显式 Locale 短星期格式化（中：`周一`..`周日`，英：`Mon`..`Sun`）。 */
    fun formatWeekdayShort(
        dayOfWeek: DayOfWeek,
        language: AppLanguage,
        systemLocale: Locale = Locale.getDefault()
    ): String = if (language.isEnglish(systemLocale)) {
        when (dayOfWeek) {
            DayOfWeek.MONDAY -> "Mon"
            DayOfWeek.TUESDAY -> "Tue"
            DayOfWeek.WEDNESDAY -> "Wed"
            DayOfWeek.THURSDAY -> "Thu"
            DayOfWeek.FRIDAY -> "Fri"
            DayOfWeek.SATURDAY -> "Sat"
            DayOfWeek.SUNDAY -> "Sun"
        }
    } else {
        when (dayOfWeek) {
            DayOfWeek.MONDAY -> "周一"
            DayOfWeek.TUESDAY -> "周二"
            DayOfWeek.WEDNESDAY -> "周三"
            DayOfWeek.THURSDAY -> "周四"
            DayOfWeek.FRIDAY -> "周五"
            DayOfWeek.SATURDAY -> "周六"
            DayOfWeek.SUNDAY -> "周日"
        }
    }
}
