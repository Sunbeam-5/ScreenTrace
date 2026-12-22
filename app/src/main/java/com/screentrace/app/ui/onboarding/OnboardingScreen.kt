package com.screentrace.app.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.screentrace.app.R
import com.screentrace.app.data.prefs.AppLanguage
import com.screentrace.app.data.prefs.PullFrequency
import com.screentrace.app.data.pull.PullChannel
import com.screentrace.app.data.pull.ProviderStatus
import com.screentrace.app.data.pull.ShizukuAuth
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.theme.ScreenTimeTheme
import com.screentrace.app.theme.ThemeVariant
import com.screentrace.app.ui.localizedLabel
import com.screentrace.app.uikit.FreshSlider
import com.screentrace.app.uikit.FreshSwitch
import com.screentrace.app.uikit.PrimaryButton
import com.screentrace.app.uikit.SecondaryButton
import kotlin.math.roundToInt

/** 向导步数（§5.8：选择语言 → 欢迎与主题 → Shizuku → 目标与频率 → 备份与云端）。 */
private const val STEP_COUNT = 5

/**
 * 首启向导（§5.8）。五步状态卡片，任何一步都能「稍后在设置中配置」。
 *
 * 设计取舍：**不阻断使用**。每一步都有跳过，最后一步的「开始使用」才是主按钮——
 * 屏幕使用统计的核心数据来自 Shizuku 授权，但没授权也应该能进 App 看到
 * 「未授权」的诚实状态（§5.8 状态机），而不是被一个向导卡死在门口。
 */
@Composable
fun OnboardingScreen(
    themeVariant: ThemeVariant,
    onThemeVariantChange: (ThemeVariant) -> Unit,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
    dailyGoalMin: Int,
    onDailyGoalChange: (Int) -> Unit,
    pullFrequency: PullFrequency,
    onPullFrequencyChange: (PullFrequency) -> Unit,
    channelStatuses: List<Pair<PullChannel, ProviderStatus>>,
    onRefreshStatuses: () -> Unit,
    onFinish: () -> Unit,
    appLanguage: AppLanguage = AppLanguage.SYSTEM,
    onAppLanguageChange: (AppLanguage) -> Unit = {}
) {
    val palette = LocalFreshPalette.current
    var step by rememberSaveable { mutableIntStateOf(0) }
    val scrollState = rememberScrollState()

    val shizuku = channelStatuses.firstOrNull { it.first == PullChannel.SHIZUKU }?.second

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .systemBarsPadding()
            .padding(horizontal = 20.dp)
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(Modifier.height(16.dp))

        // 进度点：一眼能看出还剩几步
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(STEP_COUNT) { index ->
                Box(
                    Modifier
                        .width(if (index == step) 22.dp else 8.dp)
                        .height(8.dp)
                        .clip(CircleShape)
                        .background(
                            if (index <= step) palette.primary else palette.track
                        )
                )
            }
        }

        when (step) {
            0 -> LanguageStep(
                appLanguage = appLanguage,
                onAppLanguageChange = onAppLanguageChange
            )
            1 -> WelcomeStep(
                themeVariant = themeVariant,
                onThemeVariantChange = onThemeVariantChange,
                darkTheme = darkTheme,
                onDarkThemeChange = onDarkThemeChange
            )
            2 -> ShizukuStep(
                status = shizuku,
                onRefresh = onRefreshStatuses
            )
            3 -> GoalStep(
                dailyGoalMin = dailyGoalMin,
                onDailyGoalChange = onDailyGoalChange,
                pullFrequency = pullFrequency,
                onPullFrequencyChange = onPullFrequencyChange
            )
            else -> SyncStep()
        }

        Spacer(Modifier.height(8.dp))

        // 主按钮每屏只有一个（§5.5）：最后一步是「开始使用」，其余是「下一步」
        PrimaryButton(
            text = stringResource(
                if (step == STEP_COUNT - 1) R.string.onboarding_start else R.string.onboarding_next
            ),
            onClick = {
                if (step == STEP_COUNT - 1) onFinish() else step++
            },
            modifier = Modifier.fillMaxWidth()
        )
        if (step < STEP_COUNT - 1) {
            SecondaryButton(
                text = stringResource(R.string.onboarding_later),
                onClick = { step++ },
                modifier = Modifier.fillMaxWidth()
            )
        }
        SecondaryButton(
            text = stringResource(R.string.onboarding_skip),
            onClick = onFinish,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun StepTitle(title: String, subtitle: String) {
    val palette = LocalFreshPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = title, style = FreshType.pageTitle, color = palette.onSurface)
        Text(text = subtitle, style = FreshType.body, color = palette.onSurfaceVariant)
    }
}

