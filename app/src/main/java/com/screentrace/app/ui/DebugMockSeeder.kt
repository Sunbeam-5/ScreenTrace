package com.screentrace.app.ui

import androidx.room.withTransaction
import com.screentrace.app.AppContainer
import com.screentrace.app.BuildConfig
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.NotificationType
import com.screentrace.app.data.db.AppUsageEntity
import com.screentrace.app.data.db.CollectionStatusValues
import com.screentrace.app.data.db.DataQualityValues
import com.screentrace.app.data.db.DaySummaryEntity
import com.screentrace.app.data.db.HourUsageEntity
import com.screentrace.app.data.db.NotificationEventEntity
import com.screentrace.app.data.db.PullLogEntity
import com.screentrace.app.data.db.ScreenSessionEntity
import com.screentrace.app.data.db.UnlockEventEntity
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.min

/**
 * 仅 Debug 构建生效的模拟器演示数据灌入工具（`--ez debug_seed_mock true`）。
 * Release 构建下 [seed] 恒返回 false，不触碰任何表。
 */
object DebugMockSeeder {

    internal data class MockApp(
        val pkg: String,
        val name: String,
        val category: String,
        val weight: Int,
        val notifies: Boolean
    )

    internal data class MockDataset(
        val days: List<DaySummaryEntity>,
        val apps: List<AppUsageEntity>,
        val hours: List<HourUsageEntity>,
        val sessions: List<ScreenSessionEntity>,
        val unlocks: List<UnlockEventEntity>,
        val notifications: List<NotificationEventEntity>,
        val pullLog: PullLogEntity
    )

    private val MOCK_APPS = listOf(
        MockApp("com.tencent.mm", "微信", AppCategory.SOCIAL.label, 28, true),
        MockApp("tv.danmaku.bili", "哔哩哔哩", AppCategory.VIDEO.label, 22, true),
        MockApp("com.openai.chatgpt", "ChatGPT", AppCategory.AI.label, 14, false),
        MockApp("com.android.chrome", "Chrome", AppCategory.TOOLS.label, 12, true),
        MockApp("com.ss.android.ugc.aweme", "抖音", AppCategory.VIDEO.label, 10, true),
        MockApp("com.miHoYo.Yuanshen", "原神", AppCategory.GAME.label, 6, false),
        MockApp("com.taobao.taobao", "淘宝", AppCategory.SHOPPING.label, 5, true),
        MockApp("com.tencent.qqmusic", "QQ音乐", AppCategory.OTHER.label, 3, false)
    )

    private val WAKING_HOURS = listOf(8, 9, 12, 13, 15, 18, 19, 20, 21, 22, 23)
    private val HOUR_WEIGHTS = listOf(6, 7, 10, 8, 9, 8, 11, 13, 12, 10, 6)
    private val GAP_OFFSETS = setOf(18L, 19L)
    private const val TOTAL_DAYS = 45
    private const val EVENT_DAYS = 14

    suspend fun seed(container: AppContainer, isDebug: Boolean = BuildConfig.DEBUG): Boolean {
        if (!isDebug) return false
        val deviceId = container.settings.getOrCreateDeviceId()
        container.setCurrentDevice(deviceId)
        val dataset = buildDataset(
            today = LocalDate.now(),
            nowMs = System.currentTimeMillis(),
            deviceId = deviceId
        )
        val db = container.db
        container.withDbWriteLock {
            db.withTransaction {
                db.daySummaryDao().deleteAll()
                db.appUsageDao().deleteAll()
                db.hourUsageDao().deleteAll()
                db.screenSessionDao().deleteAll()
                db.unlockEventDao().deleteAll()
                db.notificationEventDao().deleteAll()
                db.pullLogDao().deleteAll()

                db.daySummaryDao().upsert(dataset.days)
                db.appUsageDao().insertAll(dataset.apps)
                db.hourUsageDao().insertAll(dataset.hours)
                db.screenSessionDao().insert(dataset.sessions)
                db.unlockEventDao().insertIgnore(dataset.unlocks)
                db.notificationEventDao().insertIgnore(dataset.notifications)
                db.pullLogDao().insert(dataset.pullLog)
            }
        }
        android.util.Log.i(
            "DebugMockSeeder",
            "Seeded ${dataset.days.size} days, ${dataset.apps.size} app rows for $deviceId"
        )
        return true
    }

