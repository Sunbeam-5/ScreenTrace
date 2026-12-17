package com.screentrace.app.data.reminder

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.screentrace.app.MainActivity
import com.screentrace.app.R
import com.screentrace.app.ScreenTraceApp
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.data.prefs.AppLocale
import com.screentrace.app.data.prefs.SettingsStore
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 提醒排程单一真源协调器：
 * 所有 WorkManager 写入均在互斥锁内重新读取持久化 DataStore 最新配置与已发送键再计算排程，
 * 无需内存版本号或跨线程在途计数，天然消除 UI↔UI、Worker↔UI、冷启动↔Worker 之间的代际漂移。
 */
internal class ReminderReconciler(
    private val mutex: Mutex = Mutex()
) {
    suspend fun reconcile(
        readState: suspend () -> Triple<ReminderConfig, String?, String?>,
        applySchedule: (config: ReminderConfig, lastWeeklyKey: String?, lastMonthlyKey: String?) -> Unit
    ) = mutex.withLock {
        val (config, lastWeekly, lastMonthly) = readState()
        applySchedule(config, lastWeekly, lastMonthly)
    }
}

/**
 * CR-30 §7-30：周期总结提醒 WorkManager 非精确调度器。
 *
 * - 所有 WorkManager `enqueueUniqueWork` / `cancelUniqueWork` 严格收敛于 [reconciler]；
 * - 每次提交都在锁内以持久化 DataStore 为唯一真源重算排程；
 * - 关闭即取消排期，无常驻服务、无精确闹钟；
 * - 通知点击直达「日历 → 周期总结」对应周期。
 */
object PeriodReminderScheduler {

    const val WORK_NAME = "screentrace_period_summary_reminder"
    const val CHANNEL_ID = "period_summary_reminders"
    const val EXTRA_PERIOD_TYPE = "open_period_type"

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reconciler = ReminderReconciler()

    /** 底层 WorkManager 写入，严禁对外暴露以免绕过 [reconciler]。 */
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

    /**
     * 以持久化 DataStore 为唯一真源重算并提交 WorkManager 排程（App 启动、设置变更、Worker 结束统一入口）：
     * - App 启动（`allowCatchUp = true`）：若存在已到期未发周期，以短延迟补发；
     * - 设置页变更 / Worker 结束后（`allowCatchUp = false`）：按下一个自然周周一 / 次月 1 日排程。
     */
    suspend fun syncFromStore(
        context: Context,
        config: ReminderConfig? = null,
        settings: SettingsStore,
        now: LocalDateTime = LocalDateTime.now(),
        allowCatchUp: Boolean = true
    ) {
        reconciler.reconcile(
            readState = {
                val persisted = runCatching { settings.readReminderConfig() }.getOrElse { config ?: ReminderConfig() }
                val lastWeekly = runCatching { settings.lastWeeklyReminderKey.first() }.getOrNull()
                val lastMonthly = runCatching { settings.lastMonthlyReminderKey.first() }.getOrNull()
                Triple(persisted, lastWeekly, lastMonthly)
            },
            applySchedule = { latestConfig, lastWeekly, lastMonthly ->
                applyWorkManagerSchedule(
                    context = context,
                    config = latestConfig,
                    now = now,
                    lastWeeklyKey = lastWeekly,
                    lastMonthlyKey = lastMonthly,
                    allowCatchUp = allowCatchUp
                )
            }
        )
    }

