package com.screentrace.app.ui

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.screentrace.app.contract.PeriodRange
import com.screentrace.app.contract.PeriodSummary
import com.screentrace.app.data.ai.AiAnalysisStyle
import com.screentrace.app.data.ai.AiApiProtocol
import com.screentrace.app.data.ai.AiCachedSummary
import com.screentrace.app.data.ai.AiKeyStore
import com.screentrace.app.data.ai.AiProfileConfig
import com.screentrace.app.data.ai.AiPromptBuilder
import com.screentrace.app.data.ai.AiPromptPayload
import com.screentrace.app.data.ai.AiProvider
import com.screentrace.app.data.ai.AiProviderPreset
import com.screentrace.app.data.ai.AiRequestConfig
import com.screentrace.app.data.ai.AiResult
import com.screentrace.app.data.ai.AiStreamAccumulator
import com.screentrace.app.data.ai.AiSummaryStore
import com.screentrace.app.data.ai.AiTransportSecurity
import com.screentrace.app.data.ai.aiSummaryCacheKey
import com.screentrace.app.data.ai.assessAiEndpointSecurity
import com.screentrace.app.data.ai.decodeProfilesJson
import com.screentrace.app.data.ai.encodeProfilesJson
import com.screentrace.app.data.ai.parseSummaryCacheKey
import com.screentrace.app.data.prefs.DeviceIds
import com.screentrace.app.data.prefs.SettingsStore
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class AiPeriodSummaryState(
    val loading: Boolean = false,
    val streaming: Boolean = false,
    val thinking: Boolean = false,
    val content: String? = null,
    val reasoning: String? = null,
    val error: String? = null,
    val model: String? = null,
    val styleId: String? = null,
    val generatedAtMs: Long? = null
)

data class AiPendingPreview(
    val period: PeriodSummary,
    val payload: AiPromptPayload
)

private data class StoredAiSettings(
    val activePresetId: String,
    val profilesJson: String,
    val legacyUrl: String,
    val legacyModel: String
)

/**
 * 批 14b / AI 2.0（§5.11）：AI 分析 UI 协作者，从 `AppViewModel` 抽离以保持视图模型轻量。
 *
 * 硬约束（§7-28）：
 * - 默认关闭；仅响应用户显式点击，绝不在 `init` 或后台自动发起请求；
 * - 模式 B 必须先生成匿名预览弹窗并由用户确认，才可调用 [AiProvider.summarizeStream]。
 */
