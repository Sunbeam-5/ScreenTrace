package com.screentrace.app.data.backup

import androidx.room.withTransaction
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.data.IngestSanity
import com.screentrace.app.data.SessionUnion
import com.screentrace.app.data.SourceArchive
import com.screentrace.app.data.db.AppUsageEntity
import com.screentrace.app.data.db.DataQualityValues
import com.screentrace.app.data.db.DaySummaryEntity
import com.screentrace.app.data.db.DeviceMergeLedgerEntity
import com.screentrace.app.data.db.HourUsageEntity
import com.screentrace.app.data.db.NotificationEventEntity
import com.screentrace.app.data.db.PullLogEntity
import com.screentrace.app.data.db.ScreenEvidenceEntity
import com.screentrace.app.data.db.ScreenSessionEntity
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.db.SourceIds
import com.screentrace.app.data.db.UnlockEventEntity
import com.screentrace.app.data.db.UsageWindowEntity
import com.screentrace.app.data.parse.AppUsageRow
import com.screentrace.app.data.parse.DayMetrics
import com.screentrace.app.data.prefs.PullFrequency
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.prefs.ThemeMode
import com.screentrace.app.data.reminder.ReminderConfig
import com.screentrace.app.theme.ThemeVariant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first

/**
 * TD-06：备份恢复与跨设备合并器（单事务 OVERWRITE / MERGE / mergeAccumulate / 指纹读取）。
 * 所有写操作均在 [ScreenTraceDatabase.withTransaction] 中执行，失败整体回滚。
 */
