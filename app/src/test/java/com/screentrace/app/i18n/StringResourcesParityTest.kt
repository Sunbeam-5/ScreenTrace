package com.screentrace.app.i18n

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Phase 5（A3）：中英文 `strings.xml` 键名、占位符与翻译洁净度守卫测试（纯 JVM）。
 *
 * 1. `res/values/strings.xml` 与 `res/values-en/strings.xml` 必须 100% 键名对齐；
 * 2. 所有带 printf 占位符（`%1$s` / `%2$d` 等）的词条占位符集合与类型必须 100% 一致；
 * 3. 两份文件均不得出现空词条；
 * 4. `res/values-en/strings.xml` 除白名单（`lang_zh_cn`）外不得残留任何 CJK 字符。
 */
class StringResourcesParityTest {

    private val placeholderRegex = Regex("""%(?:\d+\$)?[-#+0,(]*(?:\d+)?(?:\.\d+)?[sdifxXoegGaAcbBhH]""")
    private val cjkRegex = Regex("""[\u4E00-\u9FFF]""")
    private val cjkAllowlistInEn = setOf("lang_zh_cn")

    private fun resolveResFile(relative: String): File {
        val candidates = listOf(
            File("src/main/res/$relative"),
            File("app/src/main/res/$relative")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Cannot locate resource file: $relative (cwd=${File(".").absolutePath})")
    }

    private fun parseStringsXml(file: File): LinkedHashMap<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            val name = el.getAttribute("name")
            assertFalse("Duplicate string key '$name' in ${file.path}", name in map)
            map[name] = el.textContent
        }
        return map
    }

    @Test
    fun `中英文strings_xml键名100百分比对齐且无空串`() {
        val zh = parseStringsXml(resolveResFile("values/strings.xml"))
        val en = parseStringsXml(resolveResFile("values-en/strings.xml"))

        assertTrue("values/strings.xml must not be empty", zh.isNotEmpty())
        val missingInEn = zh.keys - en.keys
        val extraInEn = en.keys - zh.keys
        assertEquals("Missing keys in values-en/strings.xml", emptySet<String>(), missingInEn)
        assertEquals("Extra keys in values-en/strings.xml", emptySet<String>(), extraInEn)

        zh.forEach { (k, v) -> assertTrue("Blank zh value for key '$k'", v.isNotBlank()) }
        en.forEach { (k, v) -> assertTrue("Blank en value for key '$k'", v.isNotBlank()) }
    }

    @Test
    fun `中英文占位符集合与类型严格一致`() {
        val zh = parseStringsXml(resolveResFile("values/strings.xml"))
        val en = parseStringsXml(resolveResFile("values-en/strings.xml"))

        zh.forEach { (key, zhVal) ->
            val enVal = en.getValue(key)
            val zhPlaceholders = placeholderRegex.findAll(zhVal.replace("%%", "")).map { it.value }.sorted().toList()
            val enPlaceholders = placeholderRegex.findAll(enVal.replace("%%", "")).map { it.value }.sorted().toList()
            assertEquals(
                "Placeholder mismatch for key '$key': zh='$zhVal', en='$enVal'",
                zhPlaceholders,
                enPlaceholders
            )
        }
    }

    @Test
    fun `英文strings_xml除白名单外无残留中文字符`() {
        val en = parseStringsXml(resolveResFile("values-en/strings.xml"))
        val offenders = en.filter { (key, value) ->
            key !in cjkAllowlistInEn && cjkRegex.containsMatchIn(value)
        }
        assertEquals("Unexpected CJK characters in values-en/strings.xml", emptyMap<String, String>(), offenders)
    }
}
