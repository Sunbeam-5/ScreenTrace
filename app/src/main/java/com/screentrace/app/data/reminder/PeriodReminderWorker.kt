package com.screentrace.app.data.reminder

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.screentrace.app.MainActivity
import com.screentrace.app.ScreenTraceApp
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.contract.UsageCalculator
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * 提醒排程并发协调器：统一收口所有 WorkManager 写入（UI 配置变更、App 启动同步、Worker 执行后重排）。
 *
 * - 权威变更（UI / 启动）调用 [nextToken] 在调用线程同步签发递增版本号并登记在途计数，
 *   通过 [submit] 在互斥锁内仅允许最新版本号落定；
 * - Worker 启动读配置前调用 [currentToken] 抓取基线版本，执行结束通过 [submitFromWorker] 提交重排：
 *   只要期间发生过任意权威变更（或存在在途权威变更），旧 Worker 的重排一律丢弃，绝不复活已关闭提醒或回滚新时间。
 */
internal class ReminderSyncCoordinator {
    private val generation = AtomicLong(0L)
    private val inFlightAuthoritative = AtomicLong(0L)
    private val applyMutex = Mutex()

    /** 读取当前权威版本号（供 Worker 启动时记录基线，不推进版本号）。 */
    fun currentToken(): Long = generation.get()

    /** 检查 Worker 基线版本号是否依然有效（未发生新权威变更且无在途权威变更）。 */
    fun isWorkerTokenValid(observedToken: Long): Boolean =
        observedToken == generation.get() && inFlightAuthoritative.get() == 0L

    /** 权威持久化开始前立即推进版本并标记在途，确保并发中的旧 Worker 立刻失效不得再发通知。 */
    fun beginAuthoritativeWrite(): Long {
        inFlightAuthoritative.incrementAndGet()
        return generation.incrementAndGet()
    }

    /** 权威持久化结束（或失败）时释放本次在途计数。 */
    fun endAuthoritativeWrite() {
        inFlightAuthoritative.updateAndGet { (it - 1L).coerceAtLeast(0L) }
    }

    /** 在调用线程同步签发权威版本号并标记在途，确保先发起的变更版本号严格小于后发起的变更。 */
    fun nextToken(): Long {
        inFlightAuthoritative.incrementAndGet()
        return generation.incrementAndGet()
    }

    suspend fun submit(
        token: Long,
        readKeys: suspend () -> Pair<String?, String?>,
        applySchedule: (lastWeeklyKey: String?, lastMonthlyKey: String?) -> Unit
    ): Boolean {
        return try {
            val (lastWeekly, lastMonthly) = readKeys()
            applyMutex.withLock {
                if (token != generation.get()) return@withLock false
                applySchedule(lastWeekly, lastMonthly)
                true
            }
        } finally {
            inFlightAuthoritative.decrementAndGet()
        }
    }

    /**
     * Worker 完成后的受控重排入口：仅当自 Worker 读配置起未发生任何权威配置变更、
     * 且当前无在途权威变更时才允许提交下一次排程。
     */
    suspend fun submitFromWorker(
        observedToken: Long,
        applySchedule: () -> Unit
    ): Boolean = applyMutex.withLock {
        if (observedToken != generation.get() || inFlightAuthoritative.get() > 0L) {
            return@withLock false
        }
        applySchedule()
        true
    }
}

/**
 * CR-30 §7-30：周期总结提醒 WorkManager 非精确调度器。
 *
 * - 所有 WorkManager `enqueueUniqueWork` / `cancelUniqueWork` 严格收敛于 [ReminderSyncCoordinator]；
 * - 关闭即取消排期，无常驻服务、无精确闹钟；
 * - 触发前复查开关与有效统计数据，无有效数据不发误导通知；
 * - 通知点击直达「日历 → 周期总结」对应周期。
 */
object PeriodReminderScheduler {

    const val WORK_NAME = "screentrace_period_summary_reminder"
    const val CHANNEL_ID = "period_summary_reminders"
    const val EXTRA_PERIOD_TYPE = "open_period_type"

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val coordinator = ReminderSyncCoordinator()