    /**
     * 供 UI 配置变更回调使用：在共享后台作用域串行调用 [syncFromStore]（以 DataStore 为真源，`allowCatchUp = false`）。
     */
    fun enqueueSyncFromStore(
        context: Context,
        config: ReminderConfig,
        settings: SettingsStore,
        now: LocalDateTime = LocalDateTime.now()
    ) {
        val appContext = context.applicationContext
        syncScope.launch {
            runCatching {
                syncFromStore(
                    context = appContext,
                    config = config,
                    settings = settings,
                    now = now,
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
        val localized = AppLocale.wrap(context)
        val channel = NotificationChannel(
            CHANNEL_ID,
            localized.getString(R.string.notif_period_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = localized.getString(R.string.notif_period_channel_desc)
        }
        // createNotificationChannel 对已存在渠道会原地更新名称与描述，切语言后同步生效
        nm.createNotificationChannel(channel)
    }

    /** v1.1.0：发送一条本地测试通知，用于即时验证系统通知权限与渠道畅通。 */
    fun sendTestNotification(context: Context): Boolean {
        if (!hasNotificationPermission(context)) return false
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return false
        ensureChannel(context)
        val localized = AppLocale.wrap(context)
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
            .setSmallIcon(R.drawable.ic_stat_screentrace)
            .setContentTitle(localized.getString(R.string.notif_period_test_title))
            .setContentText(localized.getString(R.string.notif_period_test_body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        return runCatching {
            nm.notify(2099, notification)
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

        val shouldRetry = runReminderWork(
            now = LocalDateTime.now(),
            runAttemptCount = runAttemptCount,
            readConfig = { runCatching { settings.readReminderConfig() }.getOrDefault(ReminderConfig()) },
            readSentKeys = {
                val lastWeekly = runCatching { settings.lastWeeklyReminderKey.first() }.getOrNull()
                val lastMonthly = runCatching { settings.lastMonthlyReminderKey.first() }.getOrNull()
                lastWeekly to lastMonthly
            },
            hasPermission = {
                PeriodReminderScheduler.hasNotificationPermission(applicationContext) &&
                    NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()
            },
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
                    true
                }.onFailure {
                    Log.w(TAG, "保存周期总结去重键失败（$periodType/$key）", it)
                }.getOrDefault(false)
            },
            reconcileNext = { now ->
                runCatching {
                    PeriodReminderScheduler.syncFromStore(
                        context = applicationContext,
                        settings = settings,
                        now = now,
                        allowCatchUp = false
                    )
                }
            }
        )
        return if (shouldRetry) Result.retry() else Result.success()
    }

    private fun postReminderNotification(context: Context, due: ReminderDue, avgMinutes: Int): Boolean {
        val nm = NotificationManagerCompat.from(context)
        if (!PeriodReminderScheduler.hasNotificationPermission(context) || !nm.areNotificationsEnabled()) {
            return false
        }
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
        val language = AppLocale.readSaved(context)
        val localized = AppLocale.wrap(context, language)
        val title = when (due.periodType) {
            PeriodType.WEEK -> localized.getString(R.string.notif_period_week_title)
            PeriodType.MONTH -> localized.getString(R.string.notif_period_month_title)
            PeriodType.YEAR -> localized.getString(R.string.notif_period_year_title)
        }
        val rangeText = AppLocale.formatDateRange(due.startDate, due.endDate, language)
        val durationText = AppLocale.formatDuration(avgMinutes, language)
        val body = localized.getString(R.string.notif_period_body, rangeText, durationText)

        val notification = NotificationCompat.Builder(context, PeriodReminderScheduler.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_screentrace)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        return runCatching {
            nm.notify(2000 + due.periodType.ordinal, notification)
            true
        }.getOrDefault(false)
    }

    companion object {
        private const val TAG = "PeriodReminderWorker"
        /** 单周期通知投递失败时的最大自动重试次数，避免异常环境下无限重试。 */
        const val MAX_RETRY_ATTEMPTS: Int = 3

        /**
         * 周期总结 Worker 核心执行流程（与 [doWork] 共用同一份代码，返回 `true` 表示需要 `Result.retry()`）：
         * 1. 读取最新持久化配置，未开启时直接按 DataStore 真源重算（取消残留任务）；
         * 2. 统计查询返回后、发送通知前再次读取持久化配置确认对应开关仍然开启；
         * 3. 仅在通知实际投递成功后写入去重键；若投递失败且未超过 [MAX_RETRY_ATTEMPTS]，返回 `true` 交由 WorkManager 重试当前周期；
         * 4. 无需重试时调用 [reconcileNext]，由统一协调器按 DataStore 最新真源排入下一周期。
         */
        internal suspend fun runReminderWork(
            now: LocalDateTime,
            runAttemptCount: Int = 0,
            readConfig: suspend () -> ReminderConfig,
            readSentKeys: suspend () -> Pair<String?, String?>,
            hasPermission: () -> Boolean,
            ensureChannel: () -> Unit,
            loadAvgMinutes: suspend (ReminderDue) -> Int?,
            postNotification: (ReminderDue, Int) -> Boolean,
            markSentKey: suspend (PeriodType, String) -> Boolean,
            reconcileNext: suspend (LocalDateTime) -> Unit
        ): Boolean {
            val initialConfig = readConfig()
            if (!initialConfig.anyEnabled) {
                reconcileNext(now)
                return false
            }

            val (lastWeekly, lastMonthly) = readSentKeys()
            val dueList = PeriodReminderPolicy.evaluateDueReminders(now, initialConfig, lastWeekly, lastMonthly)
            var anyDeliveryFailed = false

            if (dueList.isNotEmpty() && hasPermission()) {
                ensureChannel()
                for (due in dueList) {
                    val avgMin = loadAvgMinutes(due) ?: continue
                    // 发送前直接复核持久化真源：若查询期间用户已关闭对应开关，跳过发送
                    val latestConfig = readConfig()
                    val stillEnabled = when (due.periodType) {
                        PeriodType.WEEK -> latestConfig.weeklyEnabled
                        PeriodType.MONTH -> latestConfig.monthlyEnabled
                        PeriodType.YEAR -> false
                    }
                    if (!stillEnabled) continue

                    if (postNotification(due, avgMin)) {
                        markSentKey(due.periodType, due.periodKey)
                    } else {
                        anyDeliveryFailed = true
                    }
                }
            }

            if (anyDeliveryFailed && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                return true
            }
            reconcileNext(now)
            return false
        }
    }
}
