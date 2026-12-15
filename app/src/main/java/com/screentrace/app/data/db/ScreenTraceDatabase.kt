package com.screentrace.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * §4 六表（初次建库即全量，避免先四表再迁移——CR-01 C01）。
 * 版本 1：原四表 schema 严格照 §4 红线 + CR-01 两张事件表（只增不改）。
 * 版本 2（批 6g 三轮）：+ screen_session（亮/锁屏会话区间，跨拉取真并集）。
 * 版本 3（批 6g 四轮）：清空 app_usage（MIUI totalTimeUsed 虚高，旧值不可信，见 MIGRATION_2_3）。
 * 版本 4（批 6g 四轮）：清空 hour_usage（旧时段算法与并集后口径不一致，见 MIGRATION_3_4）。
 * 版本 5（批 8 第一步）：+ app_limit（应用限额；备份 schemaVersion=4 要包含它）。
 * 版本 6（CR-27）：+ device_merge_ledger（跨设备合并的防重复记账，与数据同事务）。
 * 版本 7（CR-28）：六表加 sourceDeviceId（来源维度），事件表主键加 seq（同毫秒多条
 *   不丢 + 重复拉取幂等）；旧值 sourceDeviceId 置 ''（未归档），首启由 SourceArchive
 *   按「合并账本内 → '__legacy__'、纯本机日 → 本机 ID」归档。
 * 版本 8（CR-28 批次 D）：+ rebuild_log（历史重建流水，快照/核对/回滚记录）。
 * 版本 9（CR-30-R11）：四表补可空质量/采集状态列 + screen_evidence + usage_window。
 * 版本 10（CR-30 P2-1）：screen_evidence 主键补入 sourceDumpAt。
 * 版本 11（D-07 方案 C+）：pull_log 补可空事件观测窗口列。
 * 版本 12（D-07 Review P1-1）：pull_log 补可空 sourceDeviceId 列按设备隔离。
 * 版本 13（v1.2.0 Phase 2）：为 app_usage(pkg, date)、pull_log(sourceDeviceId, ok, pulledAt)、
 *   unlock_event(sourceDeviceId, occurredAtMs) 与 notification_event(sourceDeviceId, occurredAtMs) 补齐复合索引。
 */
@Database(
    entities = [
        DaySummaryEntity::class,
        AppUsageEntity::class,
        HourUsageEntity::class,
        PullLogEntity::class,
        UnlockEventEntity::class,
        NotificationEventEntity::class,
        ScreenSessionEntity::class,
        AppLimitEntity::class,
        DeviceMergeLedgerEntity::class,
        RebuildLogEntity::class,
        ScreenEvidenceEntity::class,
        UsageWindowEntity::class
    ],
    version = 13,
    // P2-1（6a 评审）：导出 schema JSON 到 app/schemas，供批 6b+ 的迁移与批 8 备份校验使用。
    // 注意区分：这里的 version 是**数据库结构版本**，备份文件的 schemaVersion（§5.10 C07）是另一套。
    exportSchema = true
)
abstract class ScreenTraceDatabase : RoomDatabase() {
    abstract fun daySummaryDao(): DaySummaryDao
    abstract fun appUsageDao(): AppUsageDao
    abstract fun hourUsageDao(): HourUsageDao
    abstract fun pullLogDao(): PullLogDao
    abstract fun unlockEventDao(): UnlockEventDao
    abstract fun notificationEventDao(): NotificationEventDao
    abstract fun screenSessionDao(): ScreenSessionDao
    abstract fun appLimitDao(): AppLimitDao
    abstract fun deviceMergeLedgerDao(): DeviceMergeLedgerDao
    abstract fun rebuildLogDao(): RebuildLogDao
    abstract fun screenEvidenceDao(): ScreenEvidenceDao
    abstract fun usageWindowDao(): UsageWindowDao
}
