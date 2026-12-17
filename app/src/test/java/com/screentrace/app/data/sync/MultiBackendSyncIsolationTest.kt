package com.screentrace.app.data.sync

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screentrace.app.contract.EmptyUsageRepository
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.prefs.DeviceInfo
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.prefs.SyncFrequency
import com.screentrace.app.ui.AppViewModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 4 + Phase 1B 遗留收口：验证 WebDAV 与 Google Drive 在 SettingsStore、
 * SyncManager、AutoSyncScheduler、DeviceOperations 与 AppViewModel 五层的彻底隔离。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MultiBackendSyncIsolationTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: ScreenTraceDatabase
    private lateinit var prefsFile: File
    private lateinit var settings: SettingsStore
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
        prefsFile = File(context.cacheDir, "multi-backend-${System.nanoTime()}.preferences_pb")
        settings = SettingsStore(PreferenceDataStoreFactory.create { prefsFile }, "测试机")
        runBlocking { settings.getOrCreateDeviceId() }
        backups = BackupRepository(
            db = db,
            settings = settings,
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

    private fun stubProvider(
        id: String,
        testResult: SyncResult = SyncResult.Ok()
    ): SyncProvider = object : SyncProvider {
        override val id: String = id
        override suspend fun testConnection(): SyncResult = testResult
        override suspend fun upload(path: String, bytes: ByteArray): SyncResult = SyncResult.Ok()
        override suspend fun download(path: String): SyncResult =
            SyncResult.Err(SyncFailure.NOT_FOUND, "404")
        override suspend fun list(): SyncResult = SyncResult.Ok()
        override suspend fun listIn(path: String): SyncResult = SyncResult.Listed(emptyList())
        override suspend fun delete(path: String): SyncResult = SyncResult.Ok()
        override suspend fun disconnect() = Unit
    }

    @Test
    fun `SettingsStore与SyncManager按后端隔离频率仅WiFi与上次同步结果`() = runBlocking {
        settings.setSyncFrequency(SyncBackend.WEBDAV, SyncFrequency.EVERY_1_DAY)
        settings.setSyncWifiOnly(SyncBackend.WEBDAV, false)
        settings.setSyncFrequency(SyncBackend.GOOGLE_DRIVE, SyncFrequency.EVERY_PULL)
        settings.setSyncWifiOnly(SyncBackend.GOOGLE_DRIVE, true)

        val webdavManager = SyncManager(
            provider = stubProvider("webdav", SyncResult.Ok()),
            backups = backups,
            settings = settings,
            backend = SyncBackend.WEBDAV
        )
        val driveManager = SyncManager(
            provider = stubProvider("google_drive", SyncResult.Err(SyncFailure.AUTH, "401")),
            backups = backups,
            settings = settings,
            backend = SyncBackend.GOOGLE_DRIVE
        )

        webdavManager.testConnection()
        driveManager.testConnection()

        assertEquals(SyncFrequency.EVERY_1_DAY, settings.syncFrequency(SyncBackend.WEBDAV).first())
        assertEquals(SyncFrequency.EVERY_PULL, settings.syncFrequency(SyncBackend.GOOGLE_DRIVE).first())
        assertFalse(settings.syncWifiOnly(SyncBackend.WEBDAV).first())
        assertTrue(settings.syncWifiOnly(SyncBackend.GOOGLE_DRIVE).first())

        assertEquals(true, settings.syncLastOk(SyncBackend.WEBDAV).first())
        assertEquals(false, settings.syncLastOk(SyncBackend.GOOGLE_DRIVE).first())
        assertEquals("成功", settings.syncLastMessage(SyncBackend.WEBDAV).first())
        assertTrue(settings.syncLastMessage(SyncBackend.GOOGLE_DRIVE).first().contains("鉴权失败"))
    }

    @Test
    fun `AutoSyncScheduler按后端独立判定与调度互不阻塞`() = runBlocking {
        settings.setSyncFrequency(SyncBackend.WEBDAV, SyncFrequency.OFF)
        settings.setSyncFrequency(SyncBackend.GOOGLE_DRIVE, SyncFrequency.EVERY_PULL)
        settings.setSyncWifiOnly(SyncBackend.GOOGLE_DRIVE, false)

        val webdavManager = SyncManager(
            provider = stubProvider("webdav"),
            backups = backups,
            settings = settings,
            backend = SyncBackend.WEBDAV
        )
        val driveManager = SyncManager(
            provider = stubProvider("google_drive"),
            backups = backups,
            settings = settings,
            backend = SyncBackend.GOOGLE_DRIVE
        )

        val scheduled = mutableListOf<Pair<SyncBackend, Boolean>>()
        AutoSyncScheduler.onPullSuccess(
            context = ApplicationProvider.getApplicationContext(),
            syncManagers = mapOf(
                SyncBackend.WEBDAV to webdavManager,
                SyncBackend.GOOGLE_DRIVE to driveManager
            ),
            settings = settings,
            schedule = { backend, wifiOnly -> scheduled += backend to wifiOnly }
        )

        assertEquals(listOf(SyncBackend.GOOGLE_DRIVE to false), scheduled)
        assertEquals(AutoSyncScheduler.WORK_NAME, AutoSyncScheduler.workNameFor(SyncBackend.WEBDAV))
        assertEquals(
            "screentrace-auto-sync-google_drive",
            AutoSyncScheduler.workNameFor(SyncBackend.GOOGLE_DRIVE)
        )
    }

    @Test
    fun `AppViewModel双后端状态与独立加密口令互不串扰`() = runTest(dispatcher) {
        val creds = SyncCredentials(InMemorySharedPreferences())
        val vm = AppViewModel(
            repository = EmptyUsageRepository(),
            settings = settings,
            syncManagers = mapOf(
                SyncBackend.WEBDAV to SyncManager(
                    provider = stubProvider("webdav", SyncResult.Ok()),
                    backups = backups,
                    settings = settings,
                    backend = SyncBackend.WEBDAV
                ),
                SyncBackend.GOOGLE_DRIVE to SyncManager(
                    provider = stubProvider("google_drive", SyncResult.Err(SyncFailure.QUOTA, "full")),
                    backups = backups,
                    settings = settings,
                    backend = SyncBackend.GOOGLE_DRIVE
                )
            ),
            syncCredentials = creds
        )
        advanceUntilIdle()

        vm.setWebdavPassphrase("webdav-pass-1234")
        vm.setGoogleDrivePassphrase("gdrive-pass-5678")
        assertTrue(vm.webdavPassphraseSaved.value)
        assertTrue(vm.googleDrivePassphraseSaved.value)

        // 清除 Google Drive 口令不影响 WebDAV 口令
        vm.setGoogleDrivePassphrase("")
        assertFalse(vm.googleDrivePassphraseSaved.value)
        assertTrue(vm.webdavPassphraseSaved.value)
        assertEquals("webdav-pass-1234", creds.encryptionPassphrase)
        assertNull(creds.googleDrivePassphrase)

        // 分别测试连接：WebDAV 成功、Google Drive 失败，各自状态独立刷新
        vm.testCloudConnection(SyncBackend.WEBDAV)
        vm.testCloudConnection(SyncBackend.GOOGLE_DRIVE)
        advanceUntilIdle()
        assertEquals(true, vm.syncLastOk.value)
        assertEquals(false, vm.googleDriveLastOk.value)
    }
}
