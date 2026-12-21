package cn.zhupi.android.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.zhupi.android.app.ui.common.horizontalEdgeFade
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiAccentDim
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgCode
import cn.zhupi.android.app.ui.theme.ZhupiBlue
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiCodeComment
import cn.zhupi.android.app.ui.theme.ZhupiCodeKeyword
import cn.zhupi.android.app.ui.theme.ZhupiCodeNumber
import cn.zhupi.android.app.ui.theme.ZhupiCodeString
import cn.zhupi.android.app.ui.theme.ZhupiColors
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3

/**
 * Markdown 渲染——iOS `Components/TinyMarkdown.swift` 的 Compose 同构：标题/段落/有序·无序·
 * 任务·嵌套列表/引用块/代码块/管道表格/分割线 + 行内粗体·斜体·删除线·代码·链接。
 *
 * 2026-12-21 重写（用户报障「表格没有竖线区分不开」+「主会话界面每个渲染组件都要检查和
 * 优化」）。旧版每行各成一段、表格逐行各排各的（列不对齐且无竖线）、无有序/嵌套列表与引用块。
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
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.tiny)) {
        blocks.forEach { block ->
            MdBlockView(block, fontSize, codeFontSize, highlightQuery, listDepth = 0)
        }
    }
}

/** 字阶只用 8 档（10/11/12/13/14/15/17/22） */
private fun headingSize(level: Int): Int = when (level) {
    1 -> 22
    2 -> 17
    3, 4 -> 15
    else -> 13
}

private fun headingLineHeight(level: Int): Int = when (level) {
    1 -> 28
    2 -> 24
    else -> 22
}

@Composable
private fun MdBlockView(
    block: MdBlock,
    fontSize: Float,
    codeFontSize: Float,
    highlightQuery: String,
    listDepth: Int,
) {
    when (block) {
        is MdBlock.Heading -> Text(
            text = inlineAnnotated(block.inlines, highlightQuery),
            // 标题上方留白：连续多级标题 / 标题后接正文都与正文行距区分得开
            modifier = Modifier.padding(top = if (block.level <= 2) ZhupiSpacing.sm else ZhupiSpacing.xs),
            style = TextStyle(
                fontSize = headingSize(block.level).sp,
                fontWeight = if (block.level <= 3) FontWeight.Bold else FontWeight.SemiBold,
                lineHeight = headingLineHeight(block.level).sp,
            ),
            color = ZhupiText,
        )

        is MdBlock.Paragraph -> Text(
            text = inlineAnnotated(block.inlines, highlightQuery),
            style = TextStyle(fontSize = fontSize.sp, lineHeight = (fontSize + 8f).sp),
            color = ZhupiText,
        )

        is MdBlock.ListBlock -> Column(
            modifier = Modifier.fillMaxWidth().testTag("05-md-list"),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xxs),
        ) {
            block.items.forEachIndexed { offset, item ->
                MdListRow(
                    item = item,
                    marker = if (block.ordered) "${block.start + offset}." else null,
                    fontSize = fontSize,
                    codeFontSize = codeFontSize,
                    highlightQuery = highlightQuery,
                    depth = listDepth,
                )
            }
        }

        is MdBlock.Blockquote -> Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).testTag("05-md-quote"),
        ) {
            // 引用竖条：IntrinsicSize.Min 让竖条撑满本段高度
            Box(
                Modifier
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(ZhupiAccent.copy(alpha = ZhupiAlpha.half)),
            )
            Column(
                Modifier.padding(start = ZhupiSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.tiny),
            ) {
                block.children.forEach { child ->
                    MdBlockView(child, fontSize, codeFontSize, highlightQuery, listDepth)
                }
            }
        }

        is MdBlock.Code -> CodeBlock(block, codeFontSize)

        is MdBlock.Table -> MarkdownTable(block, highlightQuery)

        MdBlock.Rule -> HorizontalDivider(
            modifier = Modifier.fillMaxWidth().padding(vertical = ZhupiSpacing.sm),
            thickness = 1.dp,
            color = ZhupiBorder,
        )
    }
}

/**
 * 列表项：标记列 + 正文 + 缩进的子块（嵌套列表 / 项内段落）。标记与正文用同一行高 →
 * 顶对齐即首行基线对齐。
 */
