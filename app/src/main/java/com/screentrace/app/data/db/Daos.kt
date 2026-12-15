package com.screentrace.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface DaySummaryDao {

    /** §5.10「覆盖本地」：清空该表后再导入备份。 */
    @Query("DELETE FROM day_summary")
    suspend fun deleteAll()

    @Query("SELECT * FROM day_summary WHERE date BETWEEN :start AND :end ORDER BY date")
    suspend fun getBetween(start: String, end: String): List<DaySummaryEntity>

    @Query("SELECT * FROM day_summary ORDER BY date")
    suspend fun getAll(): List<DaySummaryEntity>

    /**
     * CR-28：按日期聚合的**跨来源合计**（读侧口径：总使用时长/解锁/启动 SUM、
     * 最长连续 MAX）——读路径唯一入口，替代「取原始行再算」。
     */
    @Query(
        """
        SELECT date, SUM(screenMin) AS screenMin, SUM(screenUnlockMin) AS screenUnlockMin,
               SUM(unlocks) AS unlocks, SUM(launches) AS launches,
               MAX(longestSessionMin) AS longestSessionMin, MAX(pulledAt) AS pulledAt,
               CASE
                   WHEN SUM(CASE WHEN screenQuality = 'PARTIAL' THEN 1 ELSE 0 END) > 0 THEN 'PARTIAL'
                   WHEN SUM(CASE WHEN screenQuality IS NOT NULL AND screenQuality NOT IN ('EXACT', 'PARTIAL') THEN 1 ELSE 0 END) > 0 THEN 'UNKNOWN'
                   WHEN SUM(CASE WHEN screenQuality IS NULL AND sourceDeviceId = '__legacy__' THEN 1 ELSE 0 END) > 0 AND COUNT(*) > 1 THEN 'UNKNOWN'
                   WHEN SUM(CASE WHEN screenQuality = 'EXACT' THEN 1 ELSE 0 END) = COUNT(*) THEN 'EXACT'
                   ELSE 'LEGACY'
               END AS dayQuality
        FROM day_summary WHERE date BETWEEN :start AND :end GROUP BY date ORDER BY date
        """
    )
    suspend fun sumRange(start: String, end: String): List<DaySummaryAggregated>

    /** CR-28：全量历史的跨来源合计（streak 用）。 */
    @Query(
        """
        SELECT date, SUM(screenMin) AS screenMin, SUM(screenUnlockMin) AS screenUnlockMin,
               SUM(unlocks) AS unlocks, SUM(launches) AS launches,
               MAX(longestSessionMin) AS longestSessionMin, MAX(pulledAt) AS pulledAt,
               CASE
                   WHEN SUM(CASE WHEN screenQuality = 'PARTIAL' THEN 1 ELSE 0 END) > 0 THEN 'PARTIAL'
                   WHEN SUM(CASE WHEN screenQuality IS NOT NULL AND screenQuality NOT IN ('EXACT', 'PARTIAL') THEN 1 ELSE 0 END) > 0 THEN 'UNKNOWN'
                   WHEN SUM(CASE WHEN screenQuality IS NULL AND sourceDeviceId = '__legacy__' THEN 1 ELSE 0 END) > 0 AND COUNT(*) > 1 THEN 'UNKNOWN'
                   WHEN SUM(CASE WHEN screenQuality = 'EXACT' THEN 1 ELSE 0 END) = COUNT(*) THEN 'EXACT'
                   ELSE 'LEGACY'
               END AS dayQuality
        FROM day_summary GROUP BY date ORDER BY date
        """
    )
    suspend fun sumAll(): List<DaySummaryAggregated>

    @Query("SELECT * FROM day_summary WHERE date = :date")
    suspend fun get(date: String): DaySummaryEntity?

    /** CR-28：按来源取行（写路径的同来源取大合并用；跨来源求和在读侧聚合）。 */
    @Query("SELECT * FROM day_summary WHERE date = :date AND sourceDeviceId = :sourceDeviceId")
    suspend fun get(date: String, sourceDeviceId: String): DaySummaryEntity?

    /** 评审 P0-1：整页空态判定用（降级通道不写本表，须三表一起看）。 */
    @Query("SELECT COUNT(*) FROM day_summary")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM day_summary WHERE date BETWEEN :start AND :end")
    suspend fun countBetween(start: String, end: String): Int

    @Query("SELECT DISTINCT date FROM day_summary WHERE date BETWEEN :start AND :end")
    suspend fun datesBetween(start: String, end: String): List<String>

    @Query("SELECT MAX(date) FROM day_summary")
    suspend fun latestDate(): String?

    @Query("DELETE FROM day_summary WHERE date = :date")
    suspend fun delete(date: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: DaySummaryEntity)

    /** 批 8：恢复/重算时批量写入（REPLACE 语义）。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: DaySummaryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rows: List<DaySummaryEntity>)

    /** CR-28 归档（[com.screentrace.app.data.SourceArchive]）：未归档行按日期命中 [dates] 归 [to]。 */
    @Query("UPDATE day_summary SET sourceDeviceId = :to WHERE sourceDeviceId = '' AND date IN (:dates)")
    suspend fun archiveUnarchived(dates: List<String>, to: String): Int

    /** CR-28 归档：剩余未归档行归 [to]。 */
    @Query("UPDATE day_summary SET sourceDeviceId = :to WHERE sourceDeviceId = ''")
    suspend fun archiveRest(to: String): Int

    /** Phase 2：冷启动归档预检（走 sourceDeviceId 索引，干净库 0 写入）。 */
    @Query("SELECT EXISTS(SELECT 1 FROM day_summary WHERE sourceDeviceId = '' LIMIT 1)")
    suspend fun hasUnarchived(): Boolean

    /** Phase 2：冷启动超 24h 脏行预检（limit 1 短路）。 */
    @Query("SELECT EXISTS(SELECT 1 FROM day_summary WHERE screenMin > :maxDayMin LIMIT 1)")
    suspend fun hasOversized(maxDayMin: Int = 1440): Boolean

    /** Phase 2：直接按 SQL 过滤超 24h 脏行，避免干净路径或清洗阶段全表扫描。 */
    @Query("SELECT * FROM day_summary WHERE screenMin > :maxDayMin ORDER BY date")
    suspend fun getOversized(maxDayMin: Int = 1440): List<DaySummaryEntity>
}

