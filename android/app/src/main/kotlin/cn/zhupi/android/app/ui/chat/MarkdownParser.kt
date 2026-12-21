package cn.zhupi.android.app.ui.chat

/**
 * 轻量 Markdown（CommonMark + GFM 常用子集）解析——iOS `Components/TinyMarkdown.swift` 的同构移植
 * （两端同一算法、同一份样张 `StubRenderSample` / `RenderSample` 的解析单测把门）。
 *
 * 块级：ATX 标题（1–6）/ 段落（软换行保留）/ 有序·无序·任务·嵌套列表 / 引用块（可嵌套）/
 * 围栏代码块（``` 与 ~~~）/ GFM 管道表格（列对齐、转义管道、代码段内管道）/ 分割线。
 * 行内：**粗体**、*斜体*、***粗斜体***、~~删除线~~、`代码`、[链接](url)、![图片](url)、
 * 裸链接、反斜杠转义。
 *
 * 2026-12-21 重写（用户报障「表格没有竖线区分不开」+「主会话界面每个渲染组件都要检查和优化」）。
 * 旧版：每行各成一段、表格逐行各排各的（列不对齐且无竖线）、无有序/嵌套/任务列表、
 * 无引用块/分割线/链接/删除线。
 */

/** 行内节点 */
sealed interface MdInline {
    data class Text(val text: String) : MdInline
    data class Code(val code: String) : MdInline
    data class Strong(val children: List<MdInline>) : MdInline
    data class Emphasis(val children: List<MdInline>) : MdInline
    data class Strike(val children: List<MdInline>) : MdInline
    data class Link(val children: List<MdInline>, val url: String) : MdInline
    /** 会话流里图片按链接呈「alt · url」（附件有独立上传通道） */
    data class Image(val alt: String, val url: String) : MdInline
    /** 段落内换行（聊天场景软/硬换行同呈现：保留作者换行） */
    data object LineBreak : MdInline
}

enum class MdAlignment { Leading, Center, Trailing }

data class MdListItem(
    val inlines: List<MdInline>,
    /** 任务列表项（`- [ ]` / `- [x]`）；null = 普通列表项 */
    val checked: Boolean? = null,
    val children: List<MdBlock> = emptyList(),
)

sealed interface MdBlock {
    data class Heading(val level: Int, val inlines: List<MdInline>) : MdBlock
    data class Paragraph(val inlines: List<MdInline>) : MdBlock
    data class ListBlock(val ordered: Boolean, val start: Int, val items: List<MdListItem>) : MdBlock
    data class Blockquote(val children: List<MdBlock>) : MdBlock
    data class Code(val language: String?, val code: String) : MdBlock
    data class Table(
        val header: List<String>,
        val aligns: List<MdAlignment>,
        val rows: List<List<String>>,
    ) : MdBlock {
        val columnCount: Int get() = maxOf(header.size, 1)
    }
    data object Rule : MdBlock
}

object MarkdownParser {
    /** 流式输出时围栏可能未闭合：未闭合的 ``` 之后全部按代码块处理（不丢内容） */
    fun parse(text: String): List<MdBlock> {
        var lines = text.replace("\r\n", "\n").split("\n")
        while (lines.isNotEmpty() && lines.last().isLineBlank()) lines = lines.dropLast(1)
        return LineScanner(lines).parseBlocks()
    }

    /** 行内解析（表格单元格 / 列表项正文等独立入口） */
    fun parseInline(text: String): List<MdInline> = InlineScanner.scan(text)
}

// MARK: - 块级行扫描

private fun String.isLineBlank(): Boolean = all { it == ' ' || it == '\t' }

private class ListMarker(val ordered: Boolean, val start: Int, val prefixLength: Int)
private class Fence(val char: Char, val length: Int, val language: String?)

private class LineScanner(private val lines: List<String>) {
    private var index = 0

