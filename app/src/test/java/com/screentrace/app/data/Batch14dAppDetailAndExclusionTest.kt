package com.screentrace.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.NotificationType
import com.screentrace.app.data.backup.BackupCodec
import com.screentrace.app.data.backup.BackupFile
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.backup.BackupSettings
import com.screentrace.app.data.db.AppUsageEntity
import com.screentrace.app.data.db.DataQualityValues
import com.screentrace.app.data.db.DaySummaryEntity
import com.screentrace.app.data.db.NotificationEventEntity
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.prefs.SettingsStore
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 批 14d（1A 单应用详情页 + 2A 统计排除列表）回归与行为变异测试（M-14D1 ~ M-14D3）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Batch14dAppDetailAndExclusionTest {

    private lateinit var db: ScreenTraceDatabase
    private lateinit var storeScope: CoroutineScope
    private lateinit var storeFile: File
    private lateinit var settings: SettingsStore
    private lateinit var repo: RoomUsageRepository
    private val zone: ZoneId = ZoneId.systemDefault()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ScreenTraceDatabase::class.java
        )
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        storeFile = File.createTempFile("b14d_settings_", ".preferences_pb")
        storeFile.delete()
        val ds = PreferenceDataStoreFactory.create(scope = storeScope) { storeFile }
        settings = SettingsStore(ds, defaultDeviceName = "TestPhone")
        repo = RoomUsageRepository(db = db, settings = settings)
    }

    @After
    fun tearDown() {
        db.close()
        storeScope.cancel()
        storeFile.delete()
    }

    @Test
    fun `M-14D1 统计排除名单DataStore持久化与BackupSettings v7向下兼容往返`() = runBlocking {
        assertTrue(settings.excludedPackages.first().isEmpty())
        settings.setPackageExcluded("com.miui.home", true)
        settings.setPackageExcluded("com.android.systemui", true)
        assertEquals(setOf("com.miui.home", "com.android.systemui"), settings.excludedPackages.first())

        val backupRepo = BackupRepository(db = db, settings = settings)
        val exported = backupRepo.buildFile("1.0")
        assertEquals(
            listOf("com.android.systemui", "com.miui.home"),
            exported.settings?.excludedPackages
        )

        // 清空后勾选恢复设置 -> 排除名单完整恢复
        settings.setExcludedPackages(emptySet())
        assertTrue(settings.excludedPackages.first().isEmpty())
        val decoded = BackupCodec.decode(BackupCodec.encode(exported)) as BackupCodec.DecodeResult.Ok
        backupRepo.restore(decoded.file, strategy = BackupRepository.Strategy.MERGE, importSettings = true)
        assertEquals(setOf("com.miui.home", "com.android.systemui"), settings.excludedPackages.first())

        // 旧版 v7 备份 excludedPackages == null 时，恢复不得覆盖本地已有排除名单
        val legacyBackup = BackupFile(
            schemaVersion = 7,
            exportedAt = "2026-11-28T10:00:00",
            appVersion = "1.0",
            settings = BackupSettings(dailyGoalMin = 300, excludedPackages = null)
        )
        backupRepo.restore(legacyBackup, strategy = BackupRepository.Strategy.MERGE, importSettings = true)
        assertEquals(
            "旧备份无 excludedPackages 字段时不得清空本地排除名单",
            setOf("com.miui.home", "com.android.systemui"),
            settings.excludedPackages.first()
        )
    }

    @Test
    fun `M-14D2 排除名单仅隐藏应用排行与每日Top_不动物理总亮屏与底层原始数据`() = runBlocking {
        val d1 = LocalDate.of(2026, 11, 27)
        val d2 = LocalDate.of(2026, 11, 28)
        db.daySummaryDao().upsert(
            DaySummaryEntity(d1.toString(), 120, 120, 5, 10, 40, 1_000L, "dev1", DataQualityValues.EXACT)
        )
        db.daySummaryDao().upsert(
            DaySummaryEntity(d2.toString(), 180, 180, 8, 12, 60, 2_000L, "dev1", DataQualityValues.EXACT)
        )
        db.appUsageDao().insertAll(
            listOf(
                AppUsageEntity(d1.toString(), "com.miui.home", "系统桌面", 50, 20, AppCategory.TOOLS.name, "dev1"),
                AppUsageEntity(d1.toString(), "com.tencent.mm", "微信", 70, 15, AppCategory.SOCIAL.name, "dev1"),
                AppUsageEntity(d2.toString(), "com.miui.home", "系统桌面", 40, 18, AppCategory.TOOLS.name, "dev1"),
                AppUsageEntity(d2.toString(), "tv.danmaku.bili", "哔哩哔哩", 140, 9, AppCategory.VIDEO.name, "dev1")
            )
        )

        val sel = DateSelection.Range(d1, d2)
        // 未排除前：3 个应用都在排行中
        assertEquals(3, repo.appRanking(sel, limit = 20).size)

        // 排除 com.miui.home
        settings.setPackageExcluded("com.miui.home", true)

        val rankingAfter = repo.appRanking(sel, limit = 20)
        assertTrue("排行必须过滤掉已排除应用", rankingAfter.none { it.pkg == "com.miui.home" })
        assertEquals(listOf("tv.danmaku.bili", "com.tencent.mm"), rankingAfter.map { it.pkg })

        val topPerDay = repo.topAppsPerDay(sel, limit = 3)
        assertTrue("每日 Top 必须过滤掉已排除应用", topPerDay.values.flatten().none { it.pkg == "com.miui.home" })

        // 2A 核心红线：物理亮屏总时长、应用分类全集、底层 app_usage 均 100% 不动
        assertEquals(300, repo.summary(sel).totalScreenUnlockMin)
        assertTrue("应用分类/排除管理列表仍须保留已排除应用供恢复", repo.appCategories().any { it.pkg == "com.miui.home" })
        assertEquals(4, db.appUsageDao().count())

        // 取消排除 -> 历史立即完整回来
        settings.setPackageExcluded("com.miui.home", false)
        val restoredRanking = repo.appRanking(sel, limit = 20)
        assertEquals(90, restoredRanking.single { it.pkg == "com.miui.home" }.minutes)
    }

    @Test
    fun `M-14D3 单应用详情页精准聚合累计日均启动峰值占比与通知源诚实性`() = runBlocking {
        val d1 = LocalDate.of(2026, 11, 25)
        val d2 = LocalDate.of(2026, 11, 26)
        val d3 = LocalDate.of(2026, 11, 27)
        val sel = DateSelection.Range(d1, d3)

        // 故意区分物理亮屏 screenMin（100+200=300m）与扣锁屏 screenUnlockMin（80+160=240m），
        // 锁定 sharePercent 分母必取物理亮屏 screenMin（120/300 = 40%，绝非 120/240 = 50%）
        db.daySummaryDao().upsert(
            DaySummaryEntity(d1.toString(), 100, 80, 4, 8, 30, 1_000L, "dev1", DataQualityValues.EXACT)
        )
        db.daySummaryDao().upsert(
            DaySummaryEntity(d3.toString(), 200, 160, 6, 10, 50, 2_000L, "dev1", DataQualityValues.EXACT)
        )
        // d1=30m/5次，d2无记录，d3=90m/11次（两来源 60+30 合并）；同期物理亮屏 300m -> 占比 120/300 = 40%
        db.appUsageDao().insertAll(
            listOf(
                AppUsageEntity(d1.toString(), "com.tencent.mm", "微信", 30, 5, AppCategory.SOCIAL.name, "dev1"),
                AppUsageEntity(d3.toString(), "com.tencent.mm", "微信", 60, 7, AppCategory.SOCIAL.name, "dev1"),
                AppUsageEntity(d3.toString(), "com.tencent.mm", "微信", 30, 4, AppCategory.SOCIAL.name, "dev2")
            )
        )
        settings.setPackageExcluded("com.tencent.mm", true)

        // 1) 无任何通知事件时：hasNotificationSource == false（绝不把缺事件源当成 0 次）
        val detailNoNotif = repo.appDetail("com.tencent.mm", sel)
        assertNotNull(detailNoNotif)
        assertEquals("微信", detailNoNotif.name)
        assertEquals(120, detailNoNotif.totalMinutes)
        assertEquals(2, detailNoNotif.activeDays)
        assertEquals(60, detailNoNotif.dailyAverageMin)
        assertEquals(16, detailNoNotif.totalLaunches)
        assertEquals(d3, detailNoNotif.peakDate)
        assertEquals(90, detailNoNotif.peakMinutes)
        assertEquals("分母必须取物理亮屏 screenMin(300) 得 40%，而非 screenUnlockMin(240) 的 50%", 40, detailNoNotif.sharePercent)
        assertEquals(3, detailNoNotif.dailyPoints.size)
        assertFalse(detailNoNotif.dailyPoints[1].recorded)
        assertFalse("无通知事件源时 hasNotificationSource 必为 false", detailNoNotif.hasNotificationSource)
        assertTrue("排除应用仍可正常查看详情且标记 excluded=true", detailNoNotif.excluded)

        // 2) 写入通知事件后：精确按 pkg 统计打扰与已查看
        val tNotif = d3.atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        db.notificationEventDao().insertIgnore(
            listOf(
                NotificationEventEntity(tNotif, NotificationType.INTERRUPTION.name, "com.tencent.mm", "ch1", "dev1", 0),
                NotificationEventEntity(tNotif + 1000L, NotificationType.INTERRUPTION.name, "com.tencent.mm", "ch1", "dev1", 1),
                NotificationEventEntity(tNotif + 2000L, NotificationType.SEEN.name, "com.tencent.mm", "ch1", "dev1", 0),
                NotificationEventEntity(tNotif + 3000L, NotificationType.INTERRUPTION.name, "com.other", "ch2", "dev1", 0)
            )
        )
        val detailWithNotif = repo.appDetail("com.tencent.mm", sel)
        assertTrue(detailWithNotif.hasNotificationSource)
        assertEquals(2, detailWithNotif.notificationInterruptions)
        assertEquals(1, detailWithNotif.notificationSeen)

        // 3) GPT 8ec5c93 边界建议：物理亮屏分母为 0 时 sharePercent 必为 null；超过 100% 时保留真实值不静默截断
        val dZero = LocalDate.of(2026, 11, 20)
        db.appUsageDao().insertAll(
            listOf(AppUsageEntity(dZero.toString(), "com.zero.test", "零分母测试", 30, 1, AppCategory.TOOLS.name, "dev1"))
        )
        assertNull(
            "无物理亮屏分母时 sharePercent 必为 null",
            repo.appDetail("com.zero.test", DateSelection.Day(dZero)).sharePercent
        )
        val dOver = LocalDate.of(2026, 11, 21)
        db.daySummaryDao().upsert(
            DaySummaryEntity(dOver.toString(), 60, 60, 1, 1, 60, 3_000L, "dev1", DataQualityValues.EXACT)
        )
        db.appUsageDao().insertAll(
            listOf(AppUsageEntity(dOver.toString(), "com.over.test", "超百测试", 90, 2, AppCategory.TOOLS.name, "dev1"))
        )
        assertEquals(
            "占比超过 100% 时保留真实 150%，不静默截断为 100%",
            150,
            repo.appDetail("com.over.test", DateSelection.Day(dOver)).sharePercent
        )
    }

    @Test
    fun `M-14D4 重复下拉刷新同一未闭合ANCHOR_ONLY锚点不重复堆叠screen_evidence行`() = runBlocking {
        val day = LocalDate.of(2026, 11, 30)
        val human = listOf(
            "user=0",
            "    time=\"2026-11-30 08:06:23\" type=SCREEN_INTERACTIVE package=android flags=0x0",
            "    time=\"2026-11-30 10:56:45\" type=ACTIVITY_RESUMED package=com.screentrace.app flags=0x0",
            "  Currently Active:com.screentrace.app, "
        ).joinToString("\n")
        val pipeline = IngestPipeline(db = db, localDeviceId = { "redmi-test" }, zone = zone)
        val t1 = day.atTime(13, 54, 16).atZone(zone).toInstant().toEpochMilli()
        val t2 = day.atTime(14, 11, 45).atZone(zone).toInstant().toEpochMilli()

        val p1 = com.screentrace.app.data.parse.UsageDumpParser.parse("", human, zone, null, capturedAtMs = t1)
        val p2 = com.screentrace.app.data.parse.UsageDumpParser.parse("", human, zone, null, capturedAtMs = t2)
        assertTrue(pipeline.ingest(p1, source = "shizuku", pulledAtMs = t1).ok)
        assertTrue(pipeline.ingest(p2, source = "shizuku", pulledAtMs = t2).ok)

        val anchors = db.screenEvidenceDao().getAll().filter { it.endMs == null && it.kind == "SCREEN" }
        assertEquals("同一 08:06:23 锚点连续两次拉取后必须只保留 1 条记录", 1, anchors.size)
        // 同时验证实时封口后的日质量必为 PARTIAL，绝不升格 EXACT
        assertEquals(
            DataQualityValues.PARTIAL,
            db.daySummaryDao().get(day.toString(), "redmi-test")?.screenQuality
        )
    }

    @Test
    fun `M-LIVE-3 跨自然日实时封口应用时长不得标EXACT且正常闭合历史日不受误伤`() = runBlocking {
        val d28 = LocalDate.of(2026, 11, 28)
        val d29 = LocalDate.of(2026, 11, 29)
        val d30 = LocalDate.of(2026, 11, 30)
        val pulledAt = d30.atTime(2, 0).atZone(zone).toInstant().toEpochMilli()
        val pipeline = IngestPipeline(db = db, localDeviceId = { "redmi-live" }, zone = zone)

        // 1) 11-28 正常闭合历史日 + 11-29 23:00 起跨午夜至 11-30 02:00 实时封口
        val human = listOf(
            "user=0",
            "    time=\"2026-11-28 10:00:00\" type=ACTIVITY_RESUMED package=com.closed.app flags=0x0",
            "    time=\"2026-11-28 11:00:00\" type=ACTIVITY_PAUSED package=com.closed.app flags=0x0",
            "    time=\"2026-11-29 23:00:00\" type=ACTIVITY_RESUMED package=com.screentrace.app flags=0x0",
            "  Currently Active:com.screentrace.app, "
        ).joinToString("\n")

        val parsed = com.screentrace.app.data.parse.UsageDumpParser.parse(
            "", human, zone, today = null, capturedAtMs = pulledAt
        )
        assertTrue(d29 in parsed.liveClosedDates)
        assertTrue(d30 in parsed.liveClosedDates)
        assertFalse("正常闭合历史日 11-28 不得进入 liveClosedDates", d28 in parsed.liveClosedDates)

        assertTrue(pipeline.ingest(parsed, source = "shizuku", pulledAtMs = pulledAt).ok)

        // 11-29 受跨午夜实时封口影响：screenQuality 与 app_usage.minutesQuality 均必为 PARTIAL，绝不得为 EXACT
        assertEquals(
            DataQualityValues.PARTIAL,
            db.daySummaryDao().get(d29.toString(), "redmi-live")?.screenQuality
        )
        assertEquals(
            "跨日实时封口涉及的 11-29 应用时长绝不得标 EXACT",
            DataQualityValues.PARTIAL,
            db.appUsageDao().get(d29.toString(), "com.screentrace.app", "redmi-live")?.minutesQuality
        )
        // 正常闭合历史日 11-28 不受误伤，保持 EXACT
        assertEquals(
            "正常闭合历史日 11-28 应用时长应保持 EXACT",
            DataQualityValues.EXACT,
            db.appUsageDao().get(d28.toString(), "com.closed.app", "redmi-live")?.minutesQuality
        )

        // 2) 不满足实时封口条件（无 Currently Active）时，11-29 不会凭空产出 com.screentrace.app
        val humanNoActive = listOf(
            "user=0",
            "    time=\"2026-11-29 23:00:00\" type=ACTIVITY_RESUMED package=com.screentrace.app flags=0x0"
        ).joinToString("\n")
        val parsedNoActive = com.screentrace.app.data.parse.UsageDumpParser.parse(
            "", humanNoActive, zone, today = null, capturedAtMs = pulledAt
        )
        assertTrue(parsedNoActive.liveClosedDates.isEmpty())
        assertTrue(parsedNoActive.appUsage.none { it.pkg == "com.screentrace.app" })
    }
}