@Composable
private fun StepCard(content: @Composable () -> Unit) {
    val palette = LocalFreshPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(palette.surface)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        content()
    }
}

// ---------------------------------------------------------------- ① 选择语言（中英双语自称）

@Composable
private fun LanguageStep(
    appLanguage: AppLanguage,
    onAppLanguageChange: (AppLanguage) -> Unit
) {
    StepTitle(
        title = "选择语言 / Choose Language",
        subtitle = "随时可在设置中更改 · Change anytime in Settings"
    )
    StepCard {
        val options = listOf(
            AppLanguage.SYSTEM to "跟随系统 / Follow System",
            AppLanguage.ZH_CN to "简体中文",
            AppLanguage.EN to "English"
        )
        options.forEach { (lang, label) ->
            OnboardingChoice(
                label = label,
                selected = appLanguage == lang,
                onClick = { onAppLanguageChange(lang) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

// ---------------------------------------------------------------- ② 欢迎与主题

@Composable
private fun WelcomeStep(
    themeVariant: ThemeVariant,
    onThemeVariantChange: (ThemeVariant) -> Unit,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit
) {
    val palette = LocalFreshPalette.current
    StepTitle(
        title = stringResource(R.string.onboarding_welcome_title),
        subtitle = stringResource(R.string.onboarding_welcome_subtitle)
    )
    StepCard {
        Text(
            text = stringResource(R.string.onboarding_choose_theme),
            style = FreshType.body,
            color = palette.onSurface
        )
        ThemeVariant.entries.chunked(3).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                row.forEach { variant ->
                    OnboardingChoice(
                        label = variant.localizedLabel(),
                        selected = variant == themeVariant,
                        onClick = { onThemeVariantChange(variant) },
                        modifier = Modifier.weight(1f)
                    )
                }
                // 最后一行不足 3 个时占位，避免被拉伸成不等宽
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.onboarding_dark_mode),
                style = FreshType.body,
                color = palette.onSurface
            )
            FreshSwitch(
                checked = darkTheme,
                onCheckedChange = onDarkThemeChange
            )
        }
    }
}

// ---------------------------------------------------------------- ② Shizuku

@Composable
private fun ShizukuStep(status: ProviderStatus?, onRefresh: () -> Unit) {
    val palette = LocalFreshPalette.current
    StepTitle(
        title = stringResource(R.string.onboarding_shizuku_title),
        subtitle = stringResource(R.string.onboarding_shizuku_subtitle)
    )
    StepCard {
        Text(
            text = stringResource(
                when (status) {
                    ProviderStatus.AVAILABLE -> R.string.onboarding_shizuku_ok
                    ProviderStatus.NOT_INSTALLED -> R.string.onboarding_shizuku_not_installed
                    ProviderStatus.PERMISSION_DENIED -> R.string.onboarding_shizuku_denied
                    ProviderStatus.TEMPORARILY_UNAVAILABLE, null -> R.string.onboarding_shizuku_unavailable
                    ProviderStatus.USAGE_ACCESS_DENIED -> R.string.onboarding_shizuku_usage_denied
                }
            ),
            style = FreshType.body,
            color = if (status == ProviderStatus.AVAILABLE) palette.primary else palette.onSurface
        )
        Text(
            text = stringResource(
                when (status) {
                    ProviderStatus.AVAILABLE -> R.string.onboarding_shizuku_desc_ok
                    ProviderStatus.NOT_INSTALLED -> R.string.onboarding_shizuku_desc_not_installed
                    else -> R.string.onboarding_shizuku_desc_other
                }
            ),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(text = stringResource(R.string.onboarding_recheck), onClick = onRefresh)
            if (status != ProviderStatus.AVAILABLE) {
                SecondaryButton(
                    text = stringResource(R.string.onboarding_request_auth),
                    onClick = {
                        ShizukuAuth.request()
                        onRefresh()
                    }
                )
            }
        }
    }
}

// ---------------------------------------------------------------- ③ 目标与频率

@Composable
private fun GoalStep(
    dailyGoalMin: Int,
    onDailyGoalChange: (Int) -> Unit,
    pullFrequency: PullFrequency,
    onPullFrequencyChange: (PullFrequency) -> Unit
) {
    val palette = LocalFreshPalette.current
    StepTitle(
        title = stringResource(R.string.onboarding_goal_title),
        subtitle = stringResource(R.string.onboarding_goal_subtitle)
    )
    StepCard {
        var draftHours by remember(dailyGoalMin) {
            mutableFloatStateOf((dailyGoalMin / 60f).coerceIn(1f, 16f))
        }
        Text(
            text = stringResource(R.string.onboarding_goal_hours_day, draftHours.roundToInt()),
            style = FreshType.metricNumber,
            color = palette.onSurface
        )
        FreshSlider(
            label = "",
            valueLabel = stringResource(R.string.onboarding_goal_hours_day, draftHours.roundToInt()),
            value = draftHours,
            valueRange = 1f..16f,
            enabled = true,
            onValueChange = { draftHours = it },
            onValueChangeFinished = { onDailyGoalChange(draftHours.roundToInt() * 60) }
        )
        Text(
            text = stringResource(R.string.onboarding_pull_freq),
            style = FreshType.body,
            color = palette.onSurface
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PullFrequency.entries.forEach { frequency ->
                OnboardingChoice(
                    label = frequency.localizedLabel(),
                    selected = frequency == pullFrequency,
                    onClick = { onPullFrequencyChange(frequency) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Text(
            text = stringResource(R.string.onboarding_pull_hint),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }
}

// ---------------------------------------------------------------- ④ 备份与云端

@Composable
private fun SyncStep() {
    val palette = LocalFreshPalette.current
    var showPrivacyPolicy by remember { mutableStateOf(false) }
    StepTitle(
        title = stringResource(R.string.onboarding_sync_title),
        subtitle = stringResource(R.string.onboarding_sync_subtitle)
    )
    StepCard {
        Text(
            text = stringResource(R.string.onboarding_local_backup_title),
            style = FreshType.body,
            color = palette.onSurface
        )
        Text(
            text = stringResource(R.string.onboarding_local_backup_desc),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        Text(
            text = stringResource(R.string.onboarding_cloud_sync_title),
            style = FreshType.body,
            color = palette.onSurface
        )
        Text(
            text = stringResource(R.string.onboarding_cloud_sync_desc),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
        SecondaryButton(
            text = stringResource(R.string.onboarding_view_privacy),
            onClick = { showPrivacyPolicy = true },
            modifier = Modifier.fillMaxWidth()
        )
    }
    if (showPrivacyPolicy) {
        com.screentrace.app.ui.PrivacyPolicySheet(onDismiss = { showPrivacyPolicy = false })
    }
}

@Composable
private fun OnboardingChoice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(CircleShape)
            .background(if (selected) palette.primary else palette.track)
            .semantics {
                role = Role.Button
                contentDescription = label
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = FreshType.label,
            color = if (selected) palette.onPrimary else palette.onSurfaceVariant
        )
    }
}

@Preview(widthDp = 360, showBackground = true)
@Composable
private fun OnboardingLanguageStepPreview() {
    ScreenTimeTheme {
        OnboardingScreen(
            themeVariant = ThemeVariant.MINT,
            onThemeVariantChange = {},
            darkTheme = false,
            onDarkThemeChange = {},
            dailyGoalMin = 240,
            onDailyGoalChange = {},
            pullFrequency = PullFrequency.DAILY,
            onPullFrequencyChange = {},
            channelStatuses = emptyList(),
            onRefreshStatuses = {},
            onFinish = {},
            appLanguage = AppLanguage.SYSTEM,
            onAppLanguageChange = {}
        )
    }
}
