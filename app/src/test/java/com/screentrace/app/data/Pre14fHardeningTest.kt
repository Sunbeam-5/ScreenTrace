package com.screentrace.app.data

import com.screentrace.app.data.parse.UsageDumpParser
import com.screentrace.app.data.sync.SyncFailure
import com.screentrace.app.data.sync.SyncResult
import com.screentrace.app.data.sync.WebDavConfig
import com.screentrace.app.data.sync.WebDavProvider
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.CalendarLevel
import com.screentrace.app.contract.Coverage
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.ExtremesInfo
import com.screentrace.app.contract.HourBucket
import com.screentrace.app.contract.MetricDetail
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.contract.PeriodRange
import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.contract.PullResult
import com.screentrace.app.contract.StreakInfo
import com.screentrace.app.contract.Summary
import com.screentrace.app.contract.UsageCalculator
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.ui.AppViewModel
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.time.YearMonth
import java.util.Base64
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient

/**
 * 发版前质量加固（Claude 评审 #1～#6）专项回归测试：
 * - M-H1（#1）：WebDAV PUT/DELETE 收到 405/409/301 绝不误报成功，仅 MKCOL 放行 405/409；
 * - M-H2（#6）：UsageDumpParser.durMs 遇到单个损坏 token 跳过该行，不导致整次拉取崩溃。
 */
class Pre14fHardeningTest {

    private lateinit var server: MockWebServer
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun testProvider(): WebDavProvider = WebDavProvider(
        config = {
            WebDavConfig(
                baseUrl = server.url("/dav/").toString(),
                username = "u",
                password = "p",
                remoteDir = "/screentrace/"
            )
        },
        allowInsecureHttpForTests = true
    )

    @Test
    fun `M-H1 WebDAV PUT收到405或409或301必须报错绝不误报成功`() = runBlocking {
        val provider = testProvider()

        // PUT -> 405（MKCOL 返回 405 已存在，随后 PUT 返回 405 只读目录）
        server.enqueue(MockResponse().setResponseCode(405))
        server.enqueue(MockResponse().setResponseCode(405))
        val res405 = provider.upload("manual.json", "{}".toByteArray())
        assertTrue("PUT 405 必须返回 Err 而非假成功", res405 is SyncResult.Err)

        // PUT -> 409（目录缺失/冲突）
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setResponseCode(409))
        val res409 = provider.upload("manual.json", "{}".toByteArray())
        assertTrue("PUT 409 必须返回 Err 而非假成功", res409 is SyncResult.Err)

        // PUT -> 301 重定向必须直接报 FORMAT 错误，不得跟随转为无 body GET
        server.enqueue(MockResponse().setResponseCode(201))
        server.enqueue(MockResponse().setResponseCode(301).addHeader("Location", server.url("/dav/other/").toString()))
        val res301 = provider.upload("manual.json", "{}".toByteArray())
        assertTrue("PUT 301 必须返回 Err", res301 is SyncResult.Err)
        assertEquals(SyncFailure.FORMAT, (res301 as SyncResult.Err).kind)