    fun parseBlocks(): List<MdBlock> {
        val out = ArrayList<MdBlock>()
        while (index < lines.size) {
            val line = lines[index]
            if (line.isLineBlank()) {
                index += 1
                continue
            }
            val indent = indentOf(line)
            val body = line.dropWhile { it == ' ' || it == '\t' }
            // 4 列及以上缩进不参与块标记判定（缩进代码块不做：聊天输出里更常见的是误缩进的正文）
            val fence = if (indent < 4) fenceOf(body) else null
            if (fence != null) {
                out += parseFence(fence)
                continue
            }
            val heading = if (indent < 4) headingOf(body) else null
            if (heading != null) {
                index += 1
                out += MdBlock.Heading(heading.first, MarkdownParser.parseInline(heading.second))
                continue
            }
            if (indent < 4 && isRule(body)) {
                index += 1
                out += MdBlock.Rule
                continue
            }
            if (indent < 4 && body.startsWith(">")) {
                out += parseQuote()
                continue
            }
            if (indent < 4 && listMarkerOf(body) != null) {
                out += parseList()
                continue
            }
            if (index + 1 < lines.size && tableStart(line, lines[index + 1])) {
                out += parseTable()
                continue
            }
            out += parseParagraph()
        }
        return out
    }

    private fun parseFence(fence: Fence): MdBlock {
        index += 1
        val code = ArrayList<String>()
        while (index < lines.size) {
            val line = lines[index]
            if (indentOf(line) < 4 && closesFence(line.dropWhile { it == ' ' || it == '\t' }, fence)) {
                index += 1
                break
            }
            code += line
            index += 1
        }
        return MdBlock.Code(fence.language, code.joinToString("\n"))
    }

    private fun parseQuote(): MdBlock {
        val inner = ArrayList<String>()
        while (index < lines.size) {
            val line = lines[index]
            if (line.isLineBlank()) break
            val stripped = strippingQuoteMarker(line)
            if (stripped != null) {
                inner += stripped
                index += 1
                continue
            }
            // 懒续行：未带 > 的普通文本行并入引用（空行或新块才结束）
            if (startsNewBlock(line)) break
            inner += line.trim()
            index += 1
        }
        return MdBlock.Blockquote(LineScanner(inner).parseBlocks())
    }

    private fun parseList(): MdBlock {
        val first = lines[index]
        val firstIndent = indentOf(first)
        val firstMarker = listMarkerOf(first.dropWhile { it == ' ' || it == '\t' })
            ?: return MdBlock.Paragraph(emptyList())
        val ordered = firstMarker.ordered
        val items = ArrayList<MdListItem>()
        var current: MutableList<String>? = null
        var contentIndent = 0
        while (index < lines.size) {
            val line = lines[index]
            val indent = indentOf(line)
            if (line.isLineBlank()) {
                // 空行：其后仍有属于本列表的行（项内缩进续行 / 同级新项）则不结束列表
                var continues = false
                if (index + 1 < lines.size) {
                    val next = lines[index + 1]
                    val nextIndent = indentOf(next)
                    if (!next.isLineBlank() && current != null && nextIndent >= contentIndent) {
                        continues = true
                    } else {
                        val marker = listMarkerOf(next.dropWhile { it == ' ' || it == '\t' })
                        if (marker != null && marker.ordered == ordered && nextIndent <= firstIndent + 3) continues = true
                    }
                }
                if (!continues) break
                if (current != null && index + 1 < lines.size && indentOf(lines[index + 1]) >= contentIndent) {
                    current!!.add("")
                }
                index += 1
                continue
            }
            // 缩进到达当前项内容列 = 续行 / 嵌套内容（含嵌套列表的标记行）
            if (current != null && indent >= contentIndent) {
                current!!.add(strippingIndent(line, contentIndent))
                index += 1
                continue
            }
            // 同级新项（嵌套项的标记行缩进 ≥ 内容列，已被上一分支收走）
            val marker = listMarkerOf(line.dropWhile { it == ' ' || it == '\t' })
            if (marker != null && marker.ordered == ordered && indent <= firstIndent + 3) {
                current?.let { items += makeItem(it) }
                current = mutableListOf(line.dropWhile { it == ' ' || it == '\t' }.drop(marker.prefixLength))
                contentIndent = indent + marker.prefixLength
                index += 1
                continue
            }
            if (current == null) break
            // 懒续行：未缩进的非新块文本行并入当前项
            if (startsNewBlock(line)) break
            current!!.add(line.trim())
            index += 1
        }
        current?.let { items += makeItem(it) }
        return MdBlock.ListBlock(ordered, firstMarker.start, items)
    }

