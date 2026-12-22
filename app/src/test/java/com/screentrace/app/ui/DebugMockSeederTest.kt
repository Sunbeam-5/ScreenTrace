package com.screentrace.app.ui

import com.screentrace.app.contract.NotificationType
import com.screentrace.app.data.db.CollectionStatusValues
import com.screentrace.app.data.db.DataQualityValues
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugMockSeederTest {

    @Test
    fun `buildDataset generates 43 recorded days with valid hourly and event rows`() {
        val zone = ZoneId.of("UTC")
        val today = LocalDate.of(2026, 12, 22)
        val nowMs = today.atTime(15, 0).atZone(zone).toInstant().toEpochMilli()
        val deviceId = "emu-test-device"

        val ds = DebugMockSeeder.buildDataset(today, nowMs, deviceId, zone)

        // 45 natural days minus 2 intentional gap days
        assertEquals(43, ds.days.size)
        assertTrue(ds.days.none { it.date == today.minusDays(18).toString() })
        assertTrue(ds.days.none { it.date == today.minusDays(19).toString() })
        assertTrue(ds.days.all { it.screenQuality == DataQualityValues.EXACT && it.sourceDeviceId == deviceId })
        assertTrue(ds.apps.isNotEmpty())
        assertTrue(ds.hours.isNotEmpty())
        assertTrue(ds.hours.all { it.minutes in 1..60 })
        assertTrue(ds.sessions.isNotEmpty())
        assertTrue(ds.sessions.all { it.endMs > it.startMs })
        assertTrue(ds.unlocks.isNotEmpty())
        assertTrue(ds.notifications.any { it.type == NotificationType.INTERRUPTION.name })
        assertTrue(ds.notifications.any { it.type == NotificationType.SEEN.name })
        assertEquals("shizuku", ds.pullLog.source)
        assertEquals(CollectionStatusValues.OK, ds.pullLog.collectionStatus)
        assertTrue(ds.pullLog.ok)
    }

    @Test
    fun `buildDataset generates today unlock and notification events before 8am`() {
        val zone = ZoneId.of("UTC")
        val today = LocalDate.of(2026, 12, 22)
        val dayStartMs = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val nowMs = today.atTime(7, 15).atZone(zone).toInstant().toEpochMilli()
        val deviceId = "emu-early-device"

        val ds = DebugMockSeeder.buildDataset(today, nowMs, deviceId, zone)
        val todayUnlocks = ds.unlocks.filter { it.occurredAtMs in dayStartMs..nowMs }
        val todayNotifs = ds.notifications.filter { it.occurredAtMs in dayStartMs..nowMs }

        assertTrue("Expected non-empty today unlocks before 8am", todayUnlocks.isNotEmpty())
        assertTrue("Expected non-empty today notifications before 8am", todayNotifs.isNotEmpty())
        assertTrue(todayUnlocks.all { it.occurredAtMs in dayStartMs..nowMs })
        assertTrue(todayNotifs.all { it.occurredAtMs in dayStartMs..nowMs })
    }

    @Test
    fun `parseSeedMock is strictly disabled in release mode`() {
        assertFalse(DebugLaunchRoute.parseSeedMock(true, isDebug = false))
        assertFalse(DebugLaunchRoute.parseSeedMock(false, isDebug = false))
        assertTrue(DebugLaunchRoute.parseSeedMock(true, isDebug = true))
        assertFalse(DebugLaunchRoute.parseSeedMock(false, isDebug = true))
    }
}
