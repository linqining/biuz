package cn.biuz.android.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.biuz.android.app.ui.theme.BiuZAccent
import cn.biuz.android.app.ui.theme.BiuZAccentDim
import cn.biuz.android.app.ui.theme.BiuZSpacing
import cn.biuz.android.app.ui.theme.BiuZBgCard
import cn.biuz.android.app.ui.theme.BiuZBgCode
import cn.biuz.android.app.ui.theme.BiuZBorder
import cn.biuz.android.app.ui.theme.BiuZCodeComment
import cn.biuz.android.app.ui.theme.BiuZCodeKeyword
import cn.biuz.android.app.ui.theme.BiuZCodeNumber
import cn.biuz.android.app.ui.theme.BiuZCodeString
import cn.biuz.android.app.ui.theme.BiuZColors
import cn.biuz.android.app.ui.theme.BiuZRadius
import cn.biuz.android.app.ui.theme.BiuZText
import cn.biuz.android.app.ui.theme.BiuZText2
import cn.biuz.android.app.ui.theme.BiuZText3

/**
 * Markdown 渲染（块级 + 行内 `**粗体**` / `` `行内代码` ``）——
 * iOS `Components/TinyMarkdown.swift` 的 Compose 同构：标题/段落/列表/代码块/管道表格。
 * 代码块与表格样式对齐 iOS `CodeBlockView` / `MarkdownTableView`（等宽 + 表头底色 +
 * 横向滚动，窄屏不挤压列）。
 */
@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: Float = 14f,
    codeFontSize: Float = 12f,
    highlightQuery: String = "",
) {
    val blocks = remember(text) { MarkdownParser.parse(text) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    val headingSize = when (block.level) {
                        1 -> 22.sp
                        2 -> 17.sp
                        else -> 15.sp
                    }
                    val headingLineHeight = when (block.level) {
                        1 -> 28.sp
                        2 -> 24.sp
                        else -> 22.sp
                    }
                    Text(
                        text = inlineAnnotated(block.text, highlightQuery),
                        style = TextStyle(
                            fontSize = headingSize,
                            fontWeight = FontWeight.Bold,
                            lineHeight = headingLineHeight,
                        ),
                        color = BiuZText,
                    )
                }

                is MdBlock.Paragraph -> Text(
                    text = inlineAnnotated(block.text, highlightQuery),
                    style = TextStyle(fontSize = fontSize.sp, lineHeight = (fontSize + 8f).sp),
                    color = BiuZText,
                )

                is MdBlock.ListItem -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = BiuZSpacing.sm)
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(BiuZText3),
                    )
                    Text(
                        text = inlineAnnotated(block.text, highlightQuery),
                        style = TextStyle(fontSize = fontSize.sp, lineHeight = (fontSize + 8f).sp),
                        color = BiuZText,
                        modifier = Modifier.weight(1f),
                    )
                }

                is MdBlock.Code -> CodeBlock(block, codeFontSize)

                is MdBlock.Table -> MarkdownTable(block, codeFontSize, highlightQuery)
            }
        }
    }
}

@Composable
private fun CodeBlock(block: MdBlock.Code, codeFontSize: Float) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(block.code) { mutableStateOf(false) }
    val palette = BiuZColors.current
    val highlighted = remember(block.code, block.language, palette) {
        highlightCodeAnnotated(block.code, block.language)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(BiuZRadius.medium)
            .background(BiuZBgCode)
            .border(1.dp, BiuZBorder, BiuZRadius.medium),
    ) {
        val preview = cn.biuz.android.app.ui.theme.CodePreviewScale.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = BiuZSpacing.md, vertical = BiuZSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BiuZSpacing.xs),
        ) {
            Text(
                text = block.language.orEmpty(),
                style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                color = BiuZText3,
                modifier = Modifier.weight(1f),
            )
            // U-09：代码块内一键切换 [自动换行]
            Text(
                text = androidx.compose.ui.res.stringResource(
                    if (preview.wrapLongLines) cn.biuz.android.app.R.string.code_wrap_on
                    else cn.biuz.android.app.R.string.code_wrap_off,
                ),
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                color = if (preview.wrapLongLines) BiuZAccent else BiuZText3,
                modifier = Modifier
                    .clip(BiuZRadius.small)
                    .clickable {
                        cn.biuz.android.app.ui.theme.CodePreviewScale.current =
                            preview.copy(wrapLongLines = !preview.wrapLongLines)
                    }
                    .padding(horizontal = BiuZSpacing.xs, vertical = BiuZSpacing.xxs),
            )
            Text(
                text = if (copied) {
                    androidx.compose.ui.res.stringResource(cn.biuz.android.app.R.string.chat_msg_copied)
                } else {
                    androidx.compose.ui.res.stringResource(cn.biuz.android.app.R.string.chat_msg_copy)
                },
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                color = if (copied) BiuZAccent else BiuZText3,
                modifier = Modifier
                    .clip(BiuZRadius.small)
                    .clickable {
                        clipboard.setText(AnnotatedString(block.code))
                        copied = true
                    }
                    .padding(horizontal = BiuZSpacing.xs, vertical = BiuZSpacing.xxs),
            )
        }
        val effectiveSp = cn.biuz.android.app.ui.theme.CodePreviewScale.fixedSp(preview.fontSizePx)
        val effectiveLineHeight = cn.biuz.android.app.ui.theme.CodePreviewScale.fixedSp(preview.fontSizePx + 6)
        val scroll = rememberScrollState()
        Text(
            text = highlighted,
            modifier = Modifier
                .fillMaxWidth()
                // U-09：关闭自动换行时横向滚动容器保留 16dp 左右安全区，防手势返回冲突
                .then(
                    if (preview.wrapLongLines) {
                        Modifier.padding(horizontal = BiuZSpacing.md, vertical = BiuZSpacing.sm)
                    } else {
                        Modifier
                            .padding(horizontal = BiuZSpacing.lg)
                            .horizontalScroll(scroll)
                            .padding(vertical = BiuZSpacing.sm)
                    },
                ),
            style = TextStyle(
                fontSize = effectiveSp,
                lineHeight = effectiveLineHeight,
                fontFamily = FontFamily.Monospace,
            ),
            color = BiuZText2,
            softWrap = preview.wrapLongLines,
        )
    }
}