@Composable
private fun MdListRow(
    item: MdListItem,
    marker: String?,
    fontSize: Float,
    codeFontSize: Float,
    highlightQuery: String,
    depth: Int,
) {
    val bodyLineHeight = (fontSize + 8f).sp
    Row(modifier = Modifier.fillMaxWidth()) {
        when {
            item.checked != null -> Icon(
                imageVector = if (item.checked) Icons.Filled.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                contentDescription = null,
                tint = if (item.checked) ZhupiAccent else ZhupiText3,
                // 与首行视觉居中：正文行高 22sp − 图标 16dp 的一半
                modifier = Modifier.padding(top = ZhupiSpacing.xs).width(16.dp).height(16.dp),
            )
            marker != null -> Text(
                text = marker,
                style = TextStyle(fontSize = 13.sp, lineHeight = bodyLineHeight, fontWeight = FontWeight.Medium),
                color = ZhupiText3,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 22.dp),
            )
            // 项目符号按嵌套深度轮换字形（• ◦ ▪），实心/空心区分层级
            else -> Text(
                text = when (depth % 3) {
                    0 -> "•"
                    1 -> "◦"
                    else -> "▪"
                },
                style = TextStyle(fontSize = 15.sp, lineHeight = bodyLineHeight),
                color = if (depth % 3 == 0) ZhupiAccent else ZhupiText3,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(16.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f).padding(start = ZhupiSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.tiny),
        ) {
            if (item.inlines.isNotEmpty()) {
                Text(
                    text = inlineAnnotated(item.inlines, highlightQuery),
                    style = TextStyle(fontSize = fontSize.sp, lineHeight = bodyLineHeight),
                    color = ZhupiText,
                )
            }
            item.children.forEach { child ->
                Box(Modifier.padding(start = ZhupiSpacing.xs)) {
                    MdBlockView(child, fontSize, codeFontSize, highlightQuery, listDepth = depth + 1)
                }
            }
        }
    }
}

/**
 * 管道表格：真正的网格——各列按内容定宽（表头与各行同列同宽，窄屏放不下时横向滚动），
 * 列间竖线 + 行间横线分隔（用户报障「没有竖线区分不开」；web 端 HTML 表格靠列对齐分隔、
 * 只有横线，手机窄屏上竖线是必要的第二重线索）。
 */
@Composable
private fun MarkdownTable(block: MdBlock.Table, highlightQuery: String) {
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .testTag("05-md-table"),
    ) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        // 可用宽 = 容器宽 − 左右描边
        val availablePx = with(density) { maxWidth.toPx() } - with(density) { 2.dp.toPx() }
        val widths = remember(block, availablePx, density) {
            computeColumnWidths(block, availablePx, measurer, density)
        }
        val totalWidth = widths.fold(0.dp) { acc, width -> acc + width } + ((widths.size - 1).coerceAtLeast(0)).dp
        val scroll = rememberScrollState()
        Column(
            Modifier
                // 渐隐必须排在 horizontalScroll 外侧（HorizontalEdgeFade 文档：内侧时渐隐落在视口之外）
                .horizontalEdgeFade(scroll, ZhupiBgCard)
                .horizontalScroll(scroll),
        ) {
            TableRow(block.header, widths, block.aligns, header = true, highlightQuery = highlightQuery)
            block.rows.forEach { cells ->
                HorizontalDivider(modifier = Modifier.width(totalWidth), thickness = 1.dp, color = ZhupiBorder)
                TableRow(cells, widths, block.aligns, header = false, highlightQuery = highlightQuery)
            }
        }
    }
}

/**
 * 各列宽度：取该列（表头 + 各行）内容自然宽度的最大值，长单元格封顶后自动换行；
 * 总宽不足可用宽度时余量均分（撑满，web `min-w-full` 同义），超出则保持自然宽横向滚动。
 */
