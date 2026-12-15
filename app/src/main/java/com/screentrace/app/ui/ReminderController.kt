package com.screentrace.app.ui

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.reminder.PeriodReminderPolicy
import com.screentrace.app.data.reminder.ReminderConfig
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * TD-05：周期总结提醒与 Shizuku 掉线提醒的状态与串行写盘协作者（从 [AppViewModel] 抽离）。
 */
internal class ReminderController(
    private val scope: CoroutineScope,
    private val settings: SettingsStore?,
    private val onReminderConfigChanged: ((ReminderConfig) -> Unit)?,
    private val todayProvider: () -> LocalDate,
    private val showNotice: (String) -> Unit,
    private val persist: (onDone: (() -> Unit)?, block: suspend (SettingsStore) -> Unit) -> Unit
) {
    private val _weeklyReminderEnabled = mutableStateOf(false)
    val weeklyReminderEnabled: State<Boolean> = _weeklyReminderEnabled

    private val _monthlyReminderEnabled = mutableStateOf(false)
    val monthlyReminderEnabled: State<Boolean> = _monthlyReminderEnabled

    /** 批 14e：Shizuku 掉线 / 重启主动提醒开关（默认关闭）。 */
    private val _shizukuAlertEnabled = mutableStateOf(false)
    val shizukuAlertEnabled: State<Boolean> = _shizukuAlertEnabled

    /** 在途写盘计数 + 串行锁：防 DataStore 旧值回放覆盖乐观态，并保证连续切换最终落盘与 UI 一致。 */
    private var shizukuAlertInFlightWrites: Int = 0
    private val shizukuAlertWriteMutex = Mutex()
    private var reminderInFlightWrites: Int = 0
    private val reminderWriteMutex = Mutex()

    private val _reminderHour = mutableStateOf(ReminderConfig.DEFAULT_HOUR)
    val reminderHour: State<Int> = _reminderHour
    private val _reminderMinute = mutableStateOf(ReminderConfig.DEFAULT_MINUTE)
    val reminderMinute: State<Int> = _reminderMinute

    fun observeSettings(store: SettingsStore) {
        // CR-30 §7-30：周期总结提醒（默认关闭；在途写盘屏蔽旧回放，避免快速切换回弹）
        scope.launch {
            runCatching {
                store.weeklyReminderEnabled.collect { value ->
                    if (reminderInFlightWrites == 0) _weeklyReminderEnabled.value = value
                }
            }
        }
        scope.launch {
            runCatching {
                store.monthlyReminderEnabled.collect { value ->
                    if (reminderInFlightWrites == 0) _monthlyReminderEnabled.value = value
                }
            }
        }
        scope.launch {
            runCatching {
                store.shizukuDisconnectAlertEnabled.collect { value ->
                    if (shizukuAlertInFlightWrites == 0) {
                        _shizukuAlertEnabled.value = value
                    }
                }
            }
        }
        scope.launch {
            runCatching {
                store.reminderHour.collect { value ->
                    if (reminderInFlightWrites == 0) _reminderHour.value = value
                }
            }
        }
        scope.launch {
            runCatching {
                store.reminderMinute.collect { value ->
                    if (reminderInFlightWrites == 0) _reminderMinute.value = value
                }
            }
        }
    }

    /**
     * 原子持久化周期提醒配置并在落盘后按持久化真源同步 WorkManager：
     * - 使用单次 `store.setReminderConfig(...)` 原子落盘；
     * - 写入成功时触发排程与提示；写入失败时从 DataStore 回滚 UI 状态、提示失败，并按持久化旧配置兜底重算排程；
     * - 开启周/月开关时预置当前已到期周期的去重键，避免下次冷启动突兀补发开启前的旧周期。
     */
    private fun persistReminderConfigAndSchedule(
        seedWeeklyKey: String? = null,
        seedMonthlyKey: String? = null,
        successNotice: String? = null
    ) {
        val store = settings
        if (store == null) {
            onReminderConfigChanged?.invoke(currentReminderConfig())
            successNotice?.let { showNotice(it) }
            return
        }
        reminderInFlightWrites++
        scope.launch {
            try {
                reminderWriteMutex.withLock {
                    val latest = currentReminderConfig()
                    val saveResult = runCatching {
                        store.setReminderConfig(
                            weeklyEnabled = latest.weeklyEnabled,
                            monthlyEnabled = latest.monthlyEnabled,
                            hour = latest.hour,
                            minute = latest.minute,
                            seedLastWeeklyKey = seedWeeklyKey,
                            seedLastMonthlyKey = seedMonthlyKey
                        )
                    }
                    if (saveResult.isSuccess) {
                        onReminderConfigChanged?.invoke(latest)
                        successNotice?.let { showNotice(it) }
                    } else {
                        // 落盘失败：从 DataStore 恢复真实持久化状态并按旧真源恢复排程，绝不宣称修改成功
                        val persisted = runCatching { store.readReminderConfig() }.getOrNull()
                        if (persisted != null) {
                            _weeklyReminderEnabled.value = persisted.weeklyEnabled
                            _monthlyReminderEnabled.value = persisted.monthlyEnabled
                            _reminderHour.value = persisted.hour
                            _reminderMinute.value = persisted.minute
                            onReminderConfigChanged?.invoke(persisted)
                        }
                        showNotice("保存提醒设置失败，请重试")
                    }
                }
            } finally {
                reminderInFlightWrites = (reminderInFlightWrites - 1).coerceAtLeast(0)
            }
        }
    }

    fun setWeeklyReminderEnabled(enabled: Boolean) {
        if (enabled == _weeklyReminderEnabled.value) return
        _weeklyReminderEnabled.value = enabled
        val seedKey = if (enabled) {
            val now = LocalDateTime.of(todayProvider(), LocalTime.now())
            PeriodReminderPolicy.evaluateDueReminders(
                now = now,
                config = currentReminderConfig().copy(weeklyEnabled = true, monthlyEnabled = false)
            ).firstOrNull()?.periodKey
        } else {
            null
        }
        persistReminderConfigAndSchedule(seedWeeklyKey = seedKey)
    }

    fun setMonthlyReminderEnabled(enabled: Boolean) {
        if (enabled == _monthlyReminderEnabled.value) return
        _monthlyReminderEnabled.value = enabled
        val seedKey = if (enabled) {
            val now = LocalDateTime.of(todayProvider(), LocalTime.now())
            PeriodReminderPolicy.evaluateDueReminders(
                now = now,
                config = currentReminderConfig().copy(weeklyEnabled = false, monthlyEnabled = true)
            ).firstOrNull()?.periodKey
        } else {
            null
        }
        persistReminderConfigAndSchedule(seedMonthlyKey = seedKey)
    }

    /** 批 14e：切换 Shizuku 掉线主动提醒开关（在途写盘屏蔽旧回放 + 互斥串行落盘最新值）。 */
    fun setShizukuAlertEnabled(enabled: Boolean) {
        if (enabled == _shizukuAlertEnabled.value) return
        _shizukuAlertEnabled.value = enabled
        shizukuAlertInFlightWrites++
        persist({
            shizukuAlertInFlightWrites = (shizukuAlertInFlightWrites - 1).coerceAtLeast(0)
        }) { store ->
            shizukuAlertWriteMutex.withLock {
                val latest = _shizukuAlertEnabled.value
                store.setShizukuDisconnectAlertEnabled(latest)
                if (!latest) store.setLastShizukuDisconnectAlertMs(null)
            }
        }
    }

    /** v1.1.0：修改周期总结推送时间并原子落盘后再重排 WorkManager 任务。 */
    fun setReminderTime(hour: Int, minute: Int) {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        _reminderHour.value = h
        _reminderMinute.value = m
        persistReminderConfigAndSchedule(
            successNotice = "提醒时间已更新为 %02d:%02d".format(h, m)
        )
    }

    private fun currentReminderConfig() = ReminderConfig(
        weeklyEnabled = _weeklyReminderEnabled.value,
        monthlyEnabled = _monthlyReminderEnabled.value,
        hour = _reminderHour.value,
        minute = _reminderMinute.value
    )
}