/** CR-28：日聚合的跨来源合计行（[DaySummaryDao.sumRange] / [DaySummaryDao.sumAll]）。 */
data class DaySummaryAggregated(
    val date: String,
    val screenMin: Int,
    val screenUnlockMin: Int,
    val unlocks: Int,
    val launches: Int,
    val longestSessionMin: Int,
    val pulledAt: Long,
    val dayQuality: String = "LEGACY"
)

@Dao
interface AppUsageDao {

    /** §5.10「覆盖本地」：清空该表后再导入备份。 */
    @Query("DELETE FROM app_usage")
    suspend fun deleteAll()

    /**
     * §5.7 排行：区间按 (pkg) 聚合（分钟/启动数求和，name/category 取一致值）。
     *
     * name 用 `MAX(CASE WHEN name = pkg THEN '' ELSE name END)` 而不是裸 `MAX(name)`
     * （6b-6d 评审 P2-1）：裸 MAX 是**字符串字典序**比较，包名占位（如 `com.xxx`）
     * 会把回填过的真名（如 `Zenly`）比下去，界面又退回包名。这里先把「名字 == 包名」
     * 视作空串参与比较，真名只要存在就一定赢。
     */
    @Query(
        """
        SELECT pkg, MAX(CASE WHEN name = pkg THEN '' ELSE name END) AS name,
               MAX(category) AS category,
               SUM(minutes) AS minutes, SUM(launches) AS launches
        FROM app_usage WHERE date BETWEEN :start AND :end
        GROUP BY pkg ORDER BY minutes DESC
        """
    )
    suspend fun sumBetween(start: String, end: String): List<AppUsageAggregated>

