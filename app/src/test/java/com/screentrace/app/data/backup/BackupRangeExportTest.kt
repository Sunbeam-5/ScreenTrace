package com.screentrace.app.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.data.db.AppUsageEntity
import com.screentrace.app.data.db.DaySummaryEntity
import com.screentrace.app.data.db.HourUsageEntity
import com.screentrace.app.data.db.PullLogEntity
import com.screentrace.app.data.db.ScreenEvidenceEntity
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.db.UsageWindowEntity
import com.screentrace.app.data.SessionUnion
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v1.1.0 评审整改回归：
 * - P1-1：未闭合 screenEvidence 锚点（endMs == null）绝不改时间戳，仅按原始 startMs 判定归属；
 * - P1-2：pull_log 观测窗口按导出区间裁剪，恢复后不会把范围外日期误判为 EXACT；
 * - P2-1：usageWindow 仅导出完整落入区间的窗口；screenEvidence 裁剪后 measuredMs 等比收敛；
 * - P2-4：BackupCodec.verify() 全表校验与结构化 passed；
 * - CSV 公式注入前缀转义。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BackupRangeExportTest {

    private val zone = ZoneId.systemDefault()
    private lateinit var db: ScreenTraceDatabase
    private lateinit var repo: BackupRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ScreenTraceDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = BackupRepository(db, zone = zone)
    }

    @After
    fun tearDown() = db.close()

    private fun ms(date: String, hour: Int, minute: Int = 0): Long =
        LocalDate.parse(date).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `P1-1 未闭合 screenEvidence 锚点只保留范围内且绝不篡改时间`() = runBlocking {
        val beforeAnchor = ms("2026-12-03", 23, 50)
        val insideAnchor = ms("2026-12-04", 12, 30)
        val endBoundaryAnchor = ms("2026-12-05", 0, 0)

        db.screenEvidenceDao().insertIgnore(
            listOf(
                ScreenEvidenceEntity(
                    startMs = beforeAnchor, endMs = null, kind = "SCREEN",
                    evidenceType = "ANCHOR", quality = "EXACT", measuredMs = null, sourceDumpAt = beforeAnchor
                ),
                ScreenEvidenceEntity(
                    startMs = insideAnchor, endMs = null, kind = "SCREEN",
                    evidenceType = "ANCHOR", quality = "EXACT", measuredMs = null, sourceDumpAt = insideAnchor
                ),
                ScreenEvidenceEntity(
                    startMs = endBoundaryAnchor, endMs = null, kind = "SCREEN",
                    evidenceType = "ANCHOR", quality = "EXACT", measuredMs = null, sourceDumpAt = endBoundaryAnchor
                )
            )
        )

        val range = DateSelection.Range(LocalDate.of(2026, 12, 4), LocalDate.of(2026, 12, 4))
        val exported = repo.buildFile("1.1.0", range = range)

        assertEquals(1, exported.screenEvidence.size)
        assertEquals(insideAnchor, exported.screenEvidence.single().startMs)
        assertEquals(null, exported.screenEvidence.single().endMs)
    }

    @Test
    fun `P1-2 区间导出裁剪 pull_log 观测窗口且恢复后范围外日期不被误判 EXACT`() = runBlocking {
        val dec3Start = ms("2026-12-03", 0, 0)
        val dec4Start = ms("2026-12-04", 0, 0)
        val dec4Pull = ms("2026-12-04", 23, 55)
        val dec5Start = ms("2026-12-05", 0, 0)

        db.pullLogDao().insert(
            PullLogEntity(
                pulledAt = dec4Pull,
                source = "shizuku",
                ok = true,
                note = "ok",
                collectionStatus = "COMPLETE",
                eventWindowStartMs = dec3Start,
                eventWindowEndMs = dec5Start,
                sourceDeviceId = "dev-1"
            )
        )

        val range = DateSelection.Range(LocalDate.of(2026, 12, 4), LocalDate.of(2026, 12, 4))
        val exported = repo.buildFile("1.1.0", range = range)

        assertEquals(1, exported.pullLog.size)
        val log = exported.pullLog.single()
        assertEquals(dec4Pull, log.pulledAt)
        assertEquals(dec4Start, log.eventWindowStartMs)
        assertEquals(dec5Start, log.eventWindowEndMs)

        // 恢复到空库后，检查 12-03 不具备完整观测覆盖（不能误判 EXACT），12-04 仍具备完整覆盖
        val context = ApplicationProvider.getApplicationContext<Context>()
        val targetDb = Room.inMemoryDatabaseBuilder(context, ScreenTraceDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val targetRepo = BackupRepository(targetDb, zone = zone)
            targetRepo.restore(exported, BackupRepository.Strategy.OVERWRITE, importSettings = false)
            // 与 IngestPipeline.kt:120-143 完全同源的 D-07 G2 覆盖判定
            val restoredSpans = SessionUnion.union(
                targetDb.pullLogDao().shizukuEventWindows("dev-1").map {
                    SessionUnion.Span(it.eventWindowStartMs, it.eventWindowEndMs)
                }
            )
            val dec3Covered = restoredSpans.any { it.startMs <= dec3Start && it.endMs >= dec4Start }
            val dec4Covered = restoredSpans.any { it.startMs <= dec4Start && it.endMs >= dec5Start }
            assertFalse("范围外日期 2026-12-03 不应被覆盖为 EXACT", dec3Covered)
            assertTrue("范围内日期 2026-12-04 应保持完整覆盖", dec4Covered)
        } finally {
            targetDb.close()
        }
    }

    @Test
    fun `P2-1 usageWindow 只保留完整落入区间的记录且 screenEvidence 裁剪后同步缩放 measuredMs`() = runBlocking {
        val crossingStart = ms("2026-12-03", 22, 0)
        val crossingEnd = ms("2026-12-04", 2, 0) // 4 小时跨午夜，落在 12-04 为 2 小时（50%）
        val fullStart = ms("2026-12-04", 9, 0)
        val fullEnd = ms("2026-12-04", 11, 0)

        db.usageWindowDao().insert(
            listOf(
                UsageWindowEntity(crossingStart, crossingEnd, "com.cross", "Cross", 240, 8, "TOOLS"),
                UsageWindowEntity(fullStart, fullEnd, "com.full", "Full", 120, 4, "TOOLS")
            )
        )
        db.screenEvidenceDao().insertIgnore(
            listOf(
                ScreenEvidenceEntity(
                    startMs = crossingStart, endMs = crossingEnd, kind = "SCREEN",
                    evidenceType = "INTERVAL", quality = "EXACT",
                    measuredMs = 4L * 3600_000L, sourceDumpAt = crossingEnd
                )
            )
        )

        val range = DateSelection.Range(LocalDate.of(2026, 12, 4), LocalDate.of(2026, 12, 4))
        val exported = repo.buildFile("1.1.0", range = range)

        // usageWindow：跨午夜窗口排除，完整窗口保留
        assertEquals(1, exported.usageWindow.size)
        assertEquals("com.full", exported.usageWindow.single().pkg)
        assertEquals(120, exported.usageWindow.single().minutes)

        // screenEvidence：裁剪为 [12-04 00:00, 12-04 02:00]，measuredMs 同步减半为 2h
        assertEquals(1, exported.screenEvidence.size)
        val ev = exported.screenEvidence.single()
        assertEquals(ms("2026-12-04", 0, 0), ev.startMs)
        assertEquals(crossingEnd, ev.endMs)
        assertEquals(2L * 3600_000L, ev.measuredMs)
    }

    @Test
    fun `P2-4 BackupCodec verify 覆盖全表合法性并修正仅含小时数据时不误判空备份`() {
        val hourOnly = BackupFile(
            schemaVersion = BackupCodec.SCHEMA_VERSION,
            exportedAt = "2026-12-10 08:00",
            appVersion = "1.1.0",
            hourUsage = listOf(HourUsageDto("2026-12-04", 10, 30))
        )
        assertTrue(BackupCodec.verify(hourOnly).passed)

        val badHour = hourOnly.copy(hourUsage = listOf(HourUsageDto("2026-12-04", 10, -5)))
        assertFalse(BackupCodec.verify(badHour).passed)

        val badSession = hourOnly.copy(screenSession = listOf(ScreenSessionDto(1000L, 1000L, "SCREEN")))
        assertFalse(BackupCodec.verify(badSession).passed)

        val badDayLaunches = BackupFile(
            schemaVersion = BackupCodec.SCHEMA_VERSION,
            exportedAt = "2026-12-10 08:00",
            appVersion = "1.1.0",
            daySummary = listOf(DaySummaryDto("2026-12-04", 60, 60, 5, -1, 20, 1000L))
        )
        assertFalse(BackupCodec.verify(badDayLaunches).passed)
    }

    @Test
    fun `CSV 导出对公式前缀字符进行转义防表格注入`() = runBlocking {
        db.daySummaryDao().insert(DaySummaryEntity("2026-12-04", 60, 60, 5, 10, 20, 1000L))
        db.appUsageDao().insert(AppUsageEntity("2026-12-04", "com.evil", "=CMD()", 30, 2, "TOOLS"))

        val (_, zipBytes) = repo.exportCsvZip("1.1.0")
        var appCsv: String? = null
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name == "app_usage.csv") {
                    appCsv = zis.readBytes().toString(Charsets.UTF_8)
                }
            }
        }
        assertNotNull(appCsv)
        assertTrue("公式前缀应加单引号转义：$appCsv", appCsv!!.contains("'=CMD()"))
    }
}
