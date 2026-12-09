package com.screentrace.app.data.backup

import java.io.ByteArrayInputStream
import java.time.LocalDateTime
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupExportAndVerifyTest {

    @Test
    fun `verify aggregates top level and multi-device sources and computes top apps`() {
        val file = BackupFile(
            schemaVersion = BackupCodec.SCHEMA_VERSION,
            exportedAt = "2026-04-18 12:00",
            appVersion = "1.1.0",
            device = BackupDevice(id = "dev-a", nickname = "主力机", model = "Pixel"),
            daySummary = listOf(
                DaySummaryDto("2026-04-17", 200, 180, 30, 50, 40, 1_000L)
            ),
            appUsage = listOf(
                AppUsageDto("2026-04-17", "com.mm", "微信", 80, 10, "SOCIAL"),
                AppUsageDto("2026-04-17", "com.code", "代码", 40, 5, "TOOLS")
            ),
            sources = listOf(
                BackupSource(
                    device = BackupDevice(id = "dev-b", nickname = "备用机", model = "Pad"),
                    daySummary = listOf(
                        DaySummaryDto("2026-04-18", 120, 110, 15, 20, 30, 2_000L)
                    ),
                    appUsage = listOf(
                        AppUsageDto("2026-04-18", "com.mm", "微信", 50, 6, "SOCIAL"),
                        AppUsageDto("2026-04-18", "com.read", "阅读", 90, 3, "READING")
                    )
                )
            )
        )

        val report = BackupCodec.verify(file)
        assertTrue(report.passed)
        assertEquals("2026-04-17 ~ 2026-04-18", report.rangeText)
        assertEquals(2, report.dayRows)
        assertEquals(4, report.appRows)
        assertEquals(listOf("主力机", "备用机"), report.deviceLabels)
        assertEquals("com.mm", report.topApps[0].pkg)
        assertEquals(130, report.topApps[0].totalMinutes)
        assertEquals("com.read", report.topApps[1].pkg)
        assertEquals(90, report.topApps[1].totalMinutes)
    }

    @Test
    fun `verify flags negative values and empty backups`() {
        val empty = BackupFile(
            schemaVersion = BackupCodec.SCHEMA_VERSION,
            exportedAt = "2026-04-18 12:00",
            appVersion = "1.1.0"
        )
        val emptyReport = BackupCodec.verify(empty)
        assertFalse(emptyReport.passed)
        assertTrue(emptyReport.warnings.any { it.contains("不含任何") })

        val negative = empty.copy(
            daySummary = listOf(DaySummaryDto("2026-04-18", -10, 0, 0, 0, 0, 0L))
        )
        val negReport = BackupCodec.verify(negative)
        assertFalse(negReport.passed)
        assertTrue(negReport.warnings.any { it.contains("负值") })
    }

    @Test
    fun `BackupZipCodec packs entries with UTF-8 BOM intact and csvZipFileName uses zip extension`() {
        val bytes = BackupZipCodec.pack(
            listOf(
                "overview.csv" to "\uFEFFdate,screen_unlock_min\n2026-04-18,120\n",
                "day_summary.csv" to "\uFEFFdate,screen_min\n2026-04-18,130\n"
            )
        )
        val unpacked = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                unpacked[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        assertEquals(setOf("overview.csv", "day_summary.csv"), unpacked.keys)
        assertTrue(unpacked["overview.csv"]!!.startsWith("\uFEFF"))
        assertTrue(unpacked["day_summary.csv"]!!.startsWith("\uFEFF"))
        assertEquals(
            "screen-time-csv-20260418-0930.zip",
            BackupCodec.csvZipFileName(LocalDateTime.of(2026, 4, 18, 9, 30))
        )
    }
}