internal class BackupRestorer(
    private val db: ScreenTraceDatabase,
    private val settings: SettingsStore? = null,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val sourceDeviceId: suspend () -> String = { SourceIds.UNSPECIFIED }
) {

    suspend fun restore(
        file: BackupFile,
        strategy: BackupRepository.Strategy,
        importSettings: Boolean
    ): BackupRepository.RestoreResult = db.withTransaction {
        // CR-28-R1 ⑦：**写入前先归档**——迁移遗留的未归档（''）行归属本库主体来源
        // （副本库＝该副本设备、本机库＝本机）；只动 '' 行、幂等。副本库没有独立的
        // 启动挂点，挂在这里覆盖全部恢复路径。
        // CR-28-R2 ④：归档失败**必须上抛**（它是恢复前的来源不变量保障）→ 触发整个
        // 恢复事务回滚、原数据不变；不得 runCatching 静默吞掉后带病继续恢复。
        SourceArchive.archive(db, sourceDeviceId(), emptySet(), zone)
        val result = when (strategy) {
            BackupRepository.Strategy.OVERWRITE -> overwrite(file)
            BackupRepository.Strategy.MERGE -> merge(file)
        }
        val settingsRestored = if (importSettings) applySettings(file.settings) else false
        result.copy(settingsRestored = settingsRestored)
    }

    private suspend fun overwrite(file: BackupFile): BackupRepository.RestoreResult {
        db.daySummaryDao().deleteAll()
        db.appUsageDao().deleteAll()
        db.hourUsageDao().deleteAll()
        db.pullLogDao().deleteAll()
        db.unlockEventDao().deleteAll()
        db.notificationEventDao().deleteAll()
        db.screenSessionDao().deleteAll()
        db.screenEvidenceDao().deleteAll()
        db.usageWindowDao().deleteAll()

        // CR-28：按来源派生写行（顶层＝导出设备 device.id、sources[] 各归各的；
        // 无 device.id → '__legacy__'，绝不归导入设备）
        var total = 0
        for ((src, rows) in sourceGroupsOf(file)) {
            insertDaySummaries(rows.daySummary, src)
            insertAppUsage(rows.appUsage, src)
            insertHourUsage(rows.hourUsage, src)
            db.unlockEventDao().insertIgnore(
                rows.unlockEvent.map { UnlockEventEntity(it.occurredAtMs, src, it.seq) }
            )
            db.notificationEventDao().insertIgnore(
                rows.notificationEvent.map {
                    NotificationEventEntity(it.occurredAtMs, it.type, it.pkg, it.channelId, src, it.seq)
                }
            )
            db.screenSessionDao().insert(
                rows.screenSession.map { ScreenSessionEntity(it.startMs, it.endMs, it.kind, src) }
            )
            insertEvidenceAndWindows(rows, src)
            total += rows.daySummary.size + rows.appUsage.size + rows.hourUsage.size +
                rows.unlockEvent.size + rows.notificationEvent.size + rows.screenSession.size +
                rows.screenEvidence.size + rows.usageWindow.size
        }
        insertPullLog(file.pullLog)
        // CR-30 §7-30：旧备份里的 app_limit 兼容读取后忽略，不写入也不报错
        total += file.pullLog.size
        return BackupRepository.RestoreResult(added = total, updated = 0, skipped = 0, settingsRestored = false)
    }

    /**
     * CR-28：把**一个来源**的八表分量并入本库——`merge` / `mergeAccumulate` / `sources[]`
     * 的公共核心。
     *
     * - 同来源取大（[BackupMerge]）；跨来源行互不参与对方的合并判定；
     * - **`'__legacy__'` 只增不改**（legacy 只读保护）：本地已有键保留原值，只补本地没有的；
     * - 事件按完整主键 `insertIgnore`（含来源 + `seq`：幂等、同毫秒多条不丢）；
     * - 会话同来源扫线并集（legacy 组不并集、不重算）。
     */
    private suspend fun mergeGroup(src: String, rows: SourceRows): BackupMerge.Report {
        var report = BackupMerge.Report()
        val legacy = src == SourceIds.LEGACY

        val existingDays = db.daySummaryDao().getAll().filter { it.sourceDeviceId == src }.map {
            DaySummaryDto(
                it.date, it.screenMin, it.screenUnlockMin, it.unlocks,
                it.launches, it.longestSessionMin, it.pulledAt, it.screenQuality
            )
        }
        val dayPlan = if (legacy) {
            val have = existingDays.map { it.date }.toSet()
            val fresh = rows.daySummary.filterNot { it.date in have }
            BackupMerge.Plan(fresh, BackupMerge.Report(added = fresh.size))
        } else {
            BackupMerge.daySummaries(existingDays, CrossDeviceMerge.dedupeDaySummaries(rows.daySummary))
        }
        insertDaySummaries(dayPlan.rows, src)
        report += dayPlan.report

        // 评审 P1-1：备份的应用/时段数据同样要过自洽校验（IngestSanity 与拉取入库同口径）。
        // 参照物是**该来源合并后的**日聚合（既有行 + 本次胜出行）。
        val sanityDays = (existingDays + dayPlan.rows).associateBy { it.date }.map { (date, d) ->
            LocalDate.parse(date) to DayMetrics(
                screenMin = d.screenMin,
                screenUnlockMin = d.screenUnlockMin,
                unlocks = d.unlocks,
                launches = d.launches,
                longestSessionMin = d.longestSessionMin
            )
        }.toMap()
        val sanityVerdict = IngestSanity.check(
            days = sanityDays,
            appUsage = rows.appUsage.map {
                AppUsageRow(LocalDate.parse(it.date), it.pkg, it.minutes * 60_000L, it.launches)
            },
            hourMinutes = rows.hourUsage
                .groupBy { it.date }
                .mapKeys { LocalDate.parse(it.key) }
                .mapValues { (_, r) -> (0..23).map { h -> r.firstOrNull { it.hour == h }?.minutes ?: 0 } }
        )
        val badDates = sanityVerdict.droppedDates.toSet()
        val safeApp = rows.appUsage.filterNot { LocalDate.parse(it.date) in badDates }
        val safeHour = rows.hourUsage.filterNot { LocalDate.parse(it.date) in badDates }
        if (sanityVerdict.hasDrops) {
            report += BackupMerge.Report(
                skipped = (rows.appUsage.size - safeApp.size) + (rows.hourUsage.size - safeHour.size)
            )
        }

        if (legacy) {
            val haveApp = db.appUsageDao().getAll().filter { it.sourceDeviceId == src }
                .map { it.date to it.pkg }.toSet()
            val newApp = CrossDeviceMerge.dedupeAppUsage(safeApp).filterNot { (it.date to it.pkg) in haveApp }
            insertAppUsage(newApp, src)
            report += BackupMerge.Report(added = newApp.size)
            val haveHour = db.hourUsageDao().getAll().filter { it.sourceDeviceId == src }
                .map { it.date to it.hour }.toSet()
            val newHour = CrossDeviceMerge.dedupeHourUsage(safeHour).filterNot { (it.date to it.hour) in haveHour }
            insertHourUsage(newHour, src)
            report += BackupMerge.Report(added = newHour.size)
        } else {
            val appPlan = BackupMerge.appUsage(
                db.appUsageDao().getAll().filter { it.sourceDeviceId == src }.map {
                    AppUsageDto(it.date, it.pkg, it.name, it.minutes, it.launches, it.category, it.minutesQuality)
                },
                CrossDeviceMerge.dedupeAppUsage(safeApp)
            )
            insertAppUsage(appPlan.rows, src)
            report += appPlan.report

            val hourPlan = BackupMerge.hourUsage(
                db.hourUsageDao().getAll().filter { it.sourceDeviceId == src }
                    .map { HourUsageDto(it.date, it.hour, it.minutes, it.quality) },
                CrossDeviceMerge.dedupeHourUsage(safeHour)
            )
            insertHourUsage(hourPlan.rows, src)
            report += hourPlan.report
        }

        // 事件：insertIgnore 全部（主键含来源 + 确定性 seq：重复导入幂等、同毫秒多条不丢）
        val unlockRows = rows.unlockEvent.map { UnlockEventEntity(it.occurredAtMs, src, it.seq) }
        db.unlockEventDao().insertIgnore(unlockRows)
        report += BackupMerge.Report(added = unlockRows.size)
        val notifRows = rows.notificationEvent.map {
            NotificationEventEntity(it.occurredAtMs, it.type, it.pkg, it.channelId, src, it.seq)
        }
        db.notificationEventDao().insertIgnore(notifRows)
        report += BackupMerge.Report(added = notifRows.size)

        // 会话：同来源扫线并集；legacy 组只增不并（只读保护）
        if (rows.screenSession.isNotEmpty()) {
            if (legacy) {
                val haveKeys = db.screenSessionDao().getAll().filter { it.sourceDeviceId == src }
                    .map { it.startMs to it.kind }.toSet()
                val newRows = rows.screenSession
                    .map { ScreenSessionEntity(it.startMs, it.endMs, it.kind, src) }
                    .filterNot { (it.startMs to it.kind) in haveKeys }
                db.screenSessionDao().insert(newRows)
                report += BackupMerge.Report(added = newRows.size)
            } else {
                report += mergeSessions(rows.screenSession, src)
            }
        }
        // R11：独立屏幕证据与跨日窗口级应用聚合原样保留、不进会话/日表
        insertEvidenceAndWindows(rows, src)
        report += BackupMerge.Report(added = rows.screenEvidence.size + rows.usageWindow.size)
        return report
    }

    private suspend fun merge(file: BackupFile): BackupRepository.RestoreResult {
        var report = BackupMerge.Report()

        // CR-28：按来源派生逐组并入（顶层＝导出设备、sources[] 各归各的）
        for ((src, rows) in sourceGroupsOf(file)) {
            report += mergeGroup(src, rows)
        }

        // 评审 P2-1 + D-07 Review P1-1：按 (pulledAt, source, sourceDeviceId) 去重，
        // 原样透传 sourceDeviceId（旧备份 null 严禁伪造回填，远端设备 ID 严禁覆写为本机 ID）。
        val existingPullKeys = db.pullLogDao().getAll()
            .map { Triple(it.pulledAt, it.source, it.sourceDeviceId) }
            .toSet()
        val pullRows = file.pullLog
            .filterNot { Triple(it.pulledAt, it.source, it.sourceDeviceId) in existingPullKeys }
            .map {
                PullLogEntity(
                    pulledAt = it.pulledAt,
                    source = it.source,
                    ok = it.ok,
                    note = it.note,
                    collectionStatus = it.collectionStatus,
                    eventWindowStartMs = it.eventWindowStartMs,
                    eventWindowEndMs = it.eventWindowEndMs,
                    sourceDeviceId = it.sourceDeviceId
                )
            }
        pullRows.forEach { db.pullLogDao().insert(it) }
        report += BackupMerge.Report(added = pullRows.size)

        // CR-30 §7-30：app_limit 兼容读取后忽略（不写入本机，也不报错）
        return BackupRepository.RestoreResult(report.added, report.updated, report.skipped, settingsRestored = false)
    }

    /**
     * §4 CR-22 ②：本机库这些日期的日聚合**指纹**（供「是不是同一台机器」判定用）。
     *
     * 只读、不写库；`day_summary` 至多十几天，取全表也不贵。
     */
    suspend fun dayFingerprints(
        dates: Set<String>
    ): Map<String, SameDeviceFingerprint.DayFingerprint> {
        if (dates.isEmpty()) return emptyMap()
        val src = sourceDeviceId()
        return db.daySummaryDao().getAll()
            .filter { it.date in dates }
            // CR-28：「本机库的重叠日期」＝**本机来源行**；该日没有本机行时回退
            // legacy 行（历史混合行＝升级前的本机锅）。其他来源的分量行不参与判定
            // （拿 B 的行比 B 的备份会误判「同一台机器」）。
            .groupBy { it.date }
            .mapValues { (_, rows) ->
                val pick = rows.firstOrNull { it.sourceDeviceId == src }
                    ?: rows.firstOrNull { it.sourceDeviceId == SourceIds.LEGACY }
                    ?: rows.first()
                SameDeviceFingerprint.DayFingerprint.of(
                    DaySummaryDto(
                        pick.date, pick.screenMin, pick.screenUnlockMin, pick.unlocks,
                        pick.launches, pick.longestSessionMin, pick.pulledAt
                    )
                )
            }
    }

    /**
     * §4 CR-22 ②：本机库这些日期的**事件主键集合**（供「是不是同一台机器」判定用）。
     *
     * 同一台机器的事件时间戳到毫秒一致，所以「备份该日事件 ⊆ 本机该日事件」是同机
     * 更早快照的强证据；两台不同手机的事件时间戳不可能重合。
     */
    suspend fun dayEventKeys(
        dates: Set<String>,
        zone: ZoneId
    ): Map<String, SameDeviceFingerprint.DayEventKeys> {
        if (dates.isEmpty()) return emptyMap()
        // CR-28：「本机该日事件」＝本机来源 ∪ legacy（历史混合）事件；
        // 其他来源的分量事件不参与判定（拿 B 的事件比 B 的备份会误判「同一台机器」）。
        val src = sourceDeviceId()
        val mine: (String) -> Boolean = { it == src || it == SourceIds.LEGACY }
        val out = mutableMapOf<String, MutableSet<String>>()
        db.notificationEventDao().getAll().filter { mine(it.sourceDeviceId) }.forEach {
            val date = CrossDeviceMerge.dateOf(it.occurredAtMs, zone)
            if (date in dates) {
                out.getOrPut(date) { mutableSetOf() } += SameDeviceFingerprint.DayEventKeys
                    .ofNotification(it.occurredAtMs, it.type, it.pkg)
            }
        }
        db.unlockEventDao().getAll().filter { mine(it.sourceDeviceId) }.forEach {
            val date = CrossDeviceMerge.dateOf(it.occurredAtMs, zone)
            if (date in dates) {
                out.getOrPut(date) { mutableSetOf() } += SameDeviceFingerprint.DayEventKeys
                    .ofUnlock(it.occurredAtMs)
            }
        }
        return out.mapValues { (_, keys) -> SameDeviceFingerprint.DayEventKeys(keys) }
    }

    /**
     * §5.10 CR-27：某来源设备**已合并过**的日期（Room 账本）。
     */
    suspend fun mergedDatesOf(deviceId: String): Set<String> =
        db.deviceMergeLedgerDao().datesOf(deviceId).toSet()

    suspend fun mergeAccumulate(
        file: BackupFile,
        allowedDates: Set<String>,
        ledgerDeviceId: String = ""
    ): BackupRepository.RestoreResult = db.withTransaction {
        // Phase 2（P1-3）：与 restore() 对齐，跨设备累加合并写库前先确保未归档行幂等归档；
        // 归档失败向上抛出触发整笔合并事务回滚，避免遗留未归档脏状态。
        if (SourceArchive.hasUnarchived(db)) {
            val legacyDates = db.deviceMergeLedgerDao().allDates().toSet() +
                (settings?.let {
                    runCatching { it.mergeLedger.first().values.flatten() }.getOrDefault(emptyList())
                } ?: emptyList())
            SourceArchive.archive(db, sourceDeviceId(), legacyDates, zone)
        }
        var report = BackupMerge.Report()

        // ①②④⑤ CR-28：按**来源分量**写行（累加写入口径废除，跨来源求和只在读侧聚合）。
        // 顶层来源＝备份导出设备身份（旧备份无 device.id 时用账本的目录级来源证据
        // ledgerDeviceId——跨设备合并入口，不算伪造来源）；sources[] 各归各的。
        val legacyId = SourceIds.LEGACY
        val topSrc = file.device?.id ?: ledgerDeviceId.ifEmpty { sourceDeviceId() }
        val groups = buildList {
            add(
                topSrc to SourceRows(
                    file.daySummary, file.appUsage, file.hourUsage,
                    file.screenSession, file.unlockEvent, file.notificationEvent,
                    file.screenEvidence, file.usageWindow
                )
            )
            file.sources.forEach { s ->
                add(
                    (s.device?.id ?: legacyId) to SourceRows(
                        s.daySummary, s.appUsage, s.hourUsage,
                        s.screenSession, s.unlockEvent, s.notificationEvent,
                        s.screenEvidence, s.usageWindow
                    )
                )
            }
        }
        for ((src, rows) in groups) {
            report += mergeGroup(src, rows.allowedIn(allowedDates, zone))
        }

        // ③ 拉取日志：仅追加，按 (pulledAt, source, sourceDeviceId) 去重；
        // D-07 Review P1-1：原样透传 eventWindow 与 sourceDeviceId（旧备份 null 严禁伪造回填）。
        val existingPullKeys = db.pullLogDao().getAll()
            .map { Triple(it.pulledAt, it.source, it.sourceDeviceId) }
            .toSet()
        val pullRows = file.pullLog
            .filterNot { Triple(it.pulledAt, it.source, it.sourceDeviceId) in existingPullKeys }
            .map {
                PullLogEntity(
                    pulledAt = it.pulledAt,
                    source = it.source,
                    ok = it.ok,
                    note = it.note,
                    collectionStatus = it.collectionStatus,
                    eventWindowStartMs = it.eventWindowStartMs,
                    eventWindowEndMs = it.eventWindowEndMs,
                    sourceDeviceId = it.sourceDeviceId
                )
            }
        pullRows.forEach { db.pullLogDao().insert(it) }
        report += BackupMerge.Report(added = pullRows.size)

        // ⑥ 应用限额：**完全不写**——限额是本机用户意图，跨设备合并不搬运（§4）。

        // ⑦ 防重复记账（CR-27）：与上面的数据写入**同一个事务**。
        if (allowedDates.isNotEmpty() && ledgerDeviceId.isNotEmpty()) {
            db.deviceMergeLedgerDao().insert(
                allowedDates.map { DeviceMergeLedgerEntity(ledgerDeviceId, it) }
            )
        }
        BackupRepository.RestoreResult(report.added, report.updated, report.skipped, settingsRestored = false)
    }

    /**
     * §4 / §5.10：会话区间按扫线并集合并，再**重算受影响日期**的日聚合与小时矩阵。
     */
    private suspend fun mergeSessions(
        backup: List<ScreenSessionDto>,
        sourceOverride: String? = null
    ): BackupMerge.Report {
        val src = sourceOverride ?: sourceDeviceId()
        val incoming = backup.map { ScreenSessionEntity(it.startMs, it.endMs, it.kind, src) }
        val grouped = (db.screenSessionDao().getAll() + incoming).groupBy { it.sourceDeviceId }
        if (grouped.isEmpty()) return BackupMerge.Report()

        var added = 0
        var updated = 0
        val out = mutableListOf<ScreenSessionEntity>()
        for ((groupSource, rows) in grouped) {
            // CR-28：同来源扫线并集（跨来源区间永不合并），输出行保留各自来源
            val screen = SessionUnion.unionEntities(rows, ScreenSessionEntity.KIND_SCREEN)
                .map { it.copy(sourceDeviceId = groupSource) }
            val keyguard = SessionUnion.unionEntities(rows, ScreenSessionEntity.KIND_KEYGUARD)
                .map { it.copy(sourceDeviceId = groupSource) }
            out += screen + keyguard

            // CR-28 legacy 只读保护：'__legacy__' 行不参与重算、不被改写
            if (groupSource == SourceIds.LEGACY) continue

            val slices = SessionUnion.daySlices(screen, keyguard, zone)
            if (slices.isEmpty()) {
                added += screen.size + keyguard.size
                continue
            }

            val existingDays = db.daySummaryDao()
                .getBetween("0000-00-00", "9999-99-99")
                .filter { it.sourceDeviceId == groupSource }
                .associateBy { it.date }
            slices.forEach { (date, slice) ->
                val current = existingDays[date.toString()]
                val existingUnlock = current?.screenUnlockMin ?: -1
                val existingHours = db.hourUsageDao().getForDate(date.toString(), groupSource)
                    .associate { it.hour to it.minutes }
                val mergedHours = (0..23).map { hour ->
                    maxOf(slice.hours.getOrElse(hour) { 0 }, existingHours[hour] ?: 0)
                }
                if (current == null) added++ else if (slice.unlockMin > existingUnlock) updated++
                db.daySummaryDao().upsert(
                    DaySummaryEntity(
                        date = date.toString(),
                        screenMin = maxOf(slice.screenMin, current?.screenMin ?: 0),
                        screenUnlockMin = maxOf(slice.unlockMin, current?.screenUnlockMin ?: 0),
                        unlocks = current?.unlocks ?: 0, // 解锁次数以事件表为准，不从会话推导
                        launches = current?.launches ?: 0,
                        longestSessionMin = maxOf(slice.longestMin, current?.longestSessionMin ?: 0),
                        pulledAt = current?.pulledAt ?: System.currentTimeMillis(),
                        sourceDeviceId = groupSource,
                        screenQuality = when {
                            current == null -> DataQualityValues.UNKNOWN
                            slice.unlockMin > existingUnlock ->
                                if (current.screenQuality == DataQualityValues.EXACT) {
                                    DataQualityValues.PARTIAL
                                } else {
                                    current.screenQuality ?: DataQualityValues.UNKNOWN
                                }
                            else -> current.screenQuality
                        }
                    )
                )
                mergedHours.forEachIndexed { hour, minutes ->
                    // 评审 P2-2：0 分钟不写行——「有行」即「有记录」
                    if (minutes > 0) {
                        val existingMin = existingHours[hour] ?: -1
                        db.hourUsageDao().insert(
                            HourUsageEntity(
                                date = date.toString(),
                                hour = hour,
                                minutes = minutes,
                                sourceDeviceId = groupSource,
                                quality = if (minutes > existingMin) {
                                    DataQualityValues.EXACT
                                } else null
                            )
                        )
                    }
                }
            }
        }

        // 全表重写：并集结果已经是「所有区间的最小无重叠表示」，先删后插不会丢信息
        db.screenSessionDao().deleteAll()
        db.screenSessionDao().insert(out)

        return BackupMerge.Report(added = added, updated = updated, skipped = 0)
    }

    private suspend fun insertDaySummaries(rows: List<DaySummaryDto>, source: String) {
        rows.forEach {
            db.daySummaryDao().upsert(
                DaySummaryEntity(
                    it.date, it.screenMin, it.screenUnlockMin, it.unlocks,
                    it.launches, it.longestSessionMin, it.pulledAt, source, it.screenQuality
                )
            )
        }
    }

    private suspend fun insertAppUsage(rows: List<AppUsageDto>, source: String) {
        rows.forEach {
            db.appUsageDao().insert(
                AppUsageEntity(
                    it.date, it.pkg, it.name, it.minutes,
                    it.launches, it.category, source, it.minutesQuality
                )
            )
        }
    }

    private suspend fun insertHourUsage(rows: List<HourUsageDto>, source: String) {
        rows.forEach {
            db.hourUsageDao().insert(HourUsageEntity(it.date, it.hour, it.minutes, source, it.quality))
        }
    }

    private suspend fun insertPullLog(rows: List<PullLogDto>) {
        rows.forEach {
            db.pullLogDao().insert(
                PullLogEntity(
                    pulledAt = it.pulledAt,
                    source = it.source,
                    ok = it.ok,
                    note = it.note,
                    collectionStatus = it.collectionStatus,
                    eventWindowStartMs = it.eventWindowStartMs,
                    eventWindowEndMs = it.eventWindowEndMs,
                    sourceDeviceId = it.sourceDeviceId
                )
            )
        }
    }

    private suspend fun insertEvidenceAndWindows(rows: SourceRows, source: String) {
        if (rows.screenEvidence.isNotEmpty()) {
            db.screenEvidenceDao().insertIgnore(
                rows.screenEvidence.map {
                    ScreenEvidenceEntity(
                        startMs = it.startMs,
                        endMs = it.endMs,
                        kind = it.kind,
                        evidenceType = it.evidenceType,
                        quality = it.quality,
                        measuredMs = it.measuredMs,
                        sourceDumpAt = it.sourceDumpAt,
                        sourceDeviceId = source
                    )
                }
            )
        }
        if (rows.usageWindow.isNotEmpty()) {
            db.usageWindowDao().insert(
                rows.usageWindow.map {
                    UsageWindowEntity(
                        startMs = it.startMs,
                        endMs = it.endMs,
                        pkg = it.pkg,
                        name = it.name,
                        minutes = it.minutes,
                        launches = it.launches,
                        category = it.category,
                        sourceDeviceId = source
                    )
                }
            )
        }
    }

    /** 设置默认不导入；勾选「同时恢复设置」才写，且只写备份里真实存在的字段。 */
    private suspend fun applySettings(restored: BackupSettings?): Boolean {
        val store = settings ?: return false
        if (restored == null) return false
        restored.dailyGoalMin?.let { store.setDailyGoalMin(it) }
        restored.lowThresholdMin?.let { store.setLowUsageThresholdMin(it) }
        val restoredMode = restored.themeMode?.let { raw ->
            runCatching { ThemeMode.valueOf(raw) }.getOrNull()
        }
        if (restoredMode != null) {
            store.setThemeMode(restoredMode)
        } else {
            restored.darkTheme?.let { store.setDarkTheme(it) }
        }
        restored.dynamicColor?.let { store.setDynamicColor(it) }
        store.setCustomThemeSeed(restored.customThemeSeed)
        restored.pullFrequency?.let { store.setPullFrequency(PullFrequency.of(it)) }
        restored.themeVariant?.let { raw ->
            runCatching { ThemeVariant.valueOf(raw) }.getOrNull()?.let { store.setThemeVariant(it) }
        }
        if (restored.categoryOverrides.isNotEmpty()) {
            val overrides = restored.categoryOverrides.mapNotNull { (pkg, name) ->
                runCatching { AppCategory.valueOf(name) }.getOrNull()?.let { pkg to it }
            }.toMap()
            store.setCategoryOverrides(overrides)
        }
        restored.excludedPackages?.let { list ->
            store.setExcludedPackages(list.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet())
        }
        if (restored.customCategories != null || restored.customCategoryOverrides != null) {
            store.setCustomCategoriesAndOverrides(
                categories = restored.customCategories.orEmpty(),
                overrides = restored.customCategoryOverrides.orEmpty()
            )
        }
        if (restored.reminderHour != null || restored.reminderMinute != null) {
            val h = (restored.reminderHour ?: ReminderConfig.DEFAULT_HOUR).coerceIn(0, 23)
            val m = (restored.reminderMinute ?: ReminderConfig.DEFAULT_MINUTE).coerceIn(0, 59)
            store.setReminderTime(h, m)
        }
        return true
    }
}