    /**
     * 趋势图点柱浮层（§5.7-5）：区间内逐日原始行，按「日期升序 + 时长降序」排序，
     * 调用方在内存里按日截取前 N —— 不用窗口函数（minSdk 26 的 SQLite 没有 ROW_NUMBER）。
     */
    @Query("SELECT * FROM app_usage WHERE date BETWEEN :start AND :end ORDER BY date, minutes DESC")
    suspend fun rowsBetween(start: String, end: String): List<AppUsageEntity>

    @Query("SELECT DISTINCT pkg, name FROM app_usage")
    suspend fun allNames(): List<PkgName>

    /**
     * 有应用数据的全部日期（评审 P0-1 第 2 条）：降级通道不写 `day_summary`，
     * 覆盖范围只数日聚合会把「只有应用数据」误判成「完全无数据」。
     */
    @Query("SELECT DISTINCT date FROM app_usage")
    suspend fun dates(): List<String>

    @Query("SELECT DISTINCT date FROM app_usage WHERE date BETWEEN :start AND :end AND minutes > 0")
    suspend fun datesBetween(start: String, end: String): List<String>

    @Query("SELECT * FROM app_usage WHERE date = :date AND pkg = :pkg")
    suspend fun get(date: String, pkg: String): AppUsageEntity?

    /** CR-28：按来源取行（同来源取大合并用）。 */
    @Query("SELECT * FROM app_usage WHERE date = :date AND pkg = :pkg AND sourceDeviceId = :sourceDeviceId")
    suspend fun get(date: String, pkg: String, sourceDeviceId: String): AppUsageEntity?

    @Query("SELECT COUNT(*) FROM app_usage")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM app_usage WHERE date BETWEEN :start AND :end")
    suspend fun countBetween(start: String, end: String): Int

    @Query("SELECT MAX(date) FROM app_usage")
    suspend fun latestDate(): String?

    @Query("DELETE FROM app_usage WHERE date = :date AND pkg = :pkg")
    suspend fun delete(date: String, pkg: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: AppUsageEntity)

    /** 批 8：恢复备份时批量写入。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<AppUsageEntity>)

    /** 批 8：备份导出需要全表（不限日期区间）。 */
    @Query("SELECT * FROM app_usage ORDER BY date, minutes DESC")
    suspend fun getAll(): List<AppUsageEntity>

    /** CR-28 归档：未归档行按日期命中 [dates] 归 [to]。 */
    @Query("UPDATE app_usage SET sourceDeviceId = :to WHERE sourceDeviceId = '' AND date IN (:dates)")
    suspend fun archiveUnarchived(dates: List<String>, to: String): Int

    /** CR-28 归档：剩余未归档行归 [to]。 */
    @Query("UPDATE app_usage SET sourceDeviceId = :to WHERE sourceDeviceId = ''")
    suspend fun archiveRest(to: String): Int

    /** Phase 2：冷启动归档预检（走 sourceDeviceId 索引）。 */
    @Query("SELECT EXISTS(SELECT 1 FROM app_usage WHERE sourceDeviceId = '' LIMIT 1)")
    suspend fun hasUnarchived(): Boolean
}

data class AppUsageAggregated(
    val pkg: String,
    val name: String,
    val category: String,
    val minutes: Int,
    val launches: Int
)

data class PkgName(val pkg: String, val name: String)

@Dao
interface HourUsageDao {

    /** §5.10「覆盖本地」：清空该表后再导入备份。 */
    @Query("DELETE FROM hour_usage")
    suspend fun deleteAll()

    @Query("SELECT hour, SUM(minutes) AS minutes FROM hour_usage WHERE date BETWEEN :start AND :end GROUP BY hour ORDER BY hour")
    suspend fun sumBetween(start: String, end: String): List<HourBucketAggregated>