private fun computeColumnWidths(
    table: MdBlock.Table,
    availablePx: Float,
    measurer: TextMeasurer,
    density: Density,
): List<Dp> {
    val count = table.columnCount
    val headerStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    val bodyStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val hPadPx = with(density) { TABLE_CELL_H_PADDING.toPx() }
    val cap = maxOf(with(density) { 72.dp.toPx() }, availablePx * 0.6f)
    fun measure(text: String, style: TextStyle): Float {
        if (text.isEmpty()) return 0f
        val layout = measurer.measure(
            text = AnnotatedString(plainCell(text)),
            style = style,
            constraints = Constraints(maxWidth = (cap - 2 * hPadPx).toInt().coerceAtLeast(24)),
        )
        return layout.size.width + 1f
    }
    val widthsPx = (0 until count).map { column ->
        var width = measure(table.header.getOrNull(column).orEmpty(), headerStyle)
        table.rows.forEach { row ->
            width = maxOf(width, measure(row.getOrNull(column).orEmpty(), bodyStyle))
        }
        minOf(width + 2 * hPadPx, cap)
    }
    val separatorPx = with(density) { 1.dp.toPx() }
    val total = widthsPx.sum() + (count - 1) * separatorPx
    val final = if (total >= availablePx) widthsPx else widthsPx.map { it + (availablePx - total) / count }
    return final.map { with(density) { it.toDp() } }
}

/** 量宽用纯文本：行内标记符呈样式、不占这些字符 */
internal fun plainCell(cell: String): String =
    cell.replace("\\|", "|").replace("**", "").replace("~~", "").replace("`", "")

private val TABLE_CELL_H_PADDING = 8.dp
private val TABLE_CELL_V_PADDING = 6.dp
private val TABLE_SEPARATOR = 1.dp

@Composable
private fun TableRow(
    cells: List<String>,
    widths: List<Dp>,
    aligns: List<MdAlignment>,
    header: Boolean,
    highlightQuery: String,
) {
    Row(
        Modifier
            .height(IntrinsicSize.Min)
            .then(if (header) Modifier.background(ZhupiBgCode) else Modifier),
    ) {
        widths.forEachIndexed { column, width ->
            val align = aligns.getOrNull(column) ?: MdAlignment.Leading
            Text(
                text = inlineAnnotated(
                    MarkdownParser.parseInline(cells.getOrNull(column).orEmpty()),
                    highlightQuery,
                ),
                style = TextStyle(
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
                    textAlign = when (align) {
                        MdAlignment.Leading -> TextAlign.Start
                        MdAlignment.Center -> TextAlign.Center
                        MdAlignment.Trailing -> TextAlign.End
                    },
                ),
                color = if (header) ZhupiText else ZhupiText2,
                modifier = Modifier
                    .width(width)
                    .padding(horizontal = TABLE_CELL_H_PADDING, vertical = TABLE_CELL_V_PADDING),
            )
            if (column < widths.lastIndex) {
                // 竖向分隔线撑满行高（IntrinsicSize.Min）
                Box(Modifier.width(TABLE_SEPARATOR).fillMaxHeight().background(ZhupiBorder))
            }
        }
    }
}

