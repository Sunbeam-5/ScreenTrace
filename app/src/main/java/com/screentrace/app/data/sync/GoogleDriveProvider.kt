package com.screentrace.app.data.sync

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * 批 8b-2（A2 / P1-1 #2）：Google Drive `appDataFolder` REST v3 适配器。
 *
 * - 全部文件存储在隐藏应用数据区（`spaces=appDataFolder`），以 [SyncPaths] 逻辑路径作为 `name`。
 * - 维护「逻辑路径 → Drive File ID」内存缓存；更新已存在文件走
 *   `PATCH /upload/drive/v3/files/{id}?uploadType=media` 原地覆盖并顺手清理同名历史重复副本，
 *   新建文件走 `POST /upload/drive/v3/files?uploadType=multipart`。
 * - 遇到 401 自动触发 [GoogleDriveTokenManager] 单飞刷新并重试一次；强制 HTTPS 且禁重定向。
 */
class GoogleDriveProvider(
    private val tokenManager: GoogleDriveTokenManager,
    private val client: OkHttpClient = defaultClient(),
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
    private val uploadBaseUrl: String = DEFAULT_UPLOAD_BASE_URL,
    private val onAccountEmailResolved: suspend (String) -> Unit = {},
    internal val allowInsecureHttpForTests: Boolean = false
) : SyncProvider {

    override val id: String = SyncBackend.GOOGLE_DRIVE.id

    private val strictClient: OkHttpClient by lazy {
        client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    /** 逻辑路径 → Drive File ID 缓存，避免每次读写重复 list 查询。 */
    private val fileIdCache = ConcurrentHashMap<String, String>()

    override suspend fun testConnection(): SyncResult {
        val url = "$apiBaseUrl/about".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "user(emailAddress,displayName)")
            .build()
        return executeAuthed(
            buildRequest = { token ->
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
            },
            onResponse = { resp ->
                if (!resp.isSuccessful) return@executeAuthed mapHttpError(resp)
                val body = readBoundedString(resp.body, MAX_METADATA_BYTES)
                    ?: return@executeAuthed SyncResult.Err(SyncFailure.FORMAT, "Drive 元数据响应超出上限")
                val email = parseJsonObject(body)
                    ?.get("user")?.let { runCatching { it.jsonObject }.getOrNull() }
                    ?.get("emailAddress")?.jsonPrimitive?.contentOrNull
                    ?.trim()
                if (!email.isNullOrEmpty()) {
                    runCatching { onAccountEmailResolved(email) }
                }
                SyncResult.Ok()
            }
        )
    }

    override suspend fun upload(path: String, bytes: ByteArray): SyncResult {
        val logicalPath = normalizePath(path)
        if (logicalPath.isEmpty()) {
            return SyncResult.Err(SyncFailure.FORMAT, "无效的远端文件路径")
        }

        // 1. 优先命中 File ID 缓存执行 PATCH 原地覆盖；若远端已删（404）则清缓存回退查库
        val cachedId = fileIdCache[logicalPath]
        if (!cachedId.isNullOrEmpty()) {
            when (val patched = patchMedia(cachedId, bytes)) {
                is PatchOutcome.Ok -> return SyncResult.Ok()
                is PatchOutcome.NotFound -> fileIdCache.remove(logicalPath)
                is PatchOutcome.Err -> return patched.err
            }
        }

        // 2. 缓存未命中：查询 appDataFolder 中同名文件（按修改时间倒序）
        val existing = when (val found = findFilesByName(logicalPath)) {
            is FindOutcome.Ok -> found.files
            is FindOutcome.Err -> return found.err
        }

        if (existing.isNotEmpty()) {
            val primaryId = existing.first().id
            return when (val patched = patchMedia(primaryId, bytes)) {
                is PatchOutcome.Ok -> {
                    fileIdCache[logicalPath] = primaryId
                    // 清理同名历史重复副本（保留最新覆盖的那份，清理失败不影响主结果）
                    existing.drop(1).forEach { dup ->
                        runCatching { deleteById(dup.id) }
                    }
                    SyncResult.Ok()
                }
                is PatchOutcome.NotFound -> {
                    fileIdCache.remove(logicalPath)
                    createMultipart(logicalPath, bytes)
                }
                is PatchOutcome.Err -> patched.err
            }
        }

        // 3. 不存在同名文件：multipart 新建
        return createMultipart(logicalPath, bytes)
    }

    override suspend fun download(path: String): SyncResult {
        val logicalPath = normalizePath(path)
        if (logicalPath.isEmpty()) {
            return SyncResult.Err(SyncFailure.NOT_FOUND, "远端文件不存在")
        }

        val cachedId = fileIdCache[logicalPath]
        if (!cachedId.isNullOrEmpty()) {
            val firstTry = downloadById(cachedId)
            if (firstTry is SyncResult.Ok) return firstTry
            if (firstTry is SyncResult.Err && firstTry.kind != SyncFailure.NOT_FOUND) {
                return firstTry
            }
            fileIdCache.remove(logicalPath)
        }

        val found = when (val res = findFilesByName(logicalPath)) {
            is FindOutcome.Ok -> res.files
            is FindOutcome.Err -> return res.err
        }
        val target = found.firstOrNull()
            ?: return SyncResult.Err(SyncFailure.NOT_FOUND, "远端文件不存在")
        val downloaded = downloadById(target.id)
        if (downloaded is SyncResult.Ok) {
            fileIdCache[logicalPath] = target.id
        }
        return downloaded
    }

    override suspend fun list(): SyncResult {
        val all = when (val res = listAllAppDataFiles()) {
            is FindOutcome.Ok -> res.files
            is FindOutcome.Err -> return res.err
        }
        val seen = LinkedHashSet<String>()
        val rootFiles = mutableListOf<RemoteFile>()
        all.forEach { item ->
            val name = normalizePath(item.name)
            if (name.isNotEmpty() && '/' !in name && seen.add(name)) {
                rootFiles += RemoteFile(name = name, sizeBytes = item.sizeBytes)
            }
        }
        return SyncResult.Ok(files = rootFiles)
    }

    override suspend fun listIn(path: String): SyncResult {
        val all = when (val res = listAllAppDataFiles()) {
            is FindOutcome.Ok -> res.files
            is FindOutcome.Err -> return res.err
        }
        val normalized = normalizePath(path)
        val prefix = if (normalized.isEmpty()) "" else "$normalized/"

        val dirs = LinkedHashSet<String>()
        val files = LinkedHashMap<String, Long>()
        all.forEach { item ->
            val name = normalizePath(item.name)
            if (!name.startsWith(prefix)) return@forEach
            val rest = name.removePrefix(prefix)
            if (rest.isEmpty()) return@forEach
            val slash = rest.indexOf('/')
            if (slash >= 0) {
                val dirName = rest.substring(0, slash)
                if (dirName.isNotEmpty()) dirs += dirName
            } else {
                files.putIfAbsent(rest, item.sizeBytes)
            }
        }

        val entries = buildList {
            dirs.sorted().forEach { dir ->
                add(RemoteEntry(name = dir, sizeBytes = 0L, isCollection = true))
            }
            files.forEach { (fileName, size) ->
                add(RemoteEntry(name = fileName, sizeBytes = size, isCollection = false))
            }
        }
        return SyncResult.Listed(entries)
    }

    override suspend fun delete(path: String): SyncResult {
        val logicalPath = normalizePath(path)
        fileIdCache.remove(logicalPath)
        if (logicalPath.isEmpty()) return SyncResult.Ok()

        val existing = when (val res = findFilesByName(logicalPath)) {
            is FindOutcome.Ok -> res.files
            is FindOutcome.Err -> return res.err
        }
        if (existing.isEmpty()) return SyncResult.Ok()

        for (item in existing) {
            val deleted = deleteById(item.id)
            if (deleted is SyncResult.Err && deleted.kind != SyncFailure.NOT_FOUND) {
                return deleted
            }
        }
        return SyncResult.Ok()
    }

    override suspend fun disconnect() {
        fileIdCache.clear()
        tokenManager.disconnect()
    }

    // ---- 内部 REST v3 调用 ----

    private data class DriveFileItem(
        val id: String,
        val name: String,
        val sizeBytes: Long
    )

    private sealed interface FindOutcome {
        data class Ok(val files: List<DriveFileItem>) : FindOutcome
        data class Err(val err: SyncResult.Err) : FindOutcome
    }

    private sealed interface PatchOutcome {
        data object Ok : PatchOutcome
        data object NotFound : PatchOutcome
        data class Err(val err: SyncResult.Err) : PatchOutcome
    }

    private suspend fun findFilesByName(logicalPath: String): FindOutcome {
        val escaped = escapeDriveQuery(logicalPath)
        val q = "name = '$escaped' and 'appDataFolder' in parents and trashed = false"
        return queryFiles(q)
    }

    private suspend fun listAllAppDataFiles(): FindOutcome {
        val q = "'appDataFolder' in parents and trashed = false"
        val result = queryFiles(q)
        if (result is FindOutcome.Ok) {
            val seen = HashSet<String>()
            result.files.forEach { item ->
                val norm = normalizePath(item.name)
                if (norm.isNotEmpty() && seen.add(norm)) {
                    fileIdCache[norm] = item.id
                }
            }
        }
        return result
    }

    private suspend fun queryFiles(query: String): FindOutcome {
        val collected = mutableListOf<DriveFileItem>()
        var pageToken: String? = null
        var pages = 0

        while (pages < MAX_LIST_PAGES) {
            pages++
            val urlBuilder = "$apiBaseUrl/files".toHttpUrl().newBuilder()
                .addQueryParameter("spaces", "appDataFolder")
                .addQueryParameter("q", query)
                .addQueryParameter("fields", "nextPageToken,files(id,name,size,modifiedTime)")
                .addQueryParameter("orderBy", "modifiedTime desc")
                .addQueryParameter("pageSize", "1000")
            if (!pageToken.isNullOrEmpty()) {
                urlBuilder.addQueryParameter("pageToken", pageToken)
            }
            val url = urlBuilder.build()

            var nextToken: String? = null
            val stepResult = executeAuthed(
                buildRequest = { token ->
                    Request.Builder()
                        .url(url)
                        .header("Authorization", "Bearer $token")
                        .get()
                        .build()
                },
                onResponse = { resp ->
                    if (!resp.isSuccessful) return@executeAuthed mapHttpError(resp)
                    val body = readBoundedString(resp.body, MAX_METADATA_BYTES)
                        ?: return@executeAuthed SyncResult.Err(SyncFailure.FORMAT, "Drive 文件列表响应超出上限")
                    val json = parseJsonObject(body)
                        ?: return@executeAuthed SyncResult.Err(SyncFailure.FORMAT, "Drive 文件列表 JSON 非法")
                    val filesArray = runCatching { json["files"]?.jsonArray }.getOrNull()
                    filesArray?.forEach { elem ->
                        val obj = runCatching { elem.jsonObject }.getOrNull() ?: return@forEach
                        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                            ?: return@forEach
                        val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val size = obj["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                            ?: obj["size"]?.jsonPrimitive?.longOrNull
                            ?: 0L
                        collected += DriveFileItem(id = id, name = name, sizeBytes = size)
                    }
                    nextToken = json["nextPageToken"]?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                    SyncResult.Ok()
                }
            )
            if (stepResult is SyncResult.Err) return FindOutcome.Err(stepResult)
            if (nextToken == null) break
            pageToken = nextToken
        }

        return FindOutcome.Ok(collected)
    }

    private suspend fun patchMedia(fileId: String, bytes: ByteArray): PatchOutcome {
        val url = uploadBaseUrl.toHttpUrl().newBuilder()
            .addPathSegment("files")
            .addPathSegment(fileId)
            .addQueryParameter("uploadType", "media")
            .build()
        var notFound = false
        val res = executeAuthed(
            buildRequest = { token ->
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .patch(bytes.toRequestBody(MEDIA_OCTET_STREAM))
                    .build()
            },
            onResponse = { resp ->
                when {
                    resp.isSuccessful -> SyncResult.Ok()
                    resp.code == 404 -> {
                        notFound = true
                        SyncResult.Err(SyncFailure.NOT_FOUND, "404")
                    }
                    else -> mapHttpError(resp)
                }
            }
        )
        return when {
            notFound -> PatchOutcome.NotFound
            res is SyncResult.Ok -> PatchOutcome.Ok
            else -> PatchOutcome.Err(res as SyncResult.Err)
        }
    }

    private suspend fun createMultipart(logicalPath: String, bytes: ByteArray): SyncResult {
        val url = "$uploadBaseUrl/files".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", "id")
            .build()
        val metadataJson = buildJsonObject {
            put("name", logicalPath)
            putJsonArray("parents") { add("appDataFolder") }
        }.toString()

        val multipartBody = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadataJson.toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .addPart(bytes.toRequestBody(MEDIA_OCTET_STREAM))
            .build()

        return executeAuthed(
            buildRequest = { token ->
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .post(multipartBody)
                    .build()
            },
            onResponse = { resp ->
                if (!resp.isSuccessful) return@executeAuthed mapHttpError(resp)
                val body = readBoundedString(resp.body, MAX_METADATA_BYTES)
                    ?: return@executeAuthed SyncResult.Err(SyncFailure.FORMAT, "Drive 上传响应超出上限")
                val createdId = parseJsonObject(body)
                    ?.get("id")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                if (createdId != null) {
                    fileIdCache[logicalPath] = createdId
                }
                SyncResult.Ok()
            }
        )
    }

    private suspend fun downloadById(fileId: String): SyncResult {
        val url = apiBaseUrl.toHttpUrl().newBuilder()
            .addPathSegment("files")
            .addPathSegment(fileId)
            .addQueryParameter("alt", "media")
            .build()
        return executeAuthed(
            buildRequest = { token ->
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
            },
            onResponse = { resp ->
                when {
                    resp.isSuccessful -> {
                        val bytes = readBoundedBytes(resp.body, MAX_DOWNLOAD_BYTES)
                            ?: return@executeAuthed SyncResult.Err(
                                SyncFailure.FORMAT,
                                "远端备份体积超过 32 MB 上限"
                            )
                        SyncResult.Ok(content = bytes)
                    }
                    resp.code == 404 -> SyncResult.Err(SyncFailure.NOT_FOUND, "远端文件不存在")
                    else -> mapHttpError(resp)
                }
            }
        )
    }

    private suspend fun deleteById(fileId: String): SyncResult {
        val url = apiBaseUrl.toHttpUrl().newBuilder()
            .addPathSegment("files")
            .addPathSegment(fileId)
            .build()
        return executeAuthed(
            buildRequest = { token ->
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .delete()
                    .build()
            },
            onResponse = { resp ->
                when {
                    resp.isSuccessful || resp.code == 404 -> SyncResult.Ok()
                    else -> mapHttpError(resp)
                }
            }
        )
    }

    private suspend fun executeAuthed(
        buildRequest: (token: String) -> Request,
        onResponse: suspend (Response) -> SyncResult
    ): SyncResult {
        if (!isAllowedEndpoint(apiBaseUrl) || !isAllowedEndpoint(uploadBaseUrl)) {
            return SyncResult.Err(SyncFailure.AUTH, "Google Drive 接口必须使用 HTTPS")
        }

        val firstToken = when (val t = tokenManager.getValidAccessToken(forceRefresh = false)) {
            is GoogleDriveTokenManager.TokenResult.Ok -> t.accessToken
            is GoogleDriveTokenManager.TokenResult.Err -> return SyncResult.Err(t.failure, t.detail)
        }

        var retried = false
        var activeToken = firstToken
        while (true) {
            val outcome = withContext(Dispatchers.IO) {
                val call = strictClient.newCall(buildRequest(activeToken))
                val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
                try {
                    call.execute().use { resp ->
                        if (resp.code == 401 && !retried) {
                            null // 触发单次强制刷新重试
                        } else {
                            onResponse(resp)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    if (call.isCanceled()) throw CancellationException("请求已取消")
                    SyncResult.Err(SyncFailure.NETWORK, "网络不可达，请检查网络后重试")
                } catch (_: Exception) {
                    SyncResult.Err(SyncFailure.UNKNOWN, "同步请求失败")
                } finally {
                    cancelHandle?.dispose()
                }
            }
            if (outcome != null) return outcome
            retried = true
            activeToken = when (
                val refreshed = tokenManager.getValidAccessToken(
                    forceRefresh = true,
                    failedToken = activeToken
                )
            ) {
                is GoogleDriveTokenManager.TokenResult.Ok -> refreshed.accessToken
                is GoogleDriveTokenManager.TokenResult.Err ->
                    return SyncResult.Err(refreshed.failure, refreshed.detail)
            }
        }
    }

    private fun readBoundedBytes(body: okhttp3.ResponseBody?, maxBytes: Int): ByteArray? {
        if (body == null) return ByteArray(0)
        val source = body.source()
        if (source.request(maxBytes.toLong() + 1L)) return null
        return source.readByteArray()
    }

    private fun readBoundedString(body: okhttp3.ResponseBody?, maxBytes: Int): String? =
        readBoundedBytes(body, maxBytes)?.toString(Charsets.UTF_8)

    private fun mapHttpError(resp: Response): SyncResult.Err {
        val raw = runCatching { readBoundedString(resp.body, MAX_METADATA_BYTES).orEmpty() }.getOrDefault("")
        val json = parseJsonObject(raw)
        val errObj = runCatching { json?.get("error")?.jsonObject }.getOrNull()
        val message = errObj?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty()
        val reasons = runCatching {
            errObj?.get("errors")?.jsonArray?.mapNotNull {
                it.jsonObject["reason"]?.jsonPrimitive?.contentOrNull
            }.orEmpty()
        }.getOrDefault(emptyList())

        val isQuota = resp.code == 507 ||
            reasons.any {
                it.equals("storageQuotaExceeded", ignoreCase = true) ||
                    it.equals("quotaExceeded", ignoreCase = true)
            } ||
            message.contains("quota", ignoreCase = true)

        val failure = when {
            isQuota -> SyncFailure.QUOTA
            resp.code == 401 || resp.code == 403 -> SyncFailure.AUTH
            resp.code == 404 -> SyncFailure.NOT_FOUND
            else -> SyncFailure.UNKNOWN
        }
        val detail = message.ifBlank { "HTTP ${resp.code}" }
        return SyncResult.Err(failure, detail)
    }

    private fun isAllowedEndpoint(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) ||
            (allowInsecureHttpForTests && url.startsWith("http://", ignoreCase = true))

    private fun parseJsonObject(raw: String): JsonObject? =
        runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()

    companion object {
        const val DEFAULT_API_BASE_URL = "https://www.googleapis.com/drive/v3"
        const val DEFAULT_UPLOAD_BASE_URL = "https://www.googleapis.com/upload/drive/v3"
        private const val MAX_LIST_PAGES = 50
        private const val MAX_METADATA_BYTES = 1024 * 1024 // 1 MB
        private const val MAX_DOWNLOAD_BYTES = 32 * 1024 * 1024 // 32 MB
        private val MEDIA_OCTET_STREAM = "application/octet-stream".toMediaType()

        fun normalizePath(path: String): String =
            path.trim().trimStart('/').replace(Regex("/+"), "/").trimEnd('/')

        fun escapeDriveQuery(value: String): String =
            value.replace("\\", "\\\\").replace("'", "\\'")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
