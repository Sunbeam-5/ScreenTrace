package com.screentrace.app.data.reminder

import com.screentrace.app.data.pull.ProviderStatus
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 批 14e（1A/2A/3A）：Shizuku 掉线 / 重启主动提醒纯策略（JVM 可测，与 Android 框架解耦）。
 *
 * 规则：
 * - 默认关闭；仅对本机曾成功走过 Shizuku 主通道（`lastShizukuOkMs != null`）的设备生效，
 *   纯用降级通道 `UsageStats` 的用户绝不被打扰；
 * - 当前 Shizuku 状态不可用且距最近一次 Shizuku 成功拉取 >= 24 小时才触发；
 * - 夜间免打扰（22:00–08:00 不发通知，顺延到次日白天）；
 * - 同一轮断连每 24 小时最多提醒 1 次。
 */
sealed interface ShizukuDisconnectAlertDecision {
    data class ShouldNotify(val hoursSinceLastOk: Long) : ShizukuDisconnectAlertDecision
    data class Skip(val reason: SkipReason) : ShizukuDisconnectAlertDecision
}

enum class SkipReason {
    DISABLED,
    NEVER_USED_SHIZUKU,
    SHIZUKU_AVAILABLE,
    WITHIN_THRESHOLD,
    QUIET_HOURS,
    COOLDOWN_ACTIVE
}

object ShizukuDisconnectAlertPolicy {

    const val DISCONNECT_THRESHOLD_MS: Long = 24L * 3600L * 1000L
    const val COOLDOWN_MS: Long = 24L * 3600L * 1000L
    const val QUIET_START_HOUR: Int = 22
    const val QUIET_END_HOUR: Int = 8

    fun isQuietHours(time: LocalTime): Boolean =
        time.hour >= QUIET_START_HOUR || time.hour < QUIET_END_HOUR

    /**
     * P2（Batch 14e）：计算夜间免打扰（22:00–08:00）顺延到下一次 08:00 的延迟毫秒数。
     * 白天返回 0L；夜间返回至少 60s（避免临界秒抖动）。
     */
    fun delayToNextDaytimeMs(now: LocalDateTime): Long {
        if (!isQuietHours(now.toLocalTime())) return 0L
        val target = if (now.hour >= QUIET_START_HOUR) {
            now.toLocalDate().plusDays(1).atTime(QUIET_END_HOUR, 0)
        } else {
            now.toLocalDate().atTime(QUIET_END_HOUR, 0)
        }
        return Duration.between(now, target).toMillis().coerceAtLeast(60_000L)
    }

    fun evaluate(
        enabled: Boolean,
        shizukuStatus: ProviderStatus,
        lastShizukuOkMs: Long?,
        lastAlertSentMs: Long?,
        nowMs: Long,
        nowLocalTime: LocalTime
    ): ShizukuDisconnectAlertDecision {
        if (!enabled) return ShizukuDisconnectAlertDecision.Skip(SkipReason.DISABLED)
        if (lastShizukuOkMs == null) return ShizukuDisconnectAlertDecision.Skip(SkipReason.NEVER_USED_SHIZUKU)
        if (shizukuStatus == ProviderStatus.AVAILABLE) {
            return ShizukuDisconnectAlertDecision.Skip(SkipReason.SHIZUKU_AVAILABLE)
        }
        val elapsedMs = nowMs - lastShizukuOkMs
        if (elapsedMs < DISCONNECT_THRESHOLD_MS) {
            return ShizukuDisconnectAlertDecision.Skip(SkipReason.WITHIN_THRESHOLD)
        }
        // 冷却优先于夜间免打扰：已发过且仍在 24h 冷却期内时，不应触发夜间顺延 08:00 补发
        if (lastAlertSentMs != null && (nowMs - lastAlertSentMs) < COOLDOWN_MS) {
            return ShizukuDisconnectAlertDecision.Skip(SkipReason.COOLDOWN_ACTIVE)
        }
        if (isQuietHours(nowLocalTime)) {
            return ShizukuDisconnectAlertDecision.Skip(SkipReason.QUIET_HOURS)
        }
        val hours = (elapsedMs / (3600L * 1000L)).coerceAtLeast(24L)
        return ShizukuDisconnectAlertDecision.ShouldNotify(hoursSinceLastOk = hours)
    }
}