@Composable
private fun CodeBlock(block: MdBlock.Code, codeFontSize: Float) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(block.code) { mutableStateOf(false) }
    val palette = ZhupiColors.current
    val highlighted = remember(block.code, block.language, palette) {
        highlightCodeAnnotated(block.code, block.language)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCode)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium),
    ) {
        val preview = cn.zhupi.android.app.ui.theme.CodePreviewScale.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
        ) {
            Text(
                text = block.language.orEmpty(),
                style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                color = ZhupiText3,
                modifier = Modifier.weight(1f),
            )
            // U-09：代码块内一键切换 [自动换行]
            Text(
                text = androidx.compose.ui.res.stringResource(
                    if (preview.wrapLongLines) cn.zhupi.android.app.R.string.code_wrap_on
                    else cn.zhupi.android.app.R.string.code_wrap_off,
                ),
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                color = if (preview.wrapLongLines) ZhupiAccent else ZhupiText3,
                modifier = Modifier
                    .clip(ZhupiRadius.small)
                    .clickable {
                        cn.zhupi.android.app.ui.theme.CodePreviewScale.current =
                            preview.copy(wrapLongLines = !preview.wrapLongLines)
                    }
                    .padding(horizontal = ZhupiSpacing.xs, vertical = ZhupiSpacing.xxs),
            )
            Text(
                text = if (copied) {
                    androidx.compose.ui.res.stringResource(cn.zhupi.android.app.R.string.chat_msg_copied)
                } else {
                    androidx.compose.ui.res.stringResource(cn.zhupi.android.app.R.string.chat_msg_copy)
                },
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                color = if (copied) ZhupiAccent else ZhupiText3,
                modifier = Modifier
                    .clip(ZhupiRadius.small)
                    .clickable {
                        clipboard.setText(AnnotatedString(block.code))
                        copied = true
                    }
                    .padding(horizontal = ZhupiSpacing.xs, vertical = ZhupiSpacing.xxs),
            )
        }
        val effectiveSp = cn.zhupi.android.app.ui.theme.CodePreviewScale.fixedSp(preview.fontSizePx)
        val effectiveLineHeight = cn.zhupi.android.app.ui.theme.CodePreviewScale.fixedSp(preview.fontSizePx + 6)
        val scroll = rememberScrollState()
        Text(
            text = highlighted,
            modifier = Modifier
                .fillMaxWidth()
                // U-09：关闭自动换行时横向滚动容器保留 16dp 左右安全区，防手势返回冲突
                .then(
                    if (preview.wrapLongLines) {
                        Modifier.padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                    } else {
                        // 不自动换行 = 横向滚动：溢出侧渐隐（长行硬切在卡缘看不出还能横滑；
                        // iOS CodeBlockView 同批接入 EdgeFadedHorizontalStrip，r22 渲染走查清查）。
                        // 渐隐排 horizontalScroll 外侧（HorizontalEdgeFade 顺序要求）
                        Modifier
                            .padding(horizontal = ZhupiSpacing.lg)
                            .horizontalEdgeFade(scroll, ZhupiBgCode)
                            .horizontalScroll(scroll)
                            .padding(vertical = ZhupiSpacing.sm)
                    },
                ),
            style = TextStyle(
                fontSize = effectiveSp,
                lineHeight = effectiveLineHeight,
                fontFamily = FontFamily.Monospace,
            ),
            color = ZhupiText2,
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
    val commentStyle = SpanStyle(color = ZhupiCodeComment)
    val stringStyle = SpanStyle(color = ZhupiCodeString)
    val keywordStyle = SpanStyle(color = ZhupiCodeKeyword, fontWeight = FontWeight.SemiBold)
    val numberStyle = SpanStyle(color = ZhupiCodeNumber)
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

fun plainHighlightedAnnotated(
    text: String,
    highlightQuery: String,
    highlightBackground: Color = ZhupiAccentDim,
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

/** 文本入口（兼容旧调用面）：解析 + 渲染 */
fun inlineAnnotated(
    text: String,
    highlightQuery: String = "",
    highlightBackground: Color = ZhupiAccentDim,
): AnnotatedString = inlineAnnotated(MarkdownParser.parseInline(text), highlightQuery, highlightBackground)

/**
 * 行内节点 → AnnotatedString：粗体 / 斜体 / 删除线 / 行内代码 / 链接（LinkAnnotation.Url，
 * Material3 Text 自动可点）+ 搜索关键词底色高亮（未闭合标记按字面量保留）。
 */
fun inlineAnnotated(
    nodes: List<MdInline>,
    highlightQuery: String = "",
    highlightBackground: Color = ZhupiAccentDim,
): AnnotatedString = buildAnnotatedString {
    val q = highlightQuery.trim()
    fun render(list: List<MdInline>) {
        for (node in list) {
            when (node) {
                is MdInline.Text -> appendHighlightedSegment(node.text, q, highlightBackground)
                MdInline.LineBreak -> append('\n')
                is MdInline.Code -> {
                    pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = ZhupiBgCode, color = ZhupiAccent))
                    appendHighlightedSegment(node.code, q, highlightBackground)
                    pop()
                }
                is MdInline.Strong -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    render(node.children)
                    pop()
                }
                is MdInline.Emphasis -> {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    render(node.children)
                    pop()
                }
                is MdInline.Strike -> {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                    render(node.children)
                    pop()
                }
                is MdInline.Link -> {
                    pushStyle(SpanStyle(color = ZhupiBlue))
                    withLink(LinkAnnotation.Url(node.url)) {
                        render(node.children)
                    }
                    pop()
                }
                is MdInline.Image -> {
                    append("🖼 ")
                    render(listOf(MdInline.Link(listOf(MdInline.Text(node.alt.ifEmpty { node.url })), node.url)))
                }
            }
        }
    }
    render(nodes)
}