    /** D-07 方案 C+：按指定合格日期集合汇总时段分布（分子与分母同集合）。 */
    @Query("SELECT hour, SUM(minutes) AS minutes FROM hour_usage WHERE date IN (:dates) GROUP BY hour ORDER BY hour")
    suspend fun sumForDates(dates: List<String>): List<HourBucketAggregated>

    /**
     * D-07 Review 修复（P1-3）：按日期独立聚合 `hour_usage` 四级日质量（与 `DaySummaryDao` 最弱环口径对称）。
     * 关键约束：`__legacy__` 跨源混用判定必须使用 `COUNT(DISTINCT sourceDeviceId) > 1`
     * （严禁用 `COUNT(*) > 1`，否则单来源 24 条小时行会被误判为 UNKNOWN）。
     */
    @Query(
        """
        SELECT date,
               CASE
                   WHEN SUM(CASE WHEN quality = 'PARTIAL' THEN 1 ELSE 0 END) > 0 THEN 'PARTIAL'
                   WHEN SUM(CASE WHEN quality IS NOT NULL AND quality NOT IN ('EXACT', 'PARTIAL') THEN 1 ELSE 0 END) > 0 THEN 'UNKNOWN'
                   WHEN SUM(CASE WHEN quality IS NULL AND sourceDeviceId = '__legacy__' THEN 1 ELSE 0 END) > 0
                        AND COUNT(DISTINCT sourceDeviceId) > 1 THEN 'UNKNOWN'
                   WHEN SUM(CASE WHEN quality = 'EXACT' THEN 1 ELSE 0 END) = COUNT(*) THEN 'EXACT'
                   ELSE 'LEGACY'
               END AS dayQuality
        FROM hour_usage
        WHERE date IN (:dates)
        GROUP BY date
        """
    )
    suspend fun dayQualitiesForDates(dates: List<String>): List<HourDayQuality>

    @Query("SELECT * FROM hour_usage WHERE date = :date ORDER BY hour")
    suspend fun getForDate(date: String): List<HourUsageEntity>

    /** CR-28：按来源取行（同来源取大合并用）。 */
    @Query("SELECT * FROM hour_usage WHERE date = :date AND sourceDeviceId = :sourceDeviceId ORDER BY hour")
    suspend fun getForDate(date: String, sourceDeviceId: String): List<HourUsageEntity>

    @Query("SELECT COUNT(*) FROM hour_usage")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM hour_usage WHERE date BETWEEN :start AND :end")
    suspend fun countBetween(start: String, end: String): Int

    /** 评审 P2-2：「有记录」按分钟合计判，0 分钟行不算有使用。 */
    @Query("SELECT COALESCE(SUM(minutes), 0) FROM hour_usage WHERE date BETWEEN :start AND :end")
    suspend fun sumMinutesBetween(start: String, end: String): Int

    /** 评审 P2-2 同口径：0 分钟占位行不算有记录。 */
    @Query("SELECT DISTINCT date FROM hour_usage WHERE date BETWEEN :start AND :end AND minutes > 0")
    suspend fun datesBetween(start: String, end: String): List<String>

    @Query("DELETE FROM hour_usage WHERE date = :date AND hour = :hour")
    suspend fun delete(date: String, hour: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: HourUsageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<HourUsageEntity>)

    /** 批 8：备份导出需要全表。 */
    @Query("SELECT * FROM hour_usage ORDER BY date, hour")
    suspend fun getAll(): List<HourUsageEntity>

    /** CR-28 归档：未归档行按日期命中 [dates] 归 [to]。 */
    @Query("UPDATE hour_usage SET sourceDeviceId = :to WHERE sourceDeviceId = '' AND date IN (:dates)")
    suspend fun archiveUnarchived(dates: List<String>, to: String): Int

    /** CR-28 归档：剩余未归档行归 [to]。 */
    @Query("UPDATE hour_usage SET sourceDeviceId = :to WHERE sourceDeviceId = ''")
    suspend fun archiveRest(to: String): Int

