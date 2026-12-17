package com.screentrace.app.data.reminder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.screentrace.app.AppContainer
import com.screentrace.app.MainActivity
import com.screentrace.app.R
import com.screentrace.app.ScreenTraceApp
import com.screentrace.app.data.prefs.AppLocale
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.pull.ProviderStatus
import com.screentrace.app.data.pull.PullChannel
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

/** 批 14e P2：夜间顺延 08:00 补评估调度抽象（便于 JVM/Robolectric 确定性测试去重与取消）。 */
internal interface ShizukuDeferredScheduler {
    fun scheduleAtDelay(context: Context, delayMs: Long)
    fun cancel(context: Context)
}

internal object WorkManagerShizukuDeferredScheduler : ShizukuDeferredScheduler {
    override fun scheduleAtDelay(context: Context, delayMs: Long) {
        val req = OneTimeWorkRequestBuilder<ShizukuDisconnectAlertDeferredWorker>()
            .setInitialDelay(delayMs.coerceAtLeast(60_000L), TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            ShizukuDisconnectAlertNotifier.DEFERRED_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            req
        )
    }

    override fun cancel(context: Context) {
        WorkManager.getInstance(context.applicationContext)
            .cancelUniqueWork(ShizukuDisconnectAlertNotifier.DEFERRED_WORK_NAME)
    }
}

/** 批 14e P2：夜间免打扰顺延至次日 08:00 的一次性补评估 Worker。 */
class ShizukuDisconnectAlertDeferredWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? ScreenTraceApp ?: return Result.success()
        runCatching {
            ShizukuDisconnectAlertNotifier.evaluateAndNotify(applicationContext, app.container)
        }
        return Result.success()
    }
}

/**
 * 批 14e：Shizuku 掉线 / 重启主动提醒通知器。
 *
 * - 挂在现有 `DailyPullWorker` 之后执行，不新增常驻后台服务；
 * - 命中夜间免打扰（22:00–08:00）时自动排入次日 08:00 唯一一次性补评估任务（REPLACE 去重）；
 * - 关闭开关或主通道 Shizuku 恢复拉取成功时自动消警、清冷却并取消挂起的补评估任务。
 */
object ShizukuDisconnectAlertNotifier {

    const val CHANNEL_ID = "shizuku_disconnect_alerts"
    const val NOTIFICATION_ID = 2100
    const val EXTRA_OPEN_DIAGNOSTICS = "open_settings_diagnostics"
    const val DEFERRED_WORK_NAME = "screentrace_shizuku_alert_deferred"

    internal var deferredScheduler: ShizukuDeferredScheduler = WorkManagerShizukuDeferredScheduler

    suspend fun evaluateAndNotify(
        context: Context,
        container: AppContainer,
        nowMs: Long = System.currentTimeMillis(),
        nowLocalTime: LocalTime = LocalTime.now(),
        nowDateTime: LocalDateTime = LocalDateTime.now().with(nowLocalTime)
    ) {
        val settings = container.settings
        val enabled = runCatching { settings.shizukuDisconnectAlertEnabled.first() }.getOrDefault(false)
        if (!enabled) {
            cancelNotification(context)
            return
        }

        val statuses = runCatching { container.pullCoordinator.channelStatuses() }.getOrDefault(emptyList())
        val shizukuStatus = statuses.firstOrNull { it.first == PullChannel.SHIZUKU }?.second
            ?: ProviderStatus.TEMPORARILY_UNAVAILABLE

        if (shizukuStatus == ProviderStatus.AVAILABLE) {
            clearAlert(context, settings)
            return
        }

        val deviceId = runCatching { settings.getOrCreateDeviceId() }.getOrNull() ?: return
        val lastShizukuOkMs = runCatching {
            container.db.pullLogDao().latestOkShizukuPulledAtForDevice(deviceId)
        }.getOrNull()
        val lastAlertMs = runCatching { settings.lastShizukuDisconnectAlertMs.first() }.getOrNull()

        val decision = ShizukuDisconnectAlertPolicy.evaluate(
            enabled = true,
            shizukuStatus = shizukuStatus,
            lastShizukuOkMs = lastShizukuOkMs,
            lastAlertSentMs = lastAlertMs,
            nowMs = nowMs,
            nowLocalTime = nowLocalTime
        )
        handleDecision(
            context = context,
            settings = settings,
            decision = decision,
            nowMs = nowMs,
            nowDateTime = nowDateTime
        )
    }

    internal suspend fun handleDecision(
        context: Context,
        settings: SettingsStore,
        decision: ShizukuDisconnectAlertDecision,
        nowMs: Long,
        nowDateTime: LocalDateTime
    ) {
        when (decision) {
            is ShizukuDisconnectAlertDecision.ShouldNotify -> {
                if (PeriodReminderScheduler.hasNotificationPermission(context)) {
                    ensureChannel(context)
                    if (postNotification(context, decision.hoursSinceLastOk)) {
                        runCatching { settings.setLastShizukuDisconnectAlertMs(nowMs) }
                        cancelDeferred(context)
                    }
                }
            }
            is ShizukuDisconnectAlertDecision.Skip -> when (decision.reason) {
                SkipReason.QUIET_HOURS -> {
                    val delayMs = ShizukuDisconnectAlertPolicy.delayToNextDaytimeMs(nowDateTime)
                    if (delayMs > 0L) {
                        runCatching { deferredScheduler.scheduleAtDelay(context, delayMs) }
                    }
                }
                SkipReason.DISABLED, SkipReason.SHIZUKU_AVAILABLE -> {
                    cancelDeferred(context)
                }
                else -> Unit
            }
        }
    }

    /** 仅当主通道 Shizuku 本次拉取成功时消警并取消夜间顺延任务，防止降级 UsageStats 误清告警。 */
    suspend fun onPullSuccess(
        context: Context,
        settings: SettingsStore,
        channel: PullChannel
    ) {
        if (channel == PullChannel.SHIZUKU) {
            clearAlert(context, settings)
        }
    }

    suspend fun clearAlert(context: Context, settings: SettingsStore) {
        cancelNotification(context)
        val hasAlertTs = runCatching { settings.lastShizukuDisconnectAlertMs.first() != null }
            .getOrDefault(false)
        if (hasAlertTs) {
            runCatching { settings.setLastShizukuDisconnectAlertMs(null) }
        }
    }

    /** 关闭提醒开关或消警时同步撤销通知与次日 08:00 顺延补评估任务。 */
    fun cancelNotification(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
        cancelDeferred(context)
    }

    fun cancelDeferred(context: Context) {
        runCatching { deferredScheduler.cancel(context) }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val localized = AppLocale.wrap(context)
        val channel = NotificationChannel(
            CHANNEL_ID,
            localized.getString(R.string.notif_shizuku_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = localized.getString(R.string.notif_shizuku_channel_desc)
        }
        nm.createNotificationChannel(channel)
    }

    private fun postNotification(context: Context, hoursSinceLastOk: Long): Boolean {
        val localized = AppLocale.wrap(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_DIAGNOSTICS, true)
        }
        val pi = PendingIntent.getActivity(
            context,
            210,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_screentrace)
            .setContentTitle(localized.getString(R.string.notif_shizuku_title, hoursSinceLastOk))
            .setContentText(localized.getString(R.string.notif_shizuku_body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        return runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)
    }
}
