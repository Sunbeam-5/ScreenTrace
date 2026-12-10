package com.screentrace.app.ui

import com.screentrace.app.contract.EmptyUsageRepository
import com.screentrace.app.contract.UsageRepository
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * P2-3 回归：月历有记录日查询的取消透传、错误不毒化缓存、重载/切设备后旧查询不回写。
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
    fun `旧设备延迟查询在重载后完成时不得覆盖新状态缓存`() = runTest {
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

        // 旧查询此时才返回，绝不能把旧结果写回当前缓存
        gate.complete(staleDates)
        inflight.await()
        assertFalse(
            "旧代际查询结果不得回写到当前缓存",
            vm.recordedDatesByMonth.value.containsKey(ym)
        )
    }
}