    /** 列表项正文：首段作为项标题行，其余子块缩进挂在项下；任务标记 `- [ ]` / `- [x]` 单独识别 */
    private fun makeItem(content: List<String>): MdListItem {
        var checked: Boolean? = null
        val work = content.toMutableList()
        if (work.isNotEmpty()) {
            val first = work[0]
            val lower = first.lowercase()
            when {
                first.startsWith("[ ] ") -> { checked = false; work[0] = first.drop(4) }
                first == "[ ]" -> { checked = false; work[0] = "" }
                lower.startsWith("[x] ") -> { checked = true; work[0] = first.drop(4) }
                lower == "[x]" -> { checked = true; work[0] = "" }
            }
        }
        val children = LineScanner(work).parseBlocks().toMutableList()
        var inlines: List<MdInline> = emptyList()
        val firstChild = children.firstOrNull()
        if (firstChild is MdBlock.Paragraph) {
            inlines = firstChild.inlines
            children.removeAt(0)
        }
        return MdListItem(inlines, checked, children)
    }

    private fun parseTable(): MdBlock {
        val header = tableCells(lines[index]) ?: emptyList()
        val delimiters = tableCells(lines[index + 1]) ?: emptyList()
        val aligns = delimiters.map(::alignmentOf)
        index += 2
        val rows = ArrayList<List<String>>()
        while (index < lines.size && !lines[index].isLineBlank()) {
            val cells = tableCells(lines[index]) ?: break
            if (cells.isEmpty()) break
            val row = cells.take(header.size).toMutableList()
            while (row.size < header.size) row.add("")
            rows += row
            index += 1
        }
        return MdBlock.Table(header, aligns, rows)
    }

    private fun parseParagraph(): MdBlock {
        val texts = ArrayList<String>()
        while (index < lines.size) {
            val line = lines[index]
            if (line.isLineBlank()) break
            if (texts.isNotEmpty()) {
                if (startsNewBlock(line)) break
                // Setext 标题：段落下一行是 `===` / `---`
                val body = line.dropWhile { it == ' ' || it == '\t' }
                if (indentOf(line) < 4 && body.isNotEmpty() && (body.all { it == '=' } || body.all { it == '-' })) {
                    index += 1
                    return MdBlock.Heading(if (body.first() == '=') 1 else 2, joinLines(texts))
                }
            }
            texts += line.trim()
            index += 1
        }
        return MdBlock.Paragraph(joinLines(texts))
    }

    /** 段落各行以换行节点相连（软换行保留） */
    private fun joinLines(texts: List<String>): List<MdInline> {
        val out = ArrayList<MdInline>()
        texts.forEachIndexed { offset, text ->
            if (offset > 0) out += MdInline.LineBreak
            out += MarkdownParser.parseInline(text)
        }
        return out
    }

