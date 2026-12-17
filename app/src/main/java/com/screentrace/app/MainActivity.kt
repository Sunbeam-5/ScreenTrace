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
import com.screentrace.app.data.prefs.AppLocale
import com.screentrace.app.data.reminder.PeriodReminderScheduler
import com.screentrace.app.ui.AppNav

class MainActivity : ComponentActivity() {
    private val pendingPeriodType = mutableStateOf<PeriodType?>(null)
    private val pendingOpenDiagnostics = mutableStateOf(false)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            pendingPeriodType.value = parsePeriodIntent(intent)
            pendingOpenDiagnostics.value = parseDiagnosticsIntent(intent)
        }
        setContent {
            AppNav(
                launchPeriodType = pendingPeriodType.value,
                onConsumeLaunchPeriod = { pendingPeriodType.value = null },
                launchOpenDiagnostics = pendingOpenDiagnostics.value,
                onConsumeLaunchDiagnostics = { pendingOpenDiagnostics.value = false }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parsePeriodIntent(intent)?.let { pendingPeriodType.value = it }
        if (parseDiagnosticsIntent(intent)) {
            pendingOpenDiagnostics.value = true
        }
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
