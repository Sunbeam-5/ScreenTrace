package com.screentrace.app.data

import com.screentrace.app.data.db.ScreenTraceDatabase
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Phase 2：冷启动数据库维护协调器（来源归档 + 超 24h 脏行清洗）。
 *
 * 设计要点（P1-3）：
 * 1. **异步错峰启动**：默认延迟 [DEFAULT_INITIAL_DELAY_MS]，避开首帧渲染与首次读库高峰；
 * 2. **快速短路**：先用轻量 `EXISTS` 查询判定，干净库零写事务、不建快照目录；
 * 3. **与拉取写入互斥（[dbWriteMutex]）**：防止冷启动维护与 [com.screentrace.app.data.pull.PullCoordinator]
 *    并发写入 Room 时发生竞态；
 * 4. **单飞幂等（[runGuard] + [completed]）**：整个进程生命周期至多执行一次真实维护；
 * 5. **静默不打扰**：仅当实际归档行数 > 0 或清洗校正天数 > 0（[Result.mutated]）时，才递增
 *    [mutationVersion] 并发射 [changes]，触发 UI 重载。
 */
class StartupMaintenance(
    private val db: ScreenTraceDatabase,
    private val localDeviceIdProvider: suspend () -> String,
    private val legacyDatesProvider: suspend () -> Set<String>,
    private val snapshotDir: File,
    private val dbWriteMutex: Mutex = Mutex(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val initialDelayMs: Long = DEFAULT_INITIAL_DELAY_MS
) {

    data class Result(
        val archivedRows: Int,
        val rebuiltDays: Int
    ) {
        val mutated: Boolean get() = archivedRows > 0 || rebuiltDays > 0
    }

    private val _mutationVersion = MutableStateFlow(0L)
    val mutationVersion: StateFlow<Long> = _mutationVersion

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val changes: SharedFlow<Unit> = _changes

    private val runGuard = Mutex()
    private val completed = CompletableDeferred<Result>()

    /** 等待首次冷启动维护完成（仅供测试或显式等待场景使用）。 */
    suspend fun awaitCompleted(): Result = completed.await()

    /** 在指定作用域内延迟错峰启动维护（单飞幂等）。 */
    fun schedule(scope: CoroutineScope): Job = scope.launch {
        if (initialDelayMs > 0L) {
            delay(initialDelayMs)
        }
        runOnce()
    }

    /** 执行一次冷启动维护；若已执行过则直接返回首次结果。 */
    suspend fun runOnce(): Result = runGuard.withLock {
        if (completed.isCompleted) {
            return@withLock completed.await()
        }
        val result = dbWriteMutex.withLock {
            val archived = try {
                if (SourceArchive.hasUnarchived(db)) {
                    val localId = localDeviceIdProvider()
                    if (localId.isNotEmpty()) {
                        val legacyDates = legacyDatesProvider()
                        SourceArchive.archive(db, localId, legacyDates, zone)
                    } else {
                        0
                    }
                } else {
                    0
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                0
            }

            val rebuilt = try {
                if (SourceRebuild.hasOversizedDays(db)) {
                    val report = SourceRebuild(db, zone).rebuildOversizedDays(snapshotDir)
                    if (!report.rolledBack) {
                        report.days.count { it.status == "oversized_corrected" }
                    } else {
                        0
                    }
                } else {
                    0
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                0
            }

            Result(archivedRows = archived, rebuiltDays = rebuilt)
        }

        if (result.mutated) {
            _mutationVersion.value += 1L
            _changes.tryEmit(Unit)
        }
        completed.complete(result)
        result
    }

    companion object {
        const val DEFAULT_INITIAL_DELAY_MS = 1_500L
    }
}
