package com.screentrace.app.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.data.backup.BackupCodec
import com.screentrace.app.data.backup.BackupDevice
import com.screentrace.app.data.backup.BackupFile
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.backup.DaySummaryDto
import com.screentrace.app.data.db.DaySummaryEntity
import com.screentrace.app.data.db.DeviceMergeLedgerEntity
import com.screentrace.app.data.db.ScreenSessionEntity
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.db.SourceIds
import com.screentrace.app.data.parse.DayMetrics
import com.screentrace.app.data.parse.ParseResult
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.pull.LoadedUsage
import com.screentrace.app.data.pull.ProviderStatus
import com.screentrace.app.data.pull.PullChannel
import com.screentrace.app.data.pull.PullCoordinator
import com.screentrace.app.data.pull.PullOutcome
import com.screentrace.app.data.pull.UsageProvider
import com.screentrace.app.data.sync.DeviceOperations
import com.screentrace.app.data.sync.SyncManager
import com.screentrace.app.data.sync.SyncProvider
import com.screentrace.app.data.sync.SyncResult
import com.screentrace.app.ui.AppViewModel
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 2（P1-3 / P2-3）行为与并发门闩单测。
 *
 * 覆盖：
 * - M_P2_1：干净库冷启动快速短路，零写入、不建快照目录、不发变更信号；
 * - M_P2_2：未归档 + 超 24h 脏行清理完成后发射变更信号，触发 AppViewModel 重载；
 * - M_P2_3：StartupMaintenance 与 PullCoordinator 共享 dbWriteMutex 串行写库，不误判 AlreadyRunning；
 * - M_P2_4：BackupRestorer.mergeAccumulate 幂等前置归档与失败事务全回滚；
 * - M_P2_5：AppViewModel.handleDeviceSwitched 使用注入的 todayProvider()（Phase 1B P2-3 修复）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StartupMaintenanceTest {

    private lateinit var context: Context
    private lateinit var db: ScreenTraceDatabase
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ScreenTraceDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        tempDir = File(context.cacheDir, "startup-maint-test-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `M_P2_1_干净库快速短路不写rebuild_log也不自增mutationVersion`() = runBlocking {
        val snapDir = File(tempDir, "clean_snaps")
        // 仅插入一条已归档且 <= 1440 的正常数据
        db.daySummaryDao().insert(
            DaySummaryEntity("2026-12-01", 120, 100, 5, 10, 30, 1_700_000_000_000L, sourceDeviceId = "dev-local")
        )
        val maint = StartupMaintenance(
            db = db,
            localDeviceIdProvider = { "dev-local" },
            legacyDatesProvider = { emptySet() },
            snapshotDir = snapDir,
            initialDelayMs = 0L
        )

        val res = maint.runOnce()
        assertEquals(StartupMaintenance.Result(0, 0), res)
        assertFalse(res.mutated)
        assertEquals(0L, maint.mutationVersion.value)
        assertEquals(0, db.rebuildLogDao().count())
        assertFalse("干净库不得创建快照目录", snapDir.exists())
        // 再次调用单飞幂等
        assertEquals(res, maint.runOnce())
    }

    @Test
    fun `M_P2_2_脏库归档与超24h清洗完成后通知AppViewModel重载`() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val vmStore = ViewModelStore()
        try {
            runTest(dispatcher) {
                val today = LocalDate.of(2026, 12, 10)
                val dateStr = today.toString()
                val zone = ZoneId.systemDefault()
                val startMs = today.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
                val endMs = startMs + 120L * 60_000L

                // 写入一条未归档（""）且超 24h（2000 分钟）的脏行 + 真实 120 分钟会话证据
                db.daySummaryDao().insert(
                    DaySummaryEntity(dateStr, 2000, 1900, 0, 10, 60, 1_700_000_000_000L, sourceDeviceId = SourceIds.UNARCHIVED)
                )
                db.screenSessionDao().insert(
                    listOf(ScreenSessionEntity(startMs, endMs, ScreenSessionEntity.KIND_SCREEN, SourceIds.UNARCHIVED))
                )

                val repo = RoomUsageRepository(dbProvider = { db }, settings = null)
                val maint = StartupMaintenance(
                    db = db,
                    localDeviceIdProvider = { "dev-local" },
                    legacyDatesProvider = { emptySet() },
                    snapshotDir = File(tempDir, "dirty_snaps"),
                    zone = zone,
                    initialDelayMs = 0L
                )

                val vm = ViewModelProvider(
                    object : ViewModelStoreOwner {
                        override val viewModelStore: ViewModelStore = vmStore
                    },
                    object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(
                            repository = repo,
                            settings = null,
                            todayProvider = { today },
                            startupMaintenance = maint
                        ) as T
                    }
                )[AppViewModel::class.java]
                advanceUntilIdle()
                assertEquals(1900, vm.todayState.value.data?.summary?.totalScreenUnlockMin)

                val result = maint.runOnce()
                assertTrue("应有未归档行被归档", result.archivedRows > 0)
                assertEquals(1, result.rebuiltDays)
                assertTrue(result.mutated)
                assertEquals(1L, maint.mutationVersion.value)

                advanceUntilIdle()
                assertEquals(
                    "维护实际写库后 AppViewModel 必须自动重载到清洗后的 120 分钟",
                    120,
                    vm.todayState.value.data?.summary?.totalScreenUnlockMin
                )
            }
        } finally {
            vmStore.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `M_P2_3_StartupMaintenance与PullCoordinator共享dbWriteMutex严格串行不误报AlreadyRunning`() = runBlocking {
        val sharedMutex = Mutex()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.of(2026, 12, 11)

        // 构造一条未归档行触发 StartupMaintenance 进入 dbWriteMutex 临界区
        db.daySummaryDao().insert(
            DaySummaryEntity("2026-12-10", 60, 50, 2, 4, 20, 1_700_000_000_000L, sourceDeviceId = SourceIds.UNARCHIVED)
        )

        val maintEntered = CompletableDeferred<Unit>()
        val allowMaintFinish = CompletableDeferred<Unit>()
        val timeline = mutableListOf<String>()

        val maint = StartupMaintenance(
            db = db,
            localDeviceIdProvider = { "dev-local" },
            legacyDatesProvider = {
                timeline += "maint_enter"
                maintEntered.complete(Unit)
                allowMaintFinish.await()
                timeline += "maint_exit"
                emptySet()
            },
            snapshotDir = File(tempDir, "mutex_snaps"),
            dbWriteMutex = sharedMutex,
            zone = zone,
            initialDelayMs = 0L
        )

        var providerLoaded = false
        val fakeProvider = object : UsageProvider {
            override val channel: PullChannel = PullChannel.SHIZUKU
            override suspend fun status(): ProviderStatus = ProviderStatus.AVAILABLE
            override suspend fun load(): LoadedUsage {
                providerLoaded = true
                return LoadedUsage.Parsed(
                    result = ParseResult(
                        days = mapOf(today to DayMetrics(45, 40, 3, 5, 15)),
                        hourMinutes = emptyMap(),
                        appUsage = emptyList(),
                        unlockEvents = emptyList(),
                        notificationEvents = emptyList()
                    ),
                    capturedAtMs = 1_702_252_800_000L
                )
            }
        }
        val coordinator = PullCoordinator(
            db = db,
            pipeline = IngestPipeline(db, localDeviceId = { "dev-local" }, zone = zone),
            providers = listOf(fakeProvider),
            zone = zone,
            dbWriteMutex = sharedMutex
        )

        val maintJob = async(Dispatchers.Default) { maint.runOnce() }
        maintEntered.await()

        val pullJob = async(Dispatchers.Default) { coordinator.pull() }
        // 给 pull 足够时间走完 provider.load() 并排队等待 sharedMutex
        val waitDeadline = System.currentTimeMillis() + 2_000L
        while (!providerLoaded && System.currentTimeMillis() < waitDeadline) {
            kotlinx.coroutines.delay(10L)
        }
        assertTrue("provider.load() 不应被 dbWriteMutex 阻塞", providerLoaded)
        assertFalse("维护释放锁前，pull 不得完成入库", pullJob.isCompleted)

        allowMaintFinish.complete(Unit)
        val maintResult = maintJob.await()
        val pullOutcome = pullJob.await()

        assertTrue(maintResult.archivedRows >= 1)
        assertTrue("共享锁串行等待后应成功入库而非返回 AlreadyRunning: $pullOutcome", pullOutcome is PullOutcome.Success)
        assertEquals(listOf("maint_enter", "maint_exit"), timeline)
        assertEquals("dev-local", db.daySummaryDao().getAll().first { it.date == "2026-12-10" }.sourceDeviceId)
        assertEquals(45, db.daySummaryDao().get(today.toString(), "dev-local")?.screenMin)
    }

    @Test
    fun `M_P2_4_mergeAccumulate前置幂等归档且写库中途失败时整笔回滚`() = runBlocking {
        // 准备两条未归档旧行：dLegacy 在合并账本内，dPure 为纯本机日
        val dLegacy = "2026-11-10"
        val dPure = "2026-11-11"
        val dRemote = "2026-11-12"
        db.deviceMergeLedgerDao().insert(listOf(DeviceMergeLedgerEntity("dev-old", dLegacy)))
        db.daySummaryDao().insert(
            DaySummaryEntity(dLegacy, 100, 90, 5, 10, 30, 1L, sourceDeviceId = SourceIds.UNARCHIVED)
        )
        db.daySummaryDao().insert(
            DaySummaryEntity(dPure, 80, 70, 4, 8, 25, 2L, sourceDeviceId = SourceIds.UNARCHIVED)
        )

        val repo = BackupRepository(db, sourceDeviceId = { "dev-local" })
        val remoteBackup = BackupFile(
            schemaVersion = BackupCodec.SCHEMA_VERSION,
            exportedAt = "2026-11-13 10:00",
            appVersion = "1.2.0",
            device = BackupDevice("dev-remote", "远端机", "Pixel"),
            daySummary = listOf(DaySummaryDto(dRemote, 60, 50, 3, 6, 20, 3L))
        )

        // ① 正常路径：前置归档先落库，随后并入远端设备数据
        repo.mergeAccumulate(remoteBackup, allowedDates = setOf(dRemote), ledgerDeviceId = "dev-remote")
        assertEquals(SourceIds.LEGACY, db.daySummaryDao().getAll().first { it.date == dLegacy }.sourceDeviceId)
        assertEquals("dev-local", db.daySummaryDao().getAll().first { it.date == dPure }.sourceDeviceId)
        assertEquals(60, db.daySummaryDao().get(dRemote, "dev-remote")?.screenMin)

        // ② 回滚路径：再放一条未归档行 + 注入 write ledger 失败触发器，确认前置归档与远端写入一并回滚
        val dUnarchived2 = "2026-11-14"
        val dRemote2 = "2026-11-15"
        db.daySummaryDao().insert(
            DaySummaryEntity(dUnarchived2, 50, 40, 2, 4, 15, 4L, sourceDeviceId = SourceIds.UNARCHIVED)
        )
        db.openHelper.writableDatabase.execSQL(
            """
            CREATE TEMP TRIGGER fail_merge_ledger
            BEFORE INSERT ON device_merge_ledger
            BEGIN
                SELECT RAISE(ABORT, 'injected ledger failure');
            END;
            """.trimIndent()
        )
        var thrown: Throwable? = null
        try {
            repo.mergeAccumulate(
                remoteBackup.copy(daySummary = listOf(DaySummaryDto(dRemote2, 99, 80, 4, 7, 25, 5L))),
                allowedDates = setOf(dRemote2),
                ledgerDeviceId = "dev-remote"
            )
        } catch (t: Throwable) {
            thrown = t
        } finally {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_merge_ledger")
        }
        assertNotNull(thrown)
        assertEquals(SourceIds.UNARCHIVED, db.daySummaryDao().getAll().first { it.date == dUnarchived2 }.sourceDeviceId)
        assertEquals(null, db.daySummaryDao().get(dRemote2, "dev-remote"))
    }

    @Test
    fun `M_P2_5_handleDeviceSwitched使用注入的todayProvider而非LocalDate_now`() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val vmStore = ViewModelStore()
        try {
            runTest(dispatcher) {
                val fixedToday = LocalDate.of(2026, 1, 15)
                val prefsFile = File(tempDir, "m_p2_5.preferences_pb")
                val prefs = PreferenceDataStoreFactory.create { prefsFile }
                val store = SettingsStore(prefs, "RedmiTest")
                val localId = store.getOrCreateDeviceId()

                val noopProvider = object : SyncProvider {
                    override val id: String = "noop"
                    override suspend fun testConnection(): SyncResult = SyncResult.Ok()
                    override suspend fun upload(path: String, bytes: ByteArray): SyncResult = SyncResult.Ok()
                    override suspend fun download(path: String): SyncResult = SyncResult.Ok(content = ByteArray(0))
                    override suspend fun list(): SyncResult = SyncResult.Ok(files = emptyList())
                    override suspend fun delete(path: String): SyncResult = SyncResult.Ok()
                    override suspend fun disconnect() {}
                }
                val sync = SyncManager(
                    provider = noopProvider,
                    backups = BackupRepository(db, store, sourceDeviceId = { localId }),
                    settings = store,
                    device = { store.currentDevice() }
                )
                var currentDev = "remote-dev"
                val ops = DeviceOperations(
                    sync = sync,
                    localBackups = BackupRepository(db, store, sourceDeviceId = { localId }),
                    deviceBackups = { id -> BackupRepository(db, store, sourceDeviceId = { id }) },
                    copyHasData = { false },
                    settings = store,
                    onSwitch = { id -> currentDev = id },
                    uploadAfterMerge = { false }
                )

                db.daySummaryDao().insert(
                    DaySummaryEntity("2026-01-10", 60, 50, 2, 4, 20, 1L, sourceDeviceId = localId)
                )
                val repo = RoomUsageRepository(dbProvider = { db }, settings = store)
                val vm = ViewModelProvider(
                    object : ViewModelStoreOwner {
                        override val viewModelStore: ViewModelStore = vmStore
                    },
                    object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(
                            repository = repo,
                            settings = store,
                            sync = sync,
                            deviceOperations = ops,
                            todayProvider = { fixedToday }
                        ) as T
                    }
                )[AppViewModel::class.java]
                advanceUntilIdle()
                vm.applySelection(DateSelection.lastDays(7, fixedToday))
                advanceUntilIdle()
                assertTrue(vm.todaySelection.value is DateSelection.Range)

                vm.switchToDevice(localId)
                advanceUntilIdle()

                assertEquals(localId, currentDev)
                assertEquals(DateSelection.today(fixedToday), vm.todaySelection.value)
                assertEquals(DateSelection.lastDays(7, fixedToday), vm.statsSelection.value)
            }
        } finally {
            vmStore.clear()
            Dispatchers.resetMain()
        }
    }
}
