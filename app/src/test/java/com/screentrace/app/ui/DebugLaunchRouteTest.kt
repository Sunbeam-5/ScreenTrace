package com.screentrace.app.ui

import com.screentrace.app.data.prefs.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DebugLaunchRouteTest {

    @Test
    fun `parseRoute parses every route key case-insensitively in debug mode`() {
        DebugLaunchRoute.entries.forEach { expected ->
            assertEquals(expected, DebugLaunchRoute.parseRoute(expected.routeKey, isDebug = true))
            assertEquals(expected, DebugLaunchRoute.parseRoute("  ${expected.routeKey.uppercase()}  ", isDebug = true))
        }
        assertNull(DebugLaunchRoute.parseRoute("", isDebug = true))
        assertNull(DebugLaunchRoute.parseRoute("unknown_page", isDebug = true))
        assertNull(DebugLaunchRoute.parseRoute(null, isDebug = true))
    }

    @Test
    fun `parseRoute and parseLanguage always return null in release mode`() {
        DebugLaunchRoute.entries.forEach { route ->
            assertNull(DebugLaunchRoute.parseRoute(route.routeKey, isDebug = false))
        }
        assertNull(DebugLaunchRoute.parseLanguage("en", isDebug = false))
        assertNull(DebugLaunchRoute.parseLanguage("zh", isDebug = false))
        assertNull(DebugLaunchRoute.parseLanguage("system", isDebug = false))
    }

    @Test
    fun `parseLanguage maps supported aliases in debug mode`() {
        assertEquals(AppLanguage.ZH_CN, DebugLaunchRoute.parseLanguage("zh", isDebug = true))
        assertEquals(AppLanguage.ZH_CN, DebugLaunchRoute.parseLanguage("zh_CN", isDebug = true))
        assertEquals(AppLanguage.ZH_CN, DebugLaunchRoute.parseLanguage("zh-cn", isDebug = true))
        assertEquals(AppLanguage.EN, DebugLaunchRoute.parseLanguage(" EN ", isDebug = true))
        assertEquals(AppLanguage.SYSTEM, DebugLaunchRoute.parseLanguage("system", isDebug = true))
        assertNull(DebugLaunchRoute.parseLanguage("fr", isDebug = true))
        assertNull(DebugLaunchRoute.parseLanguage("", isDebug = true))
        assertNull(DebugLaunchRoute.parseLanguage(null, isDebug = true))
    }
}