        // PUT -> 201 正常成功
        server.enqueue(MockResponse().setResponseCode(405)) // MKCOL 已存在放行
        server.enqueue(MockResponse().setResponseCode(201))
        val res201 = provider.upload("manual.json", "{}".toByteArray())
        assertTrue("MKCOL 405 + PUT 201 应返回 Ok", res201 is SyncResult.Ok)
    }

    @Test
    fun `M-H1 WebDAV DELETE收到405或409报错_404与204幂等成功`() = runBlocking {
        val provider = testProvider()

        server.enqueue(MockResponse().setResponseCode(405))
        assertTrue("DELETE 405 必须返回 Err", provider.delete("old.json") is SyncResult.Err)

        server.enqueue(MockResponse().setResponseCode(409))
        assertTrue("DELETE 409 必须返回 Err", provider.delete("old.json") is SyncResult.Err)

        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue("DELETE 404 幂等返回 Ok", provider.delete("old.json") is SyncResult.Ok)

        server.enqueue(MockResponse().setResponseCode(204))
        assertTrue("DELETE 204 返回 Ok", provider.delete("old.json") is SyncResult.Ok)
    }

    @Test
    fun `M-H2 UsageDumpParser遇到单个损坏totalTimeUsed不炸整次拉取`() {
        val day = LocalDate.of(2026, 12, 1)
        val human = buildString {
            appendLine("user=0")
            appendLine("  In-memory daily stats")
            appendLine("  timeRange=\"2026/12/01 08:00 – 2026/12/01 10:00\"")
            appendLine("    packages")
            appendLine("      package=com.broken.app totalTimeUsed=\"99:99:99:99\" lastTimeUsed=\"2026-12-01 09:00:00\" appLaunchCount=1")
            appendLine("      package=com.good.app totalTimeUsed=\"15:00\" lastTimeUsed=\"2026-12-01 09:30:00\" appLaunchCount=2")
            appendLine("  In-memory weekly stats")
        }
        val res = UsageDumpParser.parse("", human, zone, today = day)
        assertTrue("坏 token 行应被跳过", res.appUsage.none { it.pkg == "com.broken.app" })
        val good = res.appUsage.single { it.pkg == "com.good.app" }
        assertEquals(15 * 60_000L, good.totalMs)
        assertEquals(2, good.launches)
    }

    @Test
    fun `M-H3 跨零点In-memory桶不把lastTimeUsed停在昨日的应用分摊进今日`() {
        val human = buildString {
            appendLine("user=0")
            appendLine("    time=\"2026-12-06 23:10:00\" type=SCREEN_INTERACTIVE package=android")
            appendLine("    time=\"2026-12-06 23:55:00\" type=SCREEN_NON_INTERACTIVE package=android")
            appendLine("    time=\"2026-12-07 08:00:00\" type=SCREEN_INTERACTIVE package=android")
            appendLine("    time=\"2026-12-07 08:45:00\" type=SCREEN_NON_INTERACTIVE package=android")
            appendLine("  In-memory daily stats")
            appendLine("  timeRange=\"2026/12/6 23:08 – 2026/12/7 09:13\"")
            appendLine("    packages")
            appendLine("      package=com.ss.android.ugc.aweme totalTimeUsed=\"38:00\" lastTimeUsed=\"2026-12-06 23:55:49\" appLaunchCount=4")
            appendLine("      package=com.tencent.mm totalTimeUsed=\"20:00\" lastTimeUsed=\"2026-12-07 08:40:00\" appLaunchCount=10")
            appendLine("  In-memory weekly stats")
        }
        val res = UsageDumpParser.parse("", human, zone)
        val d06 = LocalDate.of(2026, 12, 6)
        val d07 = LocalDate.of(2026, 12, 7)

        // 抖音 lastTimeUsed 停在 12-06，绝不能分摊到 12-07，且 100% 归属 12-06
        assertTrue(
            "lastTimeUsed 停在昨日的应用不得分摊进今日",
            res.appUsage.none { it.date == d07 && it.pkg == "com.ss.android.ugc.aweme" }
        )
        val douyin06 = res.appUsage.single { it.date == d06 && it.pkg == "com.ss.android.ugc.aweme" }
        assertEquals(38 * 60_000L, douyin06.totalMs)

        // 微信 lastTimeUsed 在 12-07，仍按两天亮屏权重分摊（45m / 45m -> 各 10m）
        val wx06 = res.appUsage.single { it.date == d06 && it.pkg == "com.tencent.mm" }
        val wx07 = res.appUsage.single { it.date == d07 && it.pkg == "com.tencent.mm" }
        assertEquals(10 * 60_000L, wx06.totalMs)
        assertEquals(10 * 60_000L, wx07.totalMs)
    }

    @Test
    fun `M-P1-HTTPS WebDAV读取请求遇HTTPS降级HTTP重定向必须阻断且绝不访问HTTP目标`() = runBlocking {
        val ksBytes = Base64.getDecoder().decode(SELF_SIGNED_LOCALHOST_P12_B64)
        val ks = KeyStore.getInstance("PKCS12").apply {
            load(ByteArrayInputStream(ksBytes), "changeit".toCharArray())
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, "changeit".toCharArray())
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(ks)
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, tmf.trustManagers, null)
        }
        val trustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()

        val httpsServer = MockWebServer()
        val httpTarget = MockWebServer()
        httpsServer.useHttps(sslContext.socketFactory, false)
        httpsServer.start()
        httpTarget.start()
        try {
            val client = OkHttpClient.Builder()
                .sslSocketFactory(sslContext.socketFactory, trustManager)
                .hostnameVerifier { _, _ -> true }
                .build()
            val provider = WebDavProvider(
                config = {
                    WebDavConfig(
                        baseUrl = httpsServer.url("/dav/").toString(),
                        username = "u",
                        password = "p",
                        remoteDir = "/screentrace/"
                    )
                },
                client = client
            )
            val downgradeLocation = httpTarget.url("/dav/leaked.json").toString()
            httpTarget.enqueue(MockResponse().setResponseCode(200).setBody("{\"leaked\":true}"))

            // 1) download() 遇 HTTPS -> HTTP 302 必须失败且绝不访问 httpTarget
            httpsServer.enqueue(MockResponse().setResponseCode(302).addHeader("Location", downgradeLocation))
            val dl = provider.download("manual.json")
            assertTrue("download() 遇 HTTPS->HTTP 302 必须报错", dl is SyncResult.Err)
            assertEquals(SyncFailure.FORMAT, (dl as SyncResult.Err).kind)

            // 2) list() 遇 HTTPS -> HTTP 302 必须失败
            httpsServer.enqueue(MockResponse().setResponseCode(302).addHeader("Location", downgradeLocation))
            val ls = provider.list()
            assertTrue("list() 遇 HTTPS->HTTP 302 必须报错", ls is SyncResult.Err)
            assertEquals(SyncFailure.FORMAT, (ls as SyncResult.Err).kind)

            // 3) testConnection() 遇 HTTPS -> HTTP 302 必须失败
            httpsServer.enqueue(MockResponse().setResponseCode(302).addHeader("Location", downgradeLocation))
            val tc = provider.testConnection()
            assertTrue("testConnection() 遇 HTTPS->HTTP 302 必须报错", tc is SyncResult.Err)
            assertEquals(SyncFailure.FORMAT, (tc as SyncResult.Err).kind)

            assertEquals("HTTPS->HTTP 降级重定向绝不得访问 HTTP 明文目标", 0, httpTarget.requestCount)
        } finally {
            httpsServer.shutdown()
            httpTarget.shutdown()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M-P2-GEN 慢速loadAll延后完成绝不得覆盖更新的周期排行与详情局部刷新结果`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val today = LocalDate.of(2026, 12, 7)
            val weekSel = DateSelection.Range(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 6))
            val slowLoadAllRankingGate = CompletableDeferred<Unit>()
            val slowLoadAllUnlockGate = CompletableDeferred<Unit>()
            var rankingDayCalls = 0
            var unlockCalls = 0

            val fakeRepo = object : UsageRepository {
                override suspend fun hasAnyData() = true
                override suspend fun hasDataIn(selection: DateSelection) = true
                override suspend fun summary(selection: DateSelection) = Summary(
                    selection = selection,
                    totalDays = 1,
                    recordedDays = 1,
                    hasAnyRecord = true,
                    totalScreenUnlockMin = 120,
                    averageScreenUnlockMin = 120,
                    averageUnlocks = 10,
                    longestSessionMin = 30
                )
                override suspend fun dailyTrend(selection: DateSelection) = emptyList<DailyPoint>()
                override suspend fun appRanking(selection: DateSelection, limit: Int): List<AppUsage> {
                    return if (selection == weekSel) {
                        listOf(AppUsage(weekSel.endDate, "com.new.period", "新周期应用", 300, 10, AppCategory.TOOLS))
                    } else {
                        rankingDayCalls++
                        if (rankingDayCalls == 2) {
                            // 挂起第一次 loadAll 中的 todayApps/rankingApps 写入窗口
                            slowLoadAllRankingGate.await()
                        }
                        listOf(AppUsage(today, "com.old.stale", "旧排行应用", 20, 1, AppCategory.OTHER))
                    }
                }
                override suspend fun hourlyDistribution(selection: DateSelection) = emptyList<HourBucket>()
                override suspend fun monthLevels(yearMonth: YearMonth) = emptyList<CalendarLevel>()
                override suspend fun yearLevels(anchor: LocalDate, weeks: Int, lowThresholdMin: Int) = emptyList<CalendarLevel>()
                override suspend fun streak(anchor: LocalDate) = StreakInfo(1, 1, today)
                override suspend fun extremes(selection: DateSelection, lowThresholdMin: Int) = ExtremesInfo(today, 120, today, 120, 0)
                override suspend fun metricDetail(metric: MetricKind, selection: DateSelection): MetricDetail {
                    if (metric == MetricKind.UNLOCK) {
                        unlockCalls++
                        if (unlockCalls == 1) {
                            slowLoadAllUnlockGate.await()
                            return MetricDetail(metric, selection, true, 11, null, null, emptyList(), emptyList(), null, null, null)
                        }
                        return MetricDetail(metric, selection, true, 99, null, null, emptyList(), emptyList(), null, null, null)
                    }
                    return MetricDetail(metric, selection, true, 5, null, null, emptyList(), emptyList(), null, null, null)
                }
                override suspend fun pullLatest() = PullResult(true, "ok")
            }

            val vm = AppViewModel(repository = fakeRepo, todayProvider = { today })
            // 让初始 loadAll 跑到 slowLoadAllRankingGate 挂起
            testScheduler.runCurrent()

            // 在 loadAll 挂起期间打开周期排行 -> loadRankingOnly 立刻先完成（300m 新周期应用）
            val periodSummary = PeriodSummary(
                type = PeriodType.WEEK,
                range = PeriodRange(PeriodType.WEEK, weekSel.start, weekSel.end, weekSel.end),
                summary = fakeRepo.summary(weekSel),
                previous = null,
                compare = UsageCalculator.CompareInfo("暂无上一周期数据", null),
                trend = emptyList(),
                monthTrend = emptyList(),
                extremes = ExtremesInfo(null, 0, null, 0, 0),
                topApps = emptyList(),
                appTotalMinutes = 0,
                periods = listOf(0, 0, 0, 0),
                nightPercent = 0,
                insights = emptyList(),
                insufficient = false,
                title = "上周",
                subtitle = ""
            )
            vm.openRankingFor(periodSummary)
            testScheduler.runCurrent()
            assertEquals("com.new.period", vm.rankingState.value.data?.apps?.single()?.pkg)

            // 放行 loadAll 的排行阶段：旧 loadAll 恢复后绝不得覆写 _rankingState，并继续前进到 slowLoadAllUnlockGate 挂起
            slowLoadAllRankingGate.complete(Unit)
            testScheduler.runCurrent()
            assertEquals(
                "旧 loadAll 延迟完成后绝不得覆盖 loadRankingOnly 的新周期排行",
                "com.new.period",
                vm.rankingState.value.data?.apps?.single()?.pkg
            )

            // 此时 loadAll 正挂起在 slowLoadAllUnlockGate（unlockCalls == 1）；打开解锁详情 -> loadMetricDetailOnly 先完成（total = 99）
            vm.openUnlockDetail()
            testScheduler.runCurrent()
            assertEquals(99, vm.unlockDetail.value.data?.total)

            // 现在放行滞后的旧 loadAll 解锁阶段：绝不得把新周期排行与新解锁详情覆写回旧值
            slowLoadAllUnlockGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                "旧 loadAll 延迟完成后绝不得覆盖 loadRankingOnly 的新周期排行",
                "com.new.period",
                vm.rankingState.value.data?.apps?.single()?.pkg
            )
            assertEquals(
                "旧 loadAll 延迟完成后绝不得覆盖 loadMetricDetailOnly 的新解锁详情",
                99,
                vm.unlockDetail.value.data?.total
            )
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M-P2-ERR 慢速loadAll抛出异常绝不得向已成功的局部刷新排行与双详情写入过期error`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val today = LocalDate.of(2026, 12, 7)
            val weekSel = DateSelection.Range(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 6))
            val staleLoadAllGate = CompletableDeferred<Unit>()
            var summaryCalls = 0

            val fakeRepo = object : UsageRepository {
                override suspend fun hasAnyData() = true
                override suspend fun hasDataIn(selection: DateSelection) = true
                override suspend fun summary(selection: DateSelection): Summary {
                    summaryCalls++
                    if (summaryCalls == 1) {
                        staleLoadAllGate.await()
                        throw IllegalStateException("stale loadAll failure")
                    }
                    return Summary(
                        selection = selection,
                        totalDays = 1,
                        recordedDays = 1,
                        hasAnyRecord = true,
                        totalScreenUnlockMin = 120,
                        averageScreenUnlockMin = 120,
                        averageUnlocks = 10,
                        longestSessionMin = 30
                    )
                }
                override suspend fun dailyTrend(selection: DateSelection) = emptyList<DailyPoint>()
                override suspend fun appRanking(selection: DateSelection, limit: Int): List<AppUsage> =
                    listOf(AppUsage(weekSel.endDate, "com.fresh.period", "最新周期排行", 240, 8, AppCategory.TOOLS))
                override suspend fun hourlyDistribution(selection: DateSelection) = emptyList<HourBucket>()
                override suspend fun monthLevels(yearMonth: YearMonth) = emptyList<CalendarLevel>()
                override suspend fun yearLevels(anchor: LocalDate, weeks: Int, lowThresholdMin: Int) = emptyList<CalendarLevel>()
                override suspend fun streak(anchor: LocalDate) = StreakInfo(1, 1, today)
                override suspend fun extremes(selection: DateSelection, lowThresholdMin: Int) = ExtremesInfo(today, 120, today, 120, 0)
                override suspend fun metricDetail(metric: MetricKind, selection: DateSelection): MetricDetail =
                    MetricDetail(
                        metric = metric,
                        selection = selection,
                        hasEventSource = true,
                        total = if (metric == MetricKind.UNLOCK) 88 else 66,
                        dailyAverage = null,
                        notification = null,
                        points = emptyList(),
                        appRanking = emptyList(),
                        peakHour = null,
                        hourlyAverage = null,
                        busiestDate = null
                    )
                override suspend fun pullLatest() = PullResult(true, "ok")
            }

            val vm = AppViewModel(repository = fakeRepo, todayProvider = { today })
            testScheduler.runCurrent()

            val periodSummary = PeriodSummary(
                type = PeriodType.WEEK,
                range = PeriodRange(PeriodType.WEEK, weekSel.start, weekSel.end, weekSel.end),
                summary = Summary(weekSel, 7, 7, true, 700, 100, 10, 40),
                previous = null,
                compare = UsageCalculator.CompareInfo("暂无上一周期数据", null),
                trend = emptyList(),
                monthTrend = emptyList(),
                extremes = ExtremesInfo(null, 0, null, 0, 0),
                topApps = emptyList(),
                appTotalMinutes = 0,
                periods = listOf(0, 0, 0, 0),
                nightPercent = 0,
                insights = emptyList(),
                insufficient = false,
                title = "上周",
                subtitle = ""
            )
            vm.openRankingFor(periodSummary)
            testScheduler.runCurrent()
            vm.openUnlockDetail()
            testScheduler.runCurrent()
            vm.openNotificationDetail()
            testScheduler.runCurrent()

            staleLoadAllGate.complete(Unit)
            advanceUntilIdle()

            assertEquals("stale loadAll failure", vm.todayState.value.error)
            assertNull("旧 loadAll 异常不得污染新排行 error", vm.rankingState.value.error)
            assertEquals("com.fresh.period", vm.rankingState.value.data?.apps?.single()?.pkg)
            assertNull("旧 loadAll 异常不得污染新解锁详情 error", vm.unlockDetail.value.error)
            assertEquals(88, vm.unlockDetail.value.data?.total)
            assertNull("旧 loadAll 异常不得污染新通知详情 error", vm.notificationDetail.value.error)
            assertEquals(66, vm.notificationDetail.value.data?.total)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M-P2-EMPTY 慢速loadAll命中NO_DATA绝不得通过setAllEmpty清空已成功的局部刷新状态`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val today = LocalDate.of(2026, 12, 7)
            val staleHasDataGate = CompletableDeferred<Boolean>()
            var hasDataCalls = 0

            val fakeRepo = object : UsageRepository {
                override suspend fun hasAnyData(): Boolean {
                    hasDataCalls++
                    return if (hasDataCalls == 1) staleHasDataGate.await() else true
                }
                override suspend fun hasDataIn(selection: DateSelection) = true
                override suspend fun summary(selection: DateSelection) = Summary(
                    selection = selection,
                    totalDays = 1,
                    recordedDays = 1,
                    hasAnyRecord = true,
                    totalScreenUnlockMin = 90,
                    averageScreenUnlockMin = 90,
                    averageUnlocks = 5,
                    longestSessionMin = 25
                )
                override suspend fun dailyTrend(selection: DateSelection) = emptyList<DailyPoint>()
                override suspend fun appRanking(selection: DateSelection, limit: Int) =
                    listOf(AppUsage(today, "com.keep.alive", "保留应用", 90, 3, AppCategory.SOCIAL))
                override suspend fun hourlyDistribution(selection: DateSelection) = emptyList<HourBucket>()
                override suspend fun monthLevels(yearMonth: YearMonth) = emptyList<CalendarLevel>()
                override suspend fun yearLevels(anchor: LocalDate, weeks: Int, lowThresholdMin: Int) = emptyList<CalendarLevel>()
                override suspend fun streak(anchor: LocalDate) = StreakInfo(1, 1, today)
                override suspend fun extremes(selection: DateSelection, lowThresholdMin: Int) = ExtremesInfo(today, 90, today, 90, 0)
                override suspend fun metricDetail(metric: MetricKind, selection: DateSelection) =
                    MetricDetail(
                        metric = metric,
                        selection = selection,
                        hasEventSource = true,
                        total = if (metric == MetricKind.UNLOCK) 42 else 77,
                        dailyAverage = null,
                        notification = null,
                        points = emptyList(),
                        appRanking = emptyList(),
                        peakHour = null,
                        hourlyAverage = null,
                        busiestDate = null
                    )
                override suspend fun pullLatest() = PullResult(true, "ok")
            }

            val vm = AppViewModel(repository = fakeRepo, todayProvider = { today })
            testScheduler.runCurrent()

            vm.openRanking()
            testScheduler.runCurrent()
            vm.openUnlockDetail()
            testScheduler.runCurrent()
            vm.openNotificationDetail()
            testScheduler.runCurrent()

            staleHasDataGate.complete(false)
            advanceUntilIdle()

            assertNull(vm.todayState.value.data)
            assertEquals("com.keep.alive", vm.rankingState.value.data?.apps?.single()?.pkg)
            assertEquals(42, vm.unlockDetail.value.data?.total)
            assertEquals(77, vm.notificationDetail.value.data?.total)
        } finally {
            Dispatchers.resetMain()
        }
    }

    companion object {
        private const val SELF_SIGNED_LOCALHOST_P12_B64 =
            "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"
    }
}