    /** 底层 WorkManager 写入，严禁对外暴露以免绕过 [coordinator]。 */
    private fun applyWorkManagerSchedule(
        context: Context,
        config: ReminderConfig,
        now: LocalDateTime = LocalDateTime.now(),
        lastWeeklyKey: String? = null,
        lastMonthlyKey: String? = null,
        allowCatchUp: Boolean = false
    ) {
        val delayMs = PeriodReminderPolicy.scheduleDelayMillis(
            now = now,
            config = config,
            lastWeeklyKey = lastWeeklyKey,
            lastMonthlyKey = lastMonthlyKey,
            allowCatchUp = allowCatchUp
        )
        val wm = WorkManager.getInstance(context.applicationContext)
        if (delayMs == null) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val req = OneTimeWorkRequestBuilder<PeriodReminderWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()
        wm.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, req)
    }

    /** Worker 读取配置前抓取基线版本号。 */
    internal fun captureWorkerToken(): Long = coordinator.currentToken()

    /** Worker 发送通知前复核基线版本号是否仍有效。 */
    internal fun isWorkerTokenValid(observedToken: Long): Boolean =
        coordinator.isWorkerTokenValid(observedToken)

    /** UI 开始持久化提醒配置前立即标记在途权威变更，阻止并发中的旧 Worker 发出过期通知。 */
    internal fun markAuthoritativeWriteStarted() {
        coordinator.beginAuthoritativeWrite()
    }

    /** UI 持久化提醒配置结束（成功触发排程后或写盘失败时）释放外层在途计数。 */
    internal fun markAuthoritativeWriteFinished() {
        coordinator.endAuthoritativeWrite()
    }

    /** Worker 执行完后经协调器提交下一次排程（或空配置取消），绝不覆盖较新的 UI 配置。 */
    internal suspend fun syncFromWorker(
        context: Context,
        config: ReminderConfig,
        now: LocalDateTime = LocalDateTime.now(),
        observedToken: Long
    ): Boolean = coordinator.submitFromWorker(observedToken) {
        applyWorkManagerSchedule(
            context = context,
            config = config,
            now = now,
            allowCatchUp = false
        )
    }

    /**
     * 从持久化设置读取已发送周期 key 后重排提醒（App 启动与配置变更入口使用）：
     * - App 启动（`allowCatchUp = true`）若当前周期已到点且未发送，以短延迟触发补发，避免 `REPLACE` 覆盖掉延迟中的提醒；
     * - 设置页手动开关/改时间（`allowCatchUp = false`）按下一个自然周周一 / 次月 1 日生效，避免刚开开关 5 秒后突兀补发旧周期。
     * 通过同步版本号 + 互斥提交确保旧配置不会晚到覆盖新配置。
     */
    suspend fun syncFromStore(
        context: Context,
        config: ReminderConfig,
        settings: com.screentrace.app.data.prefs.SettingsStore,
        now: LocalDateTime = LocalDateTime.now(),
        token: Long = coordinator.nextToken(),
        allowCatchUp: Boolean = true
    ) {
        coordinator.submit(
            token = token,
            readKeys = {
                val lastWeekly = runCatching { settings.lastWeeklyReminderKey.first() }.getOrNull()
                val lastMonthly = runCatching { settings.lastMonthlyReminderKey.first() }.getOrNull()
                lastWeekly to lastMonthly
            },
            applySchedule = { lastWeekly, lastMonthly ->
                applyWorkManagerSchedule(
                    context = context,
                    config = config,
                    now = now,
                    lastWeeklyKey = lastWeekly,
                    lastMonthlyKey = lastMonthly,
                    allowCatchUp = allowCatchUp
                )
            }
        )
    }

    /**
     * 供 UI 配置变更回调使用：在调用线程同步签发最新版本号并在共享后台作用域中串行落定，
     * 避免每次回调创建独立 CoroutineScope 导致乱序覆盖；设置变更按未来周期排程（`allowCatchUp = false`）。
     */
    fun enqueueSyncFromStore(
        context: Context,
        config: ReminderConfig,
        settings: com.screentrace.app.data.prefs.SettingsStore,
        now: LocalDateTime = LocalDateTime.now()
    ) {
        val appContext = context.applicationContext
        val token = coordinator.nextToken()
        syncScope.launch {
            runCatching {
                syncFromStore(
                    context = appContext,
                    config = config,
                    settings = settings,
                    now = now,
                    token = token,
                    allowCatchUp = false
                )
            }
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "周期总结提醒",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "每周一与每月 1 日提醒查看上一完整周期的屏幕使用总结"
        }
        nm.createNotificationChannel(channel)
    }

    /** v1.1.0：发送一条本地测试通知，用于即时验证系统通知权限与渠道畅通。 */
    fun sendTestNotification(context: Context): Boolean {
        if (!hasNotificationPermission(context)) return false
        ensureChannel(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            199,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(com.screentrace.app.R.drawable.ic_stat_screentrace)
            .setContentTitle("屏迹提醒测试")
            .setContentText("通知通道正常，周/月总结与掉线提醒都会按设定送达。")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        return runCatching {
            NotificationManagerCompat.from(context).notify(2099, notification)
            true
        }.getOrDefault(false)
    }
}

class PeriodReminderWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ScreenTraceApp ?: return Result.success()
        val container = app.container
        val settings = container.settings

        runReminderWork(
            now = LocalDateTime.now(),
            captureToken = PeriodReminderScheduler::captureWorkerToken,
            isTokenValid = PeriodReminderScheduler::isWorkerTokenValid,
            readConfig = {
                val weekly = runCatching { settings.weeklyReminderEnabled.first() }.getOrDefault(false)
                val monthly = runCatching { settings.monthlyReminderEnabled.first() }.getOrDefault(false)
                val hour = runCatching { settings.reminderHour.first() }.getOrDefault(ReminderConfig.DEFAULT_HOUR)
                val minute = runCatching { settings.reminderMinute.first() }.getOrDefault(ReminderConfig.DEFAULT_MINUTE)
                ReminderConfig(weeklyEnabled = weekly, monthlyEnabled = monthly, hour = hour, minute = minute)
            },
            readSentKeys = {
                val lastWeekly = runCatching { settings.lastWeeklyReminderKey.first() }.getOrNull()
                val lastMonthly = runCatching { settings.lastMonthlyReminderKey.first() }.getOrNull()
                lastWeekly to lastMonthly
            },
            hasPermission = { PeriodReminderScheduler.hasNotificationPermission(applicationContext) },
            ensureChannel = { PeriodReminderScheduler.ensureChannel(applicationContext) },
            loadAvgMinutes = { due ->
                val selection = DateSelection.Range(due.startDate, due.endDate)
                val summary = runCatching { container.repository.summary(selection) }.getOrNull()
                if (summary != null && summary.hasAnyRecord && summary.completeDays > 0) {
                    summary.averageScreenUnlockMin
                } else {
                    null
                }
            },
            postNotification = { due, avgMin -> postReminderNotification(applicationContext, due, avgMin) },
            markSentKey = { periodType, key ->
                runCatching {
                    when (periodType) {
                        PeriodType.WEEK -> settings.setLastWeeklyReminderKey(key)
                        PeriodType.MONTH -> settings.setLastMonthlyReminderKey(key)
                        PeriodType.YEAR -> Unit
                    }
                }
            },
            reschedule = { config, now, observedToken ->
                runCatching {
                    PeriodReminderScheduler.syncFromWorker(
                        context = applicationContext,
                        config = config,
                        now = now,
                        observedToken = observedToken
                    )
                }
            }
        )
        return Result.success()
    }

    private fun postReminderNotification(context: Context, due: ReminderDue, avgMinutes: Int): Boolean {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(PeriodReminderScheduler.EXTRA_PERIOD_TYPE, due.periodType.name)
        }
        val pi = PendingIntent.getActivity(
            context,
            due.periodType.ordinal + 100,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = when (due.periodType) {
            PeriodType.WEEK -> "上周使用总结已生成"
            PeriodType.MONTH -> "上月使用总结已生成"
            PeriodType.YEAR -> "周期总结已生成"
        }
        val rangeText = "${due.startDate.monthValue}月${due.startDate.dayOfMonth}日–" +
            "${due.endDate.monthValue}月${due.endDate.dayOfMonth}日"
        val body = "$rangeText · 日均 ${UsageCalculator.formatDuration(avgMinutes)}"

        val notification = NotificationCompat.Builder(context, PeriodReminderScheduler.CHANNEL_ID)
            .setSmallIcon(com.screentrace.app.R.drawable.ic_stat_screentrace)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        return runCatching {
            NotificationManagerCompat.from(context).notify(2000 + due.periodType.ordinal, notification)
            true
        }.getOrDefault(false)
    }

    companion object {
        /**
         * 周期总结 Worker 核心执行流程（可独立单测，与 [doWork] 共用同一份代码）：
         * 1. 读配置前抓取协调器基线版本；
         * 2. 统计查询返回后、发送通知前再次核对代际，失效则立即中止（不发过期通知、不写去重键、不重排）；
         * 3. 仅在通知实际投递成功后才写入去重键（失败保留补发机会；固定通知 ID 覆盖保证无重复堆积）。
         */
        internal suspend fun runReminderWork(
            now: LocalDateTime,
            captureToken: () -> Long,
            isTokenValid: (Long) -> Boolean,
            readConfig: suspend () -> ReminderConfig,
            readSentKeys: suspend () -> Pair<String?, String?>,
            hasPermission: () -> Boolean,
            ensureChannel: () -> Unit,
            loadAvgMinutes: suspend (ReminderDue) -> Int?,
            postNotification: (ReminderDue, Int) -> Boolean,
            markSentKey: suspend (PeriodType, String) -> Unit,
            reschedule: suspend (ReminderConfig, LocalDateTime, Long) -> Unit
        ) {
            val observedToken = captureToken()
            val config = readConfig()
            if (!config.anyEnabled) {
                reschedule(config, now, observedToken)
                return
            }

            val (lastWeekly, lastMonthly) = readSentKeys()
            val dueList = PeriodReminderPolicy.evaluateDueReminders(now, config, lastWeekly, lastMonthly)

            if (dueList.isNotEmpty() && hasPermission()) {
                ensureChannel()
                for (due in dueList) {
                    val avgMin = loadAvgMinutes(due) ?: continue
                    // 发送通知前复核协调器代际：若统计查询期间用户已关闭或修改配置，立即中止
                    if (!isTokenValid(observedToken)) return
                    if (postNotification(due, avgMin)) {
                        markSentKey(due.periodType, due.periodKey)
                    }
                }
            }

            reschedule(config, now, observedToken)
        }
    }
}
