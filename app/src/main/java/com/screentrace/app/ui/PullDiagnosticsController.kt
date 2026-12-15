package com.screentrace.app.ui

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.screentrace.app.data.prefs.PullFrequency
import com.screentrace.app.data.pull.DataCollectionSignal
import com.screentrace.app.data.pull.DataCollectionVerdict
import com.screentrace.app.data.pull.HistoryCoverage
import com.screentrace.app.data.pull.ProviderStatus
import com.screentrace.app.data.pull.PullChannel
import com.screentrace.app.data.pull.PullCoordinator
import com.screentrace.app.data.pull.PullDiagnosticSnapshot
import com.screentrace.app.data.pull.PullOutcome
import com.screentrace.app.data.pull.evaluateChannelTransition
import com.screentrace.app.data.pull.resolveDataCollectionState
import com.screentrace.app.data.pull.staleThresholdMsFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * TD-05：拉取编排、授权状态探测与采集八态仲裁协作者（从 [AppViewModel] 抽离）。
 */
internal class PullDiagnosticsController(
    private val scope: CoroutineScope,
    private val pulls: PullCoordinator?,
    private val pullFrequency: () -> PullFrequency,
    private val hasTodayData: () -> Boolean,
    private val hasStatsData: () -> Boolean,
    private val hasRankingData: () -> Boolean,
    private val syncDateRolloverIfNeeded: () -> Boolean,
    private val onReloadAll: () -> Unit,
    private val showNotice: (String) -> Unit
) {
    /**
     * 两条通道的授权状态（Shizuku / 使用情况访问）。
     *
     * 每次进设置页重探一次而不是缓存：用户常是「去 Shizuku 里点完授权再切回来」，
     * 缓存会让设置页一直显示「未授权」——这类假状态比没有状态更糟（§6）。
     */
    private val _channelStatuses =
        mutableStateOf<List<Pair<PullChannel, ProviderStatus>>>(emptyList())
    val channelStatuses: State<List<Pair<PullChannel, ProviderStatus>>> = _channelStatuses

    private val _pulling = mutableStateOf(false)
    val pulling: State<Boolean> = _pulling

    /** 已有历史时拉取失败的内联错误（§5.8：保留旧数据 + 顶部内联错误，不整页报错）。 */
    private val _pullError = mutableStateOf<String?>(null)
    val pullError: State<String?> = _pullError

    /** 库里已有数据的覆盖范围（「部分历史 / 完全无数据」两态判定）。 */
    private val _coverage = mutableStateOf<HistoryCoverage?>(null)
    val coverage: State<HistoryCoverage?> = _coverage

    private val _lastPulledAt = mutableStateOf<Long?>(null)
    val lastPulledAt: State<Long?> = _lastPulledAt

    /** CR-30 阶段 E（§7-67）：数据采集八态仲裁结论与详细诊断快照。 */
    private val _diagnosticSnapshot = mutableStateOf<PullDiagnosticSnapshot?>(null)
    val diagnosticSnapshot: State<PullDiagnosticSnapshot?> = _diagnosticSnapshot

    private val _collectionVerdict = mutableStateOf<DataCollectionVerdict?>(null)
    val collectionVerdict: State<DataCollectionVerdict?> = _collectionVerdict

    fun updateCoverage(value: HistoryCoverage?) {
        _coverage.value = value
    }

    /**
     * §2.1：App 打开时拉取，30 分钟内不重复（节流在 [PullCoordinator] 里，
     * 以 `pull_log` 为准，进程重启也不会重复拉）。
     */
    fun pullOnOpen() {
        val coordinator = pulls ?: return
        scope.launch {
            _pulling.value = true
            recomputeCollectionVerdict()
            // `finally` 不是洁癖：applyPullOutcome 里的 historyCoverage()/loadAll() 都在
            // runCatching 之外，一旦抛异常（或协程被取消）`_pulling` 会永久停在 true，
            // 顶部「正在拉取使用记录」条与今日页的读取中状态就再也不消失。
            try {
                val outcome = runCatching { coordinator.pullIfStale() }
                    .getOrElse {
                        PullOutcome.Failure(
                            ProviderStatus.TEMPORARILY_UNAVAILABLE,
                            it.message ?: "拉取失败",
                            false
                        )
                    }
                applyPullOutcome(outcome, coordinator)
            } finally {
                _pulling.value = false
                recomputeCollectionVerdict()
            }
        }
    }

    /** 设置页/内联错误条的「手动重试」：不节流。 */
    fun retryPull() {
        val coordinator = pulls ?: return
        scope.launch {
            _pulling.value = true
            recomputeCollectionVerdict()
            try {
                val outcome = runCatching { coordinator.pull() }
                    .getOrElse {
                        PullOutcome.Failure(
                            ProviderStatus.TEMPORARILY_UNAVAILABLE,
                            it.message ?: "拉取失败",
                            false
                        )
                    }
                applyPullOutcome(outcome, coordinator)
            } finally {
                _pulling.value = false
                recomputeCollectionVerdict()
            }
        }
    }

    /**
     * §7-19 下拉手势触发的强制拉取：绕过 [PullCoordinator.pullIfStale] 的 10 分钟节流。
     */
    suspend fun refreshFromPull() {
        val dateRolled = syncDateRolloverIfNeeded()
        val coordinator = pulls ?: return
        if (_pulling.value) return
        val startedAt = System.currentTimeMillis()
        val last = _lastPulledAt.value ?: 0L
        if (last > 0 && startedAt - last in 0 until AppViewModel.PULL_REFRESH_COOLDOWN_MS) {
            onReloadAll()
            val elapsed = System.currentTimeMillis() - startedAt
            if (elapsed < AppViewModel.PULL_REFRESH_MIN_SPIN_MS) {
                delay(AppViewModel.PULL_REFRESH_MIN_SPIN_MS - elapsed)
            }
            return
        }
        val outcome = runCatching { coordinator.pull() }
            .getOrElse {
                PullOutcome.Failure(
                    ProviderStatus.TEMPORARILY_UNAVAILABLE,
                    it.message ?: "拉取失败",
                    false
                )
            }
        if (dateRolled && outcome !is PullOutcome.Success) {
            onReloadAll()
        }
        applyPullOutcome(outcome, coordinator)
        val elapsed = System.currentTimeMillis() - startedAt
        if (elapsed < AppViewModel.PULL_REFRESH_MIN_SPIN_MS) {
            delay(AppViewModel.PULL_REFRESH_MIN_SPIN_MS - elapsed)
        }
    }

    fun dismissPullError() {
        _pullError.value = null
    }

    /** 设置页可见/回到前台时重探两条通道与诊断快照（§5.8 / §7-67 授权状态必须真实）。 */
    fun refreshChannelStatuses() {
        val coordinator = pulls ?: return
        scope.launch {
            refreshDiagnosticsInternal(coordinator, triggerAutoRecovery = true)
        }
    }

    /** CR-30 阶段 E（§7-67）：Shizuku binder 到达/断开或授权回调实时触发的状态回流。 */
    fun onChannelStateChanged() {
        refreshChannelStatuses()
    }

    /**
     * 阶段 E 审阅 P2 修复：前台恢复统一入口。
     * 先完成通道状态探测与恢复判定；若已因授权恢复触发自动补拉，则不再重复调用 `pullOnOpen()`，
     * 防止在 60 秒失败冷却期内出现并发竞态吞掉自动补拉。
     */
    fun onResumeForeground() {
        val dateRolled = syncDateRolloverIfNeeded()
        val coordinator = pulls
        if (coordinator == null) {
            if (dateRolled) onReloadAll()
            return
        }
        scope.launch {
            val autoPulled = refreshDiagnosticsInternal(coordinator, triggerAutoRecovery = true)
            if (!autoPulled) {
                if (dateRolled) onReloadAll()
                pullOnOpen()
            }
        }
    }

    private suspend fun applyPullOutcome(outcome: PullOutcome, coordinator: PullCoordinator) {
        when (outcome) {
            is PullOutcome.Success -> {
                _pullError.value = null
                _lastPulledAt.value = outcome.pulledAtMs
                _coverage.value = coordinator.historyCoverage()
                onReloadAll()
            }

            PullOutcome.Throttled, PullOutcome.AlreadyRunning -> {
                // 节流/并发：只刷新覆盖范围与最近拉取时间
                _coverage.value = coordinator.historyCoverage()
                // 但「这次没拉」不等于「库里没有新数据」：后台 Worker 可能刚写完，
                // 而界面还停在启动时那次空查询的结果上。只在当前没有数据时补读一次，
                // 免得每次回前台都把已有画面重算一遍（§5.7 不闪骨架）。
                if (!hasTodayData()) onReloadAll()
            }

            PullOutcome.EmptyDump -> {
                _pullError.value = "系统暂无可解析的使用记录（dump 为空），已保留原有数据"
                _coverage.value = coordinator.historyCoverage()
            }

            is PullOutcome.Failure -> {
                _pullError.value = if (outcome.keptOldData) {
                    "拉取失败：${outcome.message}（已保留原有数据）"
                } else {
                    "拉取失败：${outcome.message}"
                }
                _coverage.value = coordinator.historyCoverage()
                onReloadAll()
            }
        }
        refreshDiagnosticsInternal(coordinator, triggerAutoRecovery = false)
    }

    private suspend fun refreshDiagnosticsInternal(
        coordinator: PullCoordinator,
        triggerAutoRecovery: Boolean
    ): Boolean {
        val prevStatuses = _channelStatuses.value
        val prevState = _collectionVerdict.value?.state
        val snapshot = runCatching { coordinator.diagnosticSnapshot() }.getOrNull()
        val currStatuses = snapshot?.channelStatuses
            ?: runCatching { coordinator.channelStatuses() }.getOrDefault(emptyList())
        _channelStatuses.value = currStatuses
        if (snapshot != null) {
            _diagnosticSnapshot.value = snapshot
            _coverage.value = snapshot.coverage
            if (snapshot.lastOkAtMs != null) {
                _lastPulledAt.value = snapshot.lastOkAtMs
            }
        }
        recomputeCollectionVerdict()
        if (triggerAutoRecovery && prevStatuses.isNotEmpty()) {
            val transition = evaluateChannelTransition(
                previous = prevStatuses,
                current = currStatuses,
                previousState = prevState
            )
            transition.noticeMessage?.let { showNotice(it) }
            if (transition.recoveredForAutoPull && !_pulling.value) {
                retryPull()
                return true
            }
        }
        return false
    }

    private fun recomputeCollectionVerdict() {
        val snapshot = _diagnosticSnapshot.value
        val statuses = snapshot?.channelStatuses ?: _channelStatuses.value
        val shizuku = statuses.firstOrNull { it.first == PullChannel.SHIZUKU }?.second
        val usageStats = statuses.firstOrNull { it.first == PullChannel.USAGE_STATS }?.second
        val latest = snapshot?.latestLog
        val hasAny = snapshot?.hasAnyData ?: (hasTodayData() || hasStatsData() || hasRankingData())
        val hasDaySummary = snapshot?.hasDaySummary ?: hasTodayData()
        val signal = DataCollectionSignal(
            pulling = _pulling.value,
            shizukuStatus = shizuku,
            usageStatsStatus = usageStats,
            hasAnyData = hasAny,
            hasDaySummary = hasDaySummary,
            latestPullOk = latest?.ok,
            latestCollectionStatus = latest?.collectionStatus,
            latestPullNote = latest?.note ?: _pullError.value,
            lastOkPullAtMs = snapshot?.lastOkAtMs ?: _lastPulledAt.value,
            nowMs = System.currentTimeMillis(),
            staleThresholdMs = staleThresholdMsFor(pullFrequency()),
            isPartialHistory = snapshot?.isPartialHistory ?: false,
            recentGapDays = snapshot?.recentGapDates?.size ?: 0
        )
        _collectionVerdict.value = resolveDataCollectionState(signal)
    }
}
