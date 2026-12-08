package com.screentrace.app.data.parse

import com.screentrace.app.contract.NotificationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * §7-5 / §7-17 解析器 golden fixtures（自建、可独立重复执行）：
 * M:SS 两段式、毫秒/秒两级去重、跨零点、数字事件类型、锁屏扣减、未闭合亮屏、
 * 小时合计一致性；CR-01 增补：同秒多条通知不丢失、双源合并不重复计数、
 * 解锁事件毫秒逐条。原始切片 sample-*.txt 只读引用做格式回归（不得修改）。
 */
class UsageDumpParserTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val day1: LocalDate = LocalDate.of(2026, 11, 3)

    /** 本地时间 → 毫秒（与解析器同 zone，测试与实现时区无关）。 */
    private fun ms(date: LocalDate, hour: Int, minute: Int = 0, second: Int = 0): Long =
        date.atTime(hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private fun ev(
        ms: Long,
        type: String,
        pkg: String = "android",
        channel: String? = null,
        instanceId: String? = null
    ): String =
        "      time=$ms type=$type package=$pkg" +
            (channel?.let { " channelId=$it" } ?: "") +
            (instanceId?.let { " instanceId=$it" } ?: "") + " flags=0x0"

    private fun humanEv(
        ms: Long,
        type: String,
        pkg: String = "android",
        instanceId: String? = null
    ): String =
        "    time=\"" + java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .format(java.time.Instant.ofEpochMilli(ms).atZone(zone)) +
            "\" type=$type package=$pkg" +
            (instanceId?.let { " instanceId=$it" } ?: "") + " flags=0x0"

    private fun checkin(intervalLines: List<String>, events: List<String>, pkgs: List<String> = emptyList()): String =
        (intervalLines + events + pkgs).joinToString("\n")

    private fun parseOf(checkin: String, human: String = "", today: LocalDate? = null) =
        UsageDumpParser.parse(checkin, human, zone, today)

    // ---- §7-5：M:SS 两段式（分:秒）与三段式 ----

    @Test
    fun mSsDurationParsesAsMinutesSeconds() {
        val human = """
            In-memory daily stats
                package=com.foo totalTimeUsed="54:01" lastTimeUsed="1970-01-01 08:00:00" appLaunchCount=3
                package=com.bar totalTimeUsed="1:02:03" lastTimeUsed="1970-01-01 08:00:00" appLaunchCount=1
            In-memory weekly stats
        """.trimIndent()
        val result = parseOf("", human)
        val foo = result.appUsage.first { it.pkg == "com.foo" }
        val bar = result.appUsage.first { it.pkg == "com.bar" }
        assertEquals(3241_000L, foo.totalMs) // 54:01 = 54 分 1 秒
        assertEquals(3723_000L, bar.totalMs) // 1:02:03 = 时:分:秒
        assertEquals(3, foo.launches)
    }

    // ---- §7-5：跨零点切分 ----

    @Test
    fun crossMidnightSplitsByNaturalDay() {
        val events = listOf(
            ev(ms(day1, 23, 30), "SCREEN_INTERACTIVE"),
            ev(ms(day1.plusDays(1), 0, 30), "SCREEN_NON_INTERACTIVE")
        )
        val result = parseOf(checkin(emptyList(), events))
        assertEquals(30, result.days.getValue(day1).screenUnlockMin)
        assertEquals(30, result.days.getValue(day1.plusDays(1)).screenUnlockMin)
    }

    // ---- §7-5：锁屏扣减（sub_kg）与未闭合亮屏截断 ----

    @Test
    fun subKgDeductsKeyguardOverlap() {
        val events = listOf(
            ev(ms(day1, 9, 0), "SCREEN_INTERACTIVE"),
            ev(ms(day1, 9, 20), "KEYGUARD_SHOWN"),
            ev(ms(day1, 9, 40), "KEYGUARD_HIDDEN"),
            ev(ms(day1, 10, 0), "SCREEN_NON_INTERACTIVE")
        )
        val result = parseOf(checkin(emptyList(), events))
        val day = result.days.getValue(day1)
        assertEquals(60, day.screenMin)
        assertEquals(40, day.screenUnlockMin) // 60 - 20 锁屏
        assertEquals(1, day.unlocks)
    }

    @Test
    fun unclosedScreenIntervalTruncatedToLastEvent() {
        val events = listOf(
            ev(ms(day1, 22, 0), "SCREEN_INTERACTIVE"),
            ev(ms(day1, 23, 0), "KEYGUARD_HIDDEN") // 末事件，亮屏未闭合
        )
        val result = parseOf(checkin(emptyList(), events))
        assertTrue("R11 E3：未闭合亮屏不得伪造 screenSessions", result.screenSessions.isEmpty())
        assertEquals(0, result.days.getValue(day1).screenUnlockMin)
        assertEquals(1, result.days.getValue(day1).unlocks)
        assertTrue(day1 in result.truncatedScreenDates)
        val anchor = result.screenEvidence.single()
        assertEquals("ANCHOR", anchor.evidenceType)
        assertEquals("ANCHOR_ONLY", anchor.quality)
        assertEquals(ms(day1, 22, 0), anchor.startMs)
        assertEquals(null, anchor.endMs)
    }

    @Test
    fun onToOnOrphanRecordsAnchorOnlyWithoutBridgingToLaterOff() {
        val events = listOf(
            ev(ms(day1, 8, 0), "SCREEN_INTERACTIVE"),  // 缺 OFF 的孤儿 ON
            ev(ms(day1, 12, 0), "SCREEN_INTERACTIVE"), // 4 小时后新的正常 ON->OFF
            ev(ms(day1, 12, 30), "SCREEN_NON_INTERACTIVE")
        )
        val result = parseOf(checkin(emptyList(), events))
        assertEquals("只应统计 12:00-12:30 = 30m，绝不把 08:00 孤儿连到 12:30", 30, result.days.getValue(day1).screenMin)
        val anchor = result.screenEvidence.single()
        assertEquals("ANCHOR_ONLY", anchor.quality)
        assertEquals(ms(day1, 8, 0), anchor.startMs)
        assertEquals(null, anchor.endMs)
    }

    @Test
    fun crossChannelUnclosedScreenDoesNotBridgeAcrossChannels() {
        val checkinText = checkin(emptyList(), listOf(ev(ms(day1, 8, 0), "SCREEN_INTERACTIVE")))
        val humanText = listOf(
            humanEv(ms(day1, 12, 0), "SCREEN_NON_INTERACTIVE")
        ).joinToString("\n")
        val result = parseOf(checkinText, humanText)
        assertTrue("checkin 未闭合 ON 不得跨通道拼接到 human OFF", result.screenSessions.isEmpty())
        assertEquals(1, result.screenEvidence.count { it.quality == "ANCHOR_ONLY" && it.endMs == null })
    }

    // ---- §7-5：小时合计与同日 screen_unlock 一致（§6 红线口径）----

    @Test
    fun hourMatrixUsesUnlockBucketsAndSumsToDayTotal() {
        val events = listOf(
            ev(ms(day1, 9, 0), "SCREEN_INTERACTIVE"),
            ev(ms(day1, 9, 20), "KEYGUARD_SHOWN"),
            ev(ms(day1, 9, 40), "KEYGUARD_HIDDEN"),
            ev(ms(day1, 10, 30), "SCREEN_NON_INTERACTIVE")
        )
        val result = parseOf(checkin(emptyList(), events))
        val buckets = result.hourMinutes.getValue(day1)
        assertEquals(40, buckets[9]) // 9:00–9:20 + 9:40–10:00（扣锁屏 20 分钟）
        assertEquals(30, buckets[10])
        assertEquals(70, buckets.sum())
        assertEquals(70, result.days.getValue(day1).screenUnlockMin) // 取整误差内一致
    }

    // ---- §7-5：数字事件类型归一化 ----

    @Test
    fun numericEventTypesNormalize() {
        val events = listOf(
            ev(ms(day1, 8, 0), "15"), // SCREEN_INTERACTIVE
            ev(ms(day1, 8, 30), "16"), // SCREEN_NON_INTERACTIVE
            ev(ms(day1, 8, 10), "18") // KEYGUARD_HIDDEN
        )
        val result = parseOf(checkin(emptyList(), events))
        assertEquals(30, result.days.getValue(day1).screenUnlockMin)
        assertEquals(1, result.days.getValue(day1).unlocks)
        assertEquals(1, result.unlockEvents.size)
    }

    // ---- §7-17：计数层毫秒保留——同秒多条通知不丢失 ----

    @Test
    fun sameSecondNotificationsNotLost() {
        val base = ms(day1, 11, 0, 0)
        val events = listOf(
            ev(base + 100, "NOTIFICATION_INTERRUPTION", "com.a", "ch1"),
            ev(base + 300, "NOTIFICATION_INTERRUPTION", "com.a", "ch1"),
            ev(base + 500, "NOTIFICATION_SEEN", "com.a", "ch1")
        )
        val result = parseOf(checkin(emptyList(), events))
        assertEquals(3, result.notificationEvents.size) // 秒级 set 去重会吞掉 2 条
        assertEquals(2, result.notificationEvents.count { it.type == NotificationType.INTERRUPTION })
        assertEquals(1, result.notificationEvents.count { it.type == NotificationType.SEEN })
        assertEquals("ch1", result.notificationEvents.first().channelId)
        assertEquals(base + 300, result.notificationEvents[1].occurredAtMs) // 毫秒逐条保真
    }

    // ---- §7-17：双源合并取较大条数（多重集合，不重复计数）----

    @Test
    fun dualSourceMergeTakesLargerSide() {
        val base = ms(day1, 12, 0, 0)
        val checkinEvents = listOf(
            ev(base + 100, "NOTIFICATION_INTERRUPTION", "com.a"),
            ev(base + 200, "NOTIFICATION_INTERRUPTION", "com.a"),
            ev(base + 300, "NOTIFICATION_INTERRUPTION", "com.a")
        )
        val humanEvents = listOf(humanEv(base, "NOTIFICATION_INTERRUPTION", "com.a"))
        // checkin 3 条 vs human 1 条 → 取 3（不加和为 4）
        val result = parseOf(checkin(emptyList(), checkinEvents), humanEvents.joinToString("\n"))
        assertEquals(3, result.notificationEvents.size)

        // 反向：checkin 1 条 vs human 3 条 → 取 3
        val result2 = parseOf(
            checkin(emptyList(), listOf(ev(base + 100, "NOTIFICATION_INTERRUPTION", "com.a"))),
            listOf(
                humanEv(base, "NOTIFICATION_INTERRUPTION", "com.a"),
                humanEv(base, "NOTIFICATION_INTERRUPTION", "com.a"),
                humanEv(base, "NOTIFICATION_SEEN", "com.a")
            ).joinToString("\n")
        )
        // 同秒同 type 的两条 human 同 key 组：该组条数 2 vs checkin 1 → 2；SEEN 组 1 条独立
        assertEquals(3, result2.notificationEvents.size)
    }

    // ---- §7-17：解锁事件毫秒逐条 + 最长连续口径 ----

    @Test
    fun unlockEventsCarryMillisecondsAndLongestSession() {
        val base = ms(day1, 7, 0, 0)
        val events = listOf(
            ev(base + 111, "KEYGUARD_HIDDEN"),
            ev(base + 222, "KEYGUARD_HIDDEN"),
            ev(ms(day1, 7, 0), "SCREEN_INTERACTIVE"),
            ev(ms(day1, 7, 30), "SCREEN_NON_INTERACTIVE"),
            ev(ms(day1, 8, 0), "SCREEN_INTERACTIVE"),
            ev(ms(day1, 8, 10), "SCREEN_NON_INTERACTIVE")
        )
        val result = parseOf(checkin(emptyList(), events))
        assertEquals(listOf(base + 111, base + 222), result.unlockEvents.map { it.occurredAtMs })
        assertEquals(2, result.days.getValue(day1).unlocks)
        assertEquals(30, result.days.getValue(day1).longestSessionMin) // 单区间 sub_kg 最大值
    }

    // ---- CR-02：区间全账户保留（不再 >50 包过滤），0 时长滤除 ----

    @Test
    fun allIntervalsAggregateWithZeroFiltered() {
        val begin = ms(day1, 0, 0)
        val end = ms(day1, 23, 59)
        val pkgs = (1..60).joinToString("\n") { i ->
            "      package=com.pkg$i totalTimeUsed=60000 lastTimeUsed=$begin appLaunchCount=1"
        }
        val text = """
            beginTime=$begin endTime=$end
                package=com.small totalTimeUsed=60000 lastTimeUsed=$begin appLaunchCount=1
                package=com.zero totalTimeUsed=0 lastTimeUsed=$begin appLaunchCount=0
            beginTime=$begin endTime=$end
            $pkgs
        """.trimIndent()
        val result = parseOf(text)
        assertTrue(result.appUsage.none { it.pkg == "com.zero" }) // 0 时长滤除
        assertTrue(result.appUsage.any { it.pkg == "com.small" }) // CR-02：小账户也收
        assertEquals(60, result.appUsage.count { it.pkg.startsWith("com.pkg") })
        assertEquals(day1, result.appUsage.first().date) // 归属日 = end-60s 所在自然日
    }

    // ---- 原始切片只读格式回归（§7-5：sample-*.txt 不修改、可重复执行）----

    @Test
    fun sampleSlicesParseWithoutError() {
        val checkinFile = File("../reference/sample-checkin.txt")
        val humanFile = File("../reference/sample-human.txt")
        assertTrue("sample-checkin.txt 缺失", checkinFile.exists())
        assertTrue("sample-human.txt 缺失", humanFile.exists())
        val result = parseOf(checkinFile.readText(), humanFile.readText())
        assertTrue("样本应解析出日指标", result.days.isNotEmpty())
        assertTrue("样本应解析出通知事件", result.notificationEvents.isNotEmpty())
    }

    // ---- 返修 P0-1（CR-02）：系统镜像事件跨账户收敛 ----

    @Test
    fun systemMirrorEventsConvergeAcrossUsers() {
        val base = ms(day1, 8, 0, 0)
        // 三账户各广播一条 KEYGUARD_HIDDEN（±100ms）→ 同一物理事件，收敛为 1
        val text = listOf(
            "user=0",
            ev(base, "KEYGUARD_HIDDEN"),
            "user=666",
            ev(base + 100, "KEYGUARD_HIDDEN"),
            "user=999",
            ev(base + 200, "KEYGUARD_HIDDEN")
        ).joinToString("\n")
        val result = parseOf(text)
        assertEquals(1, result.days.getValue(day1).unlocks) // 未收敛时为 3
        assertEquals(1, result.unlockEvents.size)
    }

    @Test
    fun appEventsAcrossUsersAreNeverConverged() {
        val base = ms(day1, 9, 0, 0)
        // 同秒同 pkg 的通知来自三个账户：应用级事件独立，全收（CR-01 红线）
        val text = listOf(
            "user=0",
            ev(base + 10, "NOTIFICATION_INTERRUPTION", "com.a"),
            "user=666",
            ev(base + 20, "NOTIFICATION_INTERRUPTION", "com.a"),
            "user=999",
            ev(base + 30, "NOTIFICATION_SEEN", "com.a")
        ).joinToString("\n")
        val result = parseOf(text)
        assertEquals(3, result.notificationEvents.size)
    }

    // ---- 返修 P0-2：最长连续逐日切片，不跨零点复制整段 ----

    @Test
    fun longestSessionSlicesByNaturalDay() {
        // 23:00 – 02:00 跨零点亮屏：day1 最长 60（切片），day2 120；不得都记 180
        val events = listOf(
            ev(ms(day1, 23, 0), "SCREEN_INTERACTIVE"),
            ev(ms(day1.plusDays(1), 2, 0), "SCREEN_NON_INTERACTIVE")
        )
        val result = parseOf(checkin(emptyList(), events))
        assertEquals(60, result.days.getValue(day1).longestSessionMin)
        assertEquals(120, result.days.getValue(day1.plusDays(1)).longestSessionMin)
    }

    // ---- 返修 P1-5/P1-6：In-memory 跨账户归属、与区间取大、滤 0、一行一日一包 ----

    @Test
    fun inMemoryMergesAcrossUsersPerPkg() {
        val human = """
            user=0
            In-memory daily stats
                package=com.tencent.mm totalTimeUsed="10:00" lastTimeUsed="1970-01-01 08:00:00" appLaunchCount=2
                package=com.zero totalTimeUsed="00:00" lastTimeUsed="1970-01-01 08:00:00" appLaunchCount=0
            In-memory weekly stats
            user=999
            In-memory daily stats
                package=com.tencent.mm totalTimeUsed="05:00" lastTimeUsed="1970-01-01 08:00:00" appLaunchCount=1
            In-memory weekly stats
        """.trimIndent()
        val result = parseOf("", human, today = day1)
        val mm = result.appUsage.single { it.pkg == "com.tencent.mm" }
        assertEquals(15 * 60_000L, mm.totalMs) // 跨账户求和（分身微信 + 主微信 = 一行）
        assertEquals(3, mm.launches)
        assertTrue(result.appUsage.none { it.pkg == "com.zero" }) // 0 时长行滤除
    }

    @Test
    fun inMemoryTakesLargerInsteadOfAddingToIntervals() {
        // 同 (date,pkg)：区间 10min + In-memory 5min → 取 10（补采不叠加）
        val begin = ms(day1, 0, 0)
        val end = ms(day1, 23, 59)
        val checkinText = """
            beginTime=$begin endTime=$end
                package=com.foo totalTimeUsed=600000 lastTimeUsed=$begin appLaunchCount=1
        """.trimIndent()
        val human = """
            user=0
            In-memory daily stats
                package=com.foo totalTimeUsed="05:00" lastTimeUsed="1970-01-01 08:00:00" appLaunchCount=1
            In-memory weekly stats
        """.trimIndent()
        val result = parseOf(checkinText, human, today = day1)
        val foo = result.appUsage.single { it.pkg == "com.foo" }
        assertEquals(600_000L, foo.totalMs) // 10min（取大），不是 15min
    }

    // ---- In-memory 跨天分摊（真机 23.7 小时窗口，批次 6e）----

    /**
     * 真机（小米 Android 16）的 `In-memory daily stats` 窗口常跨两天且约 23.7 小时。
     * 不分摊的后果：累计全压到后一天 → 单日应用合计超过当日屏幕时长 →
     * 入库自洽性校验整日丢弃 → 「屏幕时长有数、应用排行空白」。
     */
    private fun crossDayPlain(): String {
        val d10 = LocalDate.of(2026, 11, 10)
        val d11 = LocalDate.of(2026, 11, 11)
        return listOf(
            "user=0 ",
            "  Last 24 hour events (timeRange=\"2026/11/10 12:00 – 2026/11/11 02:00\" )",
            // 明屏 12:00–18:00（360 分钟）
            humanEv(ms(d10, 12), "SCREEN_INTERACTIVE"),
            humanEv(ms(d10, 18), "SCREEN_NON_INTERACTIVE"),
            // 明屏 20:00–次日 02:00（跨零点：11-10 得 240、11-11 得 120）
            humanEv(ms(d10, 20), "SCREEN_INTERACTIVE"),
            humanEv(ms(d11, 2), "SCREEN_NON_INTERACTIVE"),
            "  In-memory daily stats",
            "  timeRange=\"2026/11/10 12:00 – 2026/11/11 02:00\" ",
            "    packages",
            // 三段式才是 时:分:秒；两段式 "12:00" 是 分:秒（= 12 分钟），§2.2 坑 1
            "      package=com.foo totalTimeUsed=\"12:00:00\" lastTimeUsed=\"2026-11-11 02:00:00\" appLaunchCount=4",
            "    event aggregations",
            "      screen-interactive: 1x for \"00:00\" (now running, started at )"
        ).joinToString("\n")
    }

    @Test
    fun inMemorySplitsAcrossDaysByScreenTime() {
        val result = parseOf("", crossDayPlain())
        val byDate = result.appUsage.associate { it.date to it.totalMs / 60_000 }

        // 屏幕权重：11-10 = 360 + 240 = 600，11-11 = 120；包累计 720 分钟
        assertEquals("11-10 应分到 600 分钟", 600L, byDate[LocalDate.of(2026, 11, 10)])
        assertEquals("11-11 应分到 120 分钟", 120L, byDate[LocalDate.of(2026, 11, 11)])
        // 分摊是守恒的：两日之和必须等于原始累计，不能凭空多出或少掉
        assertEquals(
            "分摊前后总量必须一致",
            720L,
            result.appUsage.sumOf { it.totalMs } / 60_000
        )
    }

    @Test
    fun inMemoryStaysOnTodayWhenExplicitlyRequested() {
        // 显式传 today 表示「只关心这一天」，保留旧口径（批 6b 的今日语义）
        val d11 = LocalDate.of(2026, 11, 11)
        val result = parseOf("", crossDayPlain(), today = d11)
        val rows = result.appUsage.filter { it.pkg == "com.foo" }
        assertEquals("全归当天，不应再分摊出 11-10 的行", 1, rows.size)
        assertEquals(d11, rows.single().date)
        assertEquals(720L, rows.single().totalMs / 60_000)
    }

    @Test
    fun inMemoryPackageWithoutLaunchCountIsStillCounted() {
        // 真机主空间的 In-memory 段：223 个包行里只有 132 行带 appLaunchCount
        // （系统在值为 0 时省略该字段）。把 appLaunchCount 写进主正则会把 91 个包
        // 连同真实时长一起丢掉——表现为排行页只剩几个应用。
        val human = """
            user=0 
            In-memory daily stats
            timeRange="2026-11-11 00:00 – 2026-11-11 08:00" 
                packages
                  package=com.no.launch totalTimeUsed="01:00:00" lastTimeUsed="2026-11-11 08:00:00" totalTimeVisible="01:00:00"
            In-memory weekly stats
        """.trimIndent()
        val result = parseOf("", human)
        val row = result.appUsage.single { it.pkg == "com.no.launch" }
        assertEquals("缺 appLaunchCount 也必须保留时长", 60L, row.totalMs / 60_000)
        assertEquals("缺字段按 0 计，不当成拿不到", 0, row.launches)
    }

    // ---- bug 13：应用时长与屏幕时长必须同源 ----

    /**
     * 没有 In-memory 包行、也没有 checkin `packages:` 段时，应用时长也必须算得出来。
     *
     * 真机现象（小米 Android 16 / HyperOS 3）：圆环 9:42，应用构成只有 28 分钟。
     * 原因是应用时长只依赖 In-memory 的 `totalTimeUsed`（该 ROM 上窗口只剩 37 分钟），
     * 而屏幕时长走事件流覆盖全天——两个窗口不同，数字天生对不上。
     *
     * 这条钉住修法：只用 ACTIVITY_RESUMED/PAUSED 配对也要能算出时长，
     * 且量级与屏幕时长一致。
     */
    @Test
    fun appDurationComesFromEventStreamWhenNoPackageRows() {
        val human = listOf(
            humanEv(ms(day1, 9), "SCREEN_INTERACTIVE"),
            humanEv(ms(day1, 9), "ACTIVITY_RESUMED", "com.foo"),
            humanEv(ms(day1, 10), "ACTIVITY_RESUMED", "com.bar"),
            humanEv(ms(day1, 11), "SCREEN_NON_INTERACTIVE"),
            humanEv(ms(day1, 11), "ACTIVITY_PAUSED", "com.bar")
        ).joinToString("\n")

        val result = parseOf("", human)
        val foo = result.appUsage.first { it.pkg == "com.foo" }
        val bar = result.appUsage.first { it.pkg == "com.bar" }
        assertEquals("09:00–10:00 前台 1 小时", 60 * 60_000L, foo.totalMs)
        assertEquals("10:00–11:00 前台 1 小时", 60 * 60_000L, bar.totalMs)
        assertEquals("屏幕 09:00–11:00 共 2 小时", 120, result.days.getValue(day1).screenMin)
        // 应用合计不应超过屏幕时长（同源后自洽，入库校验不会被误杀）
        assertEquals(120, result.appUsage.filter { it.date == day1 }.sumOf { it.totalMs } / 60_000)
    }

    /**
     * 事件推导的时长必须按自然日切开：22:00 用到次日 02:00 要算成两天各 2 小时。
     * 不切的话单日会出现「4 小时」，与当天屏幕时长（2 小时）冲突并被入库校验丢弃。
     */
    /**
     * 真机反馈：米家 8h27 + 屏迹 4h36 + 桌面 28min = 13h31 > 屏幕 11h09。
     *
     * MIUI 的 `totalTimeUsed` 会把后台常驻、画中画、跨天累计都算进来（同一天块里出现过
     * 148h、914h 的荒谬值）。同一时刻只可能有一个应用在前台，所以「当天应用合计」必须
     * ≤ 屏幕时长；一旦撑破，说明该天 In-memory 整体不可信，整天退回事件流推导值。
     */
    @Test
    fun appTotalOverScreenFallsBackToEventStream() {
        val human = listOf(
            humanEv(ms(day1, 9), "SCREEN_INTERACTIVE"),
            humanEv(ms(day1, 9), "ACTIVITY_RESUMED", "com.foo"),
            humanEv(ms(day1, 9, 30), "ACTIVITY_PAUSED", "com.foo"),
            humanEv(ms(day1, 9, 30), "ACTIVITY_RESUMED", "com.bar"),
            humanEv(ms(day1, 9, 50), "ACTIVITY_PAUSED", "com.bar"),
            humanEv(ms(day1, 10), "SCREEN_NON_INTERACTIVE"),
            "  In-memory daily stats",
            "  timeRange=\"${day1.year}/${day1.monthValue}/${day1.dayOfMonth} 09:00 – " +
                "${day1.year}/${day1.monthValue}/${day1.dayOfMonth} 10:00\"",
            "    packages",
            // 各报 8 小时：合计 16h > 屏幕 1h×1.15，明显是后台/跨天累计
            "    package=com.foo totalTimeUsed=\"8:00:00\" lastTimeUsed=\"1970-01-01 08:00:00\" appLaunchCount=1",
            "    package=com.bar totalTimeUsed=\"8:00:00\" lastTimeUsed=\"1970-01-01 08:00:00\" appLaunchCount=1",
            "  In-memory weekly stats"
        ).joinToString("\n")

        val result = parseOf("", human)
        assertEquals("屏幕只有 1 小时", 60, result.days.getValue(day1).screenMin)
        val foo = result.appUsage.first { it.pkg == "com.foo" && it.date == day1 }
        val bar = result.appUsage.first { it.pkg == "com.bar" && it.date == day1 }
        // 关键：不是 In-memory 的 480 分钟，而是事件流配出来的前台时长
        assertEquals("退回事件流：09:00–09:30", 30 * 60_000L, foo.totalMs)
        assertEquals("退回事件流：09:30–09:50", 20 * 60_000L, bar.totalMs)
        assertTrue(
            "应用合计必须 ≤ 屏幕时长",
            result.appUsage.filter { it.date == day1 }.sumOf { it.totalMs } <= 60 * 60_000L
        )
    }

    @Test
    fun appTotalOverUnlockScreenFallsBackEvenWhenWithinTotalScreen() {
        val human = listOf(
            // 09:00 亮屏，09:20 才解锁，10:20 灭屏 → screenMin=80, screenUnlockMin=60
            humanEv(ms(day1, 9, 0), "SCREEN_INTERACTIVE"),
            humanEv(ms(day1, 9, 0), "KEYGUARD_SHOWN"),
            humanEv(ms(day1, 9, 20), "KEYGUARD_HIDDEN"),
            humanEv(ms(day1, 9, 20), "ACTIVITY_RESUMED", "com.foo"),
            humanEv(ms(day1, 10, 10), "ACTIVITY_PAUSED", "com.foo"),
            humanEv(ms(day1, 10, 20), "SCREEN_NON_INTERACTIVE"),
            "  In-memory daily stats",
            "  timeRange=\"${day1.year}/${day1.monthValue}/${day1.dayOfMonth} 09:00 – " +
                "${day1.year}/${day1.monthValue}/${day1.dayOfMonth} 10:20\"",
            "    packages",
            // In-memory 报 75 分钟：≤ 80×1.15(92min)，但 > 解锁亮屏 60×1.15(69min)，应退回事件流 50 分钟
            "    package=com.foo totalTimeUsed=\"1:15:00\" lastTimeUsed=\"1970-01-01 08:00:00\" appLaunchCount=1",
            "  In-memory weekly stats"
        ).joinToString("\n")

        val result = parseOf("", human)
        assertEquals(80, result.days.getValue(day1).screenMin)
        assertEquals(60, result.days.getValue(day1).screenUnlockMin)
        val foo = result.appUsage.first { it.pkg == "com.foo" && it.date == day1 }
        assertEquals("应按解锁亮屏做上限约束并退回事件流 50 分钟", 50 * 60_000L, foo.totalMs)
    }

    @Test
    fun appTotalWithinScreenKeepsLargerSource() {
        val human = listOf(
            humanEv(ms(day1, 9), "SCREEN_INTERACTIVE"),
            humanEv(ms(day1, 9), "ACTIVITY_RESUMED", "com.foo"),
            humanEv(ms(day1, 10), "ACTIVITY_PAUSED", "com.foo"),
            humanEv(ms(day1, 19), "SCREEN_NON_INTERACTIVE"),
            "  In-memory daily stats",
            "  timeRange=\"${day1.year}/${day1.monthValue}/${day1.dayOfMonth} 09:00 – " +
                "${day1.year}/${day1.monthValue}/${day1.dayOfMonth} 19:00\"",
            "    packages",
            "    package=com.foo totalTimeUsed=\"2:00:00\" lastTimeUsed=\"1970-01-01 08:00:00\" appLaunchCount=1",
            "  In-memory weekly stats"
        ).joinToString("\n")

        val result = parseOf("", human)
        assertEquals(600, result.days.getValue(day1).screenMin)
        // 屏幕 10 小时、应用合计 2 小时：没有撑破，保持「三源取大」（2h > 事件流 1h）
        val foo = result.appUsage.first { it.pkg == "com.foo" && it.date == day1 }
        assertEquals(120 * 60_000L, foo.totalMs)
    }

    /**
     * 显式 today 模式（批 6b「今日」语义）把整个窗口的 In-memory 都归到当天，
     * 与「当天屏幕时长」不是同一量纲——总量约束必须让路，否则今天会一片空白。
     */
    @Test
    fun explicitTodaySkipsAppTotalConstraint() {
        val d11 = LocalDate.of(2026, 11, 11)
        val result = parseOf("", crossDayPlain(), today = d11)
        assertTrue(
            "显式 today 不应被总量约束清空",
            result.appUsage.any { it.pkg == "com.foo" && it.date == d11 }
        )
    }

    /**
     * 真机反馈「米家 8h27 + 屏迹 4h36 + 桌面 28min = 13h31 却写 11h09」的另一半原因：
     * 屏幕时长只从 SCREEN 事件切分，而 MIUI 的事件缓冲是滚动窗口，早间时段已经过期。
     * 应用在前台时屏幕必然亮着，所以**应用前台区间是屏幕时长的下界**，必须并入。
     */
    @Test
    fun screenDurationIncludesAppForegroundSpans() {
        val human = listOf(
            // 早间 SCREEN 事件已滚出缓冲，仅存 07:00-09:00 闭合应用前台；09:00-10:00 闭合亮屏
            humanEv(ms(day1, 7), "ACTIVITY_RESUMED", "com.foo"),
            humanEv(ms(day1, 9), "ACTIVITY_PAUSED", "com.foo"),
            humanEv(ms(day1, 9), "SCREEN_INTERACTIVE"),
            humanEv(ms(day1, 9), "ACTIVITY_RESUMED", "com.bar"),
            humanEv(ms(day1, 10), "SCREEN_NON_INTERACTIVE"),
            humanEv(ms(day1, 10), "ACTIVITY_PAUSED", "com.bar")
        ).joinToString("\n")

        val result = parseOf("", human)
        // 早间闭合前台 07:00-09:00 (120m) + 闭合亮屏 09:00-10:00 (60m) = 180m
        assertEquals("屏幕时长以早间闭合应用前台为下界", 180, result.days.getValue(day1).screenMin)
        val appSum = result.appUsage.sumOf { it.totalMs } / 60_000
        assertEquals(180, appSum)
        assertTrue("应用合计不得超屏幕时长", appSum <= result.days.getValue(day1).screenMin)
    }

    @Test
    fun screenNonInteractiveTruncatesOpenForegroundApp() {
        val human = listOf(
            humanEv(ms(day1, 9), "SCREEN_INTERACTIVE"),
            humanEv(ms(day1, 9), "ACTIVITY_RESUMED", "com.foo"),
            humanEv(ms(day1, 9, 30), "ACTIVITY_RESUMED", "com.bar"),
            humanEv(ms(day1, 10), "SCREEN_NON_INTERACTIVE"),
            humanEv(ms(day1, 12), "ACTIVITY_PAUSED", "com.bar")
        ).joinToString("\n")

        val result = parseOf("", human)
        // 10:00 物理息屏必须强制收口 com.bar，息屏后的 10:00-12:00 绝不计入亮屏或应用时长
        assertEquals(60, result.days.getValue(day1).screenMin)
        assertEquals(60L, result.appUsage.sumOf { it.totalMs } / 60_000)
    }

    @Test
    fun livePullWithCurrentlyActiveClosesOpenSessionToCapturedAtAndMarksTruncated() {
        // 方案 2 正向：本机实时拉取（capturedAtMs != null）+ dump 明确输出 Currently Active:com.screentrace.app,
        // 10:56:45 RESUMED 一直停留在前台至 13:54:16 下拉刷新 -> 计入 177.5m (178m) 且强制标截断日（禁升 EXACT）
        val human = listOf(
            "user=0",
            humanEv(ms(day1, 10, 56, 45), "ACTIVITY_RESUMED", "com.screentrace.app"),
            "  Currently Active:com.screentrace.app, "
        ).joinToString("\n")
        val pulledAt = ms(day1, 13, 54, 16)
        val result = UsageDumpParser.parse("", human, zone, today = null, capturedAtMs = pulledAt)
        val app = result.appUsage.single { it.date == day1 && it.pkg == "com.screentrace.app" }
        assertEquals(pulledAt - ms(day1, 10, 56, 45), app.totalMs)
        assertEquals(178, result.days.getValue(day1).screenMin)
        assertTrue("实时封口日必须入 truncatedScreenDates 拦截 EXACT", day1 in result.truncatedScreenDates)

        // 门禁 1（无 capturedAtMs 离线解析）与 门禁 2（Currently Active 为其他包）与 门禁 3（超 6h 跨度）均绝不封口
        val offline = UsageDumpParser.parse("", human, zone, today = null, capturedAtMs = null)
        assertTrue("离线无 capturedAtMs 时绝不延伸尾部", offline.appUsage.isEmpty())

        val otherActive = listOf(
            "user=0",
            humanEv(ms(day1, 10, 56, 45), "ACTIVITY_RESUMED", "com.screentrace.app"),
            "  Currently Active:com.miui.home, "
        ).joinToString("\n")
        val mismatch = UsageDumpParser.parse("", otherActive, zone, today = null, capturedAtMs = pulledAt)
        assertTrue("Currently Active 不含 open.pkg 时绝不延伸尾部", mismatch.appUsage.isEmpty())

        val over6h = UsageDumpParser.parse("", human, zone, today = null, capturedAtMs = ms(day1, 18, 0, 0))
        assertTrue("跨度超过 6h 时绝不延伸尾部", over6h.appUsage.isEmpty())
    }

    @Test
    fun livePullAppTimeLimitsUserId0AfterUser999AttributesCurrentlyActiveToUser0() {
        // 多账户真机实态：user=0 块之后紧跟 user=999 块，App Time Limits 段位于两者之后并按 User  userId=0 归属；
        // 若不识别 User  userId=0，Currently Active 会错归 user=999，导致 user=0 的实时会话封口彻底失效。
        val human = listOf(
            "user=0",
            humanEv(ms(day1, 10, 56, 45), "ACTIVITY_RESUMED", "com.screentrace.app"),
            "user=999",
            humanEv(ms(day1, 8, 6, 25), "SCREEN_INTERACTIVE", "android"),
            "  App Time Limits",
            "   User  userId=0",
            " Currently Active:com.screentrace.app, ",
            "   User  userId=999",
            " Currently Active:"
        ).joinToString("\n")
        val pulledAt = ms(day1, 13, 54, 16)
        val result = UsageDumpParser.parse("", human, zone, today = null, capturedAtMs = pulledAt)
        val app = result.appUsage.single { it.date == day1 && it.pkg == "com.screentrace.app" }
        assertEquals(pulledAt - ms(day1, 10, 56, 45), app.totalMs)
        assertEquals(178, result.days.getValue(day1).screenMin)
        assertTrue(day1 in result.truncatedScreenDates)
    }

    @Test
    fun trailingUnclosedForegroundDoesNotExtendToEndMs() {
        val human = listOf(
            humanEv(ms(day1, 9), "ACTIVITY_RESUMED", "com.foo"),
            humanEv(ms(day1, 11), "NOTIFICATION_INTERRUPTION", "com.other")
        ).joinToString("\n")

        val result = parseOf("", human)
        assertTrue("尾部未闭合 ACTIVITY_RESUMED 绝不得延展到后续事件", result.screenSessions.isEmpty())
        assertTrue(result.appUsage.isEmpty())
        assertEquals(0, result.days[day1]?.screenMin ?: 0)
        assertEquals(1, result.days[day1]?.launches)
    }

    @Test
    fun unclosedKeyguardDoesNotDeductScreenUnlockMin() {
        // P2-1：09:00 亮屏 -> 09:20 KEYGUARD_SHOWN（缺 KEYGUARD_HIDDEN）-> 10:00 息屏 -> 11:00 通知
        // 未闭合锁屏绝不能延伸到 11:00 并从 09:00-10:00 亮屏中扣除 40m，只落 KEYGUARD ANCHOR_ONLY 诊断证据
        val events = listOf(
            ev(ms(day1, 9, 0), "SCREEN_INTERACTIVE"),
            ev(ms(day1, 9, 20), "KEYGUARD_SHOWN"),
            ev(ms(day1, 10, 0), "SCREEN_NON_INTERACTIVE"),
            ev(ms(day1, 11, 0), "NOTIFICATION_INTERRUPTION", "com.other")
        )
        val result = parseOf(checkin(emptyList(), events))
        assertEquals(60, result.days.getValue(day1).screenMin)
        assertEquals("未闭合 KEYGUARD 不得错误扣减 screenUnlockMin", 60, result.days.getValue(day1).screenUnlockMin)
        assertEquals(60, result.hourMinutes.getValue(day1)[9])
        assertTrue("未闭合 KEYGUARD 不得进入 keyguardSessions", result.keyguardSessions.isEmpty())
        val kgAnchor = result.screenEvidence.single { it.kind == "KEYGUARD" }
        assertEquals("ANCHOR", kgAnchor.evidenceType)
        assertEquals("ANCHOR_ONLY", kgAnchor.quality)
        assertEquals(ms(day1, 9, 20), kgAnchor.startMs)
        assertTrue(kgAnchor.endMs == null)
    }

    @Test
    fun dualChannelForegroundUnionsDisjointAndOverlappingIntervals() {
        // P2-2：双通道同包同日——非重叠合并相加、部分重叠取并集、完全重叠去重不双计
        val checkinText = checkin(
            emptyList(),
            listOf(
                ev(ms(day1, 8, 0), "ACTIVITY_RESUMED", "com.disjoint"),
                ev(ms(day1, 8, 30), "ACTIVITY_PAUSED", "com.disjoint"),
                ev(ms(day1, 12, 0), "ACTIVITY_RESUMED", "com.overlap"),
                ev(ms(day1, 12, 30), "ACTIVITY_PAUSED", "com.overlap"),
                ev(ms(day1, 14, 0), "ACTIVITY_RESUMED", "com.same"),
                ev(ms(day1, 14, 30), "ACTIVITY_PAUSED", "com.same")
            )
        )
        val humanText = listOf(
            humanEv(ms(day1, 10, 0), "ACTIVITY_RESUMED", "com.disjoint"),
            humanEv(ms(day1, 10, 40), "ACTIVITY_PAUSED", "com.disjoint"),
            humanEv(ms(day1, 12, 20), "ACTIVITY_RESUMED", "com.overlap"),
            humanEv(ms(day1, 13, 0), "ACTIVITY_PAUSED", "com.overlap"),
            humanEv(ms(day1, 14, 0), "ACTIVITY_RESUMED", "com.same"),
            humanEv(ms(day1, 14, 30), "ACTIVITY_PAUSED", "com.same")
        ).joinToString("\n")

        val result = parseOf(checkinText, humanText)
        fun pkgMs(pkg: String) = result.appUsage.single { it.date == day1 && it.pkg == pkg }.totalMs
        assertEquals("非重叠 30m + 40m 必须并集得 70m 而非 MAX 40m", 70 * 60_000L, pkgMs("com.disjoint"))
        assertEquals("部分重叠 12:00-12:30 ∪ 12:20-13:00 = 60m", 60 * 60_000L, pkgMs("com.overlap"))
        assertEquals("完全重叠 14:00-14:30 去重保持 30m", 30 * 60_000L, pkgMs("com.same"))
    }

    @Test
    fun futurePausedOutsideHandoffWindowDoesNotRetroactivelyConfirmOldApp() {
        // P2-3：无 E1 亮屏区间兜底时，旧应用 RESUMED -> 新应用 RESUMED -> 5 分钟后旧应用 PAUSED
        // 超出 2s 手势交接窗口的未来 PAUSED 绝不得反向确认旧区间 09:00-09:30
        val human = listOf(
            humanEv(ms(day1, 9, 0), "ACTIVITY_RESUMED", "com.old"),
            humanEv(ms(day1, 9, 30), "ACTIVITY_RESUMED", "com.new"),
            humanEv(ms(day1, 9, 35), "ACTIVITY_PAUSED", "com.old"),
            humanEv(ms(day1, 9, 40), "ACTIVITY_PAUSED", "com.new")
        ).joinToString("\n")

        val result = parseOf("", human)
        assertTrue("超出交接窗口的未来 PAUSED 不得反向确认 com.old 旧区间", result.appUsage.none { it.pkg == "com.old" })
        assertEquals(10 * 60_000L, result.appUsage.single { it.pkg == "com.new" }.totalMs)
        assertEquals(10, result.days.getValue(day1).screenMin)
    }

    @Test
    fun handoffPauseWindowBoundary2000msAcceptedAnd2001msRejected() {
        // GPT 31bf6b9 边界测试：恰好 2000ms 内到达的无 instanceId 延迟 PAUSED 允许闭合，2001ms 必须拒绝
        val t0 = ms(day1, 9, 0)
        val tSwitch = ms(day1, 9, 20)
        val exact2000 = listOf(
            ev(t0, "ACTIVITY_RESUMED", "com.old"),
            ev(tSwitch, "ACTIVITY_RESUMED", "com.new"),
            ev(tSwitch + 2_000L, "ACTIVITY_PAUSED", "com.old"),
            ev(ms(day1, 9, 30), "ACTIVITY_PAUSED", "com.new")
        )
        val res2000 = parseOf(checkin(emptyList(), exact2000))
        assertEquals(
            "恰好 2000ms 交接窗口内应确认 com.old 20 分钟",
            20 * 60_000L,
            res2000.appUsage.single { it.pkg == "com.old" }.totalMs
        )

        val over2001 = listOf(
            ev(t0, "ACTIVITY_RESUMED", "com.old"),
            ev(tSwitch, "ACTIVITY_RESUMED", "com.new"),
            ev(tSwitch + 2_001L, "ACTIVITY_PAUSED", "com.old"),
            ev(ms(day1, 9, 30), "ACTIVITY_PAUSED", "com.new")
        )
        val res2001 = parseOf(checkin(emptyList(), over2001))
        assertTrue(
            "超出 2000ms（2001ms）交接窗口且无 instanceId/E1 时绝不得反向确认 com.old",
            res2001.appUsage.none { it.pkg == "com.old" }
        )
    }

    @Test
    fun reenteredAppPausedWithinHandoffWindowDoesNotRetroactivelyConfirmOldSession() {
        // P2-3 因果非重入校验：com.old 10:00 RESUMED -> com.new 10:10 RESUMED -> com.old 10:10:00.500 再次 RESUMED -> 10:10:01 PAUSED
        // 10:10:01 的 PAUSED 属于新会话，绝不能反向确认 10:00-10:10 的旧区间
        val t1000 = ms(day1, 10, 0)
        val t1010 = ms(day1, 10, 10)
        val events = listOf(
            ev(t1000, "ACTIVITY_RESUMED", "com.old"),
            ev(t1010, "ACTIVITY_RESUMED", "com.new"),
            ev(t1010 + 500L, "ACTIVITY_RESUMED", "com.old"),
            ev(t1010 + 1_000L, "ACTIVITY_PAUSED", "com.old")
        )
        val result = parseOf(checkin(emptyList(), events))
        val oldMs = result.appUsage.firstOrNull { it.pkg == "com.old" }?.totalMs ?: 0L
        assertTrue("新会话的 PAUSED 不得反向确认旧 10 分钟区间（实际 ${oldMs}ms）", oldMs < 60_000L)
    }

    @Test
    fun sameSecondResumedPausedDoesNotLeakOpenForeground() {
        // 真机 human dump 仅精确到秒：同秒内 RESUMED -> PAUSED -> STOPPED 必须保留原始因果序立即闭合，
        // 绝不得因类型重排倒置成 PAUSED -> RESUMED 导致悬空到 24 分钟后息屏伪造前景时长
        val human = listOf(
            humanEv(ms(day1, 12, 54, 29), "ACTIVITY_RESUMED", "com.bbk.launcher2"),
            humanEv(ms(day1, 12, 54, 29), "ACTIVITY_PAUSED", "com.bbk.launcher2"),
            humanEv(ms(day1, 12, 54, 29), "ACTIVITY_STOPPED", "com.bbk.launcher2"),
            humanEv(ms(day1, 13, 18, 20), "SCREEN_NON_INTERACTIVE")
        ).joinToString("\n")

        val result = parseOf("", human)
        assertTrue(
            "同秒 RESUMED->PAUSED->STOPPED 不得泄漏悬空 open 伪造 24 分钟前景时长",
            result.appUsage.none { it.pkg == "com.bbk.launcher2" }
        )
    }

    @Test
    fun hyperosQuickstepBounceOverTwoSecondsRecoversFullSessionByInstanceId() {
        // 真机 HyperOS 3 复现（2026-11-30 09:17:02 -> 09:37:05，无 SCREEN_NON_INTERACTIVE）：
        // 09:37:02 手势切桌面并跳变两次，3s 后（>2s 交接窗口）原 instanceId=12864010 才到达 PAUSED/STOPPED
        val iidApp = "12864010"
        val iidHome = "35164118"
        val human = listOf(
            humanEv(ms(day1, 9, 17, 2), "ACTIVITY_RESUMED", "com.screentrace.app", instanceId = iidApp),
            humanEv(ms(day1, 9, 37, 2), "ACTIVITY_RESUMED", "com.miui.home", instanceId = iidHome),
            humanEv(ms(day1, 9, 37, 4), "ACTIVITY_PAUSED", "com.miui.home", instanceId = iidHome),
            humanEv(ms(day1, 9, 37, 4), "ACTIVITY_STOPPED", "com.miui.home", instanceId = iidHome),
            humanEv(ms(day1, 9, 37, 4), "ACTIVITY_RESUMED", "com.miui.home", instanceId = iidHome),
            humanEv(ms(day1, 9, 37, 5), "ACTIVITY_PAUSED", "com.screentrace.app", instanceId = iidApp),
            humanEv(ms(day1, 9, 37, 5), "ACTIVITY_STOPPED", "com.screentrace.app", instanceId = iidApp),
            humanEv(ms(day1, 9, 37, 6), "ACTIVITY_PAUSED", "com.miui.home", instanceId = iidHome)
        ).joinToString("\n")

        val result = parseOf("", human)
        val app = result.appUsage.single { it.date == day1 && it.pkg == "com.screentrace.app" }
        assertEquals("09:17:02 -> 09:37:05 共 20 分 03 秒", 1_203_000L, app.totalMs)
        assertEquals(20, result.days.getValue(day1).screenMin)
    }

    @Test
    fun latePausedAndStoppedOfOldActivityInstanceDoNotTruncateNewSamePkgSession() {
        // P1 回归：同包旧 Activity(101) 的迟到 PAUSED 与 STOPPED 均不得提前关闭新 Activity(202)
        // 10:00:00 A(101) RESUMED -> 10:10:00 B(303) RESUMED -> 10:10:01 A(202) RESUMED
        // -> 10:15:00 A(101) 迟到 PAUSED -> 10:16:00 A(101) 迟到 STOPPED -> 10:20:00 A(202) 正常 PAUSED
        val events = listOf(
            "      time=${ms(day1, 10, 0, 0)} type=ACTIVITY_RESUMED package=com.app.a instanceId=101 flags=0x0",
            "      time=${ms(day1, 10, 10, 0)} type=ACTIVITY_RESUMED package=com.app.b instanceId=303 flags=0x0",
            "      time=${ms(day1, 10, 10, 1)} type=ACTIVITY_RESUMED package=com.app.a instanceId=202 flags=0x0",
            "      time=${ms(day1, 10, 15, 0)} type=ACTIVITY_PAUSED package=com.app.a instanceId=101 flags=0x0",
            "      time=${ms(day1, 10, 16, 0)} type=ACTIVITY_STOPPED package=com.app.a instanceId=101 flags=0x0",
            "      time=${ms(day1, 10, 20, 0)} type=ACTIVITY_PAUSED package=com.app.a instanceId=202 flags=0x0"
        )
        val result = parseOf(checkin(emptyList(), events))
        val appA = result.appUsage.single { it.date == day1 && it.pkg == "com.app.a" }
        // 新会话 10:10:01 -> 10:20:00 完整 599 秒（599_000ms），不得被 10:15:00 的旧 PAUSED 截断为 299 秒
        assertEquals(
            "新 Activity(202) 必须保留完整 10:10:01~10:20:00 时长（599_000ms）",
            599_000L,
            appA.totalMs
        )
    }

    @Test
    fun samePkgInnerActivitySwitchAdvancesActiveInstanceIdAndIgnoresOldLateStop() {
        // 同包内直接切 Activity：10:00:00 A(101) RESUMED -> 10:00:30 A(202) RESUMED
        // -> 10:00:31 A(101) PAUSED/STOPPED -> 10:10:00 A(202) PAUSED => 完整 10 分钟 (600_000ms)
        val events = listOf(
            "      time=${ms(day1, 10, 0, 0)} type=ACTIVITY_RESUMED package=com.app.a instanceId=101 flags=0x0",
            "      time=${ms(day1, 10, 0, 30)} type=ACTIVITY_RESUMED package=com.app.a instanceId=202 flags=0x0",
            "      time=${ms(day1, 10, 0, 31)} type=ACTIVITY_PAUSED package=com.app.a instanceId=101 flags=0x0",
            "      time=${ms(day1, 10, 0, 31) + 50L} type=ACTIVITY_STOPPED package=com.app.a instanceId=101 flags=0x0",
            "      time=${ms(day1, 10, 10, 0)} type=ACTIVITY_PAUSED package=com.app.a instanceId=202 flags=0x0"
        )
        val result = parseOf(checkin(emptyList(), events))
        val appA = result.appUsage.single { it.date == day1 && it.pkg == "com.app.a" }
        assertEquals(600_000L, appA.totalMs)
    }

    @Test
    fun reenteredAppWithInstanceIdDoesNotRetroactivelyConfirmOldSuspendedSession() {
        // 非重入守卫（带 instanceId）：旧会话 instanceId=101 被切走后，同包新会话 instanceId=202 再次 RESUMED，
        // 旧挂起项必须立即作废，新会话的 PAUSED(202) 与迟到的 PAUSED(101) 均不得反向确认 10:00-10:10 旧区间
        val t1000 = ms(day1, 10, 0)
        val t1010 = ms(day1, 10, 10)
        val events = listOf(
            ev(t1000, "ACTIVITY_RESUMED", "com.old", instanceId = "101"),
            ev(t1010, "ACTIVITY_RESUMED", "com.new", instanceId = "303"),
            ev(t1010 + 500L, "ACTIVITY_RESUMED", "com.old", instanceId = "202"),
            ev(t1010 + 1_000L, "ACTIVITY_PAUSED", "com.old", instanceId = "202"),
            ev(t1010 + 1_500L, "ACTIVITY_PAUSED", "com.old", instanceId = "101")
        )
        val result = parseOf(checkin(emptyList(), events))
        val oldMs = result.appUsage.firstOrNull { it.pkg == "com.old" }?.totalMs ?: 0L
        assertTrue("同包重入后旧挂起实例不得反向确认 10 分钟区间（实际 ${oldMs}ms）", oldMs < 60_000L)
    }

    @Test
    fun unclosedSuspendedInstanceDoesNotExtendToScreenOffOrEndMs() {
        // 被挂起但从未收到自身 PAUSED/STOPPED（如进程被杀）的实例，在息屏或流尾不得延展伪造时长
        val human = listOf(
            humanEv(ms(day1, 9, 0, 0), "ACTIVITY_RESUMED", "com.killed", instanceId = "111"),
            humanEv(ms(day1, 9, 10, 0), "ACTIVITY_RESUMED", "com.other", instanceId = "222"),
            humanEv(ms(day1, 9, 15, 0), "ACTIVITY_PAUSED", "com.other", instanceId = "222"),
            humanEv(ms(day1, 9, 30, 0), "SCREEN_NON_INTERACTIVE"),
            humanEv(ms(day1, 10, 0, 0), "ACTIVITY_RESUMED", "com.tail", instanceId = "333"),
            humanEv(ms(day1, 10, 20, 0), "ACTIVITY_RESUMED", "com.tailnext", instanceId = "444"),
            humanEv(ms(day1, 10, 25, 0), "ACTIVITY_PAUSED", "com.tailnext", instanceId = "444")
        ).joinToString("\n")

        val result = parseOf("", human)
        assertTrue("息屏前未闭合挂起实例 com.killed 不得伪造时长", result.appUsage.none { it.pkg == "com.killed" })
        assertTrue("流尾未闭合挂起实例 com.tail 不得伪造时长", result.appUsage.none { it.pkg == "com.tail" })
        assertEquals(5 * 60_000L, result.appUsage.single { it.pkg == "com.other" }.totalMs)
        assertEquals(5 * 60_000L, result.appUsage.single { it.pkg == "com.tailnext" }.totalMs)
    }

    @Test
    fun crossUserBootDelayedScreenInteractiveDoesNotClearPrimaryUserOpenForeground() {
        // 真机 HyperOS 3 开机现象：user=0 在 08:06:23 SCREEN_INTERACTIVE + RESUMED 桌面，
        // user=999 在 08:06:25 延迟 2s 发出镜像 SCREEN_INTERACTIVE（> 1000ms），不得清掉 user=0 的桌面开放段；
        // 同时同一 user=0 自身延迟到达的 SCREEN_INTERACTIVE（> 1000ms）仍必须清理 user=0 的旧孤儿。
        val human = listOf(
            "user=0",
            humanEv(ms(day1, 8, 6, 23), "SCREEN_INTERACTIVE"),
            humanEv(ms(day1, 8, 6, 23), "ACTIVITY_RESUMED", "com.miui.home", instanceId = "10"),
            humanEv(ms(day1, 8, 26, 39), "ACTIVITY_PAUSED", "com.miui.home", instanceId = "10"),
            humanEv(ms(day1, 9, 0, 0), "ACTIVITY_RESUMED", "com.stale", instanceId = "20"),
            humanEv(ms(day1, 9, 5, 0), "SCREEN_INTERACTIVE"),
            humanEv(ms(day1, 9, 6, 0), "ACTIVITY_PAUSED", "com.stale", instanceId = "20"),
            "user=999",
            humanEv(ms(day1, 8, 6, 25), "SCREEN_INTERACTIVE")
        ).joinToString("\n")

        val result = parseOf("", human)
        val home = result.appUsage.single { it.date == day1 && it.pkg == "com.miui.home" }
        assertEquals("08:06:23 -> 08:26:39 共 20 分 16 秒", 1_216_000L, home.totalMs)
        assertTrue("同 user 自身延迟 5m 的 SCREEN_INTERACTIVE 仍应清理孤儿 com.stale", result.appUsage.none { it.pkg == "com.stale" })
        assertEquals(20, result.days.getValue(day1).screenMin)
    }

    @Test
    fun sameDayHumanInMemoryTimeRangeParsesCorrectly() {
        // HyperOS 3 同日 In-memory timeRange 省略右端日期：timeRange="2026/11/03 09:26–09:40"
        val day2 = day1.plusDays(1)
        val human = listOf(
            humanEv(ms(day2, 8, 0, 0), "SCREEN_INTERACTIVE"),
            humanEv(ms(day2, 8, 1, 0), "SCREEN_NON_INTERACTIVE"),
            "  In-memory daily stats",
            "  timeRange=\"${day1.year}/${day1.monthValue}/${day1.dayOfMonth} 09:26–09:40\"",
            "    packages",
            "      package=com.screentrace.app totalTimeUsed=\"11:02\" lastTimeUsed=\"2026-11-03 09:38:30\" appLaunchCount=2",
            "  In-memory weekly stats"
        ).joinToString("\n")

        val result = parseOf("", human)
        val row = result.appUsage.single { it.pkg == "com.screentrace.app" }
        assertEquals("同日 timeRange 应归属到 2026-11-03 而非末条事件所在日 2026-11-04", day1, row.date)
        assertEquals(662_000L, row.totalMs)
    }

    @Test
    fun eventDerivedAppDurationSplitsAcrossMidnight() {
        val day2 = day1.plusDays(1)
        val human = listOf(
            humanEv(ms(day1, 22), "ACTIVITY_RESUMED", "com.foo"),
            humanEv(ms(day2, 2), "ACTIVITY_PAUSED", "com.foo")
        ).joinToString("\n")

        val result = parseOf("", human)
        val firstDay = result.appUsage.first { it.date == day1 && it.pkg == "com.foo" }
        val secondDay = result.appUsage.first { it.date == day2 && it.pkg == "com.foo" }
        assertEquals(2 * 60 * 60_000L, firstDay.totalMs)
        assertEquals(2 * 60 * 60_000L, secondDay.totalMs)
    }

    /** 多账户（手机分身）各自配对：主空间与分身同时段各用各的，不能相互打断。 */
    @Test
    fun eventDerivedAppDurationKeepsUsersSeparate() {
        val human = listOf(
            "    user=0 ",
            humanEv(ms(day1, 9), "ACTIVITY_RESUMED", "com.main"),
            humanEv(ms(day1, 10), "ACTIVITY_PAUSED", "com.main"),
            "    user=999 ",
            humanEv(ms(day1, 9), "ACTIVITY_RESUMED", "com.clone"),
            humanEv(ms(day1, 10), "ACTIVITY_PAUSED", "com.clone")
        ).joinToString("\n")

        val result = parseOf("", human)
        val main = result.appUsage.first { it.pkg == "com.main" }
        val clone = result.appUsage.first { it.pkg == "com.clone" }
        assertEquals(60 * 60_000L, main.totalMs)
        assertEquals("分身那一路不能被主空间的 RESUMED 打断", 60 * 60_000L, clone.totalMs)
    }

    // ---- 真实 dump 不变式对账（批 5 返修验收物）----

    private fun findSourceFile(name: String): File? = listOf(
        File("E:/project/屏幕使用时间App/源数据/$name"),
        File("E:/project/屏幕使用时间App/$name"),
        File("../源数据/$name")
    ).firstOrNull { it.exists() }

    @Test
    fun realDumpReconciliationInvariants() {
        val checkinFile = findSourceFile("usagestats-checkin.txt")
        val humanFile = findSourceFile("usagestats(1).txt")
        val reportFile = findSourceFile("screen_usage_report.json")
        // 复审 P1-B：本地环境不允许静默跳过——找不到真实 dump 直接红（假绿比红更危险）；
        // 仅在 GitHub Actions CI（CI=true，不入仓隐私真机原 dump）显式标记 Assume 跳过。
        if (checkinFile == null || humanFile == null || reportFile == null) {
            org.junit.Assume.assumeFalse(
                "GitHub Actions CI 无本地隐私真机 dump 源数据，显式跳过离线对账",
                System.getenv("CI").equals("true", ignoreCase = true)
            )
            org.junit.Assert.fail("真实 dump 缺失，对账未执行（需 E:/project/屏幕使用时间App/源数据/）")
        }
        // dump 归属「今天」= 2026-11-09（文件生成日）
        val result = parseOf(
            checkinFile!!.readText(),
            humanFile!!.readText(),
            today = LocalDate.of(2026, 11, 9)
        )
        val report = reportFile!!.readText()

        // 不变式 1（复审 P1-C 收紧）：应用合计 ≤ 亮屏 × 1.15。
        // 实测最大 1.11×（11-07，滚动日界归属 + 分屏重复计时，§3-9）；留 4% 余量，
        // 只防「重复计数」级别（20%+）的错误。
        for ((date, day) in result.days) {
            val appSumMin = result.appUsage.filter { it.date == date }.sumOf { it.totalMs } / 60_000
            assertTrue(
                "[$date] 应用合计 ${appSumMin}min 超过亮屏 ${day.screenMin}min×1.15（重复计数嫌疑）",
                appSumMin <= day.screenMin * 1.15
            )
        }

        // 不变式 2（CR-30-R11 方案甲同步）：真实 dump 的 27 个 checkin 区间全部跨自然日，
        // 按方案甲进入 `usageWindows`（不再整段压入结束日单日 `appUsage`）；
        // 米家 10 天窗口级合计应吻合真值 ~356.7min（350..365）。
        val mijiaWindowMin = result.usageWindows
            .filter { it.pkg == "com.xiaomi.smarthome" }
            .sumOf { it.totalMs } / 60_000
        assertTrue(
            "米家跨日窗口合计 ${mijiaWindowMin}min 应在 350–365（真值 356.7）",
            mijiaWindowMin in 350..365
        )

        // 不变式 3（复审 P0-A 修复）：基线 days 数组每个对象含两个同名 "unlocks" 键
        //（尾部嵌套明细块），主值是 avg_session_min 紧邻那个——只取主序列，
        // require 保证断言绝不静默跳过；逐日比值 ∈ [0.98, 1.05] 并打印实测对账。
        val daysJson = report.substringAfter("\"days\":").substringBefore("\"hour_matrix_raw\"")
        val baseUnlocks = Regex(""""avg_session_min": [\d.]+,\s*"unlocks": (\d+)""")
            .findAll(daysJson).map { it.groupValues[1].toInt() }.toList()
        require(baseUnlocks.size == 10) { "基线 days 主解锁序列应 10 个，实际 ${baseUnlocks.size}" }
        val ktUnlocks = listOf("10-31", "11-01", "11-02", "11-03", "11-04", "11-05", "11-06", "11-07", "11-08", "11-09")
            .map { md ->
                val date = LocalDate.parse("2026-$md")
                requireNotNull(result.days[date]) { "解析缺失 $date" }.unlocks
            }
        val pairs = baseUnlocks.zip(ktUnlocks)
        println(
            "对账解锁逐日 kt/基线：" + pairs.joinToString(" ") { "${it.second}/${it.first}" } +
                "；合计 ${ktUnlocks.sum()}/${baseUnlocks.sum()}"
        )
        for ((base, kt) in pairs) {
            val ratio = kt.toDouble() / base.coerceAtLeast(1)
            require(ratio in 0.98..1.05) { "解锁比值 $kt/$base = $ratio 超出 [0.98,1.05]" }
        }
    }
}
