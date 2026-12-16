package com.screentrace.app.uikit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Bullet(val marker: String, val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data object Divider : MdBlock
}

/**
 * 轻量纯 Compose Markdown 渲染器（零外部依赖，适配 Fresh 主题与大字体缩放）。
 * 支持 `# / ## / ###` 标题、`- / * / 1.` 列表、`>` 引用、`---` 分割线以及行内粗体/斜体/行内代码。
 */
@Composable
fun SimpleMarkdownText(
    markdown: String,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val baseBodyStyle = remember(palette.onSurface) {
        FreshType.body.copy(lineHeight = 22.sp, color = palette.onSurface)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    val style = when (block.level) {
                        1, 2 -> FreshType.sectionTitle.copy(fontSize = 16.sp, color = palette.onSurface)
                        else -> FreshType.body.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp, color = palette.onSurface)
                    }
                    Text(
                        text = buildInlineMarkdown(
                            text = block.text,
                            strongColor = palette.onSurface,
                            codeBg = palette.surfaceVariant,
                            codeColor = palette.primary
                        ),
                        style = style,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                is MdBlock.Bullet -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = block.marker,
                            style = FreshType.body.copy(fontWeight = FontWeight.Bold, lineHeight = 22.sp),
                            color = palette.primary
                        )
                        Text(
                            text = buildInlineMarkdown(
                                text = block.text,
                                strongColor = palette.onSurface,
                                codeBg = palette.surfaceVariant,
                                codeColor = palette.primary
                            ),
                            style = baseBodyStyle,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MdBlock.Quote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.surfaceVariant.copy(alpha = 0.55f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp))
                                .background(palette.primary.copy(alpha = 0.65f))
                        )
                        Text(
                            text = buildInlineMarkdown(
                                text = block.text,
                                strongColor = palette.onSurface,
                                codeBg = palette.surface,
                                codeColor = palette.primary
                            ),
                            style = FreshType.body.copy(lineHeight = 21.sp, color = palette.onSurfaceVariant),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MdBlock.Paragraph -> {
                    Text(
                        text = buildInlineMarkdown(
                            text = block.text,
                            strongColor = palette.onSurface,
                            codeBg = palette.surfaceVariant,
                            codeColor = palette.primary
                        ),
                        style = baseBodyStyle
                    )
                }
                MdBlock.Divider -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(palette.track)
                    )
                }
            }
        }
    }
}

private val ORDERED_LIST_REGEX = Regex("""^(\d{1,2})\.\s+(.+)$""")
private val DIVIDER_REGEX = Regex("""^(-{3,}|\*{3,}|_{3,})$""")

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.replace("\r\n", "\n").replace("\r", "\n").lines()
    val blocks = ArrayList<MdBlock>()
    val paraBuf = StringBuilder()

    fun flushParagraph() {
        val text = paraBuf.toString().trim()
        if (text.isNotEmpty()) {
            blocks.add(MdBlock.Paragraph(text))
        }
        paraBuf.setLength(0)
    }

    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) {
            flushParagraph()
            continue
        }
        if (DIVIDER_REGEX.matches(trimmed)) {
            flushParagraph()
            blocks.add(MdBlock.Divider)
            continue
        }
        val headingLevel = when {
            trimmed.startsWith("### ") -> 3
            trimmed.startsWith("## ") -> 2
            trimmed.startsWith("# ") -> 1
            else -> 0
        }
        if (headingLevel > 0) {
            flushParagraph()
            blocks.add(MdBlock.Heading(headingLevel, trimmed.substring(headingLevel + 1).trim()))
            continue
        }
        if (trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ")) {
            flushParagraph()
            blocks.add(MdBlock.Bullet("•", trimmed.substring(2).trim()))
            continue
        }
        val ordMatch = ORDERED_LIST_REGEX.matchEntire(trimmed)
        if (ordMatch != null) {
            flushParagraph()
            blocks.add(MdBlock.Bullet("${ordMatch.groupValues[1]}.", ordMatch.groupValues[2].trim()))
            continue
        }
        if (trimmed.startsWith(">")) {
            flushParagraph()
            blocks.add(MdBlock.Quote(trimmed.removePrefix(">").trim()))
            continue
        }

        if (paraBuf.isNotEmpty()) paraBuf.append('\n')
        paraBuf.append(trimmed)
    }
    flushParagraph()
    return blocks
}

private fun buildInlineMarkdown(
    text: String,
    strongColor: Color,
    codeBg: Color,
    codeColor: Color
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val n = text.length
    while (i < n) {
        when {
            i + 1 < n && text[i] == '*' && text[i + 1] == '*' -> {
                val close = text.indexOf("**", startIndex = i + 2)
                if (close > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = strongColor)) {
                        append(text.substring(i + 2, close))
                    }
                    i = close + 2
                } else {
                    append("**")
                    i += 2
                }
            }
            text[i] == '`' -> {
                val close = text.indexOf('`', startIndex = i + 1)
                if (close > i + 1) {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = codeBg,
                            color = codeColor
                        )
                    ) {
                        append(" ${text.substring(i + 1, close)} ")
                    }
                    i = close + 1
                } else {
                    append('`')
                    i += 1
                }
            }
            text[i] == '*' && (i + 1 >= n || text[i + 1] != ' ') -> {
                val close = text.indexOf('*', startIndex = i + 1)
                if (close > i + 1 && text[close - 1] != ' ') {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(text.substring(i + 1, close))
                    }
                    i = close + 1
                } else {
                    append('*')
                    i += 1
                }
            }
            else -> {
                append(text[i])
                i += 1
            }
        }
    }
}
