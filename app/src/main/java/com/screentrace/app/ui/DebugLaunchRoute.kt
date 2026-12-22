package com.screentrace.app.ui

import com.screentrace.app.BuildConfig
import com.screentrace.app.data.prefs.AppLanguage

/**
 * 仅 Debug 构建生效的直达页面路由，供模拟器自动截屏验收使用。
 * Release 构建下 [parseRoute] 与 [parseLanguage] 恒返回 null，零副作用、零行为变更。
 */
enum class DebugLaunchRoute(val routeKey: String) {
    TODAY("today"),
    ONBOARDING("onboarding"),
    STATS("stats"),
    CALENDAR("calendar"),
    SETTINGS_HOME("settings_home"),
    SETTINGS_DATA("settings_data"),
    SETTINGS_APPEARANCE("settings_appearance"),
    SETTINGS_BACKUP("settings_backup"),
    SETTINGS_REMINDERS("settings_reminders"),
    SETTINGS_AI("settings_ai"),
    SETTINGS_ABOUT("settings_about"),
    SETTINGS_SYNC("settings_sync"),
    DATE_SHEET("date_sheet"),
    DATE_SHEET_DAY("date_sheet_day"),
    ASSISTANT("assistant"),
    SHARE_POSTER("share_poster");

    companion object {
        const val EXTRA_DEBUG_ROUTE = "debug_route"
        const val EXTRA_DEBUG_LANG = "debug_lang"
        const val EXTRA_DEBUG_SEED_MOCK = "debug_seed_mock"

        fun parseRoute(raw: String?, isDebug: Boolean = BuildConfig.DEBUG): DebugLaunchRoute? {
            if (!isDebug || raw.isNullOrBlank()) return null
            val key = raw.trim().lowercase()
            return entries.firstOrNull { it.routeKey == key }
        }

        fun parseLanguage(raw: String?, isDebug: Boolean = BuildConfig.DEBUG): AppLanguage? {
            if (!isDebug || raw.isNullOrBlank()) return null
            return when (raw.trim().lowercase()) {
                "zh", "zh_cn", "zh-cn" -> AppLanguage.ZH_CN
                "en" -> AppLanguage.EN
                "system" -> AppLanguage.SYSTEM
                else -> null
            }
        }

        fun parseSeedMock(raw: Boolean, isDebug: Boolean = BuildConfig.DEBUG): Boolean =
            isDebug && raw
    }
}
