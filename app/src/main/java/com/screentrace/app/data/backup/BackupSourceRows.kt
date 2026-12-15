package com.screentrace.app.data.backup

import com.screentrace.app.contract.DateSelection
import com.screentrace.app.data.db.SourceIds
import java.time.ZoneId

/** CR-28：一个来源的八表分量（导出/导入的中间形态）。 */
internal data class SourceRows(
    val daySummary: List<DaySummaryDto> = emptyList(),
    val appUsage: List<AppUsageDto> = emptyList(),
    val hourUsage: List<HourUsageDto> = emptyList(),
    val screenSession: List<ScreenSessionDto> = emptyList(),
    val unlockEvent: List<UnlockEventDto> = emptyList(),
    val notificationEvent: List<NotificationEventDto> = emptyList(),
    val screenEvidence: List<ScreenEvidenceDto> = emptyList(),
    val usageWindow: List<UsageWindowDto> = emptyList()
)

/**
 * 按日期闭区间 [range] 严格过滤/裁剪行：
 * - `screen_session` 截断到 `[rangeStartMs, rangeEndMs)` 边界内；
 * - `screen_evidence` 未闭合点状锚点（`endMs == null`）按原始 `startMs` 过滤且不改时间；
 * - 闭合 `screen_evidence`（W1 `WINDOW`）与 `usage_window` 仅保留完整落入 `[rangeStartMs, rangeEndMs]` 的窗口，跨边界整体排除。
 */
internal fun SourceRows.clipToRange(
    range: DateSelection.Range,
    dates: Set<String>,
    zone: ZoneId
): SourceRows {
    val rangeStartMs = range.start.atStartOfDay(zone).toInstant().toEpochMilli()
    val rangeEndMs = range.end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    return SourceRows(
        daySummary = daySummary.filter { it.date in dates },
        appUsage = appUsage.filter { it.date in dates },
        hourUsage = hourUsage.filter { it.date in dates },
        screenSession = screenSession.mapNotNull { s ->
            val clippedStart = maxOf(s.startMs, rangeStartMs)
            val clippedEnd = minOf(s.endMs, rangeEndMs)
            if (clippedEnd > clippedStart) s.copy(startMs = clippedStart, endMs = clippedEnd) else null
        },
        unlockEvent = unlockEvent.filter { it.occurredAtMs in rangeStartMs until rangeEndMs },
        notificationEvent = notificationEvent.filter { it.occurredAtMs in rangeStartMs until rangeEndMs },
        screenEvidence = screenEvidence.mapNotNull { ev ->
            val evEnd = ev.endMs
            if (evEnd == null) {
                // P1-1：未闭合点状锚点只按原始 startMs 归属过滤，绝不篡改发生时间
                if (ev.startMs in rangeStartMs until rangeEndMs) ev else null
            } else {
                // R11 W1 窗口级累计增量（evidenceType == "WINDOW"）及闭合证据：
                // measuredMs 为完整窗口累计计数器读数，不可按时间比例拆分；
                // 仅当整个窗口完整落入导出区间 [rangeStartMs, rangeEndMs] 时原样保留，跨边界整体排除。
                if (evEnd > ev.startMs && ev.startMs >= rangeStartMs && evEnd <= rangeEndMs) {
                    ev
                } else {
                    null
                }
            }
        },
        // P2-1：usageWindow 携带绑定完整区间的 minutes/launches，不做半截裁剪，只导出完整落入范围的窗口
        usageWindow = usageWindow.filter { w ->
            w.endMs > w.startMs && w.startMs >= rangeStartMs && w.endMs <= rangeEndMs
        }
    )
}

/** 只保留 [dates] 内的行（跨设备合并的防重复过滤；事件/会话按本地时区归属日期）。 */
internal fun SourceRows.allowedIn(dates: Set<String>, zone: ZoneId): SourceRows = SourceRows(
    daySummary = daySummary.filter { it.date in dates },
    appUsage = appUsage.filter { it.date in dates },
    hourUsage = hourUsage.filter { it.date in dates },
    screenSession = screenSession.filter { s ->
        CrossDeviceMerge.datesOfSession(s.startMs, s.endMs, zone).any { it in dates }
    },
    unlockEvent = unlockEvent.filter { CrossDeviceMerge.dateOf(it.occurredAtMs, zone) in dates },
    notificationEvent = notificationEvent.filter {
        CrossDeviceMerge.dateOf(it.occurredAtMs, zone) in dates
    },
    screenEvidence = screenEvidence.filter { ev ->
        val end = ev.endMs ?: ev.startMs
        CrossDeviceMerge.datesOfSession(ev.startMs, maxOf(ev.startMs + 1L, end), zone).any { it in dates }
    },
    usageWindow = usageWindow.filter { w ->
        CrossDeviceMerge.datesOfSession(w.startMs, w.endMs, zone).any { it in dates }
    }
)

/** CR-28：来源标识 → 备份里的设备条目（`'__legacy__'` 标「历史来源未知」）。 */
internal fun sourceDeviceOf(id: String): BackupDevice =
    if (id == SourceIds.LEGACY) {
        BackupDevice(id, "历史来源未知", "")
    } else {
        BackupDevice(id, "", "")
    }

/**
 * CR-28：导出身份 = **备份导出设备**（本库的主体来源 `sourceDeviceId()`），
 * 与导入设备无关——A 导出 → B 导入 → B 再导出，A 的数据仍属 A（§5.1 往返不变式）。
 */
internal fun topSourceOf(file: BackupFile): String =
    file.device?.id ?: SourceIds.LEGACY

/** CR-28：文件 → [(来源 ID, 该来源分量)]；顶层一组 + `sources[]` 每项一组。 */
internal fun sourceGroupsOf(file: BackupFile): List<Pair<String, SourceRows>> {
    val groups = mutableListOf(
        topSourceOf(file) to SourceRows(
            daySummary = file.daySummary,
            appUsage = file.appUsage,
            hourUsage = file.hourUsage,
            screenSession = file.screenSession,
            unlockEvent = file.unlockEvent,
            notificationEvent = file.notificationEvent,
            screenEvidence = file.screenEvidence,
            usageWindow = file.usageWindow
        )
    )
    file.sources.forEach { s ->
        groups += (s.device?.id ?: SourceIds.LEGACY) to SourceRows(
            daySummary = s.daySummary,
            appUsage = s.appUsage,
            hourUsage = s.hourUsage,
            screenSession = s.screenSession,
            unlockEvent = s.unlockEvent,
            notificationEvent = s.notificationEvent,
            screenEvidence = s.screenEvidence,
            usageWindow = s.usageWindow
        )
    }
    return groups
}
