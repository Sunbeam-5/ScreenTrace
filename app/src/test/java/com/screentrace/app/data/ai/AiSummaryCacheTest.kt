package com.screentrace.app.data.ai

import com.screentrace.app.contract.PeriodRange
import com.screentrace.app.contract.PeriodType
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 2.0：验证 [FileAiSummaryStore] 的持久化读写、按时间淘汰上限与坏文件容错。
 */
class AiSummaryCacheTest {

    @Test
    fun `persists and reloads cached summaries and evicts oldest beyond maxEntries`() = runTest {
        val dir = kotlin.io.path.createTempDirectory("ai-cache-").toFile()
        try {
            val file = File(dir, "ai_summaries.json")
            val store = FileAiSummaryStore(file = file, maxEntries = 2)

            store.put(
                AiCachedSummary(
                    rangeKey = "WEEK_2026-12-07_2026-12-13",
                    content = "第 1 周点评",
                    reasoning = "思考过程 1",
                    model = "deepseek-chat",
                    styleId = AiAnalysisStyle.BALANCED.id,
                    generatedAtMs = 1_000L
                )
            )
            store.put(
                AiCachedSummary(
                    rangeKey = "WEEK_2026-12-14_2026-12-16",
                    content = "第 2 周点评",
                    model = "gemini-2.5-flash",
                    styleId = AiAnalysisStyle.SLEEP.id,
                    generatedAtMs = 2_000L
                )
            )
            store.put(
                AiCachedSummary(
                    rangeKey = "MONTH_2026-12-01_2026-12-16",
                    content = "本月点评",
                    model = "gpt-4o-mini",
                    styleId = AiAnalysisStyle.FOCUS.id,
                    generatedAtMs = 3_000L
                )
            )

            // 用新实例从磁盘读取，确认持久化且最旧记录被淘汰
            val reloaded = FileAiSummaryStore(file = file, maxEntries = 2).loadAll()
            assertEquals(2, reloaded.size)
            assertNull(reloaded["WEEK_2026-12-07_2026-12-13"])
            assertEquals("第 2 周点评", reloaded["WEEK_2026-12-14_2026-12-16"]?.content)
            assertEquals("本月点评", reloaded["MONTH_2026-12-01_2026-12-16"]?.content)

            store.remove("WEEK_2026-12-14_2026-12-16")
            assertFalse("WEEK_2026-12-14_2026-12-16" in store.loadAll())
            store.clear()
            assertTrue(store.loadAll().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `corrupt json returns empty map safely and builds stable cache keys`() = runTest {
        val dir = kotlin.io.path.createTempDirectory("ai-cache-bad-").toFile()
        try {
            val file = File(dir, "ai_summaries.json")
            file.writeText("{not valid json")
            val store = FileAiSummaryStore(file)
            assertTrue(store.loadAll().isEmpty())

            val range = PeriodRange(
                type = PeriodType.WEEK,
                start = LocalDate.of(2026, 12, 14),
                end = LocalDate.of(2026, 12, 20),
                dataEnd = LocalDate.of(2026, 12, 16)
            )
            assertEquals("WEEK_2026-12-14_2026-12-16", aiSummaryCacheKey(range))
            assertEquals("dev-2|WEEK_2026-12-14_2026-12-16", aiSummaryCacheKey(range, "dev-2"))
            assertEquals("" to range, parseSummaryCacheKey("WEEK_2026-12-14_2026-12-16"))
            assertEquals("dev-2" to range, parseSummaryCacheKey("dev-2|WEEK_2026-12-14_2026-12-16"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
