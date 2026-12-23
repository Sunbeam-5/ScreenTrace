package com.screentrace.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.screentrace.app.R
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.theme.ScreenTimeTheme

/**
 * F-03：提醒通知与后台拉取的系统权限巡检卡。
 *
 * - 全部就绪时自动隐藏，零打扰；
 * - 仅使用普通系统设置跳转 Intent（零 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 敏感权限）；
 * - 回到前台（ON_RESUME）自动重新巡检。
 */
@Composable
internal fun PermissionHealthBanner(
    checkNotifications: Boolean,
    checkBattery: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var notifMissing by remember { mutableStateOf(checkNotifications && isPostNotificationsMissing(context)) }
    var batteryRestricted by remember { mutableStateOf(checkBattery && isBatteryOptimizationEnabled(context)) }

    DisposableEffect(lifecycleOwner, checkNotifications, checkBattery) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notifMissing = checkNotifications && isPostNotificationsMissing(context)
                batteryRestricted = checkBattery && isBatteryOptimizationEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (!notifMissing && !batteryRestricted) return

    PermissionHealthBannerContent(
        notificationsMissing = notifMissing,
        batteryRestricted = batteryRestricted,
        onOpenNotificationSettings = { openAppNotificationSettings(context) },
        onOpenBatterySettings = { openBatteryOptimizationSettings(context) },
        modifier = modifier
    )
}

@Composable
private fun PermissionHealthBannerContent(
    notificationsMissing: Boolean,
    batteryRestricted: Boolean,
    onOpenNotificationSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(palette.overTargetSurface)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = stringResource(R.string.perm_health_title),
            style = FreshType.bodySmallBold,
            color = palette.overTarget
        )
        if (notificationsMissing) {
            PermissionActionRow(
                label = stringResource(R.string.perm_health_notif_desc),
                actionText = stringResource(R.string.perm_health_action_fix),
                onClick = onOpenNotificationSettings
            )
        }
        if (batteryRestricted) {
            PermissionActionRow(
                label = stringResource(R.string.perm_health_battery_desc),
                actionText = stringResource(R.string.perm_health_action_fix),
                onClick = onOpenBatterySettings
            )
        }
    }
}

@Composable
private fun PermissionActionRow(
    label: String,
    actionText: String,
    onClick: () -> Unit
) {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = label,
            style = FreshType.label,
            color = palette.onSurface,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = actionText,
            style = FreshType.label,
            color = palette.overTarget,
            modifier = Modifier
                .clip(CircleShape)
                .background(palette.overTarget.copy(alpha = 0.14f))
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

private fun isPostNotificationsMissing(context: Context): Boolean =
    Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED

private fun isBatteryOptimizationEnabled(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return !pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun openAppNotificationSettings(context: Context) {
    val launched = runCatching {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.isSuccess
    if (!launched) {
        openAppDetailsFallback(context)
    }
}

private fun openBatteryOptimizationSettings(context: Context) {
    val launched = runCatching {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.isSuccess
    if (!launched) {
        openAppDetailsFallback(context)
    }
}

private fun openAppDetailsFallback(context: Context) {
    runCatching {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

@Preview(widthDp = 360, showBackground = true)
@Composable
private fun PermissionHealthBannerPreview() {
    ScreenTimeTheme {
        PermissionHealthBannerContent(
            notificationsMissing = true,
            batteryRestricted = true,
            onOpenNotificationSettings = {},
            onOpenBatterySettings = {},
            modifier = Modifier.padding(16.dp)
        )
    }
}