internal class AiAnalysisController(
    private val scope: CoroutineScope,
    private val settings: SettingsStore?,
    private val keyStore: AiKeyStore?,
    private val provider: AiProvider?,
    private val summaryStore: AiSummaryStore? = null,
    private val dailyGoalMinProvider: () -> Int? = { null },
    private val nowMsProvider: () -> Long = System::currentTimeMillis,
    private val onNotice: (String) -> Unit
) {
    private val _enabled = mutableStateOf(false)
    val enabled: State<Boolean> = _enabled

    private val _activePreset = mutableStateOf(AiProviderPreset.DEEPSEEK)
    val activePreset: State<AiProviderPreset> = _activePreset

    private val _protocol = mutableStateOf(AiProviderPreset.DEEPSEEK.protocol)
    val protocol: State<AiApiProtocol> = _protocol

    private val _baseUrl = mutableStateOf(AiProviderPreset.DEEPSEEK.defaultBaseUrl)
    val baseUrl: State<String> = _baseUrl

    private val _model = mutableStateOf(AiProviderPreset.DEEPSEEK.defaultModel)
    val model: State<String> = _model

    private val _includeAppNames = mutableStateOf(false)
    val includeAppNames: State<Boolean> = _includeAppNames

    private val _privacyConfirmed = mutableStateOf(false)
    val privacyConfirmed: State<Boolean> = _privacyConfirmed

    private val _analysisStyle = mutableStateOf(AiAnalysisStyle.BALANCED)
    val analysisStyle: State<AiAnalysisStyle> = _analysisStyle

    private val _customInstruction = mutableStateOf("")
    val customInstruction: State<String> = _customInstruction

    private val _apiKeySaved = mutableStateOf(keyStore?.hasApiKey(AiProviderPreset.DEEPSEEK.id) == true)
    val apiKeySaved: State<Boolean> = _apiKeySaved

    private val _savedPresetIds = mutableStateOf(keyStore?.savedProfileIds() ?: emptySet())
    val savedPresetIds: State<Set<String>> = _savedPresetIds

    private val _testing = mutableStateOf(false)
    val testing: State<Boolean> = _testing

    private val _testStatus = mutableStateOf<Pair<Boolean, String>?>(null)
    val testStatus: State<Pair<Boolean, String>?> = _testStatus

    private val _fetchingModels = mutableStateOf(false)
    val fetchingModels: State<Boolean> = _fetchingModels

    private val _fetchedModels = mutableStateOf<List<String>>(emptyList())
    val fetchedModels: State<List<String>> = _fetchedModels

    private val _fetchModelsError = mutableStateOf<String?>(null)
    val fetchModelsError: State<String?> = _fetchModelsError

    private val _periodStates = mutableStateOf<Map<PeriodRange, AiPeriodSummaryState>>(emptyMap())
    val periodStates: State<Map<PeriodRange, AiPeriodSummaryState>> = _periodStates

    private val _pendingPreview = mutableStateOf<AiPendingPreview?>(null)
    val pendingPreview: State<AiPendingPreview?> = _pendingPreview

    private var profilesMap: Map<String, AiProfileConfig> = emptyMap()
    private var cachedByRangeKey: Map<String, AiCachedSummary> = emptyMap()
    private var currentDeviceScope: String = ""

    private val inFlightByRange = mutableMapOf<Pair<String, PeriodRange>, Job>()
    private var enabledInFlightWrites = 0
    private var includeInFlightWrites = 0
    private var privacyInFlightWrites = 0
    private var styleInFlightWrites = 0
    private var configInFlightWrites = 0
    private val settingsWriteMutex = Mutex()

    init {
        loadCachedSummaries()
    }

    fun isConfigured(): Boolean =
        _baseUrl.value.isNotBlank() &&
            assessAiEndpointSecurity(_baseUrl.value).security == AiTransportSecurity.HTTPS &&
            _model.value.isNotBlank() &&
            (_apiKeySaved.value || keyStore?.hasApiKey(_activePreset.value.id) == true)

    fun isOnlineReady(): Boolean = _enabled.value && isConfigured()

    internal fun buildActiveRequestConfig(): AiRequestConfig? {
        if (!isOnlineReady()) return null
        val key = keyStore?.getApiKey(_activePreset.value.id)?.trim().orEmpty()
        if (key.isBlank()) return null
        return AiRequestConfig(
            baseUrl = _baseUrl.value.trim(),
            model = _model.value.trim(),
            apiKey = key,
            protocol = _protocol.value
        )
    }

    fun observeSettings(store: SettingsStore) {
        refreshApiKeySaved()
        scope.launch {
            runCatching {
                store.currentDeviceId.collect { raw ->
                    setDeviceScope(raw)
                }
            }
        }
        scope.launch {
            runCatching {
                store.aiEnabled.collect {
                    if (enabledInFlightWrites == 0) _enabled.value = it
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
        scope.launch {
            runCatching {
                store.aiPrivacyConfirmed.collect {
                    if (privacyInFlightWrites == 0) _privacyConfirmed.value = it
                }
            }
        }
        scope.launch {
            runCatching {
                store.aiAnalysisStyle.collect {
                    if (styleInFlightWrites == 0) _analysisStyle.value = AiAnalysisStyle.fromId(it)
                }
            }
        }
        scope.launch {
            runCatching {
                store.aiCustomInstruction.collect {
                    if (configInFlightWrites == 0) _customInstruction.value = it
                }
            }
        }
        scope.launch {
            runCatching {
                combine(
                    store.aiActivePreset,
                    store.aiProfilesJson,
                    store.aiBaseUrl,
                    store.aiModel
                ) { activeId, profilesJson, legacyUrl, legacyModel ->
                    StoredAiSettings(activeId, profilesJson, legacyUrl, legacyModel)
                }.collect { snap ->
                    if (configInFlightWrites == 0) {
                        applyStoredConfig(snap)
                    }
                }
            }
        }
    }

    private fun applyStoredConfig(snap: StoredAiSettings) {
        profilesMap = decodeProfilesJson(snap.profilesJson)
        val hasPreset = snap.activePresetId.isNotBlank()
        val preset = when {
            hasPreset -> AiProviderPreset.fromId(snap.activePresetId)
            snap.legacyUrl.isNotBlank() -> AiProviderPreset.inferFromUrl(snap.legacyUrl)
            else -> AiProviderPreset.DEEPSEEK
        }
        _activePreset.value = preset
        // P1-1：老版本（单密钥）一次性确定性迁移到匹配的预设，防止切换到其他预设时串用老密钥
        if (snap.legacyUrl.isNotBlank() && snap.profilesJson.isBlank()) {
            keyStore?.migrateLegacyKeyTo(preset.id)
        }
        val savedProfile = profilesMap[preset.id]
        when {
            savedProfile != null -> {
                _baseUrl.value = savedProfile.baseUrl
                _model.value = savedProfile.model
                _protocol.value = savedProfile.protocol
            }
            snap.legacyUrl.isNotBlank() && (!hasPreset || preset == AiProviderPreset.inferFromUrl(snap.legacyUrl)) -> {
                _baseUrl.value = snap.legacyUrl
                _model.value = snap.legacyModel.ifBlank { preset.defaultModel }
                _protocol.value = preset.protocol
            }
            else -> {
                _baseUrl.value = preset.defaultBaseUrl
                _model.value = preset.defaultModel
                _protocol.value = preset.protocol
            }
        }
        refreshApiKeySaved()
    }

    fun setDeviceScope(rawScope: String) {
        val clean = if (rawScope.isBlank()) "" else DeviceIds.safe(rawScope)
        if (clean == currentDeviceScope) return
        currentDeviceScope = clean
        _pendingPreview.value = null
        rebuildPeriodStatesForCurrentScope(keepActiveInFlight = true)
    }

    fun bindCachedSummary(range: PeriodRange) {
        if (_periodStates.value[range] != null) return
        val cached = cachedByRangeKey[aiSummaryCacheKey(range, currentDeviceScope)] ?: return
        updatePeriodState(range, cached.toState())
    }

    private fun loadCachedSummaries() {
        val store = summaryStore ?: return
        scope.launch {
            val loaded = runCatching { store.loadAll() }.getOrElse { emptyMap() }
            if (loaded.isEmpty()) return@launch
            cachedByRangeKey = loaded
            rebuildPeriodStatesForCurrentScope(keepActiveInFlight = true, mergeWithExisting = true)
        }
    }

    private fun rebuildPeriodStatesForCurrentScope(
        keepActiveInFlight: Boolean,
        mergeWithExisting: Boolean = false
    ) {
        val next = LinkedHashMap<PeriodRange, AiPeriodSummaryState>()
        if (mergeWithExisting) {
            next.putAll(_periodStates.value)
        } else if (keepActiveInFlight) {
            _periodStates.value.forEach { (range, st) ->
                if (st.loading && inFlightByRange[currentDeviceScope to range]?.isActive == true) {
                    next[range] = st
                }
            }
        }
        cachedByRangeKey.forEach { (key, entry) ->
            val (scopeId, range) = parseSummaryCacheKey(key) ?: return@forEach
            if (scopeId == currentDeviceScope && next[range] == null) {
                next[range] = entry.toState()
            }
        }
        _periodStates.value = next
    }

    fun selectPreset(preset: AiProviderPreset) {
        if (_activePreset.value == preset && _baseUrl.value.isNotEmpty()) return
        _activePreset.value = preset
        val saved = profilesMap[preset.id]
        if (saved != null) {
            _baseUrl.value = saved.baseUrl
            _model.value = saved.model
            _protocol.value = saved.protocol
        } else {
            _baseUrl.value = preset.defaultBaseUrl
            _model.value = preset.defaultModel
            _protocol.value = preset.protocol
        }
        _testStatus.value = null
        _fetchedModels.value = emptyList()
        _fetchModelsError.value = null
        refreshApiKeySaved()

        persistConfigSnapshot(preset.id, _baseUrl.value, _model.value, _customInstruction.value)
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

    fun setPrivacyConfirmed(confirmed: Boolean) {
        _privacyConfirmed.value = confirmed
        settings?.let { store ->
            privacyInFlightWrites++
            scope.launch {
                try {
                    settingsWriteMutex.withLock {
                        runCatching { store.setAiPrivacyConfirmed(_privacyConfirmed.value) }
                    }
                } finally {
                    privacyInFlightWrites = (privacyInFlightWrites - 1).coerceAtLeast(0)
                }
            }
        }
    }

    fun setAnalysisStyle(style: AiAnalysisStyle) {
        if (_analysisStyle.value == style) return
        _analysisStyle.value = style
        settings?.let { store ->
            styleInFlightWrites++
            scope.launch {
                try {
                    settingsWriteMutex.withLock {
                        runCatching { store.setAiAnalysisStyle(_analysisStyle.value.id) }
                    }
                } finally {
                    styleInFlightWrites = (styleInFlightWrites - 1).coerceAtLeast(0)
                }
            }
        }
    }

    fun saveConfig(baseUrl: String, model: String, newApiKey: String?): Boolean =
        saveConfig(
            baseUrl = baseUrl,
            model = model,
            newApiKey = newApiKey,
            protocol = _protocol.value,
            customInstruction = null
        )

    fun saveConfig(
        baseUrl: String,
        model: String,
        newApiKey: String?,
        protocol: AiApiProtocol = _protocol.value,
        customInstruction: String? = null
    ): Boolean {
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
        val preset = _activePreset.value
        _protocol.value = protocol
        _baseUrl.value = cleanUrl
        _model.value = cleanModel
        if (customInstruction != null) {
            _customInstruction.value = customInstruction.trim().take(300)
        }
        _testStatus.value = null

        profilesMap = profilesMap + (
            preset.id to AiProfileConfig(
                presetId = preset.id,
                baseUrl = cleanUrl,
                model = cleanModel,
                protocol = protocol
            )
        )

        val cleanKey = newApiKey?.trim()
        if (!cleanKey.isNullOrEmpty()) {
            keyStore?.setApiKey(preset.id, cleanKey)
        }
        refreshApiKeySaved()

        persistConfigSnapshot(
            activePresetId = preset.id,
            baseUrl = cleanUrl,
            model = cleanModel,
            customInstruction = if (customInstruction != null) _customInstruction.value else null
        )
        onNotice("已保存 AI 配置")
        return true
    }

    private fun persistConfigSnapshot(
        activePresetId: String,
        baseUrl: String,
        model: String,
        customInstruction: String?
    ) {
        val store = settings ?: return
        val profilesJson = encodeProfilesJson(profilesMap)
        configInFlightWrites++
        scope.launch {
            try {
                settingsWriteMutex.withLock {
                    runCatching {
                        store.setAiActivePreset(activePresetId)
                        store.setAiProfilesJson(profilesJson)
                        store.setAiConfig(baseUrl, model)
                        if (customInstruction != null) {
                            store.setAiCustomInstruction(customInstruction)
                        }
                    }
                }
            } finally {
                configInFlightWrites = (configInFlightWrites - 1).coerceAtLeast(0)
            }
        }
    }

    fun clearApiKey() {
        keyStore?.clear(_activePreset.value.id)
        refreshApiKeySaved()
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

    fun fetchModels(
        draftBaseUrl: String = _baseUrl.value,
        draftApiKey: String? = null,
        draftProtocol: AiApiProtocol = _protocol.value
    ) {
        if (_fetchingModels.value) return
        val cleanUrl = draftBaseUrl.trim()
        val key = draftApiKey?.trim()?.takeIf { it.isNotEmpty() }
            ?: keyStore?.getApiKey(_activePreset.value.id)?.trim().orEmpty()
        if (cleanUrl.isEmpty() || key.isEmpty()) {
            val msg = "请先填写接口地址与 API Key"
            _fetchModelsError.value = msg
            onNotice(msg)
            return
        }
        val assessment = assessAiEndpointSecurity(cleanUrl)
        if (assessment.security != AiTransportSecurity.HTTPS) {
            val msg = assessment.warningMessage ?: "接口地址仅支持 https://"
            _fetchModelsError.value = msg
            onNotice(msg)
            return
        }
        val aiProvider = provider ?: return

        _fetchingModels.value = true
        _fetchModelsError.value = null
        scope.launch {
            try {
                val config = AiRequestConfig(
                    baseUrl = cleanUrl,
                    model = _model.value.trim(),
                    apiKey = key,
                    protocol = draftProtocol
                )
                when (val result = aiProvider.fetchModels(config)) {
                    is AiResult.Ok -> {
                        _fetchedModels.value = result.value
                        _fetchModelsError.value = null
                        onNotice("已拉取 ${result.value.size} 个可用模型")
                    }
                    is AiResult.Error -> {
                        _fetchModelsError.value = result.message
                        onNotice(result.message)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = t.message?.takeIf { it.isNotBlank() } ?: "拉取模型列表失败"
                _fetchModelsError.value = msg
                onNotice(msg)
            } finally {
                _fetchingModels.value = false
            }
        }
    }

    fun requestPreview(period: PeriodSummary): Boolean {
        if (!_enabled.value) return false
        if (!isConfigured()) {
            onNotice("请先在「设置 → AI 分析」完成接口、模型与 API Key 配置")
            return false
        }
        val payload = AiPromptBuilder.buildPrompt(
            period = period,
            includeAppNames = _includeAppNames.value,
            style = _analysisStyle.value,
            dailyGoalMin = dailyGoalMinProvider(),
            customInstruction = _customInstruction.value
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
        val requestScope = currentDeviceScope
        val flightKey = requestScope to range
        if (inFlightByRange[flightKey]?.isActive == true) return

        val style = _analysisStyle.value
        val prev = _periodStates.value[range]
        updatePeriodState(
            range,
            AiPeriodSummaryState(
                loading = true,
                streaming = true,
                thinking = true,
                content = null,
                reasoning = null,
                error = null,
                model = config.model,
                styleId = style.id,
                generatedAtMs = prev?.generatedAtMs
            )
        )

        val accumulator = AiStreamAccumulator()
        var lastEmitMs = 0L
        var hadContent = false
        var lastThinking = true

        var selfJob: Job? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val uiDispatcher = currentCoroutineContext()[ContinuationInterceptor] ?: Dispatchers.Main.immediate
            try {
                val result = aiProvider.summarizeStream(config, pending.payload) { delta ->
                    withContext(uiDispatcher) {
                        accumulator.append(delta.contentChunk, delta.reasoningChunk)
                        val snap = accumulator.snapshot()
                        val now = nowMsProvider()
                        val firstBody = !hadContent && snap.visibleContent.isNotEmpty()
                        val thinkingChanged = lastThinking != snap.inThinkingBlock
                        if (firstBody || thinkingChanged || now - lastEmitMs >= STREAM_UI_THROTTLE_MS) {
                            lastEmitMs = now
                            hadContent = hadContent || snap.visibleContent.isNotEmpty()
                            lastThinking = snap.inThinkingBlock
                            if (currentDeviceScope == requestScope) {
                                updatePeriodState(
                                    range,
                                    AiPeriodSummaryState(
                                        loading = true,
                                        streaming = true,
                                        thinking = snap.inThinkingBlock && snap.visibleContent.isEmpty(),
                                        content = snap.visibleContent.ifEmpty { null },
                                        reasoning = snap.reasoning.ifEmpty { null },
                                        error = null,
                                        model = config.model,
                                        styleId = style.id,
                                        generatedAtMs = prev?.generatedAtMs
                                    )
                                )
                            }
                        }
                    }
                }
                when (result) {
                    is AiResult.Ok -> {
                        val generatedAt = nowMsProvider()
                        val outcome = result.value
                        val finalState = AiPeriodSummaryState(
                            loading = false,
                            streaming = false,
                            thinking = false,
                            content = outcome.content,
                            reasoning = outcome.reasoning,
                            error = null,
                            model = config.model,
                            styleId = style.id,
                            generatedAtMs = generatedAt
                        )
                        if (currentDeviceScope == requestScope) {
                            updatePeriodState(range, finalState)
                        }
                        val cacheKey = aiSummaryCacheKey(range, requestScope)
                        val cachedEntry = AiCachedSummary(
                            rangeKey = cacheKey,
                            content = outcome.content,
                            reasoning = outcome.reasoning,
                            model = config.model,
                            styleId = style.id,
                            generatedAtMs = generatedAt
                        )
                        cachedByRangeKey = cachedByRangeKey + (cacheKey to cachedEntry)
                        summaryStore?.let { store ->
                            runCatching { store.put(cachedEntry) }
                        }
                    }
                    is AiResult.Error -> {
                        if (currentDeviceScope == requestScope) {
                            updatePeriodState(
                                range,
                                AiPeriodSummaryState(
                                    loading = false,
                                    streaming = false,
                                    thinking = false,
                                    content = prev?.content,
                                    reasoning = prev?.reasoning,
                                    error = result.message,
                                    model = prev?.model,
                                    styleId = prev?.styleId,
                                    generatedAtMs = prev?.generatedAtMs
                                )
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                if (currentDeviceScope == requestScope) {
                    val snap = accumulator.snapshot()
                    val partial = snap.visibleContent.trim().ifEmpty { null }
                    updatePeriodState(
                        range,
                        if (partial != null) {
                            AiPeriodSummaryState(
                                loading = false,
                                streaming = false,
                                thinking = false,
                                content = partial,
                                reasoning = snap.reasoning.trim().ifEmpty { null },
                                error = null,
                                model = config.model,
                                styleId = style.id,
                                generatedAtMs = prev?.generatedAtMs
                            )
                        } else {
                            AiPeriodSummaryState(
                                loading = false,
                                streaming = false,
                                thinking = false,
                                content = prev?.content,
                                reasoning = prev?.reasoning,
                                error = prev?.error,
                                model = prev?.model,
                                styleId = prev?.styleId,
                                generatedAtMs = prev?.generatedAtMs
                            )
                        }
                    )
                }
                throw ce
            } catch (t: Throwable) {
                if (currentDeviceScope == requestScope) {
                    updatePeriodState(
                        range,
                        AiPeriodSummaryState(
                            loading = false,
                            streaming = false,
                            thinking = false,
                            content = prev?.content,
                            reasoning = prev?.reasoning,
                            error = t.message?.takeIf { it.isNotBlank() } ?: "AI 分析失败，请稍后重试",
                            model = prev?.model,
                            styleId = prev?.styleId,
                            generatedAtMs = prev?.generatedAtMs
                        )
                    )
                }
            } finally {
                if (inFlightByRange[flightKey] === selfJob) {
                    inFlightByRange.remove(flightKey)
                }
            }
        }
        selfJob = job
        inFlightByRange[flightKey] = job
        job.start()
    }

    fun cancelSummarize(range: PeriodRange) {
        inFlightByRange[currentDeviceScope to range]?.cancel()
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
        val key = keyStore?.getApiKey(_activePreset.value.id)?.trim().orEmpty()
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
        return AiRequestConfig(
            baseUrl = cleanUrl,
            model = cleanModel,
            apiKey = key,
            protocol = _protocol.value
        )
    }

    private fun refreshApiKeySaved() {
        val presetId = _activePreset.value.id
        _apiKeySaved.value = keyStore?.hasApiKey(presetId) == true
        _savedPresetIds.value = keyStore?.savedProfileIds() ?: emptySet()
    }

    private fun updatePeriodState(range: PeriodRange, state: AiPeriodSummaryState) {
        _periodStates.value = _periodStates.value + (range to state)
    }

    private fun AiCachedSummary.toState(): AiPeriodSummaryState = AiPeriodSummaryState(
        loading = false,
        streaming = false,
        thinking = false,
        content = content,
        reasoning = reasoning,
        error = null,
        model = model.takeIf { it.isNotBlank() },
        styleId = styleId,
        generatedAtMs = generatedAtMs.takeIf { it > 0L }
    )

    companion object {
        private const val STREAM_UI_THROTTLE_MS = 40L
    }
}