    companion object {
        fun isLineBlank(line: String): Boolean = line.all { it == ' ' || it == '\t' }

        /** 行首缩进列数（制表符按 4 列计） */
        fun indentOf(line: String): Int {
            var columns = 0
            for (ch in line) {
                if (ch == ' ') {
                    columns += 1
                } else if (ch == '\t') {
                    columns += 4 - columns % 4
                } else {
                    break
                }
            }
            return columns
        }

        /** 去掉行首至多 `columns` 列空白（制表符按 4 列计；其余内容原样——代码块不变形） */
        fun strippingIndent(line: String, columns: Int): String {
            var remaining = columns
            var out = line
            while (remaining > 0 && out.isNotEmpty()) {
                val first = out[0]
                if (first == ' ') {
                    remaining -= 1
                    out = out.drop(1)
                } else if (first == '\t') {
                    val consumed = minOf(remaining, 4)
                    remaining -= consumed
                    out = (if (consumed < 4) " ".repeat(4 - consumed) else "") + out.drop(1)
                } else {
                    break
                }
            }
            return out
        }

        /** 列表标记：`-` / `*` / `+` 或 `1.` / `1)`（其后须为空格或行尾；`1.foo` 不是列表） */
        fun listMarkerOf(body: String): ListMarker? {
            val first = body.firstOrNull() ?: return null
            if (first == '-' || first == '*' || first == '+') {
                if (body.length > 1 && body[1] != ' ' && body[1] != '\t') return null
                val spaces = body.drop(1).takeWhile { it == ' ' || it == '\t' }.length
                return ListMarker(false, 1, 1 + minOf(spaces, 4))
            }
            if (first in '0'..'9') {
                var digits = 0
                while (digits < body.length && digits < 9 && body[digits] in '0'..'9') digits += 1
                if (digits == 0 || digits >= body.length) return null
                val delimiter = body[digits]
                if (delimiter != '.' && delimiter != ')') return null
                val after = body.substring(digits + 1)
                val spaces = after.takeWhile { it == ' ' || it == '\t' }.length
                if (after.isNotEmpty() && spaces < 1) return null
                val start = body.substring(0, digits).toIntOrNull() ?: return null
                return ListMarker(true, start, digits + 1 + minOf(spaces, 4))
            }
            return null
        }

        /** 围栏标记（``` 或 ~~~，≥3 个；反引号围栏的 info 串不得再含反引号） */
        fun fenceOf(body: String): Fence? {
            val first = body.firstOrNull() ?: return null
            if (first != '`' && first != '~') return null
            val length = body.takeWhile { it == first }.length
            if (length < 3) return null
            val info = body.drop(length).trim()
            if (first == '`' && info.contains('`')) return null
            val language = info.split(' ', '\t').firstOrNull { it.isNotEmpty() }
            return Fence(first, length, language)
        }

        fun closesFence(body: String, fence: Fence): Boolean {
            val candidate = fenceOf(body) ?: return false
            return candidate.char == fence.char && candidate.length >= fence.length &&
                candidate.language == null && body.dropWhile { it == fence.char }.isLineBlank()
        }

        private val closingHashes = Regex(" +#+\\s*$")

        fun headingOf(body: String): Pair<Int, String>? {
            var level = 0
            while (level < body.length && level < 6 && body[level] == '#') level += 1
            if (level == 0) return null
            if (level < body.length && body[level] != ' ' && body[level] != '\t') return null
            var text = body.substring(level).trim()
            val closed = closingHashes.find(text)
            if (closed != null) {
                text = text.substring(0, closed.range.first).trim()
            } else if (text.all { it == '#' }) {
                text = ""
            }
            return level to text
        }

        /** 分割线：≥3 个 `-` / `*` / `_`，其间可夹空白 */
        fun isRule(body: String): Boolean {
            val first = body.firstOrNull() ?: return false
            if (first != '-' && first != '*' && first != '_') return false
            var count = 0
            for (ch in body) {
                if (ch == first) {
                    count += 1
                } else if (ch != ' ' && ch != '\t') {
                    return false
                }
            }
            return count >= 3
        }

        /** 引用行：`>` 可带 0–3 列缩进，其后可跟一个空格 */
        fun strippingQuoteMarker(line: String): String? {
            if (indentOf(line) > 3) return null
            val body = line.dropWhile { it == ' ' || it == '\t' }
            if (!body.startsWith(">")) return null
            var rest = body.drop(1)
            if (rest.startsWith(" ")) rest = rest.drop(1)
            return rest
        }

        /** 该行是否另起新块（段落/引用/列表的懒续行判定） */
        fun startsNewBlock(line: String): Boolean {
            if (indentOf(line) >= 4) return false
            val body = line.dropWhile { it == ' ' || it == '\t' }
            return fenceOf(body) != null || headingOf(body) != null || isRule(body) ||
                body.startsWith(">") || listMarkerOf(body) != null
        }

        private val DELIMITER_CELL = Regex("^:?-+:?$")

        /** 表格起始 = 表头行 + 分隔行（每格 `---`，可带首尾冒号） */
        fun tableStart(header: String, delimiter: String): Boolean {
            if (indentOf(header) >= 4 || indentOf(delimiter) >= 4) return false
            val heads = tableCells(header) ?: return false
            val delimiters = tableCells(delimiter) ?: return false
            return heads.isNotEmpty() && heads.size == delimiters.size &&
                delimiters.all { DELIMITER_CELL.matches(it) }
        }

        /** 管道行切格：首尾管道可选；`\|` 转义与代码段内的 `|` 不切列；无管道符 = 不是表格行 */
        fun tableCells(line: String): List<String>? {
            val chars = line.trim().toCharArray()
            if (chars.isEmpty()) return null
            val cells = ArrayList<String>()
            val current = StringBuilder()
            var sawPipe = false
            var i = 0
            while (i < chars.size) {
                val c = chars[i]
                if (c == '\\' && i + 1 < chars.size && chars[i + 1] == '|') {
                    current.append('|')
                    i += 2
                    continue
                }
                if (c == '`') {
                    var run = 0
                    while (i + run < chars.size && chars[i + run] == '`') run += 1
                    val closeEnd = backtickRunEnd(chars, run, i + run)
                    if (closeEnd != null) {
                        current.appendRange(chars, i, closeEnd)
                        i = closeEnd
                    } else {
                        current.appendRange(chars, i, i + run)
                        i += run
                    }
                    continue
                }
                if (c == '|') {
                    sawPipe = true
                    // 首位 / 末位管道只是边界，不切出空格（`| a | b |` → a、b）
                    if (i > 0 && i < chars.size - 1) {
                        cells += current.toString().trim()
                        current.setLength(0)
                    }
                    i += 1
                    continue
                }
                current.append(c)
                i += 1
            }
            cells += current.toString().trim()
            return if (sawPipe) cells else null
        }

        private fun backtickRunEnd(chars: CharArray, run: Int, from: Int): Int? {
            var j = from
            while (j < chars.size) {
                if (chars[j] != '`') {
                    j += 1
                    continue
                }
                var length = 0
                while (j + length < chars.size && chars[j + length] == '`') length += 1
                if (length == run) return j + length
                j += length
            }
            return null
        }

        fun alignmentOf(delimiterCell: String): MdAlignment {
            val leading = delimiterCell.startsWith(":")
            val trailing = delimiterCell.endsWith(":")
            if (leading && trailing) return MdAlignment.Center
            return if (trailing) MdAlignment.Trailing else MdAlignment.Leading
        }
    }
}

