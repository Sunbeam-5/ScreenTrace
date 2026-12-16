package com.screentrace.app.data.ai

import com.screentrace.app.contract.PeriodRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

data class AiCachedSummary(
    val rangeKey: String,
    val content: String,
    val reasoning: String? = null,
    val model: String = "",
    val styleId: String = AiAnalysisStyle.BALANCED.id,
    val generatedAtMs: Long = 0L
)

fun aiSummaryCacheKey(range: PeriodRange): String =
    "${range.type.name}_${range.start}_${range.dataEnd}"

interface AiSummaryStore {
    suspend fun loadAll(): Map<String, AiCachedSummary>
    suspend fun put(entry: AiCachedSummary)
    suspend fun remove(rangeKey: String)
    suspend fun clear()
}

/**
 * AI 2.0：基于本地 JSON 文件的周期点评持久化缓存（最多保留最近 30 条），
 * 使用 `kotlinx.serialization.json` DOM 编解码，零 `@Serializable` 反射依赖，不进备份与云同步。
 */
class FileAiSummaryStore(
    private val file: File,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) : AiSummaryStore {

    private val mutex = Mutex()

    override suspend fun loadAll(): Map<String, AiCachedSummary> = mutex.withLock {
        withContext(Dispatchers.IO) { readLocked() }
    }

    override suspend fun put(entry: AiCachedSummary) {
        if (entry.content.isBlank()) return
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readLocked().toMutableMap()
                current[entry.rangeKey] = entry
                val trimmed = current.values
                    .sortedByDescending { it.generatedAtMs }
                    .take(maxEntries)
                    .associateBy { it.rangeKey }
                writeLocked(trimmed)
            }
        }
    }

    override suspend fun remove(rangeKey: String) {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readLocked().toMutableMap()
                if (current.remove(rangeKey) != null) {
                    writeLocked(current)
                }
            }
        }
    }

    override suspend fun clear() {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    if (file.exists()) file.delete()
                }
            }
        }
    }

    private fun readLocked(): Map<String, AiCachedSummary> {
        if (!file.exists()) return emptyMap()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return emptyMap()
        val array = runCatching { Json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
            ?: return emptyMap()
        val result = LinkedHashMap<String, AiCachedSummary>()
        array.forEach { elem ->
            val obj = elem as? JsonObject ?: return@forEach
            val rangeKey = (obj["rangeKey"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@forEach
            val content = (obj["content"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@forEach
            val reasoning = (obj["reasoning"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val model = (obj["model"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val styleId = (obj["styleId"] as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: AiAnalysisStyle.BALANCED.id
            val generatedAtMs = (obj["generatedAtMs"] as? JsonPrimitive)?.longOrNull ?: 0L
            result[rangeKey] = AiCachedSummary(
                rangeKey = rangeKey,
                content = content,
                reasoning = reasoning,
                model = model,
                styleId = styleId,
                generatedAtMs = generatedAtMs
            )
        }
        return result
    }

    private fun writeLocked(entries: Map<String, AiCachedSummary>) {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val json = buildJsonArray {
            entries.values.sortedByDescending { it.generatedAtMs }.forEach { entry ->
                addJsonObject {
                    put("rangeKey", entry.rangeKey)
                    put("content", entry.content)
                    entry.reasoning?.let { put("reasoning", it) }
                    put("model", entry.model)
                    put("styleId", entry.styleId)
                    put("generatedAtMs", entry.generatedAtMs)
                }
            }
        }.toString()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 30
    }
}
