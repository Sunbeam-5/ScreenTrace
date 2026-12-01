package com.screentrace.app.data.reminder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.screentrace.app.AppContainer
import com.screentrace.app.MainActivity
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.pull.ProviderStatus
import com.screentrace.app.data.pull.PullChannel
import java.time.LocalTime
import kotlinx.coroutines.flow.first

/**
 * 批 14e：Shizuku 掉线 / 重启主动提醒通知器。
 *
 * - 挂在现有 `DailyPullWorker` 之后执行，不新增常驻后台服务；
 * - 点击通知直达「设置 → 关于与诊断」；
 * - 主通道 Shizuku 恢复并拉取成功时自动消警并清冷却。
 */
object ShizukuDisconnectAlertNotifier {

    const val CHANNEL_ID = "shizuku_disconnect_alerts"
    const val NOTIFICATION_ID = 2100
    const val EXTRA_OPEN_DIAGNOSTICS = "open_settings_diagnostics"

    suspend fun evaluateAndNotify(
        context: Context,
        container: AppContainer,
        nowMs: Long = System.currentTimeMillis(),
        nowLocalTime: LocalTime = LocalTime.now()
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
        if (decision is ShizukuDisconnectAlertDecision.ShouldNotify &&
            PeriodReminderScheduler.hasNotificationPermission(context)
        ) {
            ensureChannel(context)
            if (postNotification(context, decision.hoursSinceLastOk)) {
                runCatching { settings.setLastShizukuDisconnectAlertMs(nowMs) }
            }
        }
    }

    /** 仅当主通道 Shizuku 本次拉取成功时消警，防止降级 UsageStats 拉取误清断连告警或重复探测 IPC。 */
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

    fun cancelNotification(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Shizuku 掉线提醒",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "当 Shizuku 主通道连续超过 24 小时未成功采集时温和提醒重新激活"
        }
        nm.createNotificationChannel(channel)
    }

    private fun postNotification(context: Context, hoursSinceLastOk: Long): Boolean {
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
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Shizuku 主通道已断开超过 ${hoursSinceLastOk} 小时")
            .setContentText("点击查看采集诊断并重新激活，避免屏幕使用记录断档")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        return runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)
    }
}
