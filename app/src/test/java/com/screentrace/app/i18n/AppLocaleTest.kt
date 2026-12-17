package com.screentrace.app.i18n

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.screentrace.app.R
import com.screentrace.app.data.prefs.AppLanguage
import com.screentrace.app.data.prefs.AppLocale
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 5（P1-2）：验证零依赖 `AppLocale.wrap` 在 API 26–36 下的中英文资源切换、
 * 同步镜像持久化，以及显式 Locale 时长/日期/星期格式化（不依赖全局 `Locale.getDefault()`）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppLocaleTest {

    @Test
    fun `AppLocale_wrap按EN与ZH_CN准确解析对应strings资源`() {
        val base = ApplicationProvider.getApplicationContext<Context>()

        val enCtx = AppLocale.wrap(base, AppLanguage.EN)
        assertEquals("ScreenTrace", enCtx.getString(R.string.app_name))
        assertEquals("ScreenTrace Assistant", enCtx.getString(R.string.assistant_full_name))
        assertEquals("Assistant", enCtx.getString(R.string.assistant_short_title))
        assertEquals("ScreenTrace · Today", enCtx.getString(R.string.widget_header_today))

        val zhCtx = AppLocale.wrap(base, AppLanguage.ZH_CN)
        assertEquals("屏迹", zhCtx.getString(R.string.app_name))
        assertEquals("屏迹助手", zhCtx.getString(R.string.assistant_full_name))
        assertEquals("助手", zhCtx.getString(R.string.assistant_short_title))
        assertEquals("屏迹 · 今日", zhCtx.getString(R.string.widget_header_today))
    }

    @Test
    fun `saveSync与readSaved同步持久化往返正确`() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        AppLocale.saveSync(base, AppLanguage.EN)
        assertEquals(AppLanguage.EN, AppLocale.readSaved(base))

        AppLocale.saveSync(base, AppLanguage.ZH_CN)
        assertEquals(AppLanguage.ZH_CN, AppLocale.readSaved(base))

        AppLocale.saveSync(base, AppLanguage.SYSTEM)
        assertEquals(AppLanguage.SYSTEM, AppLocale.readSaved(base))
    }

    @Test
    fun `显式Locale格式化不受全局Locale_getDefault干扰`() {
        val prev = Locale.getDefault()
        try {
            // 即使全局默认设为法语，显式 EN 与 ZH_CN 仍精确输出
            Locale.setDefault(Locale.FRENCH)

            assertEquals("2h 15m", AppLocale.formatDuration(135, AppLanguage.EN))
            assertEquals("2小时15分", AppLocale.formatDuration(135, AppLanguage.ZH_CN))
            assertEquals("45m", AppLocale.formatDuration(45, AppLanguage.EN))
            assertEquals("45分", AppLocale.formatDuration(45, AppLanguage.ZH_CN))

            val d1 = LocalDate.of(2026, 12, 10)
            val d2 = LocalDate.of(2026, 12, 17)
            assertEquals("Dec 10–Dec 17", AppLocale.formatDateRange(d1, d2, AppLanguage.EN))
            assertEquals("12月10日–12月17日", AppLocale.formatDateRange(d1, d2, AppLanguage.ZH_CN))

            assertEquals("Mon", AppLocale.formatWeekdayShort(DayOfWeek.MONDAY, AppLanguage.EN))
            assertEquals("周一", AppLocale.formatWeekdayShort(DayOfWeek.MONDAY, AppLanguage.ZH_CN))
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test
    fun `P1_2结构化云同步健康态与英文短提示判定不依赖中文展示串`() {
        assertEquals(
            com.screentrace.app.ui.CloudBackupHealth.LOCAL_ONLY,
            com.screentrace.app.ui.computeCloudBackupHealth(null, null, false, null, null)
        )
        assertEquals(
            com.screentrace.app.ui.CloudBackupHealth.SYNCED,
            com.screentrace.app.ui.computeCloudBackupHealth(null, null, true, null, null)
        )
        assertEquals(
            com.screentrace.app.ui.CloudBackupHealth.SYNCED,
            com.screentrace.app.ui.computeCloudBackupHealth(1000L, true, false, null, null)
        )
        assertEquals(
            com.screentrace.app.ui.CloudBackupHealth.NEEDS_ATTENTION,
            com.screentrace.app.ui.computeCloudBackupHealth(1000L, true, true, 2000L, false)
        )

        org.junit.Assert.assertTrue(com.screentrace.app.ui.isTransientNotice("Exported screentrace.json"))
        org.junit.Assert.assertTrue(com.screentrace.app.ui.isTransientNotice("Cloud config saved"))
        org.junit.Assert.assertTrue(com.screentrace.app.ui.isTransientNotice("Google Drive connected"))
        org.junit.Assert.assertFalse(com.screentrace.app.ui.isTransientNotice("Upload failed: network error"))
        org.junit.Assert.assertFalse(com.screentrace.app.ui.isTransientNotice("Export failed: unable to read data"))
    }

    @Test
    fun `P2_2_AppViewModel首帧语言与initialLanguage严格同步`() {
        val vm = com.screentrace.app.ui.AppViewModel(
            com.screentrace.app.contract.EmptyUsageRepository(),
            initialLanguage = AppLanguage.EN
        )
        assertEquals(AppLanguage.EN, vm.appLanguage.value)
        vm.setAppLanguage(AppLanguage.ZH_CN)
        assertEquals(AppLanguage.ZH_CN, vm.appLanguage.value)
        vm.setAppLanguage(AppLanguage.EN)
        assertEquals(AppLanguage.EN, vm.appLanguage.value)
    }
}
