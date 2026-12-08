package com.screentrace.app.data.parse

import com.screentrace.app.data.SessionUnion

import com.screentrace.app.contract.NotificationEvent
import com.screentrace.app.contract.NotificationType
import com.screentrace.app.contract.UnlockEvent
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 逐日指标（§3-5）。 */
data class DayMetrics(
    val screenMin: Int,
    val screenUnlockMin: Int,
    val unlocks: Int,
    val launches: Int,
    val longestSessionMin: Int
)

/**
 * 应用时长行（§3-6 系统聚合口径）。
 * **一行一日一包**：同日同包跨账户求和、In-memory 与区间取大（批 5 返修 P1-6）；
 * 入库「同 (date,pkg) 取较大值」语义只用于**重拉同日**合并，不适用于本列表内部。
 */
data class AppUsageRow(val date: LocalDate, val pkg: String, val totalMs: Long, val launches: Int)

/**
 * 亮屏/锁屏**会话区间**（毫秒，批 6g 三轮）：SCREEN_INTERACTIVE→NON_INTERACTIVE
 * （或 KEYGUARD_SHOWN→HIDDEN）的配对结果。入库后跨拉取做扫线真并集
 * （见 [com.screentrace.app.data.SessionUnion]），治 MIUI 滚动缓冲的少算。
 */
data class SessionSpan(val startMs: Long, val endMs: Long)

/**
 * CR-30-R11（方案甲）：跨自然日 checkin 窗口级应用聚合行。
 * 不整段归属结束日、不混入单日 `app_usage`。
 */
data class UsageWindowRow(
    val startMs: Long,
    val endMs: Long,
    val pkg: String,
    val totalMs: Long,
    val launches: Int
)

/**
 * CR-30-R11：独立屏幕证据行（E3 未闭合锚点 / W1 窗口级累计读数）。
 * 永不进入 `screen_session` / `SessionUnion.union`。
 */
data class ScreenEvidenceRow(
    val startMs: Long,
    val endMs: Long?,
    val kind: String,
    val evidenceType: String,
    val quality: String,
    val measuredMs: Long? = null
)

/**
 * 解析输出（两段 dump 文本 → 数据类，§6 纯 Kotlin 模块）。
 * hourMinutes：24 桶分钟，**screen_unlock 口径**（§6 红线）。
 */
data class ParseResult(
    val days: Map<LocalDate, DayMetrics>,
    val hourMinutes: Map<LocalDate, List<Int>>,
    val appUsage: List<AppUsageRow>,
    val unlockEvents: List<UnlockEvent>,
    val notificationEvents: List<NotificationEvent>,
    /** 本次拉取见到的亮屏会话（毫秒）；降级通道为空。 */
    val screenSessions: List<SessionSpan> = emptyList(),
    /** 本次拉取见到的锁屏会话（毫秒）；降级通道为空。 */
    val keyguardSessions: List<SessionSpan> = emptyList(),
    /** CR-30-R11（方案甲）：跨自然日 checkin 窗口级应用聚合（不混入单日 appUsage）。 */
    val usageWindows: List<UsageWindowRow> = emptyList(),
    /** CR-30-R11：独立屏幕证据（E3 锚点 / W1 计数器读数，不进 screenSessions）。 */
    val screenEvidence: List<ScreenEvidenceRow> = emptyList(),
    /** 仅作诊断字段（严禁参与 G2 完整覆盖门禁）：本次原始事件最小时间戳（毫秒）。 */
    val rawEventMinMs: Long? = null,
    /** 仅作诊断字段（严禁参与 G2 完整覆盖门禁）：本次原始事件最大时间戳（毫秒）。 */
    val rawEventMaxMs: Long? = null,
    /**
     * D-07 Review 修复（P1-2）：单通道有界连续观测窗口（BoundedObservedWindow，不计入 [isEmpty]）。
     * 注：`EXACT` 是基于单通道有界观测 + 屏幕状态机完整性检查的保守工程完整性判定策略，
     * 而非 Android `dumpsys usagestats` 的 OS 级零丢包证明。
     */
    val observedWindow: BoundedObservedWindow? = null,
    /** D-07 Review 修复（P1-2）：屏幕状态机命中截断/异常的自然日集合（不计入 [isEmpty]）。 */
    val truncatedScreenDates: Set<LocalDate> = emptySet(),
    /** 方案 2 实时封口涉及的自然日：供 IngestPipeline 独立降级 app_usage.minutesQuality 为 PARTIAL（不混同纯屏幕异常）。 */
    val liveClosedDates: Set<LocalDate> = emptySet(),
    /** 批 13（§2.3 / §7-32）：多账户镜像事件跨账户收敛自检报告（不计入 [isEmpty]）。 */
    val mirrorAudit: MirrorConvergenceReport? = null
) {
    /**
     * 「空 dump」判定（§5.8 独立状态）：全部产物**全空**才算空。
     *
     * 必须是**单一出处**——入库管道用它决定「不记成功」，拉取协调器用它返回
     * [com.screentrace.app.data.pull.PullOutcome.EmptyDump]。两处各写一份的话，
     * 一旦某天补了新产物类型（如未来的亮度事件），就会出现「管道认为非空、界面认为空」
     * 的状态错乱。
     */
    val isEmpty: Boolean
        get() = days.isEmpty() && hourMinutes.isEmpty() && appUsage.isEmpty() &&
            unlockEvents.isEmpty() && notificationEvents.isEmpty() &&
            screenSessions.isEmpty() && keyguardSessions.isEmpty() &&
            usageWindows.isEmpty() && screenEvidence.isEmpty()
}

/**
 * §2–§3 解析器（照抄 `parse_usage3.py` 已对账口径 + CR-01 修正 + 批 5 返修）：
 *
 * **账户模型（CR-02 / 返修 P0-1）**：checkin 与明文均按 `user=N` 分块。真机实测
 * user=666 为隐私空间、user=999 为手机分身，均为真人使用的独立空间——区间、
 * In-memory、应用事件**全账户保留**；但系统级事件（SCREEN_ 与 KEYGUARD_ 系列，各账户
 * 同源广播镜像）必须**跨账户收敛**（同 type+pkg、|Δt|≤1000ms 贪心合并），
 * 否则解锁/亮屏事件被三个账户各记一遍（实测 2782 vs 真实 ≈935）。
 * 应用级事件（ACTIVITY_RESUMED / 通知等）是各账户独立数据，保持毫秒多重集合
 * （同秒多条真实通知不丢——CR-01 红线），只做双源取大合并。
 *
 * 其余口径：
 * - 两级事件（§2.2 坑 2）：区间层（亮屏/锁屏配对）秒级去重；计数层保留毫秒；
 *   双源按 (user, 秒, type, pkg) 分组取条数较大的一边；
 * - `totalTimeUsed="54:01"` 两段式是 **分:秒**（§2.2 坑 1）；
 * - 自然日 `YYYY-MM-DD` + 设备本地时区（§3-4，不照抄 MM-DD/硬编码时区）；
 * - `screen_unlock` = 亮屏扣除锁屏重叠（sub_kg）；最长连续 = **逐日切片**的
 *   sub_kg 分钟最大值（返修 P0-2：整段值不跨零点复制）；
 * - 小时矩阵 sub_kg 口径（§6 红线）；
 * - 应用时长按区间归属日（end-60s 同对账参照）；In-memory **按其 `timeRange` 分摊到多日**
 *   （真机实测窗口常跨 2 天、约 23.7 小时，全归一天会让单日应用合计超过当日屏幕时长，
 *   进而被入库自洽性校验整日丢弃——详见 [dayWeights]）；
 * - 事件流（CR-01）：收敛后 KEYGUARD_HIDDEN → UnlockEvent；通知 → NotificationEvent。
 */
object UsageDumpParser {

