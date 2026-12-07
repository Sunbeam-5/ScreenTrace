package com.screentrace.app.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screentrace.app.contract.AppUsage
import com.screentrace.app.contract.CalendarLevel
import com.screentrace.app.contract.DailyPoint
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.contract.ExtremesInfo
import com.screentrace.app.contract.HourBucket
import com.screentrace.app.contract.MetricDetail
import com.screentrace.app.contract.MetricKind
import com.screentrace.app.contract.PullResult
import com.screentrace.app.contract.StreakInfo
import com.screentrace.app.contract.Summary
import com.screentrace.app.contract.UsageRepository
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.db.DaySummaryEntity
import com.screentrace.app.data.db.DeviceDatabases
import com.screentrace.app.data.db.NotificationEventEntity
import com.screentrace.app.data.db.ScreenSessionEntity
import com.screentrace.app.data.db.ScreenTraceDatabase
import com.screentrace.app.data.db.UnlockEventEntity
import com.screentrace.app.data.parse.DayMetrics
import com.screentrace.app.data.parse.ParseResult
import com.screentrace.app.data.prefs.DeviceInfo
import com.screentrace.app.data.prefs.SettingsStore
import com.screentrace.app.data.pull.ShellRunner
import com.screentrace.app.data.pull.ShizukuUsageProvider
import com.screentrace.app.data.sync.BackupCrypto
import com.screentrace.app.data.sync.RemoteEntry
import com.screentrace.app.data.sync.RemoteFile
import com.screentrace.app.data.sync.SyncFailure
import com.screentrace.app.data.sync.SyncManager
import com.screentrace.app.data.sync.SyncProvider
import com.screentrace.app.data.sync.SyncResult
import com.screentrace.app.ui.AppViewModel
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import com.screentrace.app.data.backup.BackupCodec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 批 14f（v2）确定性回归测试：
 * - M-14F1：BackupCrypto 口令强度校验、600k 默认迭代、120k 旧密文兼容、AAD 与全封装头篡改拦截、明文透传
 * - M-14F2：SyncManager 端到端加密上传与解密恢复（换口令旧备份仍需旧口令、错/缺口令报 DECRYPT、明文兼容）
 * - M-14F3：CancellationException 在 SyncManager.uploadManual/uploadAuto、ShizukuUsageProvider、IngestPipeline 绝不被吞
 * - M-14F4：SourceRebuild.rebuildOversizedDays + UnlockEventDao.entitiesInWindow 区间查询与精准校正
 * - M-14F5：AppViewModel 翻月 loadMonthLevels 取消旧任务 + 解锁/通知详情独立 Job 互不干扰
 * - M-14F6：DeviceDatabases.forDevice 多线程并发返回同一实例
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Batch14fTest {

    private lateinit var context: Context
    private lateinit var db: ScreenTraceDatabase
    private lateinit var tempDir: File
    private lateinit var settings: SettingsStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ScreenTraceDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempDir = Files.createTempDirectory("batch14f-test").toFile()
        val ds = PreferenceDataStoreFactory.create(
            produceFile = { File(tempDir, "settings.preferences_pb") }
        )
        settings = SettingsStore(ds, defaultDeviceName = "TestPhone")
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `M-14F1 BackupCrypto强度校验_AAD全封装头篡改拦截_120k旧密文兼容与明文透传`() {
        // 1) 口令强度校验与 iterations 范围校验
        assertEquals(600_000, BackupCrypto.DEFAULT_ITERATIONS)
        assertNotNull(BackupCrypto.validatePassphrase(""))
        assertNotNull(BackupCrypto.validatePassphrase("        "))
        assertNotNull(BackupCrypto.validatePassphrase("1234567"))
        assertNull(BackupCrypto.validatePassphrase("Secret#2026"))

        val plain = "{\"schemaVersion\":7,\"days\":[{\"date\":\"2026-12-07\",\"screenMin\":120}]}"
            .toByteArray(Charsets.UTF_8)

        var badIterRejected = false
        try {
            BackupCrypto.encrypt(plain, "Secret#2026", iterations = 100)
        } catch (_: IllegalArgumentException) {
            badIterRejected = true
        }
        assertTrue("非法 iterations 必须被 encrypt 拒绝", badIterRejected)

        // 2) 120,000 次历史迭代密文兼容与随机盐/IV
        val enc1 = BackupCrypto.encrypt(plain, "Secret#2026", iterations = 120_000)
        val enc2 = BackupCrypto.encrypt(plain, "Secret#2026", iterations = 120_000)
        val encText = enc1.toString(Charsets.UTF_8)

        assertTrue(BackupCrypto.isEncryptedEnvelope(enc1))
        assertFalse("密文不得包含明文字段", encText.contains("schemaVersion"))
        assertNotEquals("每次加密必须随机盐和 IV", encText, enc2.toString(Charsets.UTF_8))

        val ok = BackupCrypto.decrypt(enc1, "Secret#2026")
        assertTrue(ok is BackupCrypto.DecryptResult.Decrypted)
        assertArrayEquals(plain, (ok as BackupCrypto.DecryptResult.Decrypted).bytes)

        // 3) 缺口令、错口令
        assertTrue(BackupCrypto.decrypt(enc1, "") is BackupCrypto.DecryptResult.MissingPassphrase)
        assertTrue(BackupCrypto.decrypt(enc1, "WrongPass123") is BackupCrypto.DecryptResult.Failed)

        // 4) 全封装头字段篡改拦截（version / kdf / cipher / iterations / salt 长度 / ciphertext）
        val badVersion = encText.replace("\"screentraceEncrypted\":1", "\"screentraceEncrypted\":2").toByteArray()
        assertTrue(BackupCrypto.decrypt(badVersion, "Secret#2026") is BackupCrypto.DecryptResult.Failed)

        val badKdf = encText.replace("PBKDF2WithHmacSHA256", "PBKDF2WithHmacSHA1").toByteArray()
        assertTrue(BackupCrypto.decrypt(badKdf, "Secret#2026") is BackupCrypto.DecryptResult.Failed)

        val badCipher = encText.replace("AES/GCM/NoPadding", "AES/CBC/PKCS5Padding").toByteArray()
        assertTrue(BackupCrypto.decrypt(badCipher, "Secret#2026") is BackupCrypto.DecryptResult.Failed)

        val badIter = encText.replace("\"iterations\":120000", "\"iterations\":120001").toByteArray()
        assertTrue(BackupCrypto.decrypt(badIter, "Secret#2026") is BackupCrypto.DecryptResult.Failed)

        val shortSaltB64 = Base64.getEncoder().encodeToString(ByteArray(8) { 1 })
        val badSalt = encText.replace(Regex("\"saltB64\":\"[^\"]+\""), "\"saltB64\":\"$shortSaltB64\"").toByteArray()
        assertTrue(BackupCrypto.decrypt(badSalt, "Secret#2026") is BackupCrypto.DecryptResult.Failed)

        val tamperedCipher = encText.replace("\"ciphertextB64\":\"", "\"ciphertextB64\":\"AA").toByteArray()
        assertTrue(BackupCrypto.decrypt(tamperedCipher, "Secret#2026") is BackupCrypto.DecryptResult.Failed)

        // 4.5) 纯 AAD 锁定：用相同算法/盐/IV/口令但不带 updateAAD 构造完全合法的封装，decrypt 必须拒收
        val rawSalt = ByteArray(16) { (it + 7).toByte() }
        val rawIv = ByteArray(12) { (it + 3).toByte() }
        val rawKeySpec = PBEKeySpec("Secret#2026".toCharArray(), rawSalt, 120_000, 256)
        val rawKey = SecretKeySpec(
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(rawKeySpec).encoded,
            "AES"
        )
        val noAadCipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, rawKey, GCMParameterSpec(128, rawIv))
        }.doFinal(plain)
        val enc = Base64.getEncoder()
        val noAadEnvelope = (
            "{\"screentraceEncrypted\":1,\"kdf\":\"PBKDF2WithHmacSHA256\",\"iterations\":120000," +
                "\"cipher\":\"AES/GCM/NoPadding\",\"saltB64\":\"${enc.encodeToString(rawSalt)}\"," +
                "\"ivB64\":\"${enc.encodeToString(rawIv)}\",\"ciphertextB64\":\"${enc.encodeToString(noAadCipher)}\"}"
            ).toByteArray(Charsets.UTF_8)
        assertTrue(
            "未绑定 AAD 的合法格式密文必须被 decrypt 拒绝（去掉 updateAAD 则此处必红）",
            BackupCrypto.decrypt(noAadEnvelope, "Secret#2026") is BackupCrypto.DecryptResult.Failed
        )

        // 5) 历史明文透传
        val passthrough = BackupCrypto.decrypt(plain, null)
        assertTrue(passthrough is BackupCrypto.DecryptResult.Plaintext)
        assertArrayEquals(plain, (passthrough as BackupCrypto.DecryptResult.Plaintext).bytes)
    }

    @Test
    fun `M-14F2 SyncManager启用口令时上传密文_更换口令旧备份仍需旧口令_明文兼容`() = runBlocking {
        val remote = LinkedHashMap<String, ByteArray>()
        val fakeProvider = object : SyncProvider {
            override val id = "fake"
            override suspend fun testConnection() = SyncResult.Ok()
            override suspend fun upload(path: String, bytes: ByteArray): SyncResult {
                remote[path] = bytes
                return SyncResult.Ok()
            }
            override suspend fun download(path: String): SyncResult {
                val b = remote[path] ?: return SyncResult.Err(SyncFailure.NOT_FOUND, "404")
                return SyncResult.Ok(content = b)
            }
            override suspend fun list() = SyncResult.Ok(files = remote.map { RemoteFile(it.key, it.value.size.toLong()) })
            override suspend fun listIn(path: String) = SyncResult.Listed(
                remote.keys.filter { it.startsWith(path) }.map { RemoteEntry(it.removePrefix(path)) }
            )
            override suspend fun delete(path: String): SyncResult {
                remote.remove(path)
                return SyncResult.Ok()
            }
            override suspend fun disconnect() = Unit
        }

        val backups = BackupRepository(db, settings)
        var pass: String? = "MyCloudKey!99"
        val manager = SyncManager(
            provider = fakeProvider,
            backups = backups,
            settings = settings,
            device = { DeviceInfo("dev-a", "主力机", "Redmi") },
            encryptionPassphrase = { pass }
        )

        db.daySummaryDao().upsert(
            DaySummaryEntity("2026-12-07", 95, 95, 12, 20, 30, 1_000L)
        )

        val up = manager.uploadManual("0.1.0")
        assertTrue(up is SyncResult.Ok)
        val uploadedBytes = remote["devices/dev-a/screen-time-backup.json"]
        assertNotNull(uploadedBytes)
        assertTrue("开启口令后云端必须为加密封装", BackupCrypto.isEncryptedEnvelope(uploadedBytes!!))

        // 正确口令恢复成功
        val okDownload = manager.downloadManual()
        assertNotNull(okDownload.file)
        assertNull(okDownload.error)
        assertEquals(95, okDownload.file!!.daySummary.single().screenMin)

        // 更换新口令后，未重新上传的旧备份无法用新口令解开（返回 DECRYPT）
        pass = "NewCloudKey!88"
        val badDownload = manager.downloadManual()
        assertNull(badDownload.file)
        assertEquals(SyncFailure.DECRYPT, (badDownload.error as SyncResult.Err).kind)

        // 切回旧口令仍可正常恢复旧备份
        pass = "MyCloudKey!99"
        assertNotNull(manager.downloadManual().file)

        // 清除口令后，旧加密备份返回 DECRYPT；重新上传明文后无口令可恢复
        pass = null
        val noPassDownload = manager.downloadManual()
        assertEquals(SyncFailure.DECRYPT, (noPassDownload.error as SyncResult.Err).kind)

        val upPlain = manager.uploadManual("0.1.0")
        assertTrue(upPlain is SyncResult.Ok)
        assertFalse(BackupCrypto.isEncryptedEnvelope(remote["devices/dev-a/screen-time-backup.json"]!!))
        assertNotNull(manager.downloadManual().file)
    }

    @Test
    fun `M-14F3 SyncManager上传与数据层绝不吞掉CancellationException`() = runBlocking {
        // 1) SyncManager uploadManual 与 uploadAuto 挂起期间被取消，必须向外抛 CancellationException
        for (isAuto in listOf(false, true)) {
            val enteredUpload = CompletableDeferred<Unit>()
            val holdUpload = CompletableDeferred<Unit>()
            val suspendingProvider = object : SyncProvider {
                override val id = "suspending"
                override suspend fun testConnection() = SyncResult.Ok()
                override suspend fun upload(path: String, bytes: ByteArray): SyncResult {
                    enteredUpload.complete(Unit)
                    holdUpload.await()
                    return SyncResult.Ok()
                }
                override suspend fun download(path: String) = SyncResult.Err(SyncFailure.NOT_FOUND, "404")
                override suspend fun list() = SyncResult.Ok()
                override suspend fun delete(path: String) = SyncResult.Ok()
                override suspend fun disconnect() = Unit
            }
            val manager = SyncManager(
                provider = suspendingProvider,
                backups = BackupRepository(db, settings),
                settings = settings,
                device = { DeviceInfo("dev-c", "测试机", "Redmi") }
            )
            var caughtCancel = false
            var returnedResult: SyncResult? = null
            val job = launch {
                try {
                    returnedResult = if (isAuto) manager.uploadAuto("0.1.0") else manager.uploadManual("0.1.0")
                } catch (_: CancellationException) {
                    caughtCancel = true
                }
            }
            enteredUpload.await()
            job.cancel()
            job.join()
            assertTrue("upload(auto=$isAuto) 必须透传 CancellationException", caughtCancel)
            assertNull("upload(auto=$isAuto) 取消后绝不得返回 SyncResult.Err", returnedResult)

            // 1b) 非外层 job.cancel 场景（如内部子协程/withTimeout 抛出 CancellationException）：
            // 若 catch(Exception) 吞掉它，外层协程仍存活，record() 不会再抛取消，必须由显式 catch(CancellationException) 拦截。
            val throwingProvider = object : SyncProvider {
                override val id = "throwing"
                override suspend fun testConnection() = SyncResult.Ok()
                override suspend fun upload(path: String, bytes: ByteArray): SyncResult =
                    throw CancellationException("direct-cancel")
                override suspend fun download(path: String) = SyncResult.Err(SyncFailure.NOT_FOUND, "404")
                override suspend fun list() = SyncResult.Ok()
                override suspend fun delete(path: String) = SyncResult.Ok()
                override suspend fun disconnect() = Unit
            }
            val manager2 = SyncManager(
                provider = throwingProvider,
                backups = BackupRepository(db, settings),
                settings = settings,
                device = { DeviceInfo("dev-c", "测试机", "Redmi") }
            )
            var directCaught = false
            try {
                if (isAuto) manager2.uploadAuto("0.1.0") else manager2.uploadManual("0.1.0")
            } catch (_: CancellationException) {
                directCaught = true
            }
            assertTrue("upload(auto=$isAuto) 内部直接抛出 CancellationException 也绝不得被吞", directCaught)
        }

        // 2) ShizukuUsageProvider 透传 CancellationException
        val provider = ShizukuUsageProvider(
            shell = object : ShellRunner {
                override suspend fun exec(command: String, timeoutMs: Long): String =
                    "In-memory daily stats\ntime=\"2026-12-07 10:00:00\"\npackage=com.a totalTimeUsed=\"00:10\""
            },
            parse = { _, _ -> throw CancellationException("cancelled-in-parse") }
        )
        var providerRethrew = false
        try {
            provider.load()
        } catch (_: CancellationException) {
            providerRethrew = true
        }
        assertTrue("ShizukuUsageProvider 必须透传 CancellationException", providerRethrew)

        // 3) IngestPipeline 透传 CancellationException
        val pipeline = IngestPipeline(
            db = db,
            localDeviceId = { throw CancellationException("cancelled-in-ingest") }
        )
        var ingestRethrew = false
        try {
            pipeline.ingest(
                result = ParseResult(
                    days = mapOf(LocalDate.of(2026, 12, 7) to DayMetrics(10, 10, 1, 1, 10)),
                    hourMinutes = emptyMap(),
                    appUsage = emptyList(),
                    unlockEvents = emptyList(),
                    notificationEvents = emptyList()
                ),
                source = "shizuku",
                pulledAtMs = 1_000L
            )
        } catch (_: CancellationException) {
            ingestRethrew = true
        }
        assertTrue("IngestPipeline 必须透传 CancellationException", ingestRethrew)
    }

    @Test
    fun `M-14F4 SourceRebuild_rebuildOversizedDays与事件表半开窗口查询精确无误`() = runBlocking {
        val zone = ZoneId.of("Asia/Shanghai")
        val day = LocalDate.of(2026, 12, 6)
        val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val startMs = dayStart + 9 * 3600_000L
        val endMs = startMs + 120 * 60_000L // 120 分钟

        db.daySummaryDao().upsert(
            DaySummaryEntity(
                date = "2026-12-06",
                screenMin = 1800,
                screenUnlockMin = 1800,
                unlocks = 50,
                launches = 20,
                longestSessionMin = 300,
                pulledAt = endMs,
                sourceDeviceId = "dev-1"
            )
        )
        db.screenSessionDao().insert(
            listOf(
                ScreenSessionEntity(
                    startMs = startMs,
                    endMs = endMs,
                    kind = ScreenSessionEntity.KIND_SCREEN,
                    sourceDeviceId = "dev-1"
                )
            )
        )
        // 验证半开窗口 [dayStart, dayEnd)：含 dayStart、不含 dayEnd
        db.unlockEventDao().insertIgnore(
            listOf(
                UnlockEventEntity(dayStart - 1L, "dev-1", 0),
                UnlockEventEntity(dayStart, "dev-1", 0),
                UnlockEventEntity(dayEnd, "dev-1", 0)
            )
        )
        db.notificationEventDao().insertIgnore(
            listOf(
                NotificationEventEntity(dayStart, "POSTED", "com.a", null, "dev-1", 0),
                NotificationEventEntity(dayEnd, "POSTED", "com.a", null, "dev-1", 0)
            )
        )
        assertEquals(listOf(dayStart), db.unlockEventDao().entitiesInWindow(dayStart, dayEnd).map { it.occurredAtMs })
        assertEquals(listOf(dayStart), db.notificationEventDao().between(dayStart, dayEnd - 1).map { it.occurredAtMs })

        val report = SourceRebuild(db, zone).rebuildOversizedDays(File(tempDir, "snaps"))
        assertFalse(report.rolledBack)
        val fixed = db.daySummaryDao().get("2026-12-06", "dev-1")!!
        assertEquals(120, fixed.screenMin)
        assertEquals(120, fixed.screenUnlockMin)
        assertEquals(120, fixed.longestSessionMin)
        assertEquals(1, fixed.unlocks)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M-14F5 翻月loadMonthLevels取消旧任务_且解锁与通知详情独立Job互不取消`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val today = LocalDate.of(2026, 12, 7)
            val nov = YearMonth.of(2026, 11)
            val dec = YearMonth.of(2026, 12)
            val novGate = CompletableDeferred<Unit>()
            val unlockGate = CompletableDeferred<Unit>()

            val fakeRepo = object : UsageRepository {
                override suspend fun hasAnyData() = true
                override suspend fun hasDataIn(selection: DateSelection) = true
                override suspend fun summary(selection: DateSelection) = Summary(selection, 1, 1, true, 60, 60, 5, 20)
                override suspend fun dailyTrend(selection: DateSelection) = emptyList<DailyPoint>()
                override suspend fun appRanking(selection: DateSelection, limit: Int) = emptyList<AppUsage>()
                override suspend fun hourlyDistribution(selection: DateSelection) = emptyList<HourBucket>()
                override suspend fun monthLevels(yearMonth: YearMonth): List<CalendarLevel> {
                    if (yearMonth == nov) {
                        novGate.await()
                        return listOf(CalendarLevel(LocalDate.of(2026, 11, 1), level = 4, recorded = true, minutes = 999))
                    }
                    return listOf(CalendarLevel(LocalDate.of(2026, 12, 1), level = 1, recorded = true, minutes = 60))
                }
                override suspend fun yearLevels(anchor: LocalDate, weeks: Int, lowThresholdMin: Int) = emptyList<CalendarLevel>()
                override suspend fun streak(anchor: LocalDate) = StreakInfo(1, 1, today)
                override suspend fun extremes(selection: DateSelection, lowThresholdMin: Int) = ExtremesInfo(today, 60, today, 60, 0)
                override suspend fun metricDetail(metric: MetricKind, selection: DateSelection): MetricDetail {
                    if (metric == MetricKind.UNLOCK) unlockGate.await()
                    return MetricDetail(
                        metric = metric,
                        selection = selection,
                        hasEventSource = true,
                        total = if (metric == MetricKind.UNLOCK) 33 else 44,
                        dailyAverage = null,
                        notification = null,
                        points = emptyList(),
                        appRanking = emptyList(),
                        peakHour = null,
                        hourlyAverage = null,
                        busiestDate = null
                    )
                }
                override suspend fun pullLatest() = PullResult(true, "ok")
            }

            val vm = AppViewModel(repository = fakeRepo, todayProvider = { today })
            advanceUntilIdle()

            vm.setCalendarMonth(nov)
            testScheduler.runCurrent()
            vm.setCalendarMonth(dec)
            novGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(LocalDate.of(2026, 12, 1), vm.monthLevelsState.value.data?.single()?.date)

            vm.openUnlockDetail()
            testScheduler.runCurrent()
            vm.openNotificationDetail()
            testScheduler.runCurrent()
            assertEquals(44, vm.notificationDetail.value.data?.total)
            unlockGate.complete(Unit)
            advanceUntilIdle()
            assertFalse(vm.unlockDetail.value.loading)
            assertEquals(33, vm.unlockDetail.value.data?.total)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `M-14F6 DeviceDatabases_forDevice多线程并发返回唯一实例`() {
        val dbs = DeviceDatabases(context)
        val pool = Executors.newFixedThreadPool(6)
        try {
            val tasks = (1..12).map { Callable { dbs.forDevice("concurrent-dev-1") } }
            val results = pool.invokeAll(tasks).map { it.get() }
            val first = results.first()
            results.forEach { assertSame(first, it) }
        } finally {
            dbs.closeDeviceDbs()
            pool.shutdownNow()
        }
    }

    @Test
    fun `M-14F7 本地恢复decodeBackup支持解密加密备份_缺口令或错口令给出明确错误_明文向后兼容`() = runBlocking {
        val backups = BackupRepository(db, settings)
        db.daySummaryDao().upsert(DaySummaryEntity("2026-12-07", 88, 88, 6, 12, 25, 1_000L))
        val plainJson = BackupCodec.encode(backups.buildFile("1.0.0"))
        val encryptedText = BackupCrypto.encrypt(
            plainJson.toByteArray(Charsets.UTF_8),
            "LocalKey#2026",
            iterations = 20_000
        ).toString(Charsets.UTF_8)

        var currentPass: String? = null
        val vm = AppViewModel(backupPassphrase = { currentPass })

        val plainRes = vm.decodeBackup(plainJson)
        assertTrue(plainRes is BackupCodec.DecodeResult.Ok)
        assertEquals(88, (plainRes as BackupCodec.DecodeResult.Ok).file.daySummary.single().screenMin)

        val missingRes = vm.decodeBackup(encryptedText)
        assertTrue(missingRes is BackupCodec.DecodeResult.Invalid)
        assertTrue((missingRes as BackupCodec.DecodeResult.Invalid).reason.contains("已加密"))

        currentPass = "WrongLocalKey"
        val wrongRes = vm.decodeBackup(encryptedText)
        assertTrue(wrongRes is BackupCodec.DecodeResult.Invalid)

        currentPass = "LocalKey#2026"
        val okRes = vm.decodeBackup(encryptedText)
        assertTrue(okRes is BackupCodec.DecodeResult.Ok)
        assertEquals(88, (okRes as BackupCodec.DecodeResult.Ok).file.daySummary.single().screenMin)
    }
}