    /** Phase 2：冷启动归档预检（走 sourceDeviceId 索引）。 */
    @Query("SELECT EXISTS(SELECT 1 FROM hour_usage WHERE sourceDeviceId = '' LIMIT 1)")
    suspend fun hasUnarchived(): Boolean
}

data class HourBucketAggregated(val hour: Int, val minutes: Int)

/** D-07 Review 修复（P1-3）：`hour_usage` 独立四级日质量查询行。 */
data class HourDayQuality(val date: String, val dayQuality: String)

@Dao
interface PullLogDao {

    /** §5.10「覆盖本地」：清空该表后再导入备份。 */
    @Query("DELETE FROM pull_log")
    suspend fun deleteAll()

    @Insert
    suspend fun insert(row: PullLogEntity)

    /** 批 8：备份导出需要全表。 */
    @Query("SELECT * FROM pull_log ORDER BY pulledAt")
    suspend fun getAll(): List<PullLogEntity>

    @Query("SELECT * FROM pull_log ORDER BY pulledAt DESC LIMIT 1")
    suspend fun latest(): PullLogEntity?

    /** 6a 评审 P1-3：拉取失败/成功的毫秒时间戳（推导覆盖三态的 GAP 日）。 */
    @Query("SELECT pulledAt FROM pull_log WHERE ok = 0")
    suspend fun failedMs(): List<Long>

    @Query("SELECT pulledAt FROM pull_log WHERE ok = 1")
    suspend fun okMs(): List<Long>

    /**
     * D-07 方案 C+（G2 门禁，P1-1 按设备严格隔离）：仅取指定设备的主通道 Shizuku 有界连续观测窗口。
     * SQL 中 `NULL = :sourceDeviceId` 恒假，天然隔绝未知来源旧行与跨设备窗口。
     */
    @Query(
        "SELECT eventWindowStartMs, eventWindowEndMs FROM pull_log " +
            "WHERE ok = 1 AND source = 'shizuku' AND sourceDeviceId = :sourceDeviceId " +
            "AND eventWindowStartMs IS NOT NULL AND eventWindowEndMs IS NOT NULL"
    )
    suspend fun shizukuEventWindows(sourceDeviceId: String): List<PullWindowSpan>

    /** D-07 方案 C+（拍板 4，P1-1 按设备严格隔离）：指定设备最近一次成功采集时刻（截止今天 HH:mm 锚点）。 */
    @Query("SELECT MAX(pulledAt) FROM pull_log WHERE ok = 1 AND sourceDeviceId = :sourceDeviceId")
    suspend fun latestOkPulledAtForDevice(sourceDeviceId: String): Long?

    /** 批 14e：指定设备最近一次 Shizuku 主通道成功采集时刻（按设备严格隔离，不混入降级通道）。 */
    @Query("SELECT MAX(pulledAt) FROM pull_log WHERE ok = 1 AND source = 'shizuku' AND sourceDeviceId = :sourceDeviceId")
    suspend fun latestOkShizukuPulledAtForDevice(sourceDeviceId: String): Long?

    /** 兼容保留：全库最近一次成功采集时刻（诊断/旧调用点用；统计页/周期页必须走 [latestOkPulledAtForDevice]）。 */
    @Query("SELECT MAX(pulledAt) FROM pull_log WHERE ok = 1")
    suspend fun latestOkPulledAt(): Long?
}

@Dao
interface UnlockEventDao {

    /** §5.10「覆盖本地」：清空该表后再导入备份。 */
    @Query("DELETE FROM unlock_event")
    suspend fun deleteAll()

    /** §4 合并策略：主键去重，重复插入即忽略。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(row: UnlockEventEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(rows: List<UnlockEventEntity>)

    /** 批 8：备份导出需要全表。 */
    @Query("SELECT * FROM unlock_event ORDER BY occurredAtMs")
    suspend fun getAll(): List<UnlockEventEntity>