    internal fun buildDataset(
        today: LocalDate,
        nowMs: Long,
        deviceId: String,
        zone: ZoneId = ZoneId.systemDefault()
    ): MockDataset {
        val days = mutableListOf<DaySummaryEntity>()
        val apps = mutableListOf<AppUsageEntity>()
        val hours = mutableListOf<HourUsageEntity>()
        val sessions = mutableListOf<ScreenSessionEntity>()
        val unlocks = mutableListOf<UnlockEventEntity>()
        val notifications = mutableListOf<NotificationEventEntity>()
        val notifyApps = MOCK_APPS.filter { it.notifies }

        for (offset in (TOTAL_DAYS - 1) downTo 0) {
            if (offset.toLong() in GAP_OFFSETS) continue
            val date = today.minusDays(offset.toLong())
            val dateStr = date.toString()
            val screenMin = when (offset) {
                0 -> 235
                1 -> 278
                else -> {
                    val base = 185 + ((offset * 37) % 180)
                    val weekendBoost = if (date.dayOfWeek.value >= 6) 45 else 0
                    (base + weekendBoost).coerceIn(145, 410)
                }
            }
            val unlockCount = (28 + ((offset * 13 + screenMin / 10) % 39)).coerceIn(28, 66)
            val launchCount = (48 + ((offset * 17 + screenMin / 6) % 71)).coerceIn(48, 118)
            val longestMin = (26 + ((offset * 11 + screenMin / 9) % 49)).coerceIn(26, 74)
            val dayStartMs = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val dayPulledAt = if (offset == 0) nowMs else dayStartMs + 23L * 3600_000L

            days += DaySummaryEntity(
                date = dateStr,
                screenMin = screenMin,
                screenUnlockMin = screenMin,
                unlocks = unlockCount,
                launches = launchCount,
                longestSessionMin = longestMin,
                pulledAt = dayPulledAt,
                sourceDeviceId = deviceId,
                screenQuality = DataQualityValues.EXACT
            )

            // 应用分布（每日 6–8 个应用）
            val activeCount = 6 + (offset % 3)
            val dayApps = MOCK_APPS.take(activeCount)
            val appWeights = dayApps.mapIndexed { idx, app ->
                (app.weight + ((offset * 5 + idx * 7) % 9) - 4).coerceAtLeast(2)
            }
            val appWeightSum = appWeights.sum().coerceAtLeast(1)
            var remainingAppMin = screenMin
            dayApps.forEachIndexed { idx, app ->
                val minutes = if (idx == dayApps.lastIndex) {
                    remainingAppMin.coerceAtLeast(0)
                } else {
                    ((screenMin * appWeights[idx]) / appWeightSum).coerceAtLeast(1)
                        .also { remainingAppMin -= it }
                }
                if (minutes > 0) {
                    val appLaunches = ((launchCount * appWeights[idx]) / appWeightSum).coerceAtLeast(1)
                    apps += AppUsageEntity(
                        date = dateStr,
                        pkg = app.pkg,
                        name = app.name,
                        minutes = minutes,
                        launches = appLaunches,
                        category = app.category,
                        sourceDeviceId = deviceId,
                        minutesQuality = DataQualityValues.EXACT
                    )
                }
            }

            // 小时分布（每小时严格 <= 60 分钟）
            val hourWeightSum = HOUR_WEIGHTS.sum()
            val bucketMinutes = IntArray(WAKING_HOURS.size)
            var assigned = 0
            WAKING_HOURS.indices.forEach { idx ->
                val raw = (screenMin * HOUR_WEIGHTS[idx]) / hourWeightSum
                val clamped = min(raw, 60)
                bucketMinutes[idx] = clamped
                assigned += clamped
            }
            var leftover = screenMin - assigned
            var cursor = 0
            while (leftover > 0 && cursor < WAKING_HOURS.size * 6) {
                val idx = cursor % WAKING_HOURS.size
                if (bucketMinutes[idx] < 60) {
                    bucketMinutes[idx]++
                    leftover--
                }
                cursor++
            }
            WAKING_HOURS.forEachIndexed { idx, hour ->
                val mins = bucketMinutes[idx]
                if (mins > 0) {
                    hours += HourUsageEntity(
                        date = dateStr,
                        hour = hour,
                        minutes = mins,
                        sourceDeviceId = deviceId,
                        quality = DataQualityValues.EXACT
                    )
                }
            }

            // 亮屏会话（3–5 段互不重叠区间，包含 longestSessionMin）
            val sessionCount = 3 + (offset % 3)
            val sessionHours = listOf(8, 12, 15, 19, 21).take(sessionCount)
            var remainingSessionMin = screenMin
            sessionHours.forEachIndexed { idx, hour ->
                val lengthMin = when {
                    idx == sessionHours.lastIndex -> remainingSessionMin.coerceIn(10, 120)
                    idx == sessionHours.size / 2 -> min(longestMin, remainingSessionMin)
                    else -> ((screenMin - longestMin) / (sessionCount - 1).coerceAtLeast(1)).coerceIn(10, 60)
                }
                remainingSessionMin = (remainingSessionMin - lengthMin).coerceAtLeast(0)
                val startMs = dayStartMs + hour * 3600_000L + (idx * 7L) * 60_000L
                val endMs = (startMs + lengthMin * 60_000L).let {
                    if (offset == 0) min(it, nowMs - 1000L) else it
                }
                if (endMs > startMs) {
                    sessions += ScreenSessionEntity(
                        startMs = startMs,
                        endMs = endMs,
                        kind = ScreenSessionEntity.KIND_SCREEN,
                        sourceDeviceId = deviceId
                    )
                }
            }

            // 最近 14 天生成解锁与通知事件明细
            if (offset < EVENT_DAYS) {
                val maxTs = if (offset == 0) (nowMs - 60_000L).coerceAtLeast(dayStartMs + 60_000L)
                else dayStartMs + 23L * 3600_000L + 50L * 60_000L
                val preferredStartMs = dayStartMs + 8L * 3600_000L
                val eventStartMs = if (preferredStartMs < maxTs) {
                    preferredStartMs
                } else {
                    (maxTs - 4L * 3600_000L).coerceAtLeast(dayStartMs)
                }
                val eventSpanMs = (maxTs - eventStartMs).coerceAtLeast(1_000L)

                for (i in 0 until unlockCount) {
                    val ts = eventStartMs + (eventSpanMs * i) / unlockCount.coerceAtLeast(1)
                    if (ts <= maxTs) {
                        unlocks += UnlockEventEntity(
                            occurredAtMs = ts,
                            sourceDeviceId = deviceId,
                            seq = i
                        )
                    }
                }

                val interruptions = (42 + ((offset * 19) % 58))
                for (i in 0 until interruptions) {
                    val app = notifyApps[(i + offset) % notifyApps.size]
                    val ts = eventStartMs + (eventSpanMs * i) / interruptions.coerceAtLeast(1)
                    if (ts <= maxTs) {
                        notifications += NotificationEventEntity(
                            occurredAtMs = ts,
                            type = NotificationType.INTERRUPTION.name,
                            pkg = app.pkg,
                            channelId = "mock_ch_${app.pkg.substringAfterLast('.')}",
                            sourceDeviceId = deviceId,
                            seq = i
                        )
                        if (i % 2 == 0) {
                            val seenTs = min(ts + 45_000L, maxTs)
                            notifications += NotificationEventEntity(
                                occurredAtMs = seenTs,
                                type = NotificationType.SEEN.name,
                                pkg = app.pkg,
                                channelId = "mock_ch_${app.pkg.substringAfterLast('.')}",
                                sourceDeviceId = deviceId,
                                seq = i
                            )
                        }
                    }
                }
            }
        }

        val eventWindowStartMs = today.minusDays((EVENT_DAYS - 1).toLong())
            .atStartOfDay(zone)
            .toInstant()
            .toEpochMilli()
        val pullLog = PullLogEntity(
            pulledAt = nowMs,
            source = "shizuku",
            ok = true,
            note = "debug_mock_seed",
            collectionStatus = CollectionStatusValues.OK,
            eventWindowStartMs = eventWindowStartMs,
            eventWindowEndMs = nowMs,
            sourceDeviceId = deviceId
        )

        return MockDataset(
            days = days,
            apps = apps,
            hours = hours,
            sessions = sessions,
            unlocks = unlocks,
            notifications = notifications,
            pullLog = pullLog
        )
    }
}
