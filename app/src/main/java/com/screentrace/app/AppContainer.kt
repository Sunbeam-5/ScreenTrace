package com.screentrace.app

import android.content.Context
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.data.AppLabelResolver
import com.screentrace.app.data.IngestPipeline
import com.screentrace.app.data.RoomUsageRepository
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.db.DeviceDatabases
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.prefs.DeviceIds
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.pull.PullCoordinator
import com.screentrace.app.data.pull.ShizukuUsageProvider
import com.screentrace.app.data.pull.UsageStatsUsageProvider
import com.screentrace.app.data.pull.asPullResult
import com.screentrace.app.data.sync.DeviceOperations
import com.screentrace.app.data.sync.SyncResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 手工依赖容器（§6 依赖白名单不含 Hilt/Dagger，一个 Application 级单例足够）。
 *
 * 批 6b 的接线点：`repository` 从 `EmptyUsageRepository` 换成 [RoomUsageRepository]，
 * 页面不用改一行（UI 只依赖 `contract/UsageRepository`）。
 *
 * CR-21 ③：仓库层多了一根「**当前库**」指针——本机采集库与各远端设备副本库物理隔离，
 * 读哪台设备的数据由 [currentDb] 决定；切换设备时改指针 + 重新加载四页。
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val settings = SettingsStore(appContext)

    /** CR-21 ③：每台设备一个独立 Room 库（本机采集库 + 远端设备副本库）。 */
    val databases = DeviceDatabases(appContext)

    /** 本机采集库：UsageStats 拉取**只写它**。 */
    val db: ScreenTraceDatabase get() = databases.local

    /** 本机 deviceId（首启生成，DataStore 持久化）。 */
    @Volatile
    var localDeviceId: String = ""
        private set

    /** 当前正在查看哪台设备；空串 = 本机。 */
    @Volatile
    var currentDeviceId: String = ""
        private set

    /** §5.4 批 E：自定义壁纸（私有 no_backup 目录，不进 Room / 备份 JSON）。 */
    val wallpaperStore = com.screentrace.app.data.wallpaper.WallpaperStore(appContext)

    /**
     * §3-8 展示名：PackageManager 标签优先。同一个实例同时给入库管道与仓库读取层用，
     * 缓存共享——入库时算过的包，读取时不用再查一次 PackageManager。
     */
    private val labels = AppLabelResolver(appContext.packageManager)

    /** Phase 2（P1-3）：冷启动维护作用域与数据库写锁，与 PullCoordinator 共享，防止写库竞态。 */
    private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dbWriteMutex = Mutex()

    internal suspend fun <T> withDbWriteLock(block: suspend () -> T): T =
        dbWriteMutex.withLock { block() }

    /** 入库时写库（之后列表/搜索/详情都用真实名字）。CR-28：写行携带本机来源 ID。 */
    val pipeline = IngestPipeline(db, localDeviceId = { settings.getOrCreateDeviceId() }, labelOf = labels)

    /**
     * 通道优先级＝降级顺序（§2.1）：Shizuku 能拿事件流；拿不到（未装/未授权/临时故障）
     * 才退到 UsageStatsManager，且降级通道只提供应用级与时段数据。
     */
    val pullCoordinator = PullCoordinator(
        db = db,
        pipeline = pipeline,
        providers = listOf(
            ShizukuUsageProvider(context = appContext),
            UsageStatsUsageProvider(appContext)
        ),
        // 批 8b-2 自动同步生产接线（§5.10/§7-15）：任何拉取成功（下拉 / 手动重试 /
        // 打开节流拉取 / 每日 Worker）都走这一个钩子，按频率窗口排一次自动上传。
        // 钩子失败被 PullCoordinator.runCatching 吞掉，不影响拉取结果。
        onSuccess = { outcome ->
            com.screentrace.app.data.sync.AutoSyncScheduler.onPullSuccess(
                context = appContext,
                syncManagers = syncManagers,
                settings = settings
            )
            com.screentrace.app.widget.ScreenTraceWidgetUpdater.refreshAll(appContext)
            com.screentrace.app.data.reminder.ShizukuDisconnectAlertNotifier.onPullSuccess(
                context = appContext,
                settings = settings,
                channel = outcome.channel
            )
        },
        dbWriteMutex = dbWriteMutex
    )

    /** Phase 2（P1-3）：冷启动异步错峰维护（来源归档 + 超 24h 脏行清洗，带互斥门闩与变更信号）。 */
    val startupMaintenance = com.screentrace.app.data.StartupMaintenance(
        db = db,
        localDeviceIdProvider = { localDeviceId.ifEmpty { settings.getOrCreateDeviceId() } },
        legacyDatesProvider = {
            db.deviceMergeLedgerDao().allDates().toSet() +
                settings.mergeLedger.first().values.flatten()
        },
        snapshotDir = java.io.File(appContext.filesDir, "rebuild_snapshots"),
        dbWriteMutex = dbWriteMutex
    )

    /** 批 8：本地备份导出 / 恢复（JSON、CSV）；批 C：导出顶层带本机 `device`。 */
    val backup: BackupRepository = BackupRepository(
        db = databases.local,
        settings = settings,
        device = { settings.currentDevice() },
        // CR-28：本机库的恢复/合并行归属本机来源
        sourceDeviceId = { settings.getOrCreateDeviceId() }
    )

    /** 批 8b：云同步机密凭据（EncryptedSharedPreferences，§5.10 禁明文）。
     *  lazy：不碰云同步的测试路径不触发 AndroidKeyStore（Robolectric 无此 provider）。 */
    val syncCredentials by lazy { com.screentrace.app.data.sync.SyncCredentials(appContext) }

    /** 批 14b：AI 接口密钥（EncryptedSharedPreferences）与 OpenAI 兼容适配器（按需懒加载）。 */
    val aiCredentials: com.screentrace.app.data.ai.AiKeyStore by lazy {
        com.screentrace.app.data.ai.AiCredentials(appContext)
    }

    val aiProvider: com.screentrace.app.data.ai.AiProvider by lazy {
        com.screentrace.app.data.ai.OpenAiCompatibleAiProvider()
    }

    val aiSummaryStore: com.screentrace.app.data.ai.AiSummaryStore by lazy {
        com.screentrace.app.data.ai.FileAiSummaryStore(
            java.io.File(appContext.filesDir, "ai_summaries.json")
        )
    }

    /** 批 8b：云同步编排（WebDAV 首个 provider）。 */
    val syncManager by lazy {
        val provider = com.screentrace.app.data.sync.WebDavProvider(config = {
            com.screentrace.app.data.sync.WebDavConfig(
                baseUrl = settings.webdavUrl.first(),
                username = settings.webdavUsername.first(),
                password = syncCredentials.webdavPassword ?: "",
                remoteDir = settings.webdavRemoteDir.first()
            )
        })
        com.screentrace.app.data.sync.SyncManager(
            provider = provider,
            backups = backup,
            settings = settings,
            device = { settings.currentDevice() },
            encryptionPassphrase = { syncCredentials.encryptionPassphrase },
            backend = com.screentrace.app.data.sync.SyncBackend.WEBDAV
        )
    }

    /** 批 8b-2：Google Drive OAuth PKCE 令牌管理器（独立于 WebDAV）。 */
    val googleDriveTokenManager by lazy {
        com.screentrace.app.data.sync.GoogleDriveTokenManager(
            credentials = syncCredentials,
            clientIdProvider = {
                settings.googleDriveClientId.first()
                    .ifBlank { BuildConfig.GOOGLE_DRIVE_CLIENT_ID }
            }
        )
    }

    /** 批 8b-2：Google Drive appDataFolder 云同步编排（独立口令与状态域）。 */
    val googleDriveSyncManager by lazy {
        val provider = com.screentrace.app.data.sync.GoogleDriveProvider(
            tokenManager = googleDriveTokenManager,
            onAccountEmailResolved = { email -> settings.setGoogleDriveAccountEmail(email) }
        )
        com.screentrace.app.data.sync.SyncManager(
            provider = provider,
            backups = backup,
            settings = settings,
            device = { settings.currentDevice() },
            encryptionPassphrase = { syncCredentials.googleDrivePassphrase },
            backend = com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE
        )
    }

    /** Phase 1B / Phase 4：按后端类型隔离的云同步路由表（WebDAV 与 Google Drive 互不耦合）。 */
    val syncManagers: Map<com.screentrace.app.data.sync.SyncBackend, com.screentrace.app.data.sync.SyncManager> by lazy {
        mapOf(
            com.screentrace.app.data.sync.SyncBackend.WEBDAV to syncManager,
            com.screentrace.app.data.sync.SyncBackend.GOOGLE_DRIVE to googleDriveSyncManager
        )
    }

    fun syncManagerFor(
        backend: com.screentrace.app.data.sync.SyncBackend
    ): com.screentrace.app.data.sync.SyncManager? = syncManagers[backend]

    /**
     * Phase 4 / CR-21 ②③：按同步后端隔离的设备切换与跨设备合并编排映射。
     */
    val deviceOperationsMap: Map<com.screentrace.app.data.sync.SyncBackend, DeviceOperations> by lazy {
        syncManagers.mapValues { (_, manager) -> buildDeviceOperations(manager) }
    }

    /** 兼容入口：默认指向 WebDAV 后端的设备编排。 */
    val deviceOperations: DeviceOperations by lazy {
        deviceOperationsMap.getValue(com.screentrace.app.data.sync.SyncBackend.WEBDAV)
    }

    private fun buildDeviceOperations(
        manager: com.screentrace.app.data.sync.SyncManager
    ): DeviceOperations = DeviceOperations(
        sync = manager,
        localBackups = backup,
        deviceBackups = { id ->
            BackupRepository(
                db = databases.forDevice(id),
                settings = settings,
                device = { settings.currentDevice() },
                // CR-28：副本库的行归属该副本所属设备（不是本机）
                sourceDeviceId = { id }
            )
        },
        copyHasData = { id -> copyHasData(id) },
        settings = settings,
        onSwitch = { id -> setCurrentDevice(id) },
        uploadAfterMerge = { manager.uploadManual(appVersion = "app") is SyncResult.Ok }
    )

    val repository: UsageRepository = RoomUsageRepository(
        // CR-21 ③：按「当前库」逐次解析——切换设备后读到的是那台设备自己的库
        dbProvider = { currentDb() },
        settings = settings,
        // 设置页「立即拉取」（批 7 接 UI）：走同一条协调器，不另建通道
        pull = { pullCoordinator.pull().asPullResult() },
        // 读取层兜底：只在库里没存到名字时才真正去查
        labelResolver = labels,
        // D-07 Review 修复（P1-1）：按当前库归属设备隔离 pull_log.latestOkPulledAtForDevice
        ownerDeviceId = { currentOwnerDeviceId() }
    )

    init {
        // 指针落 DataStore：进程重启后仍停在上次查看的那台设备。
        // 读盘是异步的，期间一律按「本机」处理——先显示本机数据比空库更诚实。
        maintenanceScope.launch {
            runCatching { settings.getOrCreateDeviceId() }.getOrNull()?.let { localDeviceId = it }
            val saved = runCatching { settings.currentDeviceId.first() }.getOrDefault("")
            if (saved.isNotEmpty()) currentDeviceId = saved
            // Phase 2（P1-3）：错峰调度冷启动维护，与 PullCoordinator 串行互斥并在实际写库后通知 UI 重载。
            startupMaintenance.schedule(maintenanceScope)
        }
    }

    /** 当前库归属设备 ID：本机库归属 localDeviceId，副本库归属该远端设备 ID。 */
    fun currentOwnerDeviceId(): String {
        val current = currentDeviceId
        if (current.isEmpty()) return localDeviceId
        val local = localDeviceId
        if (local.isEmpty()) return ""
        if (DeviceIds.safe(current) == DeviceIds.safe(local)) return local
        return current
    }

    /** 当前库：本机采集库，或当前查看的那台远端设备的副本库。 */
    fun currentDb(): ScreenTraceDatabase {
        val current = currentDeviceId
        if (current.isEmpty()) return databases.local
        val local = localDeviceId
        // 本机 ID 还没读到时宁可显示本机，也不要凭空开一个副本库（那会让页面显示错的库）
        if (local.isEmpty()) return databases.local
        if (DeviceIds.safe(current) == DeviceIds.safe(local)) return databases.local
        return databases.forDevice(current)
    }

    /**
     * 切到某台设备：改内存指针 + 落 DataStore。
     *
     * 切回本机时指针存**空串**（「空 = 本机」），避免以后本机 ID 变了还停在自己身上。
     */
    suspend fun setCurrentDevice(deviceId: String) {
        val local = runCatching { settings.getOrCreateDeviceId() }.getOrDefault(localDeviceId)
        if (local.isNotEmpty()) localDeviceId = local
        val isLocal = local.isNotEmpty() && DeviceIds.safe(deviceId) == DeviceIds.safe(local)
        currentDeviceId = if (isLocal) "" else deviceId
        runCatching { settings.setCurrentDeviceId(currentDeviceId) }
    }

    /** 某台设备的本地副本库里是否已经有数据（决定切换时要不要联网下载）。 */
    private suspend fun copyHasData(deviceId: String): Boolean {
        val copy = databases.forDevice(deviceId)
        return copy.daySummaryDao().count() > 0 ||
            copy.appUsageDao().count() > 0 ||
            copy.hourUsageDao().count() > 0
    }
}