    /** 批 14f（v2）：按半开窗口 `[startMs, endMs)` 返回完整实体，供 SourceRebuild.snapshotOf 避免全表扫描。 */
    @Query("SELECT * FROM unlock_event WHERE occurredAtMs >= :startMs AND occurredAtMs < :endMs ORDER BY occurredAtMs")
    suspend fun entitiesInWindow(startMs: Long, endMs: Long): List<UnlockEventEntity>

    @Query("SELECT occurredAtMs FROM unlock_event WHERE occurredAtMs BETWEEN :startMs AND :endMs ORDER BY occurredAtMs")
    suspend fun msBetween(startMs: Long, endMs: Long): List<Long>

    /** CR-28：按来源计数（重算某来源的日聚合时，只数该来源的事件）。 */
    @Query("SELECT occurredAtMs FROM unlock_event WHERE occurredAtMs BETWEEN :startMs AND :endMs AND sourceDeviceId = :sourceDeviceId ORDER BY occurredAtMs")
    suspend fun msBetween(startMs: Long, endMs: Long, sourceDeviceId: String): List<Long>

    /** CR-28 归档：未归档且落在半开窗口 `[startMs, endMs)` 的行归 [to]。 */
    @Query("UPDATE unlock_event SET sourceDeviceId = :to WHERE sourceDeviceId = '' AND occurredAtMs >= :startMs AND occurredAtMs < :endMs")
    suspend fun archiveOverlapping(startMs: Long, endMs: Long, to: String): Int

    /** CR-28 归档：剩余未归档行归 [to]。 */
    @Query("UPDATE unlock_event SET sourceDeviceId = :to WHERE sourceDeviceId = ''")
    suspend fun archiveRest(to: String): Int

    /** Phase 2：冷启动归档预检（走 sourceDeviceId 索引）。 */
    @Query("SELECT EXISTS(SELECT 1 FROM unlock_event WHERE sourceDeviceId = '' LIMIT 1)")
    suspend fun hasUnarchived(): Boolean

    @Query("SELECT MIN(occurredAtMs) FROM unlock_event")
    suspend fun minMs(): Long?
}

@Dao
interface NotificationEventDao {

    /** §5.10「覆盖本地」：清空该表后再导入备份。 */
    @Query("DELETE FROM notification_event")
    suspend fun deleteAll()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(row: NotificationEventEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(rows: List<NotificationEventEntity>)

    @Query("SELECT * FROM notification_event WHERE occurredAtMs BETWEEN :startMs AND :endMs ORDER BY occurredAtMs")
    suspend fun between(startMs: Long, endMs: Long): List<NotificationEventEntity>

    /** CR-28：按来源取窗口行（同来源合并用；跨来源互不吞）。 */
    @Query("SELECT * FROM notification_event WHERE occurredAtMs BETWEEN :startMs AND :endMs AND sourceDeviceId = :sourceDeviceId ORDER BY occurredAtMs")
    suspend fun between(startMs: Long, endMs: Long, sourceDeviceId: String): List<NotificationEventEntity>

    @Query("SELECT * FROM notification_event ORDER BY occurredAtMs")
    suspend fun getAll(): List<NotificationEventEntity>

    /**
     * 按区间删除（6a 评审 P0）：Android 8–11 的 SQLite 绑定参数上限 999，
     * `IN (:msList)` 多日重拉必炸——区间删除无变量上限问题。
     */
    @Query("DELETE FROM notification_event WHERE occurredAtMs BETWEEN :startMs AND :endMs")
    suspend fun deleteBetween(startMs: Long, endMs: Long)

    /** CR-28：只删同来源的窗口行（legacy 只读保护：不得动其他来源）。 */
    @Query("DELETE FROM notification_event WHERE occurredAtMs BETWEEN :startMs AND :endMs AND sourceDeviceId = :sourceDeviceId")
    suspend fun deleteBetween(startMs: Long, endMs: Long, sourceDeviceId: String)

    /** CR-28 归档：未归档且落在半开窗口 `[startMs, endMs)` 的行归 [to]。 */
    @Query("UPDATE notification_event SET sourceDeviceId = :to WHERE sourceDeviceId = '' AND occurredAtMs >= :startMs AND occurredAtMs < :endMs")
    suspend fun archiveOverlapping(startMs: Long, endMs: Long, to: String): Int

    /** CR-28 归档：剩余未归档行归 [to]。 */
    @Query("UPDATE notification_event SET sourceDeviceId = :to WHERE sourceDeviceId = ''")
    suspend fun archiveRest(to: String): Int

    /** Phase 2：冷启动归档预检（走 sourceDeviceId 索引）。 */
    @Query("SELECT EXISTS(SELECT 1 FROM notification_event WHERE sourceDeviceId = '' LIMIT 1)")
    suspend fun hasUnarchived(): Boolean

    @Query("SELECT MIN(occurredAtMs) FROM notification_event")
    suspend fun minMs(): Long?
}

/**
 * 批 6g 三轮：会话区间 DAO（v2 新增表）。合并语义见 [ScreenSessionEntity] 注释：
 * 读出重叠窗口的旧行 → 与新拉取区间做扫线并集 → 先删后插（单事务）。
 */
@Dao
interface ScreenSessionDao {

