package com.screentrace.app.ui

import com.screentrace.app.contract.EmptyUsageRepository
import com.screentrace.app.contract.UsageRepository
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * P2-3 / P3-1 回归：月历有记录日查询的取消透传、错误不毒化缓存、重载/切设备后旧查询不回写、
 * 以及旧 Job finally 不误删新 Job 所有权登记。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordedDatesRaceTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `取消异常必须透传且不把空集合写入缓存`() = runTest {
        var calls = 0
        val ym = YearMonth.of(2026, 12)
        val expected = setOf(LocalDate.of(2026, 12, 9))
        val repo = object : UsageRepository by EmptyUsageRepository() {
            override suspend fun recordedDatesInMonth(yearMonth: YearMonth): Set<LocalDate> {
                calls++
                if (calls == 1) throw CancellationException("month swipe cancelled")
                return expected
            }
        }
        val vm = AppViewModel(repository = repo, todayProvider = { LocalDate.of(2026, 12, 9) })
        advanceUntilIdle()

        var caughtCancel = false
        try {
            vm.loadRecordedDates(ym)
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue("CancellationException 必须透传", caughtCancel)
        assertNull("取消后不得缓存空集合", vm.recordedDatesByMonth.value[ym])

        // 再次查询应真正命中仓库并写入正确结果
        assertEquals(expected, vm.loadRecordedDates(ym))
        assertEquals(expected, vm.recordedDatesByMonth.value[ym])
    }

    @Test
    fun `旧设备延迟查询在重载后完成时不得覆盖新状态缓存也不返回过期结果`() = runTest {
        val ym = YearMonth.of(2026, 12)
        val gate = CompletableDeferred<Set<LocalDate>>()
        val staleDates = setOf(LocalDate.of(2026, 12, 1))
        val repo = object : UsageRepository by EmptyUsageRepository() {
            override suspend fun recordedDatesInMonth(yearMonth: YearMonth): Set<LocalDate> = gate.await()
        }
        val vm = AppViewModel(repository = repo, todayProvider = { LocalDate.of(2026, 12, 9) })
        advanceUntilIdle()

        val inflight = async { vm.loadRecordedDates(ym) }
        advanceUntilIdle()

        // 模拟切设备 / 刷新导致 loadAll 清空缓存并推进代际
        vm.reload()
        advanceUntilIdle()

        // 旧查询此时才返回，绝不能把旧结果写回当前缓存，也不应将旧集合直接返回给当前日期选择器
        gate.complete(staleDates)
        val returned = inflight.await()
        assertTrue("过期代际查询不得返回旧设备日期", returned.isEmpty())
        assertFalse(
            "旧代际查询结果不得回写到当前缓存",
            vm.recordedDatesByMonth.value.containsKey(ym)
        )
    }

    @Test
    fun `P3-1 旧 Job 取消后延迟执行 finally 不得删除同月新 Job 的所有权登记`() = runTest {
        val ym = YearMonth.of(2026, 12)
        val jobAStarted = CompletableDeferred<Unit>()
        val releaseJobAFinally = CompletableDeferred<Unit>()
        val jobBGate = CompletableDeferred<Set<LocalDate>>()
        val expectedDates = setOf(LocalDate.of(2026, 12, 10))
        var callCount = 0

        val repo = object : UsageRepository by EmptyUsageRepository() {
            override suspend fun recordedDatesInMonth(yearMonth: YearMonth): Set<LocalDate> {
                val n = ++callCount
                return if (n == 1) {
                    jobAStarted.complete(Unit)
                    try {
                        CompletableDeferred<Set<LocalDate>>().await()
                    } finally {
                        // 确定性暂停旧协程 A 的清理路径，保证它在 Job B 启动之后才进入外层 finally
                        withContext(NonCancellable) {
                            releaseJobAFinally.await()
                        }
                    }
                } else {
                    jobBGate.await()
                }
            }
        }

        val vm = AppViewModel(repository = repo, todayProvider = { LocalDate.of(2026, 12, 10) })
        advanceUntilIdle()

        // 1. 启动同月查询 A
        vm.ensureMonthRecordedDates(ym)
        advanceUntilIdle()
        jobAStarted.await()
        assertEquals(1, callCount)

        // 2. 重载清空缓存并取消 Job A（A 此时停在 NonCancellable cleanup 中，尚未执行外层 finally）
        vm.reload()
        advanceUntilIdle()

        // 3. 重新启动同月查询 B
        vm.ensureMonthRecordedDates(ym)
        advanceUntilIdle()
        assertEquals(2, callCount)

        // 4. 放行旧协程 A，让其进入 ensureMonthRecordedDates 的 finally
        releaseJobAFinally.complete(Unit)
        advanceUntilIdle()

        // 5. 此时 Job B 仍在运行；再次 ensureMonthRecordedDates 不应重复发起第 3 次查询
        vm.ensureMonthRecordedDates(ym)
        advanceUntilIdle()
        assertEquals("旧 Job A 的 finally 不得删除新 Job B 的登记", 2, callCount)

        // 6. 完成 Job B，验证结果正确落库
        jobBGate.complete(expectedDates)
        advanceUntilIdle()
        assertEquals(expectedDates, vm.recordedDatesByMonth.value[ym])
    }
}
