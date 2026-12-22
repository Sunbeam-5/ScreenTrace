package com.screentrace.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.screentrace.app.contract.PeriodType
import com.screentrace.app.data.prefs.AppLanguage
import com.screentrace.app.data.prefs.AppLocale
import com.screentrace.app.data.reminder.PeriodReminderScheduler
import com.screentrace.app.ui.AppNav
import com.screentrace.app.ui.DebugLaunchRoute

class MainActivity : ComponentActivity() {
    private val pendingPeriodType = mutableStateOf<PeriodType?>(null)
    private val pendingOpenDiagnostics = mutableStateOf(false)
    private val pendingDebugRoute = mutableStateOf<DebugLaunchRoute?>(null)
    private val pendingDebugLanguage = mutableStateOf<AppLanguage?>(null)
    private val pendingDebugSeedMock = mutableStateOf(false)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (handleDebugIntent(intent)) return
        if (savedInstanceState == null) {
            pendingPeriodType.value = parsePeriodIntent(intent)
            pendingOpenDiagnostics.value = parseDiagnosticsIntent(intent)
        }
        setContent {
            AppNav(
                launchPeriodType = pendingPeriodType.value,
                onConsumeLaunchPeriod = { pendingPeriodType.value = null },
                launchOpenDiagnostics = pendingOpenDiagnostics.value,
                onConsumeLaunchDiagnostics = { pendingOpenDiagnostics.value = false },
                launchDebugRoute = if (BuildConfig.DEBUG) pendingDebugRoute.value else null,
                onConsumeLaunchDebugRoute = { pendingDebugRoute.value = null },
                launchDebugLanguage = if (BuildConfig.DEBUG) pendingDebugLanguage.value else null,
                onConsumeLaunchDebugLanguage = { pendingDebugLanguage.value = null },
                launchDebugSeedMock = if (BuildConfig.DEBUG) pendingDebugSeedMock.value else false,
                onConsumeLaunchDebugSeedMock = { pendingDebugSeedMock.value = false }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDebugIntent(intent)
        parsePeriodIntent(intent)?.let { pendingPeriodType.value = it }
        if (parseDiagnosticsIntent(intent)) {
            pendingOpenDiagnostics.value = true
        }
    }

    private fun handleDebugIntent(intent: Intent?): Boolean {
        if (!BuildConfig.DEBUG || intent == null) return false
        val debugLang = DebugLaunchRoute.parseLanguage(
            intent.getStringExtra(DebugLaunchRoute.EXTRA_DEBUG_LANG),
            isDebug = true
        )
        if (debugLang != null) {
            if (AppLocale.readSaved(applicationContext) != debugLang) {
                AppLocale.saveSync(applicationContext, debugLang)
                recreate()
                return true
            }
            intent.removeExtra(DebugLaunchRoute.EXTRA_DEBUG_LANG)
            pendingDebugLanguage.value = debugLang
        }
        val debugRoute = DebugLaunchRoute.parseRoute(
            intent.getStringExtra(DebugLaunchRoute.EXTRA_DEBUG_ROUTE),
            isDebug = true
        )
        if (debugRoute != null) {
            pendingDebugRoute.value = debugRoute
            intent.removeExtra(DebugLaunchRoute.EXTRA_DEBUG_ROUTE)
        }
        if (DebugLaunchRoute.parseSeedMock(
                intent.getBooleanExtra(DebugLaunchRoute.EXTRA_DEBUG_SEED_MOCK, false),
                isDebug = true
            )
        ) {
            pendingDebugSeedMock.value = true
            intent.removeExtra(DebugLaunchRoute.EXTRA_DEBUG_SEED_MOCK)
        }
        return false
    }

    private fun parseDiagnosticsIntent(intent: Intent?): Boolean =
        intent?.getBooleanExtra(
            com.screentrace.app.data.reminder.ShizukuDisconnectAlertNotifier.EXTRA_OPEN_DIAGNOSTICS,
            false
        ) == true

    private fun parsePeriodIntent(intent: Intent?): PeriodType? {
        val raw = intent?.getStringExtra(PeriodReminderScheduler.EXTRA_PERIOD_TYPE) ?: return null
        return runCatching { PeriodType.valueOf(raw) }.getOrNull()
    }
}
