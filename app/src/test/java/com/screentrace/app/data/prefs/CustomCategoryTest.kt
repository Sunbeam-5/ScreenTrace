package com.screentrace.app.data.prefs

import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppCategoryRow
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.data.backup.BackupCodec
import com.screentrace.app.data.backup.BackupFile
import com.screentrace.app.data.backup.BackupSettings
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomCategoryTest {

    @Test
    fun `normalize trims and collapses whitespace`() {
        assertEquals("学习 工作", CustomCategoryRules.normalize("  学习   工作  "))
        assertEquals("", CustomCategoryRules.normalize("   \t\n "))
    }

    @Test
    fun `validate rejects blank too long builtin conflict duplicate and over limit`() {
        assertNotNull(CustomCategoryRules.validate("", emptyList()))
        assertNotNull(CustomCategoryRules.validate("一二三四五六七八九十十一十二", emptyList()))
        assertNotNull(CustomCategoryRules.validate(AppCategory.SOCIAL.label, emptyList()))
        assertNotNull(CustomCategoryRules.validate("学习", listOf("学习")))
        assertNull(CustomCategoryRules.validate("学习", listOf("学习"), ignoreName = "学习"))

        val full = (1..CustomCategoryRules.MAX_COUNT).map { "分组$it" }
        assertNotNull(CustomCategoryRules.validate("新分组", full))
        assertNull(CustomCategoryRules.validate("重命名组", full, ignoreName = "分组1"))
    }

    @Test
    fun `categoryLabel prefers custom category over builtin`() {
        val day = LocalDate.of(2026, 4, 18)
        val usageDefault = AppUsage(day, "com.a", "A", 10, 1, AppCategory.TOOLS)
        assertEquals(AppCategory.TOOLS.label, usageDefault.categoryLabel)

        val usageCustom = usageDefault.copy(customCategoryName = "学习")
        assertEquals("学习", usageCustom.categoryLabel)

        val rowCustom = AppCategoryRow("com.a", "A", AppCategory.TOOLS, customCategoryName = "学习")
        assertEquals("学习", rowCustom.categoryLabel)
    }

    @Test
    fun `backup settings roundtrip preserves custom categories and stays backward compatible`() {
        val file = BackupFile(
            schemaVersion = BackupCodec.SCHEMA_VERSION,
            exportedAt = "2026-04-18 10:00",
            appVersion = "1.1.0",
            settings = BackupSettings(
                customCategories = listOf("学习", "通勤"),
                customCategoryOverrides = mapOf("com.a" to "学习")
            )
        )
        val encoded = BackupCodec.encode(file)
        val decodedResult = BackupCodec.decode(encoded)
        assertTrue(decodedResult is BackupCodec.DecodeResult.Ok)
        val decoded = (decodedResult as BackupCodec.DecodeResult.Ok).file
        assertEquals(listOf("学习", "通勤"), decoded.settings?.customCategories)
        assertEquals(mapOf("com.a" to "学习"), decoded.settings?.customCategoryOverrides)

        val legacyJson = "{\"schemaVersion\":7,\"exportedAt\":\"2026-04-01 08:00\",\"appVersion\":\"1.0.0\",\"settings\":{\"dailyGoalMin\":240}}"
        val legacyResult = BackupCodec.decode(legacyJson)
        assertTrue(legacyResult is BackupCodec.DecodeResult.Ok)
        val legacyDecoded = (legacyResult as BackupCodec.DecodeResult.Ok).file
        assertEquals(240, legacyDecoded.settings?.dailyGoalMin)
        assertNull(legacyDecoded.settings?.customCategories)
        assertNull(legacyDecoded.settings?.customCategoryOverrides)
    }
}
