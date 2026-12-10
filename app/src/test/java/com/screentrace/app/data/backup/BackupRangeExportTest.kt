package com.screentrace.app.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.data.IngestPipeline
import com.screentrace.app.data.db.AppUsageEntity
import com.screentrace.app.data.db.DataQualityValues
import com.screentrace.app.data.db.DaySummaryEntity
import com.screentrace.app.data.db.PullLogEntity
import com.screentrace.app.data.db.ScreenEvidenceEntity
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.db.UsageWindowEntity
import com.screentrace.app.data.parse.DayMetrics
import com.screentrace.app.data.parse.ParseResult
import com.screentrace.app.data.parse.ScreenEvidenceRow
import com.screentrace.app.data.parse.SessionSpan
import com.screentrace.app.data.parse.ScreenStreamAudit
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
 * - P1-1（锚点）：未闭合 screenEvidence 锚点（endMs == null）绝不改时间戳，仅按原始 startMs 判定归属；
 * - P1-1（W1）：evidenceType == "WINDOW" 的 W1 窗口级累计读数不可按时间比例拆分，完整落入范围原样保留，跨左右边界整体排除；
 * - P1-2：pull_log 观测窗口按导出区间裁剪，恢复后经完整 IngestPipeline G1/G2/G3 判定范围外日期不被误判 EXACT；
 * - P2-1：usageWindow 仅导出完整落入区间的窗口；BackupCodec.verify() 覆盖 pull_log 观测窗口全部结构约束；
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
                    evidenceType = "ANCHOR", quality = "ANCHOR_ONLY", measuredMs = null, sourceDumpAt = beforeAnchor
                ),
                ScreenEvidenceEntity(
                    startMs = insideAnchor, endMs = null, kind = "SCREEN",
                    evidenceType = "ANCHOR", quality = "ANCHOR_ONLY", measuredMs = null, sourceDumpAt = insideAnchor
                ),
                ScreenEvidenceEntity(
                    startMs = endBoundaryAnchor, endMs = null, kind = "SCREEN",
                    evidenceType = "ANCHOR", quality = "ANCHOR_ONLY", measuredMs = null, sourceDumpAt = endBoundaryAnchor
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
    fun `P1-1 W1 WINDOW 证据仅完整落入区间时原样保留且跨左右边界整体排除`() = runBlocking {
        val leftCrossStart = ms("2026-12-03", 22, 0)
        val leftCrossEnd = ms("2026-12-04", 2, 0)
        val fullStart = ms("2026-12-04", 9, 0)
        val fullEnd = ms("2026-12-04", 11, 0)
        val rightCrossStart = ms("2026-12-04", 22, 0)
        val rightCrossEnd = ms("2026-12-05", 2, 0)
        val fullMeasured = 95L * 60_000L

        db.screenEvidenceDao().insertIgnore(
            listOf(
                // 跨左边界 W1：必须整体排除，绝不可按比例拆分为 120 分钟
                ScreenEvidenceEntity(
                    startMs = leftCrossStart, endMs = leftCrossEnd, kind = "SCREEN",
                    evidenceType = "WINDOW", quality = "WINDOW",
                    measuredMs = 240L * 60_000L, sourceDumpAt = leftCrossEnd
                ),
                // 完整落入区间 W1：startMs / endMs / measuredMs 必须原样保留
                ScreenEvidenceEntity(
                    startMs = fullStart, endMs = fullEnd, kind = "SCREEN",
                    evidenceType = "WINDOW", quality = "WINDOW",
                    measuredMs = fullMeasured, sourceDumpAt = fullEnd
                ),
                // 跨右边界 W1：必须整体排除
                ScreenEvidenceEntity(
                    startMs = rightCrossStart, endMs = rightCrossEnd, kind = "SCREEN",
                    evidenceType = "WINDOW", quality = "WINDOW",
                    measuredMs = 180L * 60_000L, sourceDumpAt = rightCrossEnd
                )
            )
        )

        val range = DateSelection.Range(LocalDate.of(2026, 12, 4), LocalDate.of(2026, 12, 4))
        val exported = repo.buildFile("1.1.0", range = range)

        assertEquals(1, exported.screenEvidence.size)
        val ev = exported.screenEvidence.single()
        assertEquals("WINDOW", ev.evidenceType)
        assertEquals("WINDOW", ev.quality)
        assertEquals(fullStart, ev.startMs)
        assertEquals(fullEnd, ev.endMs)
        assertEquals(fullMeasured, ev.measuredMs)
    }

    @Test
    fun `P1-2 区间导出裁剪 pull_log 并经完整 G1 G2 G3 链路验证范围外不误判 EXACT`() = runBlocking {
        val dec3 = LocalDate.of(2026, 12, 3)
        val dec4 = LocalDate.of(2026, 12, 4)
        val dec3Start = ms("2026-12-03", 0, 0)
        val dec4Start = ms("2026-12-04", 0, 0)
        val dec5Start = ms("2026-12-05", 0, 0)

        // 两次真实合法的 <= 28h Shizuku 拉取，分别覆盖 12-03 与 12-04
        db.daySummaryDao().insert(
            DaySummaryEntity("2026-12-04", 60, 60, 3, 5, 20, ms("2026-12-05", 0, 30), sourceDeviceId = "dev-1")
        )
        db.pullLogDao().insert(
            PullLogEntity(
                pulledAt = ms("2026-12-04", 1, 0),
                source = "shizuku",
                ok = true,
                note = "pull-dec3",
                collectionStatus = "OK",
                eventWindowStartMs = dec3Start,
                eventWindowEndMs = ms("2026-12-04", 1, 0), // 25h <= 28h
                sourceDeviceId = "dev-1"
            )
        )
        db.pullLogDao().insert(
            PullLogEntity(
                pulledAt = ms("2026-12-04", 23, 55),
                source = "shizuku",
                ok = true,
                note = "pull-dec4",
                collectionStatus = "OK",
                eventWindowStartMs = ms("2026-12-03", 23, 0),
                eventWindowEndMs = dec5Start, // 25h <= 28h
                sourceDeviceId = "dev-1"
            )
        )

        val range = DateSelection.Range(dec4, dec4)
        val exported = repo.buildFile("1.1.0", range = range)
        assertTrue("区间导出备份自身必须通过结构核验", BackupCodec.verify(exported).passed)
        assertTrue(exported.pullLog.all { log ->
            val ws = log.eventWindowStartMs
            val we = log.eventWindowEndMs
            ws == null || (ws >= dec4Start && we != null && we <= dec5Start)
        })

        // 恢复到空库后，走真实 IngestPipeline 执行完整 G1/G2/G3 isExactDay 判定
        val context = ApplicationProvider.getApplicationContext<Context>()
        val targetDb = Room.inMemoryDatabaseBuilder(context, ScreenTraceDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val targetRepo = BackupRepository(targetDb, zone = zone, sourceDeviceId = { "dev-1" })
            targetRepo.restore(exported, BackupRepository.Strategy.OVERWRITE, importSettings = false)

            val pipeline = IngestPipeline(targetDb, localDeviceId = { "dev-1" }, zone = zone)
            val probeResult = ParseResult(
                days = mapOf(
                    dec3 to DayMetrics(screenMin = 65, screenUnlockMin = 65, unlocks = 4, launches = 6, longestSessionMin = 25),
                    dec4 to DayMetrics(screenMin = 70, screenUnlockMin = 70, unlocks = 4, launches = 6, longestSessionMin = 25)
                ),
                hourMinutes = emptyMap(),
                appUsage = emptyList(),
                unlockEvents = emptyList(),
                notificationEvents = emptyList(),
                screenSessions = listOf(
                    SessionSpan(ms("2026-12-03", 10, 0), ms("2026-12-03", 11, 5)),
                    SessionSpan(ms("2026-12-04", 10, 0), ms("2026-12-04", 11, 10))
                ),
                observedWindow = null // 仅依赖恢复出的历史 pull_log 执行 G2 判定
            )
            val pullRes = pipeline.ingest(
                result = probeResult,
                source = "shizuku",
                pulledAtMs = ms("2026-12-05", 1, 0) // G1：12-03 与 12-04 均已闭合
            )
            assertTrue(pullRes.ok)

            val dec3Row = targetDb.daySummaryDao().get("2026-12-03", "dev-1")
            val dec4Row = targetDb.daySummaryDao().get("2026-12-04", "dev-1")
            assertNotNull(dec3Row)
            assertNotNull(dec4Row)
            assertEquals("范围外日期 2026-12-03 必须降级为 PARTIAL", DataQualityValues.PARTIAL, dec3Row!!.screenQuality)
            assertEquals("范围内日期 2026-12-04 满足 G1+G2+G3 应为 EXACT", DataQualityValues.EXACT, dec4Row!!.screenQuality)

            // G3 门禁：同日存在未闭合 E3 锚点冲突时强制降级为 PARTIAL
            val conflictDb = Room.inMemoryDatabaseBuilder(context, ScreenTraceDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            try {
                BackupRepository(conflictDb, zone = zone, sourceDeviceId = { "dev-1" })
                    .restore(exported, BackupRepository.Strategy.OVERWRITE, importSettings = false)
                val conflictPipeline = IngestPipeline(conflictDb, localDeviceId = { "dev-1" }, zone = zone)
                conflictPipeline.ingest(
                    result = probeResult.copy(
                        screenEvidence = listOf(
                            ScreenEvidenceRow(
                                startMs = ms("2026-12-04", 15, 0),
                                endMs = null,
                                kind = "SCREEN",
                                evidenceType = "ANCHOR",
                                quality = DataQualityValues.ANCHOR_ONLY
                            )
                        )
                    ),
                    source = "shizuku",
                    pulledAtMs = ms("2026-12-05", 1, 0)
                )
                assertEquals(
                    "存在 E3 锚点冲突时 G3 必须拦截降级为 PARTIAL",
                    DataQualityValues.PARTIAL,
                    conflictDb.daySummaryDao().get("2026-12-04", "dev-1")!!.screenQuality
                )
            } finally {
                conflictDb.close()
            }
        } finally {
            targetDb.close()
        }
    }

    @Test
    fun `P2-1 usageWindow 只保留完整落入区间的记录`() = runBlocking {
        val crossingStart = ms("2026-12-03", 22, 0)
        val crossingEnd = ms("2026-12-04", 2, 0)
        val fullStart = ms("2026-12-04", 9, 0)
        val fullEnd = ms("2026-12-04", 11, 0)

        db.usageWindowDao().insert(
            listOf(
                UsageWindowEntity(crossingStart, crossingEnd, "com.cross", "Cross", 240, 8, "TOOLS"),
                UsageWindowEntity(fullStart, fullEnd, "com.full", "Full", 120, 4, "TOOLS")
            )
        )

        val range = DateSelection.Range(LocalDate.of(2026, 12, 4), LocalDate.of(2026, 12, 4))
        val exported = repo.buildFile("1.1.0", range = range)

        assertEquals(1, exported.usageWindow.size)
        assertEquals("com.full", exported.usageWindow.single().pkg)
        assertEquals(120, exported.usageWindow.single().minutes)
    }

    @Test
    fun `P2-4 BackupCodec verify 覆盖全表合法性及 pull_log 观测窗口约束`() {
        val baseStart = ms("2026-12-04", 0, 0)
        val validPull = PullLogDto(
            pulledAt = ms("2026-12-04", 23, 0),
            source = "shizuku",
            ok = true,
            note = "ok",
            eventWindowStartMs = baseStart,
            eventWindowEndMs = baseStart + 26L * 3600_000L,
            sourceDeviceId = "dev-1"
        )
        val hourOnly = BackupFile(
            schemaVersion = BackupCodec.SCHEMA_VERSION,
            exportedAt = "2026-12-10 08:00",
            appVersion = "1.1.0",
            hourUsage = listOf(HourUsageDto("2026-12-04", 10, 30)),
            pullLog = listOf(validPull)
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

        // pull_log 起止未配对
        assertFalse(
            BackupCodec.verify(hourOnly.copy(pullLog = listOf(validPull.copy(eventWindowEndMs = null)))).passed
        )
        assertFalse(
            BackupCodec.verify(hourOnly.copy(pullLog = listOf(validPull.copy(eventWindowStartMs = null)))).passed
        )
        // pull_log 起始时间为负
        assertFalse(
            BackupCodec.verify(hourOnly.copy(pullLog = listOf(validPull.copy(eventWindowStartMs = -1L)))).passed
        )
        // pull_log 结束不大于开始
        assertFalse(
            BackupCodec.verify(
                hourOnly.copy(pullLog = listOf(validPull.copy(eventWindowEndMs = baseStart)))
            ).passed
        )
        // pull_log 窗口超过 28h 上限
        assertFalse(
            BackupCodec.verify(
                hourOnly.copy(
                    pullLog = listOf(
                        validPull.copy(eventWindowEndMs = baseStart + ScreenStreamAudit.MAX_SINGLE_PULL_WINDOW_MS + 1L)
                    )
                )
            ).passed
        )
        // pull_log 非主通道来源携带观测窗口
        assertFalse(
            BackupCodec.verify(
                hourOnly.copy(pullLog = listOf(validPull.copy(source = "usage_stats")))
            ).passed
        )
        // pull_log 失败记录携带观测窗口
        assertFalse(
            BackupCodec.verify(
                hourOnly.copy(pullLog = listOf(validPull.copy(ok = false)))
            ).passed
        )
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
