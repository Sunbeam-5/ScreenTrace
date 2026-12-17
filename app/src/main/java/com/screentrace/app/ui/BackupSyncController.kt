package com.screentrace.app.ui

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.data.backup.BackupCodec
import com.screentrace.app.data.backup.BackupFile
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.prefs.DeviceIds
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.prefs.SyncFrequency
import com.screentrace.app.data.pull.HistoryCoverage
import com.screentrace.app.data.pull.PullCoordinator
import com.screentrace.app.data.sync.BackupCrypto
import com.screentrace.app.data.sync.DeviceOperations
import com.screentrace.app.data.sync.GoogleDriveOAuthCoordinator
import com.screentrace.app.data.sync.GoogleDriveTokenManager
import com.screentrace.app.data.sync.SyncBackend
import com.screentrace.app.data.sync.SyncCredentials
import com.screentrace.app.data.sync.SyncFailure
import com.screentrace.app.data.sync.SyncManager
import com.screentrace.app.data.sync.SyncResult
import com.screentrace.app.data.sync.WebDavProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TD-05 + Phase 1B P1-1：本地备份 / 恢复、云同步配置与操作、以及多设备切换/合并协作者。
 *
 * 按 [SyncBackend] 维护独立路由与设备/摘要缓存，确保 WebDAV 与 Google Drive 互不串扰。
 */