    /** §5.10「覆盖本地」：清空该表后再导入备份。 */
    @Query("DELETE FROM screen_session")
    suspend fun deleteAll()


    /** 与窗口相交的全部区间（`endMs >= lo AND startMs <= hi`）。 */
    @Query("SELECT * FROM screen_session WHERE endMs >= :startMs AND startMs <= :endMs ORDER BY startMs")
    suspend fun overlapping(startMs: Long, endMs: Long): List<ScreenSessionEntity>

    /** CR-28：按来源取窗口区间（同来源扫线并集用；跨来源区间永不合并）。 */
    @Query("SELECT * FROM screen_session WHERE endMs >= :startMs AND startMs <= :endMs AND sourceDeviceId = :sourceDeviceId ORDER BY startMs")
    suspend fun overlapping(startMs: Long, endMs: Long, sourceDeviceId: String): List<ScreenSessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(rows: List<ScreenSessionEntity>)

    /** 批 8：备份导出 / 合并后重算需要全表。 */
    @Query("SELECT * FROM screen_session ORDER BY startMs")
    suspend fun getAll(): List<ScreenSessionEntity>

    /** 与窗口相交的区间整段删除（合并输出覆盖了它们的全部范围，无信息丢失）。 */
    @Query("DELETE FROM screen_session WHERE endMs >= :startMs AND startMs <= :endMs")
    suspend fun deleteOverlapping(startMs: Long, endMs: Long)

    /** CR-28：只删同来源的窗口区间（legacy 只读保护：不得动其他来源）。 */
    @Query("DELETE FROM screen_session WHERE endMs >= :startMs AND startMs <= :endMs AND sourceDeviceId = :sourceDeviceId")
    suspend fun deleteOverlapping(startMs: Long, endMs: Long, sourceDeviceId: String)

    /** CR-28 归档：未归档且与半开窗口 `[startMs, endMs)` **相交**的区间归 [to]
     *  （CR-28-R1 P1-4：`endMs > :startMs AND startMs < :endMs`——只在边界接触的
     *  不算相交）。 */
    @Query("UPDATE screen_session SET sourceDeviceId = :to WHERE sourceDeviceId = '' AND endMs > :startMs AND startMs < :endMs")
    suspend fun archiveOverlapping(startMs: Long, endMs: Long, to: String): Int

    /** CR-28 归档：剩余未归档行归 [to]。 */
    @Query("UPDATE screen_session SET sourceDeviceId = :to WHERE sourceDeviceId = ''")
    suspend fun archiveRest(to: String): Int

