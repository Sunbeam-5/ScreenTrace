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
 * 提醒排程并发协调器：以同步递增版本号 + 互斥锁保证只有最新配置能提交 WorkManager 操作，
 * 防止旧配置异步任务（如关闭提醒）晚于新配置（如开启提醒）完成而误取消排程。
 */
internal class ReminderSyncCoordinator {
    private val generation = AtomicLong(0L)
    private val applyMutex = Mutex()

    /** 在调用线程同步签发版本号，确保先发起的变更版本号严格小于后发起的变更。 */
    fun nextToken(): Long = generation.incrementAndGet()

    suspend fun submit(
        token: Long,
        readKeys: suspend () -> Pair<String?, String?>,
        applySchedule: (lastWeeklyKey: String?, lastMonthlyKey: String?) -> Unit
    ): Boolean {
        val (lastWeekly, lastMonthly) = readKeys()
        return applyMutex.withLock {
            if (token != generation.get()) return@withLock false
            applySchedule(lastWeekly, lastMonthly)
            true
        }
    }
}

/**
 * CR-30 §7-30：周期总结提醒 WorkManager 非精确调度器。
 *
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

    fun sync(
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

    /**
     * 从持久化设置读取已发送周期 key 后重排提醒（App 启动与配置变更入口使用）：
     * 若当前周期已到点且未发送，以短延迟触发补发，避免 `REPLACE` 覆盖掉延迟中的提醒。
     * 通过同步版本号 + 互斥提交确保旧配置不会晚到覆盖新配置。
     */
    suspend fun syncFromStore(
        context: Context,
        config: ReminderConfig,
        settings: com.screentrace.app.data.prefs.SettingsStore,
        now: LocalDateTime = LocalDateTime.now(),
        token: Long = coordinator.nextToken()
    ) {
        coordinator.submit(
            token = token,
            readKeys = {
                val lastWeekly = runCatching { settings.lastWeeklyReminderKey.first() }.getOrNull()
                val lastMonthly = runCatching { settings.lastMonthlyReminderKey.first() }.getOrNull()
                lastWeekly to lastMonthly
            },
            applySchedule = { lastWeekly, lastMonthly ->
                sync(
                    context = context,
                    config = config,
                    now = now,
                    lastWeeklyKey = lastWeekly,
                    lastMonthlyKey = lastMonthly,
                    allowCatchUp = true
                )
            }
        )
    }

    /**
     * 供 UI 配置变更回调使用：在调用线程同步签发最新版本号并在共享后台作用域中串行落定，
     * 避免每次回调创建独立 CoroutineScope 导致乱序覆盖。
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
                    token = token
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

        val weekly = runCatching { settings.weeklyReminderEnabled.first() }.getOrDefault(false)
        val monthly = runCatching { settings.monthlyReminderEnabled.first() }.getOrDefault(false)
        val hour = runCatching { settings.reminderHour.first() }.getOrDefault(ReminderConfig.DEFAULT_HOUR)
        val minute = runCatching { settings.reminderMinute.first() }.getOrDefault(ReminderConfig.DEFAULT_MINUTE)
        val config = ReminderConfig(weeklyEnabled = weekly, monthlyEnabled = monthly, hour = hour, minute = minute)

        if (!config.anyEnabled) {
            runCatching { PeriodReminderScheduler.sync(applicationContext, config) }
            return Result.success()
        }

        val lastWeekly = runCatching { settings.lastWeeklyReminderKey.first() }.getOrNull()
        val lastMonthly = runCatching { settings.lastMonthlyReminderKey.first() }.getOrNull()
        val now = LocalDateTime.now()
        val dueList = PeriodReminderPolicy.evaluateDueReminders(now, config, lastWeekly, lastMonthly)

        if (dueList.isNotEmpty() && PeriodReminderScheduler.hasNotificationPermission(applicationContext)) {
            PeriodReminderScheduler.ensureChannel(applicationContext)
            for (due in dueList) {
                val selection = DateSelection.Range(due.startDate, due.endDate)
                val summary = runCatching { container.repository.summary(selection) }.getOrNull()
                val avgMin = summary?.averageScreenUnlockMin
                if (summary != null && summary.hasAnyRecord && summary.completeDays > 0 && avgMin != null) {
                    postReminderNotification(applicationContext, due, avgMin)
                    when (due.periodType) {
                        PeriodType.WEEK -> settings.setLastWeeklyReminderKey(due.periodKey)
                        PeriodType.MONTH -> settings.setLastMonthlyReminderKey(due.periodKey)
                        PeriodType.YEAR -> Unit
                    }
                }
            }
        }

        // 排入下一次未来周期提醒（本轮已评估过当前到期窗口，allowCatchUp = false 防止无权限/无数据时短延迟死循环）
        runCatching { PeriodReminderScheduler.sync(applicationContext, config, now, allowCatchUp = false) }
        return Result.success()
    }

    private fun postReminderNotification(context: Context, due: ReminderDue, avgMinutes: Int) {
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

        runCatching {
            NotificationManagerCompat.from(context).notify(2000 + due.periodType.ordinal, notification)
        }
    }
}