internal class BackupSyncController(
    private val scope: CoroutineScope,
    private val settings: SettingsStore?,
    private val backups: BackupRepository?,
    private val syncManagers: Map<SyncBackend, SyncManager>,
    private val deviceOperationsMap: Map<SyncBackend, DeviceOperations>,
    private val syncCredentials: SyncCredentials?,
    private val googleDriveTokenManager: GoogleDriveTokenManager?,
    private val backupPassphrase: () -> String?,
    private val pulls: PullCoordinator?,
    private val onUpdateCoverage: (HistoryCoverage?) -> Unit,
    private val onReloadAll: () -> Unit,
    private val onDeviceSwitched: suspend (deviceId: String) -> String,
    private val onNotice: (String) -> Unit = {}
) {
    // ---- 批 8b：云同步 UI 状态（非机密配置在 DataStore，机密在 SyncCredentials）----

    private val _webdavUrl = mutableStateOf(WebDavProvider.JIANGUOYUN_URL)
    val webdavUrl: State<String> = _webdavUrl

    private val _webdavUsername = mutableStateOf("")
    val webdavUsername: State<String> = _webdavUsername

    private val _webdavRemoteDir = mutableStateOf("/screen-time/")
    val webdavRemoteDir: State<String> = _webdavRemoteDir

    private val _syncFrequency = mutableStateOf(SyncFrequency.OFF)
    val syncFrequency: State<SyncFrequency> = _syncFrequency

    private val _syncWifiOnly = mutableStateOf(true)
    val syncWifiOnly: State<Boolean> = _syncWifiOnly

    private val _syncLastAt = mutableStateOf<Long?>(null)
    val syncLastAt: State<Long?> = _syncLastAt

    private val _syncLastOk = mutableStateOf<Boolean?>(null)
    val syncLastOk: State<Boolean?> = _syncLastOk

    private val _syncLastMessage = mutableStateOf("")
    val syncLastMessage: State<String> = _syncLastMessage

    /** WebDAV 密码是否已保存（只暴露布尔，密码本体不出 ViewModel，§5.10）。 */
    private val _webdavPasswordSaved = mutableStateOf(false)
    val webdavPasswordSaved: State<Boolean> = _webdavPasswordSaved

    /** 批 14f：WebDAV 可选端到端加密口令是否已设置（只暴露布尔）。 */
    private val _webdavPassphraseSaved = mutableStateOf(false)
    val webdavPassphraseSaved: State<Boolean> = _webdavPassphraseSaved

    // ---- 批 8b-2：Google Drive 云同步独立 UI 状态（与 WebDAV 彻底隔离）----

    private val _googleDriveClientId = mutableStateOf("")
    val googleDriveClientId: State<String> = _googleDriveClientId

    private val _googleDriveAccountEmail = mutableStateOf("")
    val googleDriveAccountEmail: State<String> = _googleDriveAccountEmail

    private val _googleDriveConnected = mutableStateOf(false)
    val googleDriveConnected: State<Boolean> = _googleDriveConnected

    private val _googleDrivePassphraseSaved = mutableStateOf(false)
    val googleDrivePassphraseSaved: State<Boolean> = _googleDrivePassphraseSaved

    private val _googleDriveFrequency = mutableStateOf(SyncFrequency.OFF)
    val googleDriveFrequency: State<SyncFrequency> = _googleDriveFrequency

    private val _googleDriveWifiOnly = mutableStateOf(true)
    val googleDriveWifiOnly: State<Boolean> = _googleDriveWifiOnly

    private val _googleDriveLastAt = mutableStateOf<Long?>(null)
    val googleDriveLastAt: State<Long?> = _googleDriveLastAt

    private val _googleDriveLastOk = mutableStateOf<Boolean?>(null)
    val googleDriveLastOk: State<Boolean?> = _googleDriveLastOk

    private val _googleDriveLastMessage = mutableStateOf("")
    val googleDriveLastMessage: State<String> = _googleDriveLastMessage

    private val _googleDriveAuthBusy = mutableStateOf(false)
    val googleDriveAuthBusy: State<Boolean> = _googleDriveAuthBusy

    // ---- CR-15 ③ 批 C：本机设备身份（昵称可改，ID 只展示短码）----

    private val _deviceNickname = mutableStateOf("本机设备")
    val deviceNickname: State<String> = _deviceNickname

    private val _deviceIdShort = mutableStateOf("")
    val deviceIdShort: State<String> = _deviceIdShort

    /** 当前正在查看哪台设备（空串 = 本机）。设备列表用它标「· 当前」。 */
    private val _currentDeviceId = mutableStateOf("")
    val currentDeviceId: State<String> = _currentDeviceId

    private val cachedCloudDevices = mutableMapOf<SyncBackend, SyncManager.DevicesResult>()
    private val cachedInspectedBackups =
        mutableMapOf<Pair<SyncBackend, String>, SyncManager.DownloadedBackup>()

    private fun managerFor(backend: SyncBackend): SyncManager? = syncManagers[backend]

    fun restoreInitialDeviceId() {
        // CR-21 ③：恢复上次查看的设备（指针在 DataStore），设备列表据此标「· 当前」
        scope.launch {
            val store = settings
            val localId = runCatching { store?.getOrCreateDeviceId() }.getOrNull().orEmpty()
            val saved = runCatching { store?.currentDeviceId?.first() }.getOrNull().orEmpty()
            _currentDeviceId.value = saved.ifEmpty { localId }
        }
    }

    fun observeSettings(store: SettingsStore) {
        scope.launch {
            runCatching { store.webdavUrl.collect { _webdavUrl.value = it } }
        }
        scope.launch {
            runCatching { store.webdavUsername.collect { _webdavUsername.value = it } }
        }
        scope.launch {
            runCatching { store.webdavRemoteDir.collect { _webdavRemoteDir.value = it } }
        }
        scope.launch {
            runCatching { store.syncFrequency.collect { _syncFrequency.value = it } }
        }
        scope.launch {
            runCatching { store.syncWifiOnly.collect { _syncWifiOnly.value = it } }
        }
        scope.launch {
            runCatching {
                store.syncLastAt(SyncBackend.WEBDAV).collect { at ->
                    _syncLastAt.value = at
                    _syncLastOk.value = store.syncLastOk(SyncBackend.WEBDAV).first()
                    _syncLastMessage.value = store.syncLastMessage(SyncBackend.WEBDAV).first()
                }
            }
        }
        // 批 8b-2：Google Drive 独立配置与状态订阅
        scope.launch {
            runCatching { store.googleDriveClientId.collect { _googleDriveClientId.value = it } }
        }
        scope.launch {
            runCatching { store.googleDriveAccountEmail.collect { _googleDriveAccountEmail.value = it } }
        }
        scope.launch {
            runCatching {
                store.syncFrequency(SyncBackend.GOOGLE_DRIVE).collect { _googleDriveFrequency.value = it }
            }
        }
        scope.launch {
            runCatching {
                store.syncWifiOnly(SyncBackend.GOOGLE_DRIVE).collect { _googleDriveWifiOnly.value = it }
            }
        }
        scope.launch {
            runCatching {
                store.syncLastAt(SyncBackend.GOOGLE_DRIVE).collect { at ->
                    _googleDriveLastAt.value = at
                    _googleDriveLastOk.value = store.syncLastOk(SyncBackend.GOOGLE_DRIVE).first()
                    _googleDriveLastMessage.value = store.syncLastMessage(SyncBackend.GOOGLE_DRIVE).first()
                }
            }
        }
        _webdavPasswordSaved.value = (syncCredentials?.webdavPassword?.isNotEmpty() == true)
        _webdavPassphraseSaved.value = (syncCredentials?.encryptionPassphrase?.isNotEmpty() == true)
        _googleDriveConnected.value = (syncCredentials?.hasGoogleDriveSession() == true)
        _googleDrivePassphraseSaved.value = (syncCredentials?.googleDrivePassphrase?.isNotEmpty() == true)

        // 监听 GoogleDriveAuthActivity 投递的 OAuth 回调（P2-2：单消费者 Channel 无丢事件窗口）
        if (googleDriveTokenManager != null) {
            scope.launch {
                GoogleDriveOAuthCoordinator.collectRedirects { uri ->
                    handleGoogleDriveRedirect(uri)
                }
            }
        }
        // 批 C：昵称随 DataStore 变，deviceId 首启生成一次后只展示短码（不进备份 settings）
        scope.launch {
            runCatching { store.deviceNickname.collect { _deviceNickname.value = it } }
        }
        scope.launch {
            runCatching { _deviceIdShort.value = DeviceIds.short(store.getOrCreateDeviceId()) }
        }
    }

    // ---- 批 8b：云同步（§5.10）----

    /** 保存 WebDAV 非机密配置（地址/账号/远端目录）。 */
    fun setWebdavConfig(url: String, username: String, remoteDir: String) {
        _webdavUrl.value = url
        _webdavUsername.value = username
        _webdavRemoteDir.value = remoteDir
        scope.launch {
            val store = settings ?: return@launch
            store.setWebdavUrl(url)
            store.setWebdavUsername(username)
            store.setWebdavRemoteDir(remoteDir)
        }
    }

    /** 保存 WebDAV 授权密码（机密 → EncryptedSharedPreferences，不进日志/备份）。 */
    fun setWebdavPassword(password: String) {
        syncCredentials?.webdavPassword = password
        _webdavPasswordSaved.value = password.isNotEmpty()
    }

    /** 批 14f：保存或清除 WebDAV 可选端到端加密口令（传空串清除）。 */
    fun setWebdavPassphrase(passphrase: String) {
        syncCredentials?.encryptionPassphrase = passphrase
        _webdavPassphraseSaved.value = passphrase.isNotEmpty()
    }

    fun setSyncFrequency(frequency: SyncFrequency) =
        setSyncFrequency(SyncBackend.WEBDAV, frequency)

    fun setSyncFrequency(backend: SyncBackend, frequency: SyncFrequency) {
        when (backend) {
            SyncBackend.WEBDAV -> _syncFrequency.value = frequency
            SyncBackend.GOOGLE_DRIVE -> _googleDriveFrequency.value = frequency
        }
        scope.launch { settings?.setSyncFrequency(backend, frequency) }
    }

    fun setSyncWifiOnly(enabled: Boolean) =
        setSyncWifiOnly(SyncBackend.WEBDAV, enabled)

    fun setSyncWifiOnly(backend: SyncBackend, enabled: Boolean) {
        when (backend) {
            SyncBackend.WEBDAV -> _syncWifiOnly.value = enabled
            SyncBackend.GOOGLE_DRIVE -> _googleDriveWifiOnly.value = enabled
        }
        scope.launch { settings?.setSyncWifiOnly(backend, enabled) }
    }

    /** 批 8b-2：保存 Google Drive GCP Android OAuth Client ID（非机密）。 */
    fun setGoogleDriveClientId(clientId: String) {
        val clean = clientId.trim()
        _googleDriveClientId.value = clean
        scope.launch { settings?.setGoogleDriveClientId(clean) }
    }

    /** 批 8b-2：保存或清除 Google Drive 独立端到端加密口令（传空串清除）。 */
    fun setGoogleDrivePassphrase(passphrase: String) {
        syncCredentials?.googleDrivePassphrase = passphrase
        _googleDrivePassphraseSaved.value = passphrase.isNotEmpty()
    }

    /** 批 8b-2：生成 Google Drive OAuth PKCE 授权 URL（调用前同步落盘 Client ID）。 */
    fun prepareGoogleDriveAuth(clientId: String): GoogleDriveTokenManager.AuthStartResult {
        val clean = clientId.trim()
        if (clean.isNotEmpty()) setGoogleDriveClientId(clean)
        val tm = googleDriveTokenManager
            ?: return GoogleDriveTokenManager.AuthStartResult.Invalid("Google Drive 模块未装配")
        return tm.prepareAuthorization(clean)
    }

    /** 批 8b-2：退出 Google Drive 登录（仅清除 Google Drive 令牌与缓存，绝不动 WebDAV）。 */
    suspend fun disconnectGoogleDrive() {
        managerFor(SyncBackend.GOOGLE_DRIVE)?.disconnect()
            ?: googleDriveTokenManager?.disconnect()
        settings?.setGoogleDriveAccountEmail("")
        cachedCloudDevices.remove(SyncBackend.GOOGLE_DRIVE)
        cachedInspectedBackups.keys.removeAll { it.first == SyncBackend.GOOGLE_DRIVE }
        _googleDriveConnected.value = false
        _googleDriveAccountEmail.value = ""
        onNotice("已退出 Google Drive 登录（云端备份与 WebDAV 配置不受影响）")
    }

    private suspend fun handleGoogleDriveRedirect(redirectUri: String) {
        val tm = googleDriveTokenManager ?: return
        _googleDriveAuthBusy.value = true
        val completed = try {
            tm.completeAuthorization(redirectUri)
        } finally {
            _googleDriveAuthBusy.value = false
        }
        when (completed) {
            GoogleDriveTokenManager.AuthCompleteResult.Ok -> {
                _googleDriveConnected.value = true
                // 授权成功后立即探测 about 以回填账号邮箱
                testCloudConnection(SyncBackend.GOOGLE_DRIVE)
                onNotice("Google Drive 授权成功")
            }
            is GoogleDriveTokenManager.AuthCompleteResult.Failed -> {
                _googleDriveConnected.value = syncCredentials?.hasGoogleDriveSession() == true
                onNotice(completed.message)
            }
        }
    }

    suspend fun testCloudConnection(backend: SyncBackend = SyncBackend.WEBDAV): SyncResult {
        val manager = managerFor(backend) ?: return SyncResult.Err(
            SyncFailure.UNKNOWN,
            "同步模块未装配"
        )
        val result = manager.testConnection()
        refreshSyncStatus(backend)
        return result
    }

    /** 手动上传：完整备份覆盖远端固定文件 screen-time-backup.json（§5.10）。 */
    suspend fun uploadToCloud(backend: SyncBackend = SyncBackend.WEBDAV): SyncResult {
        val manager = managerFor(backend) ?: return SyncResult.Err(
            SyncFailure.UNKNOWN,
            "同步模块未装配"
        )
        val result = manager.uploadManual(appVersion = "app")
        refreshSyncStatus(backend)
        return result
    }

    /** 从云端下载固定文件并解码（恢复策略二选一在 UI 层，执行仍走统一入口）。 */
    suspend fun downloadFromCloud(
        backend: SyncBackend = SyncBackend.WEBDAV
    ): SyncManager.DownloadedBackup {
        val manager = managerFor(backend) ?: return SyncManager.DownloadedBackup(
            error = SyncResult.Err(SyncFailure.UNKNOWN, "同步模块未装配")
        )
        val downloaded = manager.downloadManual()
        refreshSyncStatus(backend)
        return downloaded
    }

    /** §5.10 批 C：昵称只存本机 DataStore；空串回落机型默认值。挂起写盘，调用方等得到结果。 */
    suspend fun setDeviceNickname(value: String) {
        _deviceNickname.value = value.trim().ifEmpty { "本机设备" }
        runCatching { settings?.setDeviceNickname(value) }
    }

    /**
     * 列举所有设备备份（只读；不写库、不自动合并）。
     *
     * 默认命中本会话内存缓存，避免每次打开「切换设备」面板都重复请求远端配额；
     * 传 `forceRefresh = true`（或点击面板右上角刷新按钮）时仅刷新该 [backend] 的远端数据。
     */
    suspend fun listCloudDevices(
        backend: SyncBackend = SyncBackend.WEBDAV,
        forceRefresh: Boolean = false
    ): SyncManager.DevicesResult {
        if (!forceRefresh) {
            cachedCloudDevices[backend]?.takeIf { it.error == null }?.let { return it }
        } else {
            cachedInspectedBackups.keys.removeAll { it.first == backend }
        }
        val manager = managerFor(backend) ?: return SyncManager.DevicesResult(
            devices = emptyList(),
            error = SyncResult.Err(SyncFailure.UNKNOWN, "同步模块未装配")
        )
        val result = manager.listDevices()
        if (result.error == null) {
            cachedCloudDevices[backend] = result
        } else if (backend == SyncBackend.GOOGLE_DRIVE) {
            _googleDriveConnected.value = syncCredentials?.hasGoogleDriveSession() == true
        }
        return result
    }

    /** 只读查看指定设备的备份摘要：只下载+解码，绝不调 restore；同会话内按后端+设备缓存避免重复下载。 */
    suspend fun inspectCloudDevice(
        backend: SyncBackend = SyncBackend.WEBDAV,
        deviceId: String,
        forceRefresh: Boolean = false
    ): SyncManager.DownloadedBackup {
        val cacheKey = backend to deviceId
        if (!forceRefresh) {
            cachedInspectedBackups[cacheKey]?.takeIf { it.error == null }?.let { return it }
        }
        val manager = managerFor(backend) ?: return SyncManager.DownloadedBackup(
            error = SyncResult.Err(SyncFailure.UNKNOWN, "同步模块未装配")
        )
        val result = manager.inspectDevice(deviceId)
        if (result.error == null) {
            cachedInspectedBackups[cacheKey] = result
        } else if (backend == SyncBackend.GOOGLE_DRIVE) {
            _googleDriveConnected.value = syncCredentials?.hasGoogleDriveSession() == true
        }
        return result
    }

    // ---- CR-21：切换设备 / 跨设备合并 ----

    suspend fun switchToDevice(
        deviceId: String,
        backend: SyncBackend = SyncBackend.WEBDAV
    ): String {
        val ops = deviceOperationsMap[backend] ?: return "切换设备功能未装配"
        return when (val result = ops.switchToDevice(deviceId)) {
            is DeviceOperations.SwitchResult.Ok -> {
                _currentDeviceId.value = result.deviceId
                val dateNote = onDeviceSwitched(result.deviceId)
                result.message + dateNote
            }
            is DeviceOperations.SwitchResult.Failed -> result.message
        }
    }

    suspend fun mergeDeviceIntoLocal(
        deviceId: String,
        backend: SyncBackend = SyncBackend.WEBDAV
    ): String {
        val ops = deviceOperationsMap[backend] ?: return "合并功能未装配"
        return when (val result = ops.mergeIntoLocal(deviceId)) {
            is DeviceOperations.MergeResult.Ok -> {
                onReloadAll()
                // 诚实提示：合并写的是**本机采集库**；当前若正看着别的设备，屏幕不会变
                val localId = runCatching { settings?.getOrCreateDeviceId() }.getOrNull()
                val viewingRemote = localId != null &&
                    _currentDeviceId.value.isNotEmpty() &&
                    _currentDeviceId.value != localId
                result.message + if (viewingRemote) {
                    "（当前显示的是另一台设备的数据；本机数据已更新）"
                } else {
                    ""
                }
            }
            is DeviceOperations.MergeResult.Skipped -> result.message
            is DeviceOperations.MergeResult.Failed -> result.message
        }
    }

    private suspend fun refreshSyncStatus(backend: SyncBackend) {
        val store = settings
        if (store != null) {
            when (backend) {
                SyncBackend.WEBDAV -> {
                    _syncLastAt.value = store.syncLastAt(SyncBackend.WEBDAV).first()
                    _syncLastOk.value = store.syncLastOk(SyncBackend.WEBDAV).first()
                    _syncLastMessage.value = store.syncLastMessage(SyncBackend.WEBDAV).first()
                }
                SyncBackend.GOOGLE_DRIVE -> {
                    _googleDriveLastAt.value = store.syncLastAt(SyncBackend.GOOGLE_DRIVE).first()
                    _googleDriveLastOk.value = store.syncLastOk(SyncBackend.GOOGLE_DRIVE).first()
                    _googleDriveLastMessage.value = store.syncLastMessage(SyncBackend.GOOGLE_DRIVE).first()
                }
            }
        }
        if (backend == SyncBackend.GOOGLE_DRIVE && syncCredentials != null) {
            _googleDriveConnected.value = syncCredentials.hasGoogleDriveSession()
        }
    }

    // ---- 批 8：备份与恢复 ----

    /** 生成 JSON 备份（支持全量或自定义日期范围）：（建议文件名, 全文）。 */
    suspend fun buildBackupJson(
        appVersion: String,
        range: DateSelection.Range? = null
    ): Pair<String, String>? {
        val repo = backups ?: return null
        return runCatching { repo.exportJson(appVersion, range = range) }.getOrNull()
    }

    /** v1.1.0：生成单文件 ZIP 打包的 CSV（含 overview.csv + 6 张明细表，支持日期范围）。 */
    suspend fun buildCsvZip(
        appVersion: String,
        range: DateSelection.Range? = null
    ): Pair<String, ByteArray>? {
        val repo = backups ?: return null
        return runCatching { repo.exportCsvZip(appVersion, range = range) }.getOrNull()
    }

    /**
     * CR-28 三层兼容：导出含多来源分量（`sources[]`）时的旧版本兼容警告；
     * 无分量时 null（无需提示）。
     */
    suspend fun backupCompatWarning(appVersion: String): String? {
        val repo = backups ?: return null
        return runCatching { repo.legacyCompatWarning(repo.buildFile(appVersion)) }.getOrNull()
    }

    /** 生成六张明细表的 CSV：（文件名, 内容）列表。 */
    suspend fun buildCsvFiles(appVersion: String): List<Pair<String, String>> {
        val repo = backups ?: return emptyList()
        return runCatching { repo.exportCsv(appVersion) }.getOrDefault(emptyList())
    }

    /** 批 9 / 14f 收口（P2-1）：本地恢复自动识别明文或加密备份，依次尝试 WebDAV 与 Google Drive 口令。 */
    suspend fun decodeBackup(text: String): BackupCodec.DecodeResult =
        withContext(Dispatchers.Default) {
            val rawBytes = text.toByteArray(Charsets.UTF_8)
            val candidates = listOfNotNull(
                backupPassphrase()?.takeIf { it.isNotEmpty() },
                syncCredentials?.googleDrivePassphrase?.takeIf { it.isNotEmpty() }
            ).distinct()
            val plainText = if (candidates.isEmpty()) {
                when (val dec = BackupCrypto.decrypt(rawBytes, null)) {
                    is BackupCrypto.DecryptResult.Plaintext -> text
                    is BackupCrypto.DecryptResult.Decrypted -> dec.bytes.decodeToString()
                    BackupCrypto.DecryptResult.MissingPassphrase ->
                        return@withContext BackupCodec.DecodeResult.Invalid(
                            "此备份已加密，请先在「云端同步」设置正确的加密口令后再恢复"
                        )
                    is BackupCrypto.DecryptResult.Failed ->
                        return@withContext BackupCodec.DecodeResult.Invalid(dec.reason)
                }
            } else {
                var resolved: String? = null
                var lastErr: String? = null
                for (pass in candidates) {
                    when (val dec = BackupCrypto.decrypt(rawBytes, pass)) {
                        is BackupCrypto.DecryptResult.Plaintext -> {
                            resolved = text
                            break
                        }
                        is BackupCrypto.DecryptResult.Decrypted -> {
                            resolved = dec.bytes.decodeToString()
                            break
                        }
                        BackupCrypto.DecryptResult.MissingPassphrase -> {
                            lastErr = "此备份已加密，请先在「云端同步」设置正确的加密口令后再恢复"
                        }
                        is BackupCrypto.DecryptResult.Failed -> {
                            lastErr = dec.reason
                        }
                    }
                }
                resolved ?: return@withContext BackupCodec.DecodeResult.Invalid(
                    lastErr ?: "解密失败：请核对云端加密口令"
                )
            }
            BackupCodec.decode(plainText)
        }

    /**
     * 执行恢复（单事务）。成功后重算四页——恢复的数据与当前界面必然不一致，
     * 不重算就会出现「提示导入 8 天，今日页还是空的」。
     */
    suspend fun restoreBackup(
        file: BackupFile,
        overwrite: Boolean,
        importSettings: Boolean
    ): BackupRepository.RestoreResult? {
        val repo = backups ?: return null
        val result = runCatching {
            repo.restore(
                file = file,
                strategy = if (overwrite) {
                    BackupRepository.Strategy.OVERWRITE
                } else {
                    BackupRepository.Strategy.MERGE
                },
                importSettings = importSettings
            )
        }.getOrNull() ?: return null
        onUpdateCoverage(pulls?.historyCoverage())
        onReloadAll()
        return result
    }
}