// MARK: - 行内扫描

private object InlineScanner {
    private const val ESCAPABLE = "\\`*_{}[]()#+-.!|~>"

    private class Open(val char: Char, val strong: Boolean, val nodes: MutableList<MdInline>)

    private val bareURL = Regex(
        "(?<![A-Za-z0-9_@])((?:https?://|www\\.)[^\\s<>\\[\\]「」『』【】《》，。；：！？、]+)",
        RegexOption.IGNORE_CASE,
    )
    private val angleTarget = Regex("^[A-Za-z][A-Za-z0-9+.-]*:[^\\s<>]*$")

    /** 括号链接 `[label](url)` / 图片 `![alt](url)`；`open` = `[` 的下标 */
    private fun bracketLink(chars: CharArray, open: Int): Triple<String, String, Int>? {
        var depth = 0
        var cursor = open
        var close = -1
        while (cursor < chars.size) {
            val c = chars[cursor]
            if (c == '\\') {
                cursor += 2
                continue
            }
            if (c == '[') {
                depth += 1
            } else if (c == ']') {
                depth -= 1
                if (depth == 0) {
                    close = cursor
                    break
                }
            }
            cursor += 1
        }
        if (close < 0 || close + 1 >= chars.size || chars[close + 1] != '(') return null
        val url = StringBuilder()
        var urlDepth = 1
        var k = close + 2
        while (k < chars.size) {
            val c = chars[k]
            if (c == '\\' && k + 1 < chars.size && (chars[k + 1] == '(' || chars[k + 1] == ')')) {
                url.append(chars[k + 1])
                k += 2
                continue
            }
            if (c == '(') {
                urlDepth += 1
            } else if (c == ')') {
                urlDepth -= 1
                if (urlDepth == 0) break
            }
            url.append(c)
            k += 1
        }
        if (k >= chars.size || urlDepth != 0) return null
        val target = url.toString().substringBefore(' ')
        if (target.isEmpty()) return null
        return Triple(chars.concatToString(open + 1, close), target, k + 1)
    }