    private val EV_CHECKIN = Regex("""time=(\d+) type=(\w+) package=(\S+)""")
    private val EV_HUMAN = Regex("""time="(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2})" type=(\w+) package=(\S+)""")
    private val RANGE = Regex("""beginTime=(\d+) endTime=(\d+)""")
    private val PKG_CHECKIN = Regex("""package=(\S+) totalTimeUsed=(\d+) lastTimeUsed=(\d+).*?appLaunchCount=(\d+)""")
    /**
     * 明文 In-memory 的包行：`package=com.foo totalTimeUsed="23:06:08" lastTimeUsed="…"`
     *
     * **不把 `appLaunchCount` 写进这个正则**：真机上主空间那一段 223 个包行里只有 132 行
     * 带该字段（为 0 时系统省略），要求它会把 91 个包连同其真实时长一起丢掉——表现为
     * 「排行页只剩 4 个应用，米家以外全不见」。
     */
    private val PKG_HUMAN = Regex("""package=(\S+) totalTimeUsed="([\d:]+)"""")
    private val LAST_TIME_USED = Regex("""lastTimeUsed="(\d{4}-\d{2}-\d{2}) \d{2}:\d{2}:\d{2}"""")
    private val LAUNCH_COUNT = Regex("""appLaunchCount=(\d+)""")
    private val SCREEN_CHECKIN = Regex("""screen-interactive: (\d+)x for (\d+)""")
    private val SCREEN_HUMAN = Regex("""screen-interactive: (\d+)x for "([\d:]+)"""")
    private val CHANNEL = Regex("""channelId=(\S+)""")
    private val INSTANCE_ID = Regex("""instanceId=(\d+)""")
    private val CURRENTLY_ACTIVE = Regex("""Currently Active:(.*)""")
    private val APP_TIME_LIMIT_USER = Regex("""^\s*User\s+userId=(\d+)""")
    private val USER_HEADER = Regex("""^\s*user=(\d+)""")
    private val HUMAN_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /**
     * 明文 `In-memory daily stats` 段的时间窗：`timeRange="2026/11/10 09:15 – 2026/11/11 08:55"`
     * 或同日简写 `timeRange="2026/11/30 09:26–09:40"`（HyperOS 3 实测同日省略右端日期）。
     *
     * 分隔符在不同 ROM / Android 版本上见过 en dash（U+2013）、连字符、波浪号三种，
     * 一律按「任意非数字非空格符号」接受，别把解析挂在排版字符上。
     */
    private val HUMAN_RANGE = Regex(
        """timeRange="(\d{4}/\d{1,2}/\d{1,2}) (\d{1,2}:\d{2})\s*[^\d\s]\s*(?:(\d{4}/\d{1,2}/\d{1,2}) )?(\d{1,2}:\d{2})""""
    )
    private val HUMAN_RANGE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/M/d H:mm")

    /** 系统级镜像事件类型：各 profile 同源广播，需跨账户收敛（返修 P0-1）。 */
    private val MIRROR_TYPES = setOf(
        "SCREEN_INTERACTIVE", "SCREEN_NON_INTERACTIVE", "KEYGUARD_SHOWN", "KEYGUARD_HIDDEN"
    )

    /** 跨账户收敛容差（毫秒）。DeepSeek 实测 ±1000ms 后稳定（±2s/3s 无变化）。 */
    private const val MIRROR_TOLERANCE_MS = 1000L

    /**
     * 手势切换/应用交接时，旧应用延迟到达的 ACTIVITY_PAUSED/STOPPED 最大容差（毫秒）。
     * 实测 OriginOS/HyperOS 手势回桌面期间新应用 RESUMED 可早于旧应用 PAUSED 约 45ms~1150ms；
     * 超过 2 秒的未来 PAUSED 绝不反向确认旧区间，避免非因果误判。
     */
    private const val HANDOFF_PAUSE_WINDOW_MS = 2_000L

    /**
     * 「当天应用合计」允许超出屏幕时长的比例。
     *
     * 取 15%，与真机样本对账用的不变式（应用合计 ≤ 亮屏 × 1.15）保持一致：滚动日界
     * 归属、分屏重复计时会让正常日子到 1.11×，余量太紧会把它们也误判成坏数据。
     * 真机超标实例（834min / 669min = 1.25×）仍能稳定触发。
     */
    private const val APP_TOTAL_OVER_SCREEN_SLACK = 0.15

    private data class RawEvent(
        val ms: Long,
        val type: String,
        val pkg: String,
        val channelId: String?,
        val user: Int,
        val instanceId: String? = null
    )

    private data class PkgAgg(
        val pkg: String,
        val totalMs: Long,
        val launches: Int,
        val lastUsedDate: LocalDate? = null
    )

    private data class RawInterval(
        val user: Int,
        val beginMs: Long,
        val endMs: Long,
        val pkgs: MutableList<PkgAgg> = mutableListOf(),
        var screenAggMs: Long = 0L
    )

    fun parse(
        checkinText: String,
        humanText: String,
        zone: ZoneId = ZoneId.systemDefault(),
        today: LocalDate? = null,
        capturedAtMs: Long? = null
    ): ParseResult {
        // ---------- checkin：user 块跟踪 + 区间/包聚合/事件 ----------
        // 批 13 Review 修复（P2-1）：从整个 dump 的 user=N 分区提取实际账户集合，不从镜像事件反推
        val observedDumpUsers = mutableSetOf<Int>()
        val checkinEvents = mutableListOf<RawEvent>()
        val checkinCurrentlyActive = mutableMapOf<Int, MutableSet<String>>()
        val intervals = mutableListOf<RawInterval>()
        var currentUser = 0
        var checkinActiveUser = 0
        var current: RawInterval? = null
        for (line in checkinText.lineSequence()) {
            if (line.contains("user=")) {
                USER_HEADER.find(line)?.let {
                    currentUser = it.groupValues[1].toInt()
                    checkinActiveUser = currentUser
                    observedDumpUsers.add(currentUser)
                }
            }
            if (line.contains("userId=")) {
                APP_TIME_LIMIT_USER.find(line)?.let {
                    checkinActiveUser = it.groupValues[1].toInt()
                }
            }
            when {
                line.contains("beginTime=") -> {
                    val rangeMatch = RANGE.find(line)
                    if (rangeMatch != null) {
                        current = RawInterval(
                            user = currentUser,
                            beginMs = rangeMatch.groupValues[1].toLong(),
                            endMs = rangeMatch.groupValues[2].toLong()
                        )
                        intervals.add(current!!)
                    }
                }
                // 尾部 Broadcast/Notification/安装包列表段不混读（§2.2）
                line.contains("type=") && line.contains("time=") -> {
                    val evMatch = EV_CHECKIN.find(line)
                    if (evMatch != null) {
                        val type = EventTypes.normalize(evMatch.groupValues[2])
                        if (type != null) {
                            val ch = if (line.contains("channelId=")) CHANNEL.find(line)?.groupValues?.get(1) else null
                            val iid = if (line.contains("instanceId=")) INSTANCE_ID.find(line)?.groupValues?.get(1) else null
                            checkinEvents.add(
                                RawEvent(
                                    evMatch.groupValues[1].toLong(),
                                    type,
                                    evMatch.groupValues[3],
                                    ch,
                                    currentUser,
                                    iid
                                )
                            )
                        }
                    }
                }
                line.contains("Currently Active:") -> {
                    CURRENTLY_ACTIVE.find(line)?.let { m ->
                        val pkgs = m.groupValues[1].split(',').asSequence()
                            .map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                        if (pkgs.isNotEmpty()) {
                            checkinCurrentlyActive.getOrPut(checkinActiveUser) { mutableSetOf() }.addAll(pkgs)
                        }
                    }
                }
                line.contains("screen-interactive:") -> {
                    SCREEN_CHECKIN.find(line)?.let { current?.screenAggMs = it.groupValues[2].toLong() }
                }
                line.contains("totalTimeUsed=") -> {
                    PKG_CHECKIN.find(line)?.let { pkgMatch ->
                        current?.pkgs?.add(
                            PkgAgg(pkgMatch.groupValues[1], pkgMatch.groupValues[2].toLong(), pkgMatch.groupValues[4].toInt())
                        )
                    }
                }
            }
        }

        // ---------- 明文：In-memory 段按 user 归属（返修 P1-5）+ 事件全文件扫 ----------
        val humanTodayPkgs = mutableMapOf<Int, MutableList<PkgAgg>>() // user → In-memory 包
        val humanRanges = mutableMapOf<Int, Pair<Long, Long>>() // user → In-memory 窗口
        val humanEvents = mutableListOf<RawEvent>()
        val humanCurrentlyActive = mutableMapOf<Int, MutableSet<String>>()
        var inDaily = false
        var humanUser = 0
        var humanActiveUser = 0
        for (line in humanText.lineSequence()) {
            if (line.contains("user=")) {
                USER_HEADER.find(line)?.let {
                    humanUser = it.groupValues[1].toInt()
                    humanActiveUser = humanUser
                    observedDumpUsers.add(humanUser)
                    inDaily = false // 新 user 块，旧 In-memory 段终止
                }
            }
            if (line.contains("userId=")) {
                APP_TIME_LIMIT_USER.find(line)?.let {
                    humanActiveUser = it.groupValues[1].toInt()
                }
            }
            if (line.contains("In-memory daily stats") && line.trim() == "In-memory daily stats") {
                inDaily = true
                humanTodayPkgs.getOrPut(humanUser) { mutableListOf() }
                continue
            }
            if (inDaily) {
                if (line.contains("In-memory weekly") && line.trimStart().startsWith("In-memory weekly")) {
                    inDaily = false
                } else {
                    // 窗口边界只认 In-memory 段内的那一行
                    if (line.contains("timeRange=")) {
                        HUMAN_RANGE.find(line)?.let { m ->
                            val startDate = m.groupValues[1]
                            val startTime = m.groupValues[2]
                            val endDate = m.groupValues[3].ifEmpty { startDate }
                            val endTime = m.groupValues[4]
                            val s = LocalDateTime.parse("$startDate $startTime", HUMAN_RANGE_TIME)
                                .atZone(zone).toInstant().toEpochMilli()
                            val e = LocalDateTime.parse("$endDate $endTime", HUMAN_RANGE_TIME)
                                .atZone(zone).toInstant().toEpochMilli()
                            if (e > s) humanRanges[humanUser] = s to e
                        }
                    }
                    if (line.contains("totalTimeUsed=")) {
                        val pkgMatch = PKG_HUMAN.find(line)
                        if (pkgMatch != null) {
                            val launches = if (line.contains("appLaunchCount=")) {
                                LAUNCH_COUNT.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                            } else {
                                0
                            }
                            val parsedDur = durMs(pkgMatch.groupValues[2])
                            if (parsedDur != null) {
                                val lastUsedDate = if (line.contains("lastTimeUsed=")) {
                                    LAST_TIME_USED.find(line)?.groupValues?.get(1)?.let { ds ->
                                        runCatching { LocalDate.parse(ds) }.getOrNull()?.takeIf { it.year >= 2000 }
                                    }
                                } else {
                                    null
                                }
                                humanTodayPkgs.getOrPut(humanUser) { mutableListOf() }.add(
                                    PkgAgg(pkgMatch.groupValues[1], parsedDur, launches, lastUsedDate)
                                )
                            }
                        }
                    }
                }
            }
            if (line.contains("Currently Active:")) {
                CURRENTLY_ACTIVE.find(line)?.let { m ->
                    val pkgs = m.groupValues[1].split(',').asSequence()
                        .map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                    if (pkgs.isNotEmpty()) {
                        humanCurrentlyActive.getOrPut(humanActiveUser) { mutableSetOf() }.addAll(pkgs)
                    }
                }
            }
            if (line.contains("time=\"") && line.contains("type=")) {
                val evMatch = EV_HUMAN.find(line)
                if (evMatch != null) {
                    val type = EventTypes.normalize(evMatch.groupValues[2])
                    if (type != null) {
                        val ch = if (line.contains("channelId=")) CHANNEL.find(line)?.groupValues?.get(1) else null
                        val iid = if (line.contains("instanceId=")) INSTANCE_ID.find(line)?.groupValues?.get(1) else null
                        humanEvents.add(
                            RawEvent(
                                LocalDateTimeMs(evMatch.groupValues[1], zone),
                                type,
                                evMatch.groupValues[3],
                                ch,
                                humanUser,
                                iid
                            )
                        )
                    }
                }
            }
        }

        // ---------- 计数层：双源取大（按 user,秒,type,pkg）→ 系统镜像跨账户收敛 ----------
        val merged = mergeCountingEvents(checkinEvents, humanEvents)
        val converged = convergeMirrorEvents(merged, dumpUserCount = observedDumpUsers.size)
        val counting = converged.events

        // ---------- 区间层：分通道独立配对屏幕/锁屏（R11 裁断一）----------
        // checkinEvents 与 humanEvents 各自独立做跨账户 ±1000ms 镜像收敛与状态机配对，
        // 严禁把 checkin 未闭合的 ON/KEYGUARD 跨通道拼接到 human；
        // 流内连续 ON->ON 孤儿与尾部未闭合 ON 一律落 E3 ANCHOR_ONLY，永不伪造 screenSessions。
        val checkinScreen = pairChannelScreensAndKeyguard(checkinEvents)
        val humanScreen = pairChannelScreensAndKeyguard(humanEvents)
        val screens = checkinScreen.screensSec + humanScreen.screensSec
        val kg = SessionUnion.union(
            (checkinScreen.kgSec + humanScreen.kgSec).map {
                SessionUnion.Span(it.first * 1000, it.second * 1000)
            }
        ).map { it.startMs / 1000 to it.endMs / 1000 }

        val evidenceRows = mutableListOf<ScreenEvidenceRow>()
        (checkinScreen.anchorsMs + humanScreen.anchorsMs)
            .distinct()
            .sorted()
            .forEach { anchorMs ->
                evidenceRows.add(
                    ScreenEvidenceRow(
                        startMs = anchorMs,
                        endMs = null,
                        kind = "SCREEN",
                        evidenceType = "ANCHOR",
                        quality = "ANCHOR_ONLY"
                    )
                )
            }
        (checkinScreen.kgAnchorsMs + humanScreen.kgAnchorsMs)
            .distinct()
            .sorted()
            .forEach { anchorMs ->
                evidenceRows.add(
                    ScreenEvidenceRow(
                        startMs = anchorMs,
                        endMs = null,
                        kind = "KEYGUARD",
                        evidenceType = "ANCHOR",
                        quality = "ANCHOR_ONLY"
                    )
                )
            }

        // ---------- 应用前台区间：分通道 + 块断档 + 屏幕生命周期门控（R11 裁断二）----------
        // 应用在前台时屏幕必然是亮的（MIUI 早间 SCREEN 滚出缓冲时靠正常闭合前台补下界），
        // 但严禁跨通道混流、跨息屏延伸、跨块断档桥接或尾部无条件延展至 endMs。
        val checkinBlockBreaksMs = computeCheckinBlockBreaks(intervals, checkinEvents)
        val checkinFg = foregroundFromEvents(
            events = checkinEvents,
            zone = zone,
            e1ScreensMs = checkinScreen.screensMs,
            blockBreaksMs = checkinBlockBreaksMs,
            capturedAtMs = capturedAtMs,
            currentlyActiveByUser = checkinCurrentlyActive
        )
        val humanFg = foregroundFromEvents(
            events = humanEvents,
            zone = zone,
            e1ScreensMs = humanScreen.screensMs,
            blockBreaksMs = emptyList(),
            capturedAtMs = capturedAtMs,
            currentlyActiveByUser = humanCurrentlyActive
        )
        val foreground = mergeChannelForegrounds(checkinFg, humanFg, zone)
        // W1：checkin 区间内出现的 screen-interactive 聚合读数只入独立证据表（永不进 screenSessions）
        intervals.filter { it.screenAggMs > 0L }.forEach { iv ->
            evidenceRows.add(
                ScreenEvidenceRow(
                    startMs = iv.beginMs,
                    endMs = iv.endMs,
                    kind = "SCREEN",
                    evidenceType = "WINDOW",
                    quality = "WINDOW",
                    measuredMs = iv.screenAggMs
                )
            )
        }
        // 并入应用前台区间：屏幕、时段分布、最长连续三者从此与应用时长同源。
        // 必须做**区间并集**：主空间与分身的应用可以同时在前台（真机 user=0 与
        // user=999 时间重叠），直接累加会得到「一天 19 小时」这种不可能的屏幕时长。
        // 并集同时也是 SCREEN 事件自身的去重（多账户镜像事件收敛后仍可能残差）。
        val normalizedScreens = SessionUnion.union(
            (screens + foreground.spans).map {
                SessionUnion.Span(it.first * 1000, it.second * 1000)
            }
        ).map { it.startMs / 1000 to it.endMs / 1000 }

        fun subKg(a: Long, b: Long): Double {
            var res = (b - a).toDouble()
            for ((s, e) in kg) {
                val ov = minOf(b, e) - maxOf(a, s)
                if (ov > 0) res -= ov
            }
            return max(res, 0.0)
        }

        // ---------- 自然日 / 小时切分（sub_kg 口径）----------
        val screenDay = mutableMapOf<LocalDate, Double>()
        val unlockDay = mutableMapOf<LocalDate, Double>()
        val hourMatrix = mutableMapOf<LocalDate, MutableList<Double>>()
        val longestDay = mutableMapOf<LocalDate, Double>()
        for ((a, b) in normalizedScreens) {
            var cur = a
            while (cur < b) {
                val date = Instant.ofEpochMilli(cur * 1000).atZone(zone).toLocalDate()
                val dayEnd = minOf(b, nextDayStartSec(cur, zone))
                screenDay[date] = (screenDay[date] ?: 0.0) + (dayEnd - cur) / 60.0
                val sliceUnlock = subKg(cur, dayEnd) // 返修 P0-2：逐日切片，不跨零点复制整段
                unlockDay[date] = (unlockDay[date] ?: 0.0) + sliceUnlock / 60.0
                longestDay[date] = max(longestDay[date] ?: 0.0, sliceUnlock / 60.0)
                var hCur = cur
                while (hCur < dayEnd) {
                    val hour = Instant.ofEpochMilli(hCur * 1000).atZone(zone).hour
                    val hEnd = minOf(dayEnd, nextHourStartSec(hCur, zone))
                    val buckets = hourMatrix.getOrPut(date) { MutableList(24) { 0.0 } }
                    buckets[hour] += subKg(hCur, hEnd) / 60.0
                    hCur = hEnd
                }
                cur = dayEnd
            }
        }

        // ---------- 逐日计数（收敛后事件）----------
        val unlockCount = mutableMapOf<LocalDate, Int>()
        val launchCount = mutableMapOf<LocalDate, Int>()
        for (e in counting) {
            val date = Instant.ofEpochMilli(e.ms).atZone(zone).toLocalDate()
            if (e.type == "KEYGUARD_HIDDEN") unlockCount[date] = (unlockCount[date] ?: 0) + 1
            if (e.type == "ACTIVITY_RESUMED") launchCount[date] = (launchCount[date] ?: 0) + 1
        }

        // ---------- 应用时长：事件流推导（bug 13）----------
        // 真机现象：圆环写 9:42，应用构成只有 28 分钟——差了一个数量级。
        // 根因不是「分身没算」，而是**两个口径的时间窗口根本不同**：
        //   应用时长原来只有两个来源 → ① checkin 的 `packages:` 段（本 ROM 的
        //   `--checkin` 只给元信息，没有这段）；② 明文 In-memory 段（系统会重置，
        //   真机上只剩 09:13–09:50 共 37 分钟）。
        //   屏幕时长来自 SCREEN_INTERACTIVE/NON_INTERACTIVE 事件流，覆盖整个 24 小时。
        //
        // 这里把它们同源化：用 ACTIVITY_RESUMED/PAUSED/STOPPED 配对出前台区间，
        // 与屏幕时长吃同一批事件、同一个窗口。分身（user=999）的事件天然带 user，
        // 按 user 分别配对后自动计入，不需要额外分支。
        val eventForegroundMs = foreground.ms
        val eventLaunches = foreground.launches

        // ---------- 应用聚合（返修 P1-5/P1-6 + CR-30-R11 线 2 方案甲）----------
        // 1) 区间碎片：同一自然日内归属单日 `perUserInterval`；跨越自然日的 checkin 区间
        //    （如 11-22 10:31 → 11-23 10:31）归入窗口级 `usageWindows`，不再整段压进结束日。
        val perUserInterval = mutableMapOf<Triple<Int, LocalDate, String>, PkgAgg>()
        val windowAgg = mutableMapOf<Triple<Long, Long, String>, PkgAgg>()
        for (iv in intervals) {
            val startDate = Instant.ofEpochMilli(iv.beginMs).atZone(zone).toLocalDate()
            val endEffectiveMs = (iv.endMs - 1L).coerceAtLeast(iv.beginMs)
            val endDate = Instant.ofEpochMilli(endEffectiveMs).atZone(zone).toLocalDate()
            if (startDate == endDate) {
                for (p in iv.pkgs) {
                    val key = Triple(iv.user, endDate, p.pkg)
                    val prev = perUserInterval[key]
                    perUserInterval[key] = PkgAgg(
                        p.pkg,
                        (prev?.totalMs ?: 0) + p.totalMs,
                        (prev?.launches ?: 0) + p.launches
                    )
                }
            } else {
                for (p in iv.pkgs) {
                    if (p.totalMs <= 0L && p.launches <= 0) continue
                    val wKey = Triple(iv.beginMs, iv.endMs, p.pkg)
                    val prev = windowAgg[wKey]
                    windowAgg[wKey] = PkgAgg(
                        p.pkg,
                        (prev?.totalMs ?: 0) + p.totalMs,
                        (prev?.launches ?: 0) + p.launches
                    )
                }
            }
        }
        val usageWindowRows = windowAgg.entries.map { (key, agg) ->
            UsageWindowRow(
                startMs = key.first,
                endMs = key.second,
                pkg = key.third,
                totalMs = agg.totalMs,
                launches = agg.launches
            )
        }.filter { it.totalMs > 0L }
        // 2) In-memory 按 (user, 归属日, pkg)：窗口跨天时**按天分摊**（见 [dayWeights]）；
        //    调用方显式传 today 时按旧口径全归当天（批 6b 的「今日」语义）。
        val inferredToday = today
            ?: humanEvents.maxOfOrNull { Instant.ofEpochMilli(it.ms).atZone(zone).toLocalDate() }
            ?: LocalDate.now(zone)
        val perUserHuman = mutableMapOf<Triple<Int, LocalDate, String>, PkgAgg>()
        for ((user, pkgs) in humanTodayPkgs) {
            val weights: Map<LocalDate, Double> = when {
                today != null -> mapOf(today to 1.0)
                humanRanges[user] != null ->
                    dayWeights(humanRanges.getValue(user), screenDay, zone, inferredToday)
                else -> mapOf(inferredToday to 1.0)
            }
            for (p in pkgs) {
                // 跨零点分摊边界：In-memory 包行携带有效 lastTimeUsed 日期时，
                // 该包不可能在 lastUsedDate 之后产生使用时长，剔除超前日期后重归一化权重。
                val pkgWeights: Map<LocalDate, Double> = if (weights.size > 1 && p.lastUsedDate != null) {
                    val eligible = weights.filterKeys { !it.isAfter(p.lastUsedDate) }
                    val sum = eligible.values.sum()
                    if (sum > 0.0) eligible.mapValues { it.value / sum } else emptyMap()
                } else {
                    weights
                }
                for ((date, w) in pkgWeights) {
                    val key = Triple(user, date, p.pkg)
                    val prev = perUserHuman[key]
                    perUserHuman[key] = PkgAgg(
                        p.pkg,
                        (prev?.totalMs ?: 0) + (p.totalMs * w).roundToLong(),
                        (prev?.launches ?: 0) + (p.launches * w).roundToInt()
                    )
                }
            }
        }
        // 3) 同 user 同 (date,pkg)：三个来源**取大**，不是相加——
        //    区间片段、In-memory 累计、事件流推导观测的是同一件事（这个包那天在前台多久），
        //    相加必然双计。
        //
        //    为什么是取大而不是「事件流优先」：真机对账样本（reference/sample-checkin.txt）
        //    里 In-memory 给 356.7 分钟、事件流只配出 104 分钟——事件流在窗口边界、
        //    进程被杀、前台服务等场景下会**系统性低估**。反过来，In-memory 在窗口被
        //    重置时又会只剩几十分钟。两者谁高谁更接近真实，没法事先判断，取大最稳：
        //    · 窗口完整时 In-memory 高 → 用它（样本情形）
        //    · 窗口被重置时事件流高 → 用它（真机「应用构成只有 28 分钟」情形）
        //    真正的荒谬值（单应用 > 24h、合计 > 参照 3 倍）由 [IngestSanity] 兜底。
        val perUser = mutableMapOf<Triple<Int, LocalDate, String>, PkgAgg>()
        for (key in perUserInterval.keys + perUserHuman.keys + eventForegroundMs.keys) {
            val iv = perUserInterval[key]
            val hm = perUserHuman[key]
            val fromEvents = eventForegroundMs[key] ?: 0L
            val launchesFromEvents = eventLaunches[key] ?: 0
            val bestParsed = listOfNotNull(iv, hm).maxByOrNull { it.totalMs }
            perUser[key] = when {
                bestParsed == null -> PkgAgg(key.third, fromEvents, launchesFromEvents)
                fromEvents > bestParsed.totalMs -> PkgAgg(
                    key.third,
                    fromEvents,
                    // 启动数取较大：事件流的 RESUMED 计数比跨天分摊过的 appLaunchCount 更贴近实际
                    maxOf(launchesFromEvents, bestParsed.launches)
                )
                else -> bestParsed
            }
        }
        // 4) 总量约束（真机反馈：米家 8h27 + 屏迹 4h36 + 桌面 28min = 13h31 > 屏幕 11h09）
        //
        //    同一时刻只可能有一个应用在前台（画中画/分屏的量级远小于此），所以
        //    「某天全部应用时长之和」在物理上必须 ≤ 该天屏幕时长。
        //
        //    MIUI 的 `totalTimeUsed` 把后台常驻、画中画、前台服务都算进来，而且跨天
        //    不重置——真机实测同一个包在日块里出现过 148h、914h 这种荒谬值。一旦合计
        //    撑破屏幕时长，说明**该天的 In-memory 整体不可信**，整天退回事件流推导值
        //    （事件流是 ACTIVITY_RESUMED→PAUSED 的配对，天然串行，不可能超额）。
        //
        //    宁可少报：事件流覆盖不到的时段就是没有数据，页面会如实显示；但不能给用户
        //    看一组「加起来比屏幕还长」的数字，那等于告诉用户整个统计都不可信。
        val dayAppTotalMs = perUser.entries
            .groupBy({ it.key.second }) { it.value.totalMs }
            .mapValues { (_, v) -> v.sum() }
        // 显式 today 模式（批 6b 的「今日」语义）把整个窗口的 In-memory 都归到当天，
        // 与「当天屏幕时长」本来就不是同一量纲，套总量约束只会把数据全丢了。
        val constrained = if (today != null) perUser else mutableMapOf<Triple<Int, LocalDate, String>, PkgAgg>()
        if (today == null) for ((key, agg) in perUser) {
            val day = key.second
            val baseScreenMin = (unlockDay[day]?.takeIf { it > 0.0 } ?: screenDay[day] ?: 0.0)
            val screenMs = (baseScreenMin * 60_000).toLong()
            val total = dayAppTotalMs[day] ?: 0L
            val overScreen = screenMs > 0 && total > screenMs * (1 + APP_TOTAL_OVER_SCREEN_SLACK)
            if (!overScreen) {
                constrained[key] = agg
                continue
            }
            val fromEvents = eventForegroundMs[key] ?: 0L
            if (fromEvents > 0L) {
                constrained[key] = PkgAgg(key.third, fromEvents, eventLaunches[key] ?: 0)
            }
        }
        // 5) 跨账户求和 → 一行一日一包；滤 0 时长
        val appRows = constrained.entries
            .groupBy({ it.key.second to it.key.third }) { it.value }
            .map { (datePkg, rows) ->
                AppUsageRow(
                    date = datePkg.first,
                    pkg = datePkg.second,
                    totalMs = rows.sumOf { it.totalMs },
                    launches = rows.sumOf { it.launches }
                )
            }
            .filter { it.totalMs > 0 }

        // ---------- 组装 ----------
        val dates = (screenDay.keys + unlockCount.keys + launchCount.keys).toSortedSet()
        val days = dates.associateWith { d ->
            DayMetrics(
                screenMin = (screenDay[d] ?: 0.0).roundToInt(),
                screenUnlockMin = (unlockDay[d] ?: 0.0).roundToInt(),
                unlocks = unlockCount[d] ?: 0,
                launches = launchCount[d] ?: 0,
                longestSessionMin = (longestDay[d] ?: 0.0).roundToInt()
            )
        }
        val hourMinutes = hourMatrix.mapValues { (_, v) -> v.map { it.roundToInt() } }

        // D-07 Review 修复（P1-2）：checkin 与 human 各自独立进 ScreenStreamAudit，严禁跨通道混拼起止时间；
        // checkin 有屏幕事件且未超 28h 时优先采用毫秒级 checkin 窗口（避免 human 1s 精度误杀毫秒配对），
        // 仅当 checkin 无屏幕事件（如 HyperOS）或窗口失效时独立采用 human 通道窗口；异常截断日保守保留。
        val checkinAudit = ScreenStreamAudit.audit(
            events = checkinEvents.map { ScreenStateEvent(it.ms, it.type, it.user) },
            zone = zone,
            capturedAtMs = capturedAtMs ?: checkinEvents.maxOfOrNull { it.ms }
        )
        val humanAudit = ScreenStreamAudit.audit(
            events = humanEvents.map { ScreenStateEvent(it.ms, it.type, it.user) },
            zone = zone,
            capturedAtMs = capturedAtMs ?: humanEvents.maxOfOrNull { it.ms }
        )
        val observedWindow = checkinAudit.window ?: humanAudit.window
        val baseTruncatedDates = if (checkinAudit.window != null) {
            checkinAudit.truncatedDates
        } else {
            checkinAudit.truncatedDates + humanAudit.truncatedDates
        }
        val truncatedScreenDates = baseTruncatedDates + foreground.liveClosedDates

        return ParseResult(
            days = days,
            hourMinutes = hourMinutes,
            appUsage = appRows,
            // 区间层是秒粒度（intervalEvents 已 /1000），入会话表前回乘毫秒
            // 入库的会话必须与日矩阵同源（含应用前台区间 + 已并集），否则
            // IngestPipeline 用会话表重算的日聚合 / 小时矩阵又会退回「只有 SCREEN 事件」，
            // 屏幕时长补全了、时段分布却还停在旧口径上（真机：7 天时段合计 30h vs 屏幕 103h）
            screenSessions = normalizedScreens.map { SessionSpan(it.first * 1000, it.second * 1000) },
            keyguardSessions = kg.map { SessionSpan(it.first * 1000, it.second * 1000) },
            unlockEvents = counting.filter { it.type == "KEYGUARD_HIDDEN" }.map { UnlockEvent(it.ms) },
            notificationEvents = counting
                .filter { it.type == "NOTIFICATION_INTERRUPTION" || it.type == "NOTIFICATION_SEEN" }
                .map {
                    NotificationEvent(
                        occurredAtMs = it.ms,
                        type = if (it.type == "NOTIFICATION_SEEN") NotificationType.SEEN
                        else NotificationType.INTERRUPTION,
                        pkg = it.pkg,
                        channelId = it.channelId
                    )
                },
            usageWindows = usageWindowRows,
            screenEvidence = evidenceRows,
            rawEventMinMs = merged.minOfOrNull { it.ms },
            rawEventMaxMs = merged.maxOfOrNull { it.ms },
            observedWindow = observedWindow,
            truncatedScreenDates = truncatedScreenDates,
            liveClosedDates = foreground.liveClosedDates,
            mirrorAudit = converged.audit
        )
    }

    /**
     * 双源多重集合合并（§2.2 坑 2）：按 (user, 秒, type, pkg) 分组，
     * 取两源条数的较大值（整边），毫秒逐条保留。checkin 条数相等时优先。
     */
    private fun mergeCountingEvents(a: List<RawEvent>, b: List<RawEvent>): List<RawEvent> {
        val key: (RawEvent) -> List<Any> = { listOf(it.user, it.ms / 1000, it.type, it.pkg) }
        val ga = a.groupBy(key)
        val gb = b.groupBy(key)
        return (ga.keys + gb.keys).flatMap { k ->
            val la = ga[k].orEmpty().sortedBy { it.ms }
            val lb = gb[k].orEmpty().sortedBy { it.ms }
            if (la.size >= lb.size) la else lb
        }.sortedBy { it.ms }
    }

    /**
     * 系统镜像事件**跨账户**收敛（返修 P0-1）：同 (type, pkg) 内不同 user、
     * |Δt| ≤ 1000ms 的视为同一物理事件（各 profile 同源广播），保留最早一条；
     * 同一 user 的相邻事件不合并（「逐条输出」语义，同账户快速重复解锁保留）。
     * **只作用于 MIRROR_TYPES**——应用级事件保持多重集合，同秒多条真实通知不丢（CR-01 红线）。
     */
    private data class ConvergedEvents(
        val events: List<RawEvent>,
        val audit: MirrorConvergenceReport
    )

    private fun convergeMirrorEvents(events: List<RawEvent>, dumpUserCount: Int): ConvergedEvents {
        val (mirror, app) = events.partition { it.type in MIRROR_TYPES }
        val kept = mirror
            .groupBy { it.type to it.pkg }
            .flatMap { (_, group) ->
                val sorted = group.sortedBy { it.ms }
                val result = mutableListOf<RawEvent>()
                for (e in sorted) {
                    val duplicated = result.any {
                        it.user != e.user && kotlin.math.abs(it.ms - e.ms) <= MIRROR_TOLERANCE_MS
                    }
                    if (!duplicated) result.add(e)
                }
                result
            }
        val rawByType = mirror.groupingBy { it.type }.eachCount()
        val keptByType = kept.groupingBy { it.type }.eachCount()
        val perTypeCounts = (rawByType.keys + keptByType.keys).associateWith { type ->
            (rawByType[type] ?: 0) to (keptByType[type] ?: 0)
        }
        val audit = MirrorConvergenceAudit.evaluateByType(
            dumpUserCount = dumpUserCount,
            perTypeCounts = perTypeCounts
        )
        return ConvergedEvents(
            events = (kept + app).sortedBy { it.ms },
            audit = audit
        )
    }

    /**
     * In-memory 窗口跨天时，把包时长按天分摊的权重（和为 1）。
     *
     * 真机（小米 2407FRK8EC / Android 16）的 `In-memory daily stats` 窗口是
     * `2026/11/10 09:15 – 2026/11/11 08:55`，约 23.7 小时、横跨两天；而
     * `totalTimeUsed` 是**整段累计**，系统不告诉你怎么分到两天。
     *
     * 不分摊的后果（实测）：23 小时的累计全压到后一天 → 单日应用合计 1420 分钟，
     * 而当天屏幕时长只有 538 分钟 → 入库自洽性校验判定脏数据、整日丢弃 →
     * 「屏幕时长有数、应用排行空白」，同时前一天的应用明细凭空消失。
     *
     * 权重取**当天屏幕时长**：应用在前台的时间与屏幕亮着的时间强相关，比按窗口
     * 时长均摊更接近真实。某日没有屏幕数据时退回「窗口与该日的重叠时长」。
     */
    private fun dayWeights(
        range: Pair<Long, Long>,
        screenDay: Map<LocalDate, Double>,
        zone: ZoneId,
        fallbackDate: LocalDate
    ): Map<LocalDate, Double> {
        val (startMs, endMs) = range
        val last = Instant.ofEpochMilli(endMs).atZone(zone).toLocalDate()
        var d = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
        val days = mutableListOf<LocalDate>()
        while (!d.isAfter(last)) {
            days.add(d)
            d = d.plusDays(1)
        }
        val raw = days.associateWith { date ->
            val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val overlapMin =
                (minOf(endMs, dayEnd) - maxOf(startMs, dayStart)).coerceAtLeast(0L) / 60_000.0
            val screen = screenDay[date] ?: 0.0
            if (screen > 0) minOf(screen, overlapMin) else overlapMin
        }
        val total = raw.values.sum()
        return if (total > 0) raw.mapValues { it.value / total } else mapOf(fallbackDate to 1.0)
    }

    /**
     * 从事件流推导「(user, 自然日, 包) → 前台毫秒数」与启动次数。
     *
     * 配对规则（与降级通道 [com.screentrace.app.data.pull.ForegroundBucketer] 同一套思路，
     * 但这里是解析器内部的毫秒级事件，不复用它的 Pull 模型）：
     * - 每个 user **各自**维护一个「当前前台应用」：分身与主空间是两套独立前台栈；
     * - `ACTIVITY_RESUMED` 换应用时，用**新应用进入前台的时刻**收尾上一段——
     *   不能等 PAUSED，真机上进程被杀时根本没有 PAUSED，等它会一路延伸到窗口末尾；
     * - `ACTIVITY_PAUSED` / `ACTIVITY_STOPPED` 只在该包正是当前前台时收尾；
     * - 尾部未闭合的 `ACTIVITY_RESUMED` 仅保留启动次数，绝不延展至 `endMs`（R11 裁断二）。
     *
     * 跨零点按自然日切开：23:50 用到 00:10 必须拆成两天的 10 分钟与 10 分钟，
     * 否则单日应用合计会凭空多出一截（与自洽性校验冲突）。
     */
    private data class ChannelScreenResult(
        val screensSec: List<Pair<Long, Long>>,
        val screensMs: List<Pair<Long, Long>>,
        val kgSec: List<Pair<Long, Long>>,
        val anchorsMs: List<Long>,
        val kgAnchorsMs: List<Long>
    )

    /**
     * 单通道屏幕与锁屏状态机配对（R11 裁断一）：
     * - 仅在单通道内执行跨账户 ±1000ms 镜像收敛后配对；
     * - 流内连续非镜像 `ON -> ON` 将旧孤儿 `ON` 记为 `ANCHOR_ONLY` 并切换为新 `ON`；
     * - 尾部未闭合 `ON` 无条件记为 `ANCHOR_ONLY`，绝不延伸到后续事件伪造时长。
     */
    private fun pairChannelScreensAndKeyguard(events: List<RawEvent>): ChannelScreenResult {
        if (events.isEmpty()) {
            return ChannelScreenResult(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        }
        val screenEvents = events.filter {
            it.type == "SCREEN_INTERACTIVE" || it.type == "SCREEN_NON_INTERACTIVE"
        }
        val convergedScreens = screenEvents
            .groupBy { it.type }
            .flatMap { (_, group) ->
                val sorted = group.sortedWith(compareBy<RawEvent>({ it.ms }, { it.user }))
                val kept = mutableListOf<RawEvent>()
                for (e in sorted) {
                    val mirrored = kept.any {
                        it.user != e.user && abs(it.ms - e.ms) <= MIRROR_TOLERANCE_MS
                    }
                    if (!mirrored) kept.add(e)
                }
                kept
            }
            .sortedWith(
                compareBy<RawEvent>(
                    { it.ms },
                    { if (it.type == "SCREEN_NON_INTERACTIVE") 0 else 1 },
                    { it.user }
                )
            )

        val screensSec = mutableListOf<Pair<Long, Long>>()
        val screensMs = mutableListOf<Pair<Long, Long>>()
        val anchorsMs = mutableListOf<Long>()
        var onMs: Long? = null
        for (e in convergedScreens) {
            if (e.type == "SCREEN_INTERACTIVE") {
                val prevOn = onMs
                if (prevOn == null) {
                    onMs = e.ms
                } else if (e.ms - prevOn > MIRROR_TOLERANCE_MS) {
                    anchorsMs.add(prevOn)
                    onMs = e.ms
                }
            } else {
                val prevOn = onMs
                if (prevOn != null) {
                    if (e.ms > prevOn) {
                        screensSec.add(prevOn / 1000 to e.ms / 1000)
                        screensMs.add(prevOn to e.ms)
                    }
                    onMs = null
                }
            }
        }
        onMs?.let { anchorsMs.add(it) }

        val kgEvents = events
            .asSequence()
            .filter { it.type == "KEYGUARD_SHOWN" || it.type == "KEYGUARD_HIDDEN" }
            .map { it.ms / 1000 to it.type }
            .distinct()
            .sortedWith(compareBy<Pair<Long, String>>({ it.first }, { if (it.second == "KEYGUARD_HIDDEN") 0 else 1 }))
            .toList()
        val kgSec = mutableListOf<Pair<Long, Long>>()
        val kgAnchorsMs = mutableListOf<Long>()
        var kgOn: Long? = null
        for ((sec, type) in kgEvents) {
            when (type) {
                "KEYGUARD_SHOWN" -> {
                    val prevKg = kgOn
                    if (prevKg == null) {
                        kgOn = sec
                    } else if (sec - prevKg > 1L) {
                        // 连续未闭合 KEYGUARD_SHOWN：旧孤儿仅记诊断锚点，绝不延伸扣减亮屏时长
                        kgAnchorsMs.add(prevKg * 1000L)
                        kgOn = sec
                    }
                }
                "KEYGUARD_HIDDEN" -> {
                    val prevKg = kgOn
                    if (prevKg != null) {
                        if (sec > prevKg) kgSec.add(prevKg to sec)
                        kgOn = null
                    }
                }
            }
        }
        // P2-1 修复：尾部未闭合 KEYGUARD_SHOWN 绝不延伸至 channelLastSec 扣减 screenUnlockMin/小时分布，
        // 仅记录为 KEYGUARD ANCHOR_ONLY 诊断证据
        kgOn?.let { openKgSec -> kgAnchorsMs.add(openKgSec * 1000L) }
        return ChannelScreenResult(screensSec, screensMs, kgSec, anchorsMs, kgAnchorsMs)
    }

    /**
     * 计算 checkin 离散块边界时间戳：
     * - 同账户相邻 RawInterval 不连续（`next.beginMs - prev.endMs > 60_000L`）时记录断档边界；
     * - 区间块内完全无事件时记录该块起点为断档边界，防止跨空块桥接未闭合前台。
     */
    private fun computeCheckinBlockBreaks(
        intervals: List<RawInterval>,
        checkinEvents: List<RawEvent>
    ): List<Long> {
        if (intervals.isEmpty()) return emptyList()
        val breaks = mutableSetOf<Long>()
        val eventMsByUser = checkinEvents.groupBy({ it.user }) { it.ms }
        for ((user, userIntervals) in intervals.groupBy { it.user }) {
            val sorted = userIntervals.sortedWith(compareBy<RawInterval>({ it.beginMs }, { it.endMs }))
            val evTimes = eventMsByUser[user].orEmpty()
            for (i in sorted.indices) {
                val cur = sorted[i]
                if (evTimes.none { it in cur.beginMs..cur.endMs }) {
                    breaks.add(cur.beginMs)
                }
                if (i > 0) {
                    val prev = sorted[i - 1]
                    if (cur.beginMs - prev.endMs > 60_000L) {
                        breaks.add(prev.endMs)
                    }
                }
            }
        }
        return breaks.sorted()
    }

    private data class ForegroundResult(
        val ms: Map<Triple<Int, LocalDate, String>, Long>,
        val launches: Map<Triple<Int, LocalDate, String>, Int>,
        /** 原始前台区间（秒），用于并入屏幕会话 */
        val spans: List<Pair<Long, Long>>,
        /** 按 (user, pkg) 记录的毫秒级闭合前台区间，用于跨通道按时间区间并集去重合并（P2-2） */
        val pkgSpans: Map<Pair<Int, String>, List<Pair<Long, Long>>> = emptyMap(),
        /** 方案 2（四道门禁）：经 Currently Active 实时封口涉及的自然日，强制并入 truncatedScreenDates（必为 PARTIAL）。 */
        val liveClosedDates: Set<LocalDate> = emptySet()
    )

    /**
     * P2-2 修复：双通道前台时长按 (user, pkg) 原始时间区间执行 [SessionUnion.union] 并集去重，
     * 再按自然日切分汇总毫秒数，既不丢失双通道非重叠时段，也不重复计算重叠时段。
     */
    private fun mergeChannelForegrounds(
        a: ForegroundResult,
        b: ForegroundResult,
        zone: ZoneId
    ): ForegroundResult {
        val ms = mutableMapOf<Triple<Int, LocalDate, String>, Long>()
        val mergedPkgSpans = mutableMapOf<Pair<Int, String>, List<Pair<Long, Long>>>()
        for (key in a.pkgSpans.keys + b.pkgSpans.keys) {
            val combined = (a.pkgSpans[key].orEmpty() + b.pkgSpans[key].orEmpty())
                .map { SessionUnion.Span(it.first, it.second) }
            val unioned = SessionUnion.union(combined)
            mergedPkgSpans[key] = unioned.map { it.startMs to it.endMs }
            for (span in unioned) {
                addSpanToDay(ms, key.first, key.second, span.startMs, span.endMs, zone)
            }
        }
        val launches = mutableMapOf<Triple<Int, LocalDate, String>, Int>()
        for (k in a.launches.keys + b.launches.keys) {
            launches[k] = maxOf(a.launches[k] ?: 0, b.launches[k] ?: 0)
        }
        return ForegroundResult(
            ms = ms,
            launches = launches,
            spans = a.spans + b.spans,
            pkgSpans = mergedPkgSpans,
            liveClosedDates = a.liveClosedDates + b.liveClosedDates
        )
    }

    private fun foregroundFromEvents(
        events: List<RawEvent>,
        zone: ZoneId,
        e1ScreensMs: List<Pair<Long, Long>>,
        blockBreaksMs: List<Long>,
        capturedAtMs: Long? = null,
        currentlyActiveByUser: Map<Int, Set<String>> = emptyMap()
    ): ForegroundResult {
        val ms = mutableMapOf<Triple<Int, LocalDate, String>, Long>()
        val launches = mutableMapOf<Triple<Int, LocalDate, String>, Int>()
        val spans = mutableListOf<Pair<Long, Long>>()
        val pkgSpans = mutableMapOf<Pair<Int, String>, MutableList<Pair<Long, Long>>>()
        fun recordClosedSpan(user: Int, pkg: String, startMs: Long, endMs: Long) {
            if (endMs <= startMs) return
            spans.add(startMs / 1000 to endMs / 1000)
            pkgSpans.getOrPut(user to pkg) { mutableListOf() }.add(startMs to endMs)
            addSpanToDay(ms, user, pkg, startMs, endMs, zone)
        }

        // 稳定按时间戳排序：同毫秒/同秒事件严格保留原始日志因果序，
        // 严禁把同秒内的 `RESUMED -> PAUSED/STOPPED -> SCREEN_NON_INTERACTIVE` 倒排成悬空 `RESUMED`
        //（真机 human dump 仅精确到秒，倒排会把 0 秒闪现拉长到下一次息屏/切包）。
        val sorted = events.asSequence()
            .filter {
                it.type == "SCREEN_NON_INTERACTIVE" ||
                    it.type == "SCREEN_INTERACTIVE" ||
                    it.type == "ACTIVITY_RESUMED" ||
                    it.type == "ACTIVITY_PAUSED" ||
                    it.type == "ACTIVITY_STOPPED"
            }
            .sortedBy { it.ms }
            .toList()

        val silentGapMaxMs = 6L * 3600L * 1000L
        fun inE1(startMs: Long, endMs: Long): Boolean =
            e1ScreensMs.any { (s, t) ->
                startMs >= s - MIRROR_TOLERANCE_MS && endMs <= t + MIRROR_TOLERANCE_MS
            }

        fun hasBlockBreakBetween(fromMs: Long, toMs: Long): Boolean =
            blockBreaksMs.any { it > fromMs && it <= toMs }

        /**
         * P2-3 修复：仅接受紧邻交接窗口（`<= HANDOFF_PAUSE_WINDOW_MS = 2s`）内到达、
         * 且位于同包任何下一次 `ACTIVITY_RESUMED` 之前的 `PAUSED`/`STOPPED` 作为手势交接延迟闭合证据；
         * 超过 2 秒的未来 `PAUSED` 或新会话的 `PAUSED` 绝不反向确认旧区间。
         */
        fun hasImmediateHandoffClose(startIdx: Int, user: Int, pkg: String): Boolean {
            val anchorMs = sorted[startIdx].ms
            var scanPrevMs = anchorMs
            for (j in (startIdx + 1) until sorted.size) {
                val ev = sorted[j]
                if (ev.ms - anchorMs > HANDOFF_PAUSE_WINDOW_MS) return false
                if (hasBlockBreakBetween(scanPrevMs, ev.ms)) return false
                scanPrevMs = ev.ms
                if (ev.type == "SCREEN_NON_INTERACTIVE") return false
                if (ev.type == "SCREEN_INTERACTIVE" && ev.ms - anchorMs > MIRROR_TOLERANCE_MS) return false
                if (ev.user == user && ev.pkg == pkg) {
                    if (ev.type == "ACTIVITY_RESUMED") return false
                    if (ev.type == "ACTIVITY_PAUSED" || ev.type == "ACTIVITY_STOPPED") return true
                }
            }
            return false
        }

        val usersWithScreenInteractive = sorted.asSequence()
            .filter { it.type == "SCREEN_INTERACTIVE" }
            .map { it.user }
            .toSet()

        val open = mutableMapOf<Int, RawEvent>() // user → 当前前台的 RESUMED 事件
        // 被异包手势切换/浮窗暂时压后台的 Activity（按 (user, pkg, instanceId) 挂起，等待自身同 instanceId 的 PAUSED/STOPPED）
        val suspended = mutableMapOf<Triple<Int, String, String>, RawEvent>()
        val lastPausedMs = mutableMapOf<Pair<Int, String>, Long>() // (user, pkg) → 最近一次 PAUSED 时间戳
        var prevEvMs: Long? = null

        for (idx in sorted.indices) {
            val e = sorted[idx]
            val lastMs = prevEvMs
            if (lastMs != null) {
                if (hasBlockBreakBetween(lastMs, e.ms)) {
                    open.clear()
                    suspended.clear()
                } else if (e.ms - lastMs > silentGapMaxMs) {
                    for ((u, prev) in open.entries.toList()) {
                        if (!inE1(prev.ms, e.ms)) open.remove(u)
                    }
                    for ((k, sp) in suspended.entries.toList()) {
                        if (!inE1(sp.ms, e.ms)) suspended.remove(k)
                    }
                }
            }
            prevEvMs = e.ms

            when (e.type) {
                "SCREEN_NON_INTERACTIVE" -> {
                    for (prev in open.values) {
                        recordClosedSpan(prev.user, prev.pkg, prev.ms, e.ms)
                    }
                    open.clear()
                    // 被压住且未收到自身 PAUSED/STOPPED 的条目绝不延伸到息屏（防进程被杀后伪造时长）
                    suspended.clear()
                }
                "SCREEN_INTERACTIVE" -> {
                    // 仅清理当前用户自身的开放会话（以及没有独立 SCREEN_INTERACTIVE 流的用户）；
                    // 防止 user=999 开机延迟 2s 到达的镜像 SCREEN_INTERACTIVE 误杀 user=0 已开始的前台会话。
                    for ((u, prev) in open.entries.toList()) {
                        if ((u == e.user || u !in usersWithScreenInteractive) &&
                            e.ms - prev.ms > MIRROR_TOLERANCE_MS
                        ) {
                            open.remove(u)
                        }
                    }
                    for ((k, sp) in suspended.entries.toList()) {
                        if ((sp.user == e.user || sp.user !in usersWithScreenInteractive) &&
                            e.ms - sp.ms > MIRROR_TOLERANCE_MS
                        ) {
                            suspended.remove(k)
                        }
                    }
                }
                "ACTIVITY_RESUMED" -> {
                    // 非重入守卫：同 (user, pkg) 再次进入前台时，作废尚未闭合的旧挂起实例，绝不用新会话的 PAUSED 反向确认旧段
                    for (k in suspended.keys.filter { it.first == e.user && it.second == e.pkg }) {
                        suspended.remove(k)
                    }
                    val prev = open[e.user]
                    if (prev != null && prev.pkg != e.pkg) {
                        val immediateHandoff = hasImmediateHandoffClose(idx, prev.user, prev.pkg)
                        val hasEvidence = inE1(prev.ms, e.ms) || immediateHandoff
                        if (hasEvidence) {
                            recordClosedSpan(prev.user, prev.pkg, prev.ms, e.ms)
                            if (!immediateHandoff && prev.instanceId != null) {
                                // E1 内非紧邻交接（如取消手势上滑/浮窗）：保留剩余段至自身 PAUSED/STOPPED
                                suspended[Triple(prev.user, prev.pkg, prev.instanceId)] = prev.copy(ms = e.ms)
                            }
                        } else if (prev.instanceId != null) {
                            // 无 E1 兜底且交接窗口 >2s（如 HyperOS QuickStep 悬停 3s）：挂起等待同 instanceId 闭合事件
                            suspended[Triple(prev.user, prev.pkg, prev.instanceId)] = prev
                        }
                        open[e.user] = e
                        val key = Triple(e.user, Instant.ofEpochMilli(e.ms).atZone(zone).toLocalDate(), e.pkg)
                        launches[key] = (launches[key] ?: 0) + 1
                    } else if (prev == null) {
                        open[e.user] = e
                        val key = Triple(e.user, Instant.ofEpochMilli(e.ms).atZone(zone).toLocalDate(), e.pkg)
                        launches[key] = (launches[key] ?: 0) + 1
                    } else {
                        // 无 E1 保护且同包重复 RESUMED 间隔 > 60s 时重置起点，防跨夜孤儿虚增
                        if (!inE1(prev.ms, e.ms) && e.ms - prev.ms > 60_000L) {
                            open[e.user] = e
                        } else if (prev.instanceId != null && e.instanceId != null && prev.instanceId != e.instanceId) {
                            // 同包内切到新 Activity（无中间 PAUSED）：保留原起点 prev.ms，
                            // 更新活跃 instanceId 为新 Activity，防旧 Activity 迟到 PAUSED/STOPPED 误关新会话
                            open[e.user] = prev.copy(instanceId = e.instanceId)
                        }
                    }
                }
                else -> {
                    val prev = open[e.user]
                    if (e.type == "ACTIVITY_PAUSED") {
                        lastPausedMs[e.user to e.pkg] = e.ms
                    }
                    // 同秒内同包切 Activity（PAUSED(A) -> RESUMED(B) -> STOPPED(A)）：
                    // 若本秒已出现同包 PAUSED 且当前 open 是本秒刚打开的新 RESUMED，
                    // 则尾随 STOPPED 属于旧 Activity A，不得误杀刚打开的新 Activity B。
                    val isTrailingStopOfPreviousActivity =
                        e.type == "ACTIVITY_STOPPED" &&
                            prev != null &&
                            prev.pkg == e.pkg &&
                            prev.ms == e.ms &&
                            lastPausedMs[e.user to e.pkg] == e.ms
                    // P1 修复：当双方均携带 instanceId 且不相等时，e 属于同包旧 Activity 的迟到 PAUSED/STOPPED，
                    // 严禁提前关闭当前活跃的新 Activity 会话
                    val instanceMismatch =
                        prev != null &&
                            prev.instanceId != null &&
                            e.instanceId != null &&
                            prev.instanceId != e.instanceId
                    if (!isTrailingStopOfPreviousActivity && !instanceMismatch && prev != null && prev.pkg == e.pkg) {
                        recordClosedSpan(prev.user, prev.pkg, prev.ms, e.ms)
                        open.remove(e.user)
                    } else if (!isTrailingStopOfPreviousActivity && e.instanceId != null) {
                        val sp = suspended.remove(Triple(e.user, e.pkg, e.instanceId))
                        if (sp != null) {
                            recordClosedSpan(sp.user, sp.pkg, sp.ms, e.ms)
                        }
                    }
                }
            }
        }
        // 方案 2（四道硬门禁）：仅当本机实时拉取（capturedAtMs != null）且系统 dump 明确输出
        // `Currently Active:` 包含当前活跃 open[user].pkg，且时间合法无块断档、跨度 <= 6h 时，
        // 才将当前进行中会话临时封口至 capturedAtMs；涉及日期强制记入 liveClosedDates（落库必为 PARTIAL）。
        // 离线导入 / 无 Currently Active 证据 / suspended 挂起栈 100% 沿用 R11 尾部不延展红线。
        val liveClosedDates = mutableSetOf<LocalDate>()
        if (capturedAtMs != null && currentlyActiveByUser.isNotEmpty()) {
            for ((u, prev) in open) {
                val activePkgs = currentlyActiveByUser[u].orEmpty()
                if (prev.pkg !in activePkgs) continue
                if (capturedAtMs <= prev.ms) continue
                if (capturedAtMs - prev.ms > silentGapMaxMs) continue
                if (hasBlockBreakBetween(prev.ms, capturedAtMs)) continue
                recordClosedSpan(prev.user, prev.pkg, prev.ms, capturedAtMs)
                var d = Instant.ofEpochMilli(prev.ms).atZone(zone).toLocalDate()
                val endDate = Instant.ofEpochMilli(capturedAtMs).atZone(zone).toLocalDate()
                while (!d.isAfter(endDate)) {
                    liveClosedDates.add(d)
                    d = d.plusDays(1)
                }
            }
        }
        return ForegroundResult(ms, launches, spans, pkgSpans, liveClosedDates)
    }

    /** 把 [startMs, endMs) 按自然日切碎后累加到 [out]（毫秒）。 */
    private fun addSpanToDay(
        out: MutableMap<Triple<Int, LocalDate, String>, Long>,
        user: Int,
        pkg: String,
        startMs: Long,
        endMs: Long,
        zone: ZoneId
    ) {
        if (endMs <= startMs) return
        var cur = startMs
        while (cur < endMs) {
            val date = Instant.ofEpochMilli(cur).atZone(zone).toLocalDate()
            val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val segEnd = minOf(endMs, dayEnd)
            val key = Triple(user, date, pkg)
            out[key] = (out[key] ?: 0L) + (segEnd - cur)
            cur = segEnd
        }
    }

    /** §2.2 坑 1：两段式 "MM:SS" 是分:秒，三段式才是时:分:秒；单行坏 token 返回 null 跳过，不炸整次拉取。 */
    private fun durMs(text: String): Long? {
        val parts = text.split(":").map { it.toIntOrNull() ?: return null }
        val (h, m, s) = when (parts.size) {
            3 -> Triple(parts[0], parts[1], parts[2])
            2 -> Triple(0, parts[0], parts[1])
            else -> return null
        }
        if (h < 0 || m < 0 || s < 0) return null
        return (h * 3600L + m * 60L + s) * 1000L
    }

    private fun LocalDateTimeMs(text: String, zone: ZoneId): Long =
        java.time.LocalDateTime.parse(text, HUMAN_TIME).atZone(zone).toInstant().toEpochMilli()

    private fun nextDayStartSec(sec: Long, zone: ZoneId): Long {
        val date = Instant.ofEpochMilli(sec * 1000).atZone(zone).toLocalDate().plusDays(1)
        return date.atStartOfDay(zone).toInstant().toEpochMilli() / 1000
    }

    private fun nextHourStartSec(sec: Long, zone: ZoneId): Long {
        val t = Instant.ofEpochMilli(sec * 1000).atZone(zone)
        return t.toLocalDate().atTime(t.hour, 0).atZone(zone).toInstant().toEpochMilli() / 1000 + 3600
    }
}
