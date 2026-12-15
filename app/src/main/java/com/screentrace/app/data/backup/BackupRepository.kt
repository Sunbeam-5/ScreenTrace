package com.screentrace.app.data.backup

import com.screentrace.app.contract.DateSelection
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.db.SourceIds
import com.screentrace.app.data.prefs.DeviceInfo
import com.screentrace.app.data.prefs.SettingsStore
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * §5.10：本地备份导出与恢复门面（JSON / CSV / ZIP）。
 *
 * TD-06 拆解后仅保留对外契约与委派：
 * - 导出职责委托给 [BackupExporter]；
 * - 恢复与跨设备合并委托给 [BackupRestorer]；
 * - 来源分组与裁剪规则收拢在 `BackupSourceRows.kt`。
 */
class BackupRepository(
    db: ScreenTraceDatabase,
    settings: SettingsStore? = null,
    zone: ZoneId = ZoneId.systemDefault(),
    /** §5.10 批 C：导出 JSON 顶层 `device` 的来源；null = 不带设备标识（旧行为）。 */
    device: suspend () -> DeviceInfo? = { null },
    /**
     * CR-28：恢复/合并写行的来源标识。默认 [SourceIds.UNSPECIFIED]（与测试预置行、
     * 旧调用点同锅——行为与 CR-28 之前完全一致）；**生产构造必须显式传真实 ID**
     * （AppContainer：本机库传本机 `deviceId`、副本库传该副本所属设备 ID）。
     */
    sourceDeviceId: suspend () -> String = { SourceIds.UNSPECIFIED }
) {

    enum class Strategy { OVERWRITE, MERGE }

    data class RestoreResult(
        val added: Int,
        val updated: Int,
        val skipped: Int,
        val settingsRestored: Boolean
    )

    private val exporter = BackupExporter(
        db = db,
        settings = settings,
        zone = zone,
        device = device,
        sourceDeviceId = sourceDeviceId
    )

    private val restorer = BackupRestorer(
        db = db,
        settings = settings,
        zone = zone,
        sourceDeviceId = sourceDeviceId
    )

    // ---------------------------------------------------------------- 导出

    suspend fun buildFile(
        appVersion: String,
        at: LocalDateTime = LocalDateTime.now(),
        range: DateSelection.Range? = null
    ): BackupFile = exporter.buildFile(appVersion = appVersion, at = at, range = range)

    suspend fun exportJson(
        appVersion: String,
        range: DateSelection.Range? = null
    ): Pair<String, String> = exporter.exportJson(appVersion = appVersion, range = range)

    /**
     * CR-28 三层兼容：备份含多来源分量时，旧版本导入会丢 `sources[]`。
     * 导出 UI 必须展示此警告（§5.10 / §7-58）；无分量时返回 null（无需提示）。
     */
    fun legacyCompatWarning(file: BackupFile): String? = exporter.legacyCompatWarning(file)

    /**
     * §5.10「导出 CSV 明细」：七张明细表各一个文本（UTF-8 带 BOM，Excel 直接打开不乱码）。
     * CR-28：六张统计/事件表含 `source_device_id` 列，`sources[]` 分量行展平并入（不丢任何来源）。
     */
    suspend fun exportCsv(
        appVersion: String,
        range: DateSelection.Range? = null
    ): List<Pair<String, String>> = exporter.exportCsv(appVersion = appVersion, range = range)

    /**
     * v1.1.0：单文件 ZIP 打包导出（含 `overview.csv` 每日总览 + 6 张裸名明细 CSV，全部 UTF-8 带 BOM）。
     */
    suspend fun exportCsvZip(
        appVersion: String,
        range: DateSelection.Range? = null
    ): Pair<String, ByteArray> = exporter.exportCsvZip(appVersion = appVersion, range = range)

    /** 数据里最早 / 最晚日期（导出前「将包含的日期范围」用）。 */
    suspend fun dateRange(): Pair<LocalDate?, LocalDate?> = exporter.dateRange()

    // ---------------------------------------------------------------- 恢复与指纹

    suspend fun restore(
        file: BackupFile,
        strategy: Strategy,
        importSettings: Boolean
    ): RestoreResult = restorer.restore(file = file, strategy = strategy, importSettings = importSettings)

    /**
     * §4 CR-22 ②：本机库这些日期的日聚合**指纹**（供「是不是同一台机器」判定用）。
     */
    suspend fun dayFingerprints(
        dates: Set<String>
    ): Map<String, SameDeviceFingerprint.DayFingerprint> = restorer.dayFingerprints(dates)

    /**
     * §4 CR-22 ②：本机库这些日期的**事件主键集合**（供「是不是同一台机器」判定用）。
     */
    suspend fun dayEventKeys(
        dates: Set<String>,
        zone: ZoneId
    ): Map<String, SameDeviceFingerprint.DayEventKeys> = restorer.dayEventKeys(dates, zone)

    /**
     * §5.10 CR-27：某来源设备**已合并过**的日期（Room 账本）。
     */
    suspend fun mergedDatesOf(deviceId: String): Set<String> = restorer.mergedDatesOf(deviceId)

    /**
     * §4 CR-21：**跨设备累加合并**（按来源分量写行 + 账本同事务写入）。
     */
    suspend fun mergeAccumulate(
        file: BackupFile,
        allowedDates: Set<String>,
        ledgerDeviceId: String = ""
    ): RestoreResult = restorer.mergeAccumulate(
        file = file,
        allowedDates = allowedDates,
        ledgerDeviceId = ledgerDeviceId
    )
}
