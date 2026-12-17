package com.screentrace.app.data.sync

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 批 8b-2（A2 / P1-1 #2）：GoogleDriveProvider `appDataFolder` REST v3 适配器单测。
 */
class GoogleDriveProviderTest {

    private lateinit var server: MockWebServer
    private lateinit var credentials: SyncCredentials
    private lateinit var tokenManager: GoogleDriveTokenManager
    private var resolvedEmail: String? = null
    private var nowMs: Long = 1_700_000_000_000L

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        credentials = SyncCredentials(InMemorySharedPreferences())
        credentials.saveGoogleTokens("valid-token", "refresh-token", nowMs + 3_600_000L)
        val oauthClient = GoogleDriveOAuthClient(
            tokenEndpoint = server.url("/oauth/token").toString(),
            revokeEndpoint = server.url("/oauth/revoke").toString(),
            allowInsecureHttpForTests = true
        )
        tokenManager = GoogleDriveTokenManager(
            credentials = credentials,
            clientIdProvider = { "12345.apps.googleusercontent.com" },
            oauthClient = oauthClient,
            clockMs = { nowMs }
        )
        resolvedEmail = null
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun newProvider(): GoogleDriveProvider = GoogleDriveProvider(
        tokenManager = tokenManager,
        apiBaseUrl = server.url("/drive/v3").toString().trimEnd('/'),
        uploadBaseUrl = server.url("/upload/drive/v3").toString().trimEnd('/'),
        onAccountEmailResolved = { resolvedEmail = it },
        allowInsecureHttpForTests = true
    )

    @Test
    fun `testConnection解析about邮箱并返回Ok`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"user":{"emailAddress":"tester@gmail.com","displayName":"Tester"}}""")
        )
        val res = newProvider().testConnection()
        assertTrue(res is SyncResult.Ok)
        assertEquals("tester@gmail.com", resolvedEmail)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertTrue(req.path!!.contains("/drive/v3/about"))
        assertEquals("Bearer valid-token", req.getHeader("Authorization"))
    }

    @Test
    fun `M_GD_3_upload新建走POST_multipart_二次覆盖命中缓存走PATCH_media并清理同名重复副本`() = runBlocking {
        val provider = newProvider()
        val path = "devices/dev1/screen-time-backup.json"

        // 1. 首次上传：查询为空 → POST multipart 新建并写入缓存
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"file-new-1"}"""))
        val createRes = provider.upload(path, """{"v":1}""".toByteArray())
        assertTrue(createRes is SyncResult.Ok)

        val qReq = server.takeRequest()
        assertEquals("GET", qReq.method)
        assertTrue(qReq.path!!.contains("spaces=appDataFolder"))

        val postReq = server.takeRequest()
        assertEquals("POST", postReq.method)
        assertTrue(postReq.path!!.contains("uploadType=multipart"))
        val postBody = postReq.body.readUtf8()
        assertTrue(postBody.contains(""""name":"$path""""))
        assertTrue(postBody.contains(""""parents":["appDataFolder"]"""))

        // 2. 二次上传：命中缓存直接 PATCH media（不再额外 list 查询）
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"file-new-1"}"""))
        val patchRes = provider.upload(path, """{"v":2}""".toByteArray())
        assertTrue(patchRes is SyncResult.Ok)
        val patchReq = server.takeRequest()
        assertEquals("PATCH", patchReq.method)
        assertTrue(patchReq.path!!.contains("/upload/drive/v3/files/file-new-1"))
        assertTrue(patchReq.path!!.contains("uploadType=media"))

        // 3. 新实例遇到历史同名重复副本 → PATCH 最新一份 + DELETE 多余旧副本
        val freshProvider = newProvider()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"files":[{"id":"newest-id","name":"$path","size":"10"},{"id":"stale-dup-id","name":"$path","size":"8"}]}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"newest-id"}"""))
        server.enqueue(MockResponse().setResponseCode(204))
        val dedupRes = freshProvider.upload(path, """{"v":3}""".toByteArray())
        assertTrue(dedupRes is SyncResult.Ok)

        server.takeRequest() // GET query
        val pReq = server.takeRequest()
        assertEquals("PATCH", pReq.method)
        assertTrue(pReq.path!!.contains("/files/newest-id"))
        val delReq = server.takeRequest()
        assertEquals("DELETE", delReq.method)
        assertTrue(delReq.path!!.contains("/files/stale-dup-id"))
    }

    @Test
    fun `list与listIn支持nextPageToken分页并正确拆出设备子目录与文件`() = runBlocking {
        val provider = newProvider()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{
                    "nextPageToken":"page-2",
                    "files":[
                        {"id":"f1","name":"screen-time-backup.json","size":"120"},
                        {"id":"f2","name":"devices/devA/screen-time-backup.json","size":"200"}
                    ]
                }"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{
                    "files":[
                        {"id":"f3","name":"devices/devB/device.json","size":"50"},
                        {"id":"f4","name":"devices/devB/screen-time-backup-auto-devB-20261217-0800.json","size":"300"}
                    ]
                }"""
            )
        )

        val listed = provider.listIn("devices/")
        assertTrue(listed is SyncResult.Listed)
        val entries = (listed as SyncResult.Listed).entries
        assertEquals(2, entries.size)
        assertTrue(entries.all { it.isCollection })
        assertEquals(listOf("devA", "devB"), entries.map { it.name })

        // 确认第 2 页携带了 pageToken
        server.takeRequest()
        val page2Req = server.takeRequest()
        assertTrue(page2Req.path!!.contains("pageToken=page-2"))
    }

    @Test
    fun `401自动单次强制刷新令牌并重试成功 配额不足映射为QUOTA`() = runBlocking {
        val provider = newProvider()

        // 1. 首次 download 返回 401 → 自动刷新 token → 重试下载成功
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid Credentials"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"access_token":"refreshed-tok","expires_in":3600}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"files":[{"id":"dl-1","name":"screen-time-backup.json","size":"5"}]}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("hello"))

        val dl = provider.download("screen-time-backup.json")
        assertTrue(dl is SyncResult.Ok)
        assertArrayEquals("hello".toByteArray(), (dl as SyncResult.Ok).content)

        // 2. 403 storageQuotaExceeded → SyncFailure.QUOTA
        server.enqueue(
            MockResponse().setResponseCode(403).setBody(
                """{"error":{"errors":[{"reason":"storageQuotaExceeded"}],"message":"The user's Drive storage quota has been exceeded."}}"""
            )
        )
        val quotaRes = provider.upload("devices/dev1/new.json", "data".toByteArray())
        assertTrue(quotaRes is SyncResult.Err)
        assertEquals(SyncFailure.QUOTA, (quotaRes as SyncResult.Err).kind)
    }

    @Test
    fun `disconnect仅清GoogleDrive令牌并保留WebDAV凭据`() = runBlocking {
        credentials.webdavPassword = "keep-webdav-password"
        server.enqueue(MockResponse().setResponseCode(200))

        newProvider().disconnect()

        assertNull(credentials.googleAccessToken)
        assertNull(credentials.googleRefreshToken)
        assertEquals("keep-webdav-password", credentials.webdavPassword)
    }
}
