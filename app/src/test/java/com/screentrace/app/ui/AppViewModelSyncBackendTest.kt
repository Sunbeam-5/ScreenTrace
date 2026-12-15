package com.screentrace.app.ui

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screentrace.app.contract.EmptyUsageRepository
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.prefs.DeviceInfo
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.sync.RemoteEntry
import com.screentrace.app.data.sync.RemoteFile
import com.screentrace.app.data.sync.SyncBackend
import com.screentrace.app.data.sync.SyncFailure
import com.screentrace.app.data.sync.SyncManager
import com.screentrace.app.data.sync.SyncPaths
import com.screentrace.app.data.sync.SyncProvider
import com.screentrace.app.data.sync.SyncResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class BackendStubProvider(
    override val id: String,
    private val connectionResult: SyncResult = SyncResult.Ok(),
    private val deviceIds: List<String> = emptyList()
) : SyncProvider {
    var testConnectionCalls = 0
    var listDevicesCalls = 0

    override suspend fun testConnection(): SyncResult {
        testConnectionCalls++
        return connectionResult
    }

    override suspend fun upload(path: String, bytes: ByteArray): SyncResult = SyncResult.Ok()

    override suspend fun download(path: String): SyncResult =
        SyncResult.Err(SyncFailure.NOT_FOUND, "404")

    override suspend fun list(): SyncResult = SyncResult.Ok(files = emptyList<RemoteFile>())

    override suspend fun listIn(path: String): SyncResult {
        if (path == "${SyncPaths.DEVICES_DIR}/") {
            listDevicesCalls++
            return SyncResult.Listed(deviceIds.map { RemoteEntry(it, 0L, isCollection = true) })
        }
        return SyncResult.Listed(emptyList())
    }

    override suspend fun delete(path: String): SyncResult = SyncResult.Ok()

    override suspend fun disconnect() = Unit
}

/** Phase 1B / P1-1：验证多云后端路由与缓存隔离（含变异锚点 M_TD5_1 ~ M_TD5_3）。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppViewModelSyncBackendTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: ScreenTraceDatabase
    private lateinit var prefsFile: File
    private lateinit var store: SettingsStore
    private lateinit var backups: BackupRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ScreenTraceDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        prefsFile = File(context.cacheDir, "vm-sync-backend-${System.nanoTime()}.preferences_pb")
        val prefs = PreferenceDataStoreFactory.create { prefsFile }
        store = SettingsStore(prefs, "测试机型")
        runBlocking { store.getOrCreateDeviceId() }
        backups = BackupRepository(
            db = db,
            settings = store,
            device = { DeviceInfo("local-id", "本机", "LocalModel") },
            sourceDeviceId = { "local-id" }
        )
    }

    @After
    fun tearDown() {
        db.close()
        prefsFile.delete()
        Dispatchers.resetMain()
    }

    private fun newManager(provider: SyncProvider): SyncManager = SyncManager(
        provider = provider,
        backups = backups,
        settings = store,
        device = { DeviceInfo("local-id", "本机", "LocalModel") }
    )

    @Test
    fun `M_TD5_1_testCloudConnection按后端类型隔离路由到对应SyncManager`() = runTest(dispatcher) {
        val webdavProvider = BackendStubProvider(
            id = "webdav",
            connectionResult = SyncResult.Ok()
        )
        val driveProvider = BackendStubProvider(
            id = "google_drive",
            connectionResult = SyncResult.Err(SyncFailure.AUTH, "drive-auth-failed")
        )
        val vm = AppViewModel(
            repository = EmptyUsageRepository(),
            syncManagers = mapOf(
                SyncBackend.WEBDAV to newManager(webdavProvider),
                SyncBackend.GOOGLE_DRIVE to newManager(driveProvider)
            )
        )
        advanceUntilIdle()

        val webdavRes = vm.testCloudConnection(SyncBackend.WEBDAV)
        val driveRes = vm.testCloudConnection(SyncBackend.GOOGLE_DRIVE)

        assertTrue(webdavRes is SyncResult.Ok)
        assertTrue(driveRes is SyncResult.Err && driveRes.kind == SyncFailure.AUTH)
        assertEquals(1, webdavProvider.testConnectionCalls)
        assertEquals(1, driveProvider.testConnectionCalls)
    }

    @Test
    fun `M_TD5_2_listCloudDevices按后端隔离缓存且forceRefresh互不清除`() = runTest(dispatcher) {
        val webdavProvider = BackendStubProvider(id = "webdav", deviceIds = listOf("dev-webdav"))
        val driveProvider = BackendStubProvider(id = "google_drive", deviceIds = listOf("dev-drive"))
        val vm = AppViewModel(
            repository = EmptyUsageRepository(),
            syncManagers = mapOf(
                SyncBackend.WEBDAV to newManager(webdavProvider),
                SyncBackend.GOOGLE_DRIVE to newManager(driveProvider)
            )
        )
        advanceUntilIdle()

        val wd1 = vm.listCloudDevices(SyncBackend.WEBDAV)
        val gd1 = vm.listCloudDevices(SyncBackend.GOOGLE_DRIVE)
        assertTrue(wd1.devices.any { it.deviceId == "dev-webdav" })
        assertTrue(wd1.devices.none { it.deviceId == "dev-drive" })
        assertTrue(gd1.devices.any { it.deviceId == "dev-drive" })
        assertTrue(gd1.devices.none { it.deviceId == "dev-webdav" })

        // 对 Google Drive 强制刷新，不应导致 WebDAV 重新请求远端
        vm.listCloudDevices(SyncBackend.GOOGLE_DRIVE, forceRefresh = true)
        vm.listCloudDevices(SyncBackend.WEBDAV, forceRefresh = false)
        assertEquals(1, webdavProvider.listDevicesCalls)
        assertEquals(2, driveProvider.listDevicesCalls)
    }

    @Test
    fun `M_TD5_3_单后端缺失时返回UNKNOWN错误且不影响已装配后端`() = runTest(dispatcher) {
        val webdavProvider = BackendStubProvider(id = "webdav")
        val vm = AppViewModel(
            repository = EmptyUsageRepository(),
            sync = newManager(webdavProvider)
        )
        advanceUntilIdle()

        val driveRes = vm.testCloudConnection(SyncBackend.GOOGLE_DRIVE)
        val webdavRes = vm.testCloudConnection(SyncBackend.WEBDAV)

        assertTrue(driveRes is SyncResult.Err && driveRes.kind == SyncFailure.UNKNOWN)
        assertTrue(webdavRes is SyncResult.Ok)
        assertEquals(1, webdavProvider.testConnectionCalls)
    }
}
