package com.screentrace.app.ui

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.screentrace.app.contract.PeriodRange
import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.data.ai.AiKeyStore
import com.screentrace.app.data.ai.AiPromptBuilder
import com.screentrace.app.data.ai.AiPromptPayload
import com.screentrace.app.data.ai.AiProvider
import com.screentrace.app.data.ai.AiRequestConfig
import com.screentrace.app.data.ai.AiResult
import com.screentrace.app.data.ai.AiTransportSecurity
import com.screentrace.app.data.ai.assessAiEndpointSecurity
import com.screentrace.app.data.prefs.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class AiPeriodSummaryState(
    val loading: Boolean = false,
    val content: String? = null,
    val error: String? = null
)

data class AiPendingPreview(
    val period: PeriodSummary,
    val payload: AiPromptPayload
)

/**
 * 批 14b（§5.11）：AI 分析 UI 协作者，从 `AppViewModel` 抽离以保持视图模型轻量。
 *
 * 硬约束（§7-28）：
 * - 默认关闭；仅响应用户显式点击，绝不在 `init` 或后台自动发起请求；
 * - 模式 B 必须先生成匿名预览弹窗并由用户确认，才可调用 [AiProvider.summarize]。
 */
internal class AiAnalysisController(
    private val scope: CoroutineScope,
    private val settings: SettingsStore?,
    private val keyStore: AiKeyStore?,
    private val provider: AiProvider?,
    private val onNotice: (String) -> Unit
) {
    private val _enabled = mutableStateOf(false)
    val enabled: State<Boolean> = _enabled

    private val _baseUrl = mutableStateOf("")
    val baseUrl: State<String> = _baseUrl

    private val _model = mutableStateOf("")
    val model: State<String> = _model

    private val _includeAppNames = mutableStateOf(false)
    val includeAppNames: State<Boolean> = _includeAppNames

    private val _apiKeySaved = mutableStateOf(keyStore?.hasApiKey() == true)
    val apiKeySaved: State<Boolean> = _apiKeySaved

    private val _testing = mutableStateOf(false)
    val testing: State<Boolean> = _testing

    private val _testStatus = mutableStateOf<Pair<Boolean, String>?>(null)
    val testStatus: State<Pair<Boolean, String>?> = _testStatus

    private val _periodStates = mutableStateOf<Map<PeriodRange, AiPeriodSummaryState>>(emptyMap())
    val periodStates: State<Map<PeriodRange, AiPeriodSummaryState>> = _periodStates

    private val _pendingPreview = mutableStateOf<AiPendingPreview?>(null)
    val pendingPreview: State<AiPendingPreview?> = _pendingPreview

    private val inFlightByRange = mutableMapOf<PeriodRange, Job>()
    private var enabledInFlightWrites = 0
    private var includeInFlightWrites = 0
    private var configInFlightWrites = 0
    private val settingsWriteMutex = Mutex()

    fun isConfigured(): Boolean =
        _baseUrl.value.isNotBlank() &&
            assessAiEndpointSecurity(_baseUrl.value).security == AiTransportSecurity.HTTPS &&
            _model.value.isNotBlank() &&
            (_apiKeySaved.value || keyStore?.hasApiKey() == true)

    fun observeSettings(store: SettingsStore) {
        refreshApiKeySaved()
        scope.launch {
            runCatching {
                store.aiEnabled.collect {
                    if (enabledInFlightWrites == 0) _enabled.value = it
                }
            }
        }
        scope.launch {
            runCatching {
                store.aiBaseUrl.collect {
                    if (configInFlightWrites == 0) _baseUrl.value = it
                }
            }
        }
        scope.launch {
            runCatching {
                store.aiModel.collect {
                    if (configInFlightWrites == 0) _model.value = it
                }
            }
        }
        scope.launch {
            runCatching {
                store.aiIncludeAppNames.collect {
                    if (includeInFlightWrites == 0) _includeAppNames.value = it
                }
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        _enabled.value = enabled
        if (!enabled) {
            _pendingPreview.value = null
        }
        settings?.let { store ->
            enabledInFlightWrites++
            scope.launch {
                try {
                    settingsWriteMutex.withLock {
                        runCatching { store.setAiEnabled(_enabled.value) }
                    }
                } finally {
                    enabledInFlightWrites = (enabledInFlightWrites - 1).coerceAtLeast(0)
                }
            }
        }
    }

    fun setIncludeAppNames(include: Boolean) {
        _includeAppNames.value = include
        settings?.let { store ->
            includeInFlightWrites++
            scope.launch {
                try {
                    settingsWriteMutex.withLock {
                        runCatching { store.setAiIncludeAppNames(_includeAppNames.value) }
                    }
                } finally {
                    includeInFlightWrites = (includeInFlightWrites - 1).coerceAtLeast(0)
                }
            }
        }
    }

    fun saveConfig(baseUrl: String, model: String, newApiKey: String?): Boolean {
        val cleanUrl = baseUrl.trim()
        val cleanModel = model.trim()
        if (cleanUrl.isNotEmpty()) {
            val assessment = assessAiEndpointSecurity(cleanUrl)
            if (assessment.security != AiTransportSecurity.HTTPS) {
                val msg = assessment.warningMessage ?: "接口地址仅支持 https://"
                _testStatus.value = false to msg
                onNotice(msg)
                return false
            }
        }
        _baseUrl.value = cleanUrl
        _model.value = cleanModel
        _testStatus.value = null

        val cleanKey = newApiKey?.trim()
        if (!cleanKey.isNullOrEmpty()) {
            keyStore?.apiKey = cleanKey
            _apiKeySaved.value = keyStore?.hasApiKey() == true
        } else {
            refreshApiKeySaved()
        }

        settings?.let { store ->
            configInFlightWrites++
            scope.launch {
                try {
                    settingsWriteMutex.withLock {
                        runCatching { store.setAiConfig(_baseUrl.value, _model.value) }
                    }
                } finally {
                    configInFlightWrites = (configInFlightWrites - 1).coerceAtLeast(0)
                }
            }
        }
        onNotice("已保存 AI 配置")
        return true
    }

    fun clearApiKey() {
        keyStore?.clear()
        _apiKeySaved.value = false
        _testStatus.value = null
        onNotice("已清除 API Key")
    }

    fun testConnection() {
        if (_testing.value) return
        val config = currentRequestConfigOrNotify(noticeIfMissing = true) ?: return
        val aiProvider = provider ?: run {
            val msg = "AI 服务未就绪，请稍后重试"
            _testStatus.value = false to msg
            onNotice(msg)
            return
        }

        _testing.value = true
        _testStatus.value = null
        scope.launch {
            try {
                when (val result = aiProvider.testConnection(config)) {
                    is AiResult.Ok -> {
                        val msg = result.value.ifBlank { "连接成功" }
                        _testStatus.value = true to msg
                        onNotice(msg)
                    }
                    is AiResult.Error -> {
                        _testStatus.value = false to result.message
                        onNotice(result.message)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = t.message?.takeIf { it.isNotBlank() } ?: "连接测试失败"
                _testStatus.value = false to msg
                onNotice(msg)
            } finally {
                _testing.value = false
            }
        }
    }

    fun requestPreview(period: PeriodSummary): Boolean {
        if (!_enabled.value) return false
        if (!isConfigured()) {
            onNotice("请先在「设置 → AI 分析」完成接口地址、模型与 API Key 配置")
            return false
        }
        val payload = AiPromptBuilder.buildPrompt(
            period = period,
            includeAppNames = _includeAppNames.value
        )
        _pendingPreview.value = AiPendingPreview(period = period, payload = payload)
        return true
    }

    fun dismissPreview() {
        _pendingPreview.value = null
    }

    fun confirmSummarize() {
        val pending = _pendingPreview.value ?: return
        _pendingPreview.value = null
        if (!_enabled.value) return
        val config = currentRequestConfigOrNotify(noticeIfMissing = true) ?: return
        val aiProvider = provider ?: return
        val range = pending.period.range
        if (inFlightByRange[range]?.isActive == true) return

        val prev = _periodStates.value[range]
        updatePeriodState(range, AiPeriodSummaryState(loading = true, content = prev?.content, error = null))

        var selfJob: Job? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                when (val result = aiProvider.summarize(config, pending.payload)) {
                    is AiResult.Ok -> {
                        updatePeriodState(
                            range,
                            AiPeriodSummaryState(loading = false, content = result.value, error = null)
                        )
                    }
                    is AiResult.Error -> {
                        updatePeriodState(
                            range,
                            AiPeriodSummaryState(loading = false, content = prev?.content, error = result.message)
                        )
                    }
                }
            } catch (ce: CancellationException) {
                updatePeriodState(
                    range,
                    AiPeriodSummaryState(loading = false, content = prev?.content, error = prev?.error)
                )
                throw ce
            } catch (t: Throwable) {
                updatePeriodState(
                    range,
                    AiPeriodSummaryState(
                        loading = false,
                        content = prev?.content,
                        error = t.message?.takeIf { it.isNotBlank() } ?: "AI 分析失败，请稍后重试"
                    )
                )
            } finally {
                if (inFlightByRange[range] === selfJob) {
                    inFlightByRange.remove(range)
                }
            }
        }
        selfJob = job
        inFlightByRange[range] = job
        job.start()
    }

    fun clearPeriodError(range: PeriodRange) {
        val current = _periodStates.value[range] ?: return
        if (current.error != null) {
            updatePeriodState(range, current.copy(error = null))
        }
    }

    private fun currentRequestConfigOrNotify(noticeIfMissing: Boolean): AiRequestConfig? {
        val cleanUrl = _baseUrl.value.trim()
        val cleanModel = _model.value.trim()
        val key = keyStore?.apiKey?.trim().orEmpty()
        if (cleanUrl.isEmpty() || cleanModel.isEmpty() || key.isEmpty()) {
            if (noticeIfMissing) {
                val msg = "请先填写接口地址、模型名称并保存 API Key"
                _testStatus.value = false to msg
                onNotice(msg)
            }
            return null
        }
        val assessment = assessAiEndpointSecurity(cleanUrl)
        if (assessment.security != AiTransportSecurity.HTTPS) {
            val msg = assessment.warningMessage ?: "接口地址仅支持 https://"
            _testStatus.value = false to msg
            onNotice(msg)
            return null
        }
        return AiRequestConfig(baseUrl = cleanUrl, model = cleanModel, apiKey = key)
    }

    private fun refreshApiKeySaved() {
        _apiKeySaved.value = keyStore?.hasApiKey() == true
    }

    private fun updatePeriodState(range: PeriodRange, state: AiPeriodSummaryState) {
        _periodStates.value = _periodStates.value + (range to state)
    }
}
