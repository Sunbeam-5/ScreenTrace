package com.screentrace.app.data.backup

import com.screentrace.app.contract.DateSelection
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.db.SourceIds
import com.screentrace.app.data.prefs.DeviceInfo
import com.screentrace.app.data.prefs.SettingsStore
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.first

/**
 * TD-06：备份构建与导出器（JSON / CSV / 单文件 CSV ZIP / 兼容警告 / 日期范围）。
 * 保持「导出的数字就是库里的数字」纪律，不重算、不汇总。
 */
internal class BackupExporter(
    private val db: ScreenTraceDatabase,
    private val settings: SettingsStore? = null,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val device: suspend () -> DeviceInfo? = { null },
    private val sourceDeviceId: suspend () -> String = { SourceIds.UNSPECIFIED }
) {

    /**
     * 生成备份文件快照；传入 [range] 时仅导出该日期闭区间内的记录（同时过滤八张统计表与 `pull_log`）。
     */
    suspend fun buildFile(
        appVersion: String,
        at: LocalDateTime = LocalDateTime.now(),
        range: DateSelection.Range? = null
    ): BackupFile {
        val info = runCatching { device() }.getOrNull()
        val src = sourceDeviceId()
        val allowedDates: Set<String>? = range?.let { r ->
            buildSet {
                var d = r.start
                while (!d.isAfter(r.end)) {
                    add(d.toString())
                    d = d.plusDays(1)
                }
            }
        }

        val days = db.daySummaryDao().getAll().groupBy { it.sourceDeviceId }
        val apps = db.appUsageDao().getAll().groupBy { it.sourceDeviceId }
        val hours = db.hourUsageDao().getAll().groupBy { it.sourceDeviceId }
        val sessions = db.screenSessionDao().getAll().groupBy { it.sourceDeviceId }
        val unlocks = db.unlockEventDao().getAll().groupBy { it.sourceDeviceId }
        val notifs = db.notificationEventDao().getAll().groupBy { it.sourceDeviceId }
        val evidences = db.screenEvidenceDao().getAll().groupBy { it.sourceDeviceId }
        val windows = db.usageWindowDao().getAll().groupBy { it.sourceDeviceId }

        fun rowsOf(id: String) = SourceRows(
            daySummary = days[id].orEmpty().map {
                DaySummaryDto(
                    it.date, it.screenMin, it.screenUnlockMin, it.unlocks,
                    it.launches, it.longestSessionMin, it.pulledAt, it.screenQuality
                )
            },
            appUsage = apps[id].orEmpty().map {
                AppUsageDto(it.date, it.pkg, it.name, it.minutes, it.launches, it.category, it.minutesQuality)
            },
            hourUsage = hours[id].orEmpty().map { HourUsageDto(it.date, it.hour, it.minutes, it.quality) },
            screenSession = sessions[id].orEmpty().map { ScreenSessionDto(it.startMs, it.endMs, it.kind) },
            unlockEvent = unlocks[id].orEmpty().map { UnlockEventDto(it.occurredAtMs, it.seq) },
            notificationEvent = notifs[id].orEmpty().map {
                NotificationEventDto(it.occurredAtMs, it.type, it.pkg, it.channelId, it.seq)
            },
            screenEvidence = evidences[id].orEmpty().map {
                ScreenEvidenceDto(
                    it.startMs, it.endMs, it.kind, it.evidenceType,
                    it.quality, it.measuredMs, it.sourceDumpAt
                )
            },
            usageWindow = windows[id].orEmpty().map {
                UsageWindowDto(it.startMs, it.endMs, it.pkg, it.name, it.minutes, it.launches, it.category)
            }
        )

        val allIds = days.keys + apps.keys + hours.keys + sessions.keys + unlocks.keys + notifs.keys +
            evidences.keys + windows.keys
        val topRaw = rowsOf(src)
        val top = if (range != null && allowedDates != null) topRaw.clipToRange(range, allowedDates, zone) else topRaw
        val sources = (allIds - src).sorted().mapNotNull { id ->
            val raw = rowsOf(id)
            val r = if (range != null && allowedDates != null) raw.clipToRange(range, allowedDates, zone) else raw
            val hasAny = r.daySummary.isNotEmpty() || r.appUsage.isNotEmpty() || r.hourUsage.isNotEmpty() ||
                r.screenSession.isNotEmpty() || r.unlockEvent.isNotEmpty() || r.notificationEvent.isNotEmpty() ||
                r.screenEvidence.isNotEmpty() || r.usageWindow.isNotEmpty()
            if (allowedDates != null && !hasAny) return@mapNotNull null
            BackupSource(
                device = sourceDeviceOf(id),
                daySummary = r.daySummary,
                appUsage = r.appUsage,
                hourUsage = r.hourUsage,
                screenSession = r.screenSession,
                unlockEvent = r.unlockEvent,
                notificationEvent = r.notificationEvent,
                screenEvidence = r.screenEvidence,
                usageWindow = r.usageWindow
            )
        }

        return BackupFile(
            schemaVersion = BackupCodec.SCHEMA_VERSION,
            exportedAt = at.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")),
            appVersion = appVersion,
            settings = currentSettings(),
            daySummary = top.daySummary,
            appUsage = top.appUsage,
            hourUsage = top.hourUsage,
            pullLog = db.pullLogDao().getAll().mapNotNull { log ->
                if (range == null || allowedDates == null) {
                    PullLogDto(
                        log.pulledAt, log.source, log.ok, log.note, log.collectionStatus,
                        log.eventWindowStartMs, log.eventWindowEndMs, log.sourceDeviceId
                    )
                } else {
                    // P1-2：对观测窗口执行独立区间相交与裁剪，绝不把范围外覆盖声明带入区间备份
                    val rangeStartMs = range.start.atStartOfDay(zone).toInstant().toEpochMilli()
                    val rangeEndMs = range.end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    val pulledInRange = log.pulledAt in rangeStartMs until rangeEndMs
                    val wStart = log.eventWindowStartMs
                    val wEnd = log.eventWindowEndMs
                    val clippedWindow: Pair<Long, Long>? =
                        if (wStart != null && wEnd != null && wEnd > wStart) {
                            val cs = maxOf(wStart, rangeStartMs)
                            val ce = minOf(wEnd, rangeEndMs)
                            if (ce > cs) cs to ce else null
                        } else {
                            null
                        }
                    if (!pulledInRange && clippedWindow == null) {
                        null
                    } else {
                        PullLogDto(
                            log.pulledAt, log.source, log.ok, log.note, log.collectionStatus,
                            clippedWindow?.first, clippedWindow?.second, log.sourceDeviceId
                        )
                    }
                }
            },
            unlockEvent = top.unlockEvent,
            notificationEvent = top.notificationEvent,
            screenSession = top.screenSession,
            // CR-30 §7-30：应用限额已废除，新导出固定为空列表（旧备份保留字段可反序列化并忽略）
            appLimit = emptyList(),
            // §5.1「顶层必须保留稳定 device.id」：device() 缺失时也要写出导出主体身份
            device = info?.let { BackupDevice(it.id, it.nickname, it.model) } ?: BackupDevice(src, "", ""),
            sources = sources,
            screenEvidence = top.screenEvidence,
            usageWindow = top.usageWindow
        )
    }

    suspend fun exportJson(
        appVersion: String,
        range: DateSelection.Range? = null
    ): Pair<String, String> {
        val now = LocalDateTime.now()
        val file = buildFile(appVersion, at = now, range = range)
        return BackupCodec.fileName(now) to BackupCodec.encode(file)
    }

    /**
     * CR-28 三层兼容：备份含多来源分量时，旧版本导入会丢 `sources[]`。
     * 导出 UI 必须展示此警告（§5.10 / §7-58）；无分量时返回 null（无需提示）。
     */
    fun legacyCompatWarning(file: BackupFile): String? =
        if (file.sources.isEmpty()) {
            null
        } else {
            val names = file.sources.joinToString("、") {
                it.device?.nickname?.takeIf { n -> n.isNotBlank() }
                    ?: it.device?.id ?: SourceIds.LEGACY
            }
            "备份包含多设备分量（$names）。旧版本导入会丢失非本机来源数据，仅保留「${
                file.device?.nickname?.takeIf { n -> n.isNotBlank() } ?: file.device?.id ?: "本机"
            }」的部分。"
        }

    private suspend fun currentSettings(): BackupSettings? {
        val store = settings ?: return null
        val overrides = runCatching { store.categoryOverrides.first() }.getOrDefault(emptyMap())
        return BackupSettings(
            dailyGoalMin = runCatching { store.dailyGoalMin.first() }.getOrNull(),
            lowThresholdMin = runCatching { store.lowUsageThresholdMin.first() }.getOrNull(),
            themeVariant = runCatching { store.themeVariant.first().name }.getOrNull(),
            darkTheme = runCatching { store.darkTheme.first() }.getOrNull(),
            themeMode = runCatching { store.themeMode.first().name }.getOrNull(),
            dynamicColor = runCatching { store.dynamicColor.first() }.getOrNull(),
            customThemeSeed = runCatching { store.customThemeSeed.first() }.getOrNull(),
            pullFrequency = runCatching { store.pullFrequency.first().name }.getOrNull(),
            categoryOverrides = overrides.mapValues { it.value.name },
            alertEnabled = null, // 批 11 才有真实开关
            excludedPackages = runCatching { store.excludedPackages.first().sorted() }.getOrNull(),
            customCategories = runCatching { store.customCategories.first() }.getOrNull(),
            customCategoryOverrides = runCatching { store.customCategoryOverrides.first() }.getOrNull(),
            reminderHour = runCatching { store.reminderHour.first() }.getOrNull(),
            reminderMinute = runCatching { store.reminderMinute.first() }.getOrNull()
        )
    }

    /**
     * §5.10「导出 CSV 明细」：七张明细表各一个文本（UTF-8 带 BOM，Excel 直接打开不乱码）。
     * CR-28：六张统计/事件表含 `source_device_id` 列，`sources[]` 分量行展平并入（不丢任何来源）。
     */
    suspend fun exportCsv(
        appVersion: String,
        range: DateSelection.Range? = null
    ): List<Pair<String, String>> {
        val file = buildFile(appVersion, range = range)
        return buildCsvEntries(file, bareNames = false)
    }

    private fun buildCsvEntries(
        file: BackupFile,
        bareNames: Boolean
    ): List<Pair<String, String>> {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
        fun csv(name: String, header: List<String>, rows: List<List<String>>): Pair<String, String> {
            val body = buildString {
                append('\uFEFF')
                appendLine(header.joinToString(",") { escapeCsv(it) })
                rows.forEach { row -> appendLine(row.joinToString(",") { escapeCsv(it) }) }
            }
            val fileName = if (bareNames) "$name.csv" else "screen-time-$name-$stamp.csv"
            return fileName to body
        }
        val customCatOverrides = file.settings?.customCategoryOverrides.orEmpty()
        val builtInCatOverrides = file.settings?.categoryOverrides.orEmpty()
        // CR-28：顶层 + sources[] 展平成 (来源 ID, 行) 列表
        val topId = topSourceOf(file)
        fun <T> flat(pickTop: (BackupFile) -> List<T>, pickSource: (BackupSource) -> List<T>): List<Pair<String, T>> =
            pickTop(file).map { topId to it } + file.sources.flatMap { s ->
                val id = s.device?.id ?: SourceIds.LEGACY
                pickSource(s).map { id to it }
            }
        val flatDays = flat({ it.daySummary }, { it.daySummary })
        val flatApps = flat({ it.appUsage }, { it.appUsage })
        val flatHours = flat({ it.hourUsage }, { it.hourUsage })
        val flatUnlocks = flat({ it.unlockEvent }, { it.unlockEvent })
        val flatNotifs = flat({ it.notificationEvent }, { it.notificationEvent })
        val flatSessions = flat({ it.screenSession }, { it.screenSession })
        return listOf(
            csv(
                "day_summary",
                listOf("date", "screen_min", "screen_unlock_min", "unlocks", "launches", "longest_session_min", "pulled_at", "source_device_id"),
                flatDays.map { (src, it) ->
                    listOf(it.date, "${it.screenMin}", "${it.screenUnlockMin}", "${it.unlocks}", "${it.launches}", "${it.longestSessionMin}", "${it.pulledAt}", src)
                }
            ),
            csv(
                "app_usage",
                listOf("date", "pkg", "name", "minutes", "launches", "category", "source_device_id"),
                flatApps.map { (src, it) ->
                    val effectiveCategory = customCatOverrides[it.pkg]
                        ?: builtInCatOverrides[it.pkg]
                        ?: it.category
                    listOf(it.date, it.pkg, it.name, "${it.minutes}", "${it.launches}", effectiveCategory, src)
                }
            ),
            csv(
                "hour_usage",
                listOf("date", "hour", "minutes", "source_device_id"),
                flatHours.map { (src, it) -> listOf(it.date, "${it.hour}", "${it.minutes}", src) }
            ),
            csv(
                "unlock_event",
                listOf("occurred_at_ms", "seq", "source_device_id"),
                flatUnlocks.map { (src, it) -> listOf("${it.occurredAtMs}", "${it.seq}", src) }
            ),
            csv(
                "notification_event",
                listOf("occurred_at_ms", "type", "pkg", "channel_id", "seq", "source_device_id"),
                flatNotifs.map { (src, it) ->
                    listOf("${it.occurredAtMs}", it.type, it.pkg, it.channelId ?: "", "${it.seq}", src)
                }
            ),
            csv(
                "screen_session",
                listOf("start_ms", "end_ms", "kind", "source_device_id"),
                flatSessions.map { (src, it) -> listOf("${it.startMs}", "${it.endMs}", it.kind, src) }
            )
        )
    }

    /**
     * v1.1.0：单文件 ZIP 打包导出（含 `overview.csv` 每日总览 + 6 张裸名明细 CSV，全部 UTF-8 带 BOM）。
     */
    suspend fun exportCsvZip(
        appVersion: String,
        range: DateSelection.Range? = null
    ): Pair<String, ByteArray> {
        val now = LocalDateTime.now()
        val file = buildFile(appVersion, at = now, range = range)
        val details = buildCsvEntries(file, bareNames = true)
        val topId = topSourceOf(file)
        val flatDays = file.daySummary.map { topId to it } + file.sources.flatMap { s ->
            val id = s.device?.id ?: SourceIds.LEGACY
            s.daySummary.map { id to it }
        }
        val flatApps = file.appUsage.map { topId to it } + file.sources.flatMap { s ->
            val id = s.device?.id ?: SourceIds.LEGACY
            s.appUsage.map { id to it }
        }
        val appsByDayAndSrc = flatApps.groupBy { (src, app) -> src to app.date }
        val overviewBody = buildString {
            append('\uFEFF')
            appendLine(
                listOf(
                    "date", "screen_unlock_min", "screen_min", "unlocks",
                    "launches", "longest_session_min", "top_app_name", "top_app_minutes", "source_device_id"
                ).joinToString(",") { escapeCsv(it) }
            )
            flatDays.sortedBy { it.second.date }.forEach { (src, day) ->
                val topApp = appsByDayAndSrc[src to day.date]?.maxByOrNull { it.second.minutes }?.second
                val row = listOf(
                    day.date,
                    "${day.screenUnlockMin}",
                    "${day.screenMin}",
                    "${day.unlocks}",
                    "${day.launches}",
                    "${day.longestSessionMin}",
                    topApp?.name ?: "",
                    "${topApp?.minutes ?: 0}",
                    src
                )
                appendLine(row.joinToString(",") { escapeCsv(it) })
            }
        }
        val entries = listOf("overview.csv" to overviewBody) + details
        return BackupCodec.csvZipFileName(now) to BackupZipCodec.pack(entries)
    }

    private fun escapeCsv(value: String): String {
        val safe = if (value.isNotEmpty() && value[0] in charArrayOf('=', '+', '-', '@', '\t', '\r')) {
            "'$value"
        } else {
            value
        }
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + safe.replace("\"", "\"\"") + "\""
        } else {
            safe
        }
    }

    /** 数据里最早 / 最晚日期（导出前「将包含的日期范围」用）。 */
    suspend fun dateRange(): Pair<LocalDate?, LocalDate?> {
        val days = db.daySummaryDao().getAll()
        return days.minOfOrNull { it.date }?.let(LocalDate::parse) to
            days.maxOfOrNull { it.date }?.let(LocalDate::parse)
    }
}