    /** 尖括号自动链接 `<https://…>` */
    private fun angleAutolink(chars: CharArray, open: Int): Pair<String, Int>? {
        var close = -1
        for (j in open + 1 until minOf(chars.size, open + 2_049)) {
            if (chars[j] == '>') {
                close = j
                break
            }
        }
        if (close <= open + 1) return null
        val inner = chars.concatToString(open + 1, close)
        if (!angleTarget.matches(inner)) return null
        return inner to (close + 1)
    }

    private fun backtickRunEnd(chars: CharArray, run: Int, from: Int): Int? {
        var j = from
        while (j < chars.size) {
            if (chars[j] != '`') {
                j += 1
                continue
            }
            var length = 0
            while (j + length < chars.size && chars[j + length] == '`') length += 1
            if (length == run) return j + length
            j += length
        }
        return null
    }

    private fun tildeClose(chars: CharArray, from: Int): Int {
        var j = from
        while (j + 1 < chars.size) {
            if (chars[j] == '~' && chars[j + 1] == '~') return j
            j += 1
        }
        return -1
    }

    /** 纯文本里的裸链接 → 链接节点（尾随标点归还正文） */
    private fun linkify(text: String): List<MdInline> {
        val matches = bareURL.findAll(text).filter { it.groups[1] != null }.toList()
        if (matches.isEmpty()) return listOf(MdInline.Text(text))
        val out = ArrayList<MdInline>()
        var cursor = 0
        for (match in matches) {
            val group = match.groups[1]!!
            if (group.range.first < cursor) continue
            var url = group.value
            while (url.isNotEmpty() && url.last() in ".,;:!?、。，；：！？") url = url.dropLast(1)
            if (url.endsWith("(")) url = url.dropLast(1)
            if (url.length <= "https://".length) continue
            if (group.range.first > cursor) out += MdInline.Text(text.substring(cursor, group.range.first))
            val target = if (url.startsWith("www.", ignoreCase = true)) "https://$url" else url
            out += MdInline.Link(listOf(MdInline.Text(url)), target)
            cursor = group.range.first + url.length
        }
        if (cursor < text.length) out += MdInline.Text(text.substring(cursor))
        return out
    }