private val CODE_SYNTAX_KEYWORDS = mapOf(
    "swift" to setOf("let", "var", "func", "class", "struct", "enum", "protocol", "import", "if", "else", "guard", "switch", "case", "for", "while", "return", "self", "nil", "true", "false", "try", "catch", "async", "await", "private", "public", "static"),
    "kotlin" to setOf("val", "var", "fun", "class", "object", "interface", "enum", "data", "sealed", "if", "else", "when", "for", "while", "return", "null", "true", "false", "try", "catch", "import", "package", "suspend", "override", "private", "internal", "public"),
    "typescript" to setOf("const", "let", "var", "function", "class", "interface", "type", "enum", "return", "if", "else", "for", "while", "switch", "case", "try", "catch", "async", "await", "import", "export", "from", "null", "undefined", "true", "false"),
    "python" to setOf("def", "class", "import", "from", "as", "if", "elif", "else", "for", "while", "return", "try", "except", "with", "async", "await", "None", "True", "False", "lambda", "pass", "yield"),
    "go" to setOf("func", "package", "import", "type", "struct", "interface", "var", "const", "if", "else", "for", "range", "return", "switch", "case", "defer", "go", "nil", "true", "false"),
    "sql" to setOf("SELECT", "FROM", "WHERE", "INSERT", "INTO", "UPDATE", "SET", "DELETE", "JOIN", "LEFT", "RIGHT", "ON", "AND", "OR", "NOT", "ORDER", "BY", "GROUP", "LIMIT"),
)

private fun highlightCodeAnnotated(code: String, language: String?): AnnotatedString {
    val lang = when (language?.trim()?.lowercase()) {
        "kt", "kotlin" -> "kotlin"
        "swift" -> "swift"
        "ts", "tsx", "typescript", "js", "jsx", "javascript" -> "typescript"
        "py", "python" -> "python"
        "go", "golang" -> "go"
        "sql", "sqlite", "postgres", "mysql" -> "sql"
        else -> null
    } ?: return AnnotatedString(code)
    val kwSet = CODE_SYNTAX_KEYWORDS[lang].orEmpty()
    val commentStyle = SpanStyle(color = BiuZCodeComment)
    val stringStyle = SpanStyle(color = BiuZCodeString)
    val keywordStyle = SpanStyle(color = BiuZCodeKeyword, fontWeight = FontWeight.SemiBold)
    val numberStyle = SpanStyle(color = BiuZCodeNumber)
    return buildAnnotatedString {
        append(code)
        var i = 0
        val n = code.length
        while (i < n) {
            val ch = code[i]
            if (ch == '/' && i + 1 < n && code[i + 1] == '/') {
                val end = code.indexOf('\n', i).let { if (it < 0) n else it }
                addStyle(commentStyle, i, end)
                i = end
                continue
            }
            if (ch == '#' && lang == "python") {
                val end = code.indexOf('\n', i).let { if (it < 0) n else it }
                addStyle(commentStyle, i, end)
                i = end
                continue
            }
            if (ch == '"' || ch == '\'') {
                var j = i + 1
                while (j < n && code[j] != '\n') {
                    if (code[j] == '\\') { j += 2; continue }
                    if (code[j] == ch) { j += 1; break }
                    j += 1
                }
                addStyle(stringStyle, i, j.coerceAtMost(n))
                i = j
                continue
            }
            if (ch.isDigit() && (i == 0 || (!code[i - 1].isLetterOrDigit() && code[i - 1] != '_'))) {
                var j = i
                while (j < n && (code[j].isDigit() || code[j] == '.' || code[j] == '_')) j += 1
                addStyle(numberStyle, i, j)
                i = j
                continue
            }
            if (ch.isLetter() || ch == '_') {
                var j = i + 1
                while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j += 1
                val word = code.substring(i, j)
                val hit = if (lang == "sql") word.uppercase() in kwSet else word in kwSet
                if (hit) addStyle(keywordStyle, i, j)
                i = j
                continue
            }
            i += 1
        }
    }
}