    /** Phase 2：冷启动归档预检（走 sourceDeviceId 索引）。 */
    @Query("SELECT EXISTS(SELECT 1 FROM screen_session WHERE sourceDeviceId = '' LIMIT 1)")
    suspend fun hasUnarchived(): Boolean

    @Query("SELECT COUNT(*) FROM screen_session")
    suspend fun count(): Int

    @Query("SELECT MIN(startMs) FROM screen_session WHERE kind = 'SCREEN'")
    suspend fun minScreenStartMs(): Long?
}

/**
 * 批 8 第一步：应用限额 DAO（完整业务在批 11：CRUD + 到量提醒）。
 * 这里只提供备份/恢复需要的批量读写与清空。
 */
@Dao
interface AppLimitDao {

    @Query("SELECT * FROM app_limit ORDER BY pkg")
    suspend fun getAll(): List<AppLimitEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rows: List<AppLimitEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: AppLimitEntity)

    @Query("DELETE FROM app_limit WHERE pkg = :pkg")
    suspend fun delete(pkg: String)

    @Query("DELETE FROM app_limit")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM app_limit")
    suspend fun count(): Int
}

@Dao
interface DeviceMergeLedgerDao {

    /**
     * 某来源设备**已合并过**的日期。
     *
     * 与旧 DataStore 账本的并集由调用方合成（`DeviceOperations`）——
     * 迁移期间两边都可能有历史，取并集才不会把老账丢掉、重新累加一遍。
     */
    @Query("SELECT date FROM device_merge_ledger WHERE deviceId = :deviceId")
    suspend fun datesOf(deviceId: String): List<String>

    /** CR-28 归档：全部来源设备的已合并日期（历史混合日判定用）。 */
    @Query("SELECT DISTINCT date FROM device_merge_ledger")
    suspend fun allDates(): List<String>

    /** CR-27：与 `mergeAccumulate` 的数据写入同事务写入。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(rows: List<DeviceMergeLedgerEntity>)

    /** 测试用：账本行数。 */
    @Query("SELECT COUNT(*) FROM device_merge_ledger")
    suspend fun count(): Int
}

/** CR-28 批次 D：历史重建流水（见 [RebuildLogEntity]）。 */
@Dao
interface RebuildLogDao {

    @Insert
    suspend fun insert(row: RebuildLogEntity): Long

    @Query("SELECT * FROM rebuild_log ORDER BY id")
    suspend fun getAll(): List<RebuildLogEntity>

    @Query("SELECT COUNT(*) FROM rebuild_log")
    suspend fun count(): Int
}

/** CR-30-R11（v9）：独立屏幕证据表 DAO（不参与 `SessionUnion`）。 */
@Dao
interface ScreenEvidenceDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(rows: List<ScreenEvidenceEntity>)

    @Query("SELECT * FROM screen_evidence ORDER BY startMs")
    suspend fun getAll(): List<ScreenEvidenceEntity>

    /** 按设备仅查未闭合锚点（endMs IS NULL），避免随 W1 WINDOW 行累积每次全表加载。 */
    @Query("SELECT * FROM screen_evidence WHERE endMs IS NULL AND sourceDeviceId = :sourceDeviceId")
    suspend fun anchorsForDevice(sourceDeviceId: String): List<ScreenEvidenceEntity>

    @Query("DELETE FROM screen_evidence")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM screen_evidence")
    suspend fun count(): Int
}

/** CR-30-R11（v9）：跨自然日窗口级应用聚合表 DAO（不混入单日 `app_usage`）。 */
@Dao
interface UsageWindowDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(rows: List<UsageWindowEntity>)

    @Query("SELECT * FROM usage_window ORDER BY startMs, pkg")
    suspend fun getAll(): List<UsageWindowEntity>

    @Query("DELETE FROM usage_window")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM usage_window")
    suspend fun count(): Int
}

data class PullWindowSpan(val eventWindowStartMs: Long, val eventWindowEndMs: Long)