    fun scan(text: String): List<MdInline> {
        val chars = text.toCharArray()
        val out = ArrayList<MdInline>()
        val buffer = StringBuilder()
        val stack = ArrayList<Open>()

        fun emit(node: MdInline) {
            if (stack.isEmpty()) out += node else stack[stack.size - 1].nodes += node
        }
        fun flush() {
            if (buffer.isEmpty()) return
            for (node in linkify(buffer.toString())) emit(node)
            buffer.setLength(0)
        }

        var i = 0
        while (i < chars.size) {
            val c = chars[i]
            when {
                c == '\\' && i + 1 < chars.size && chars[i + 1] in ESCAPABLE -> {
                    buffer.append(chars[i + 1])
                    i += 2
                }
                c == '`' -> {
                    var run = 0
                    while (i + run < chars.size && chars[i + run] == '`') run += 1
                    val end = backtickRunEnd(chars, run, i + run)
                    if (end != null) {
                        flush()
                        var content = chars.concatToString(i + run, end - run)
                        if (content.length >= 2 && content.startsWith(" ") && content.endsWith(" ") && content.any { it != ' ' }) {
                            content = content.substring(1, content.length - 1)
                        }
                        emit(MdInline.Code(content))
                        i = end
                    } else {
                        buffer.appendRange(chars, i, i + run)
                        i += run
                    }
                }
                c == '!' && i + 1 < chars.size && chars[i + 1] == '[' -> {
                    val link = bracketLink(chars, i + 1)
                    if (link != null) {
                        flush()
                        emit(MdInline.Image(link.first, link.second))
                        i = link.third
                    } else {
                        buffer.append(c)
                        i += 1
                    }
                }
                c == '[' -> {
                    val link = bracketLink(chars, i)
                    if (link != null) {
                        flush()
                        emit(MdInline.Link(scan(link.first), link.second))
                        i = link.third
                    } else {
                        buffer.append(c)
                        i += 1
                    }
                }
                c == '<' -> {
                    val auto = angleAutolink(chars, i)
                    if (auto != null) {
                        flush()
                        emit(MdInline.Link(listOf(MdInline.Text(auto.first)), auto.first))
                        i = auto.second
                    } else {
                        buffer.append(c)
                        i += 1
                    }
                }
                c == '~' && i + 1 < chars.size && chars[i + 1] == '~' -> {
                    val close = tildeClose(chars, i + 2)
                    if (close > i + 2) {
                        flush()
                        emit(MdInline.Strike(scan(chars.concatToString(i + 2, close))))
                        i = close + 2
                    } else {
                        buffer.append("~~")
                        i += 2
                    }
                }
                c == '*' || c == '_' -> {
                    var run = 0
                    while (i + run < chars.size && chars[i + run] == c) run += 1
                    val next: Char? = if (i + run < chars.size) chars[i + run] else null
                    val previous: Char? = if (i > 0) chars[i - 1] else null
                    var canOpen = !(next?.isWhitespace() ?: true)
                    var canClose = !(previous?.isWhitespace() ?: true)
                    if (c == '_') {
                        // 词内下划线不成斜体（snake_case_name）
                        if (previous != null && previous.isLetterOrDigit()) canOpen = false
                        if (next != null && next.isLetterOrDigit()) canClose = false
                    }
                    // 闭合优先：同一位置既是左侧又是右侧定界符时（如 `**粗体**、`——粗体后
                    // 紧跟标点），栈上有匹配的起始定界符就按闭合处理
                    var matched = -1
                    if (canClose) {
                        matched = stack.indexOfLast { it.char == c && it.strong == (run >= 2) }
                        if (matched < 0) matched = stack.indexOfLast { it.char == c }
                    }
                    when {
                        matched >= 0 -> {
                            flush()
                            while (stack.size - 1 > matched) {
                                // 夹在中间的未闭合起始定界符：内容并入外层（定界符本身丢弃）
                                val orphan = stack.removeAt(stack.size - 1)
                                stack[stack.size - 1].nodes += orphan.nodes
                            }
                            val open = stack.removeAt(stack.size - 1)
                            emit(if (open.strong) MdInline.Strong(open.nodes) else MdInline.Emphasis(open.nodes))
                            i += run
                        }
                        canOpen -> {
                            flush()
                            stack += Open(c, run >= 2, ArrayList())
                            i += run
                        }
                        else -> {
                            buffer.appendRange(chars, i, i + run)
                            i += run
                        }
                    }
                }
                else -> {
                    buffer.append(c)
                    i += 1
                }
            }
        }
        flush()
        while (stack.isNotEmpty()) {
            // 未闭合的起始定界符按字面量回灌
            val orphan = stack.removeAt(stack.size - 1)
            out += MdInline.Text(if (orphan.strong) "${orphan.char}${orphan.char}" else orphan.char.toString())
            out += orphan.nodes
        }
        return out
    }
}