/** 管道表格：表头强调底色 + 行分隔线 + 单列滚动容器（列对齐与 iOS MarkdownTableView 同构）。 */
@Composable
private fun MarkdownTable(block: MdBlock.Table, cellFontSize: Float, highlightQuery: String = "") {
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(BiuZRadius.medium)
            .background(BiuZBgCard)
            .border(1.dp, BiuZBorder, BiuZRadius.medium),
    ) {
        Column(modifier = Modifier.horizontalScroll(scroll)) {
            Row(
                modifier = Modifier
                    .background(BiuZBgCode)
                    .padding(horizontal = BiuZSpacing.md, vertical = BiuZSpacing.tiny),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                block.header.forEach { cell ->
                    Text(
                        text = inlineAnnotated(cell, highlightQuery),
                        style = TextStyle(
                            fontSize = cellFontSize.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = BiuZText,
                    )
                }
            }
            block.rows.forEach { row ->
                Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(BiuZBorder))
                Row(
                    modifier = Modifier.padding(horizontal = BiuZSpacing.md, vertical = BiuZSpacing.tiny),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    row.forEach { cell ->
                        Text(
                            text = inlineAnnotated(cell, highlightQuery),
                            style = TextStyle(fontSize = cellFontSize.sp, fontFamily = FontFamily.Monospace),
                            color = BiuZText2,
                        )
                    }
                }
            }
        }
    }
}

fun plainHighlightedAnnotated(
    text: String,
    highlightQuery: String,
    highlightBackground: Color = BiuZAccentDim,
): AnnotatedString {
    val q = highlightQuery.trim()
    if (q.isEmpty() || text.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        appendHighlightedSegment(text, q, highlightBackground)
    }
}

private fun AnnotatedString.Builder.appendHighlightedSegment(
    segment: String,
    query: String,
    highlightBackground: Color,
) {
    if (query.isEmpty() || segment.isEmpty()) {
        append(segment)
        return
    }
    var cursor = 0
    while (cursor < segment.length) {
        val hit = segment.indexOf(query, startIndex = cursor, ignoreCase = true)
        if (hit < 0) {
            append(segment.substring(cursor))
            break
        }
        if (hit > cursor) {
            append(segment.substring(cursor, hit))
        }
        pushStyle(SpanStyle(background = highlightBackground))
        append(segment.substring(hit, hit + query.length))
        pop()
        cursor = hit + query.length
    }
}

/**
 * 行内标记 → AnnotatedString：`**粗体**` 与 `` `行内代码` ``（iOS `inline(_:)` 同口径扫描）。
 * 未闭合标记按字面量保留（流式半截文本不吞字符）。
 */
fun inlineAnnotated(
    text: String,
    highlightQuery: String = "",
    highlightBackground: Color = BiuZAccentDim,
): AnnotatedString = buildAnnotatedString {
    val q = highlightQuery.trim()
    var index = 0
    val buffer = StringBuilder()
    fun flush() {
        if (buffer.isNotEmpty()) {
            appendHighlightedSegment(buffer.toString(), q, highlightBackground)
            buffer.clear()
        }
    }
    while (index < text.length) {
        when {
            // **粗体**（先匹配双星，避免被单星规则拆开）
            text.startsWith("**", index) -> {
                val close = text.indexOf("**", index + 2)
                if (close < 0 || close == index + 2) {
                    buffer.append("*")
                    index += 1
                } else {
                    flush()
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    appendHighlightedSegment(text.substring(index + 2, close), q, highlightBackground)
                    pop()
                    index = close + 2
                }
            }
            // *斜体*
            text[index] == '*' -> {
                val close = text.indexOf('*', index + 1)
                if (close < 0 || close == index + 1) {
                    buffer.append('*')
                    index += 1
                } else {
                    flush()
                    pushStyle(SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic))
                    appendHighlightedSegment(text.substring(index + 1, close), q, highlightBackground)
                    pop()
                    index = close + 1
                }
            }
            // `行内代码`
            text[index] == '`' -> {
                val close = text.indexOf('`', index + 1)
                if (close < 0) {
                    buffer.append('`')
                    index += 1
                } else {
                    flush()
                    pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = BiuZBgCode))
                    appendHighlightedSegment(text.substring(index + 1, close), q, highlightBackground)
                    pop()
                    index = close + 1
                }
            }
            else -> {
                buffer.append(text[index])
                index += 1
            }
        }
    }
    flush()
}
