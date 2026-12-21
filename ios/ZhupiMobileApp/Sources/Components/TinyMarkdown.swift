import SwiftUI
import UIKit

/// 轻量 Markdown（CommonMark + GFM 常用子集）解析与渲染。
///
/// 块级：ATX 标题（1–6）/ 段落（软换行保留）/ 有序·无序·任务·嵌套列表 / 引用块（可嵌套）/
/// 围栏代码块（``` 与 ~~~）/ GFM 管道表格（列对齐、转义管道、代码段内管道）/ 分割线。
/// 行内：**粗体**、*斜体*、***粗斜体***、~~删除线~~、`代码`、[链接](url)、![图片](url)
/// （会话流里按链接呈「alt · url」——附件有独立通道）、裸链接、反斜杠转义。
///
/// 2026-12-21 重写（用户报障「表格没有竖线区分不开」+「主会话界面每个渲染组件都要检查
/// 和优化」）。旧版的缺陷：每行各成一段（段落被拆碎）、表格逐行各排各的（列不对齐且无
/// 竖线）、`**粗体**` 漏出星号（单星扫描把双星拆成「字面星 + 粗体」）、无有序/嵌套/任务
/// 列表、无引用块/分割线/链接/删除线。Android `MarkdownParser` / `MarkdownText` 同构。
enum TinyMarkdown {

    indirect enum InlineNode: Equatable {
        case text(String)
        case code(String)
        case strong([InlineNode])
        case emphasis([InlineNode])
        case strike([InlineNode])
        case link([InlineNode], url: String)
        case image(alt: String, url: String)
        /// 段落内换行（聊天场景软/硬换行同呈现：保留作者换行）
        case lineBreak
    }

    enum Alignment: Equatable {
        case leading, center, trailing
    }

    struct Table: Equatable {
        var header: [String]
        var aligns: [Alignment]
        var rows: [[String]]
        var columnCount: Int { max(header.count, 1) }
    }

    struct ListItem: Equatable {
        var inlines: [InlineNode]
        /// 任务列表项（`- [ ]` / `- [x]`）；nil = 普通列表项
        var checked: Bool?
        var children: [BlockNode]
    }

    indirect enum BlockNode: Equatable {
        case heading(level: Int, inlines: [InlineNode])
        case paragraph([InlineNode])
        case list(ordered: Bool, start: Int, items: [ListItem])
        case blockquote([BlockNode])
        case code(language: String?, code: String)
        case table(Table)
        case rule
    }

    struct Block: Identifiable, Equatable {
        let id: Int
        let content: BlockNode
    }

    /// 解析结果缓存（按全文为键）：流式输出每个增量都会重算正文，避免同一帧重复解析
    final class ParseCache {
        private var key: String?
        private var blocks: [Block] = []
        func blocks(for text: String) -> [Block] {
            if key != text {
                key = text
                blocks = TinyMarkdown.parse(text)
            }
            return blocks
        }
    }

    // MARK: - 块级解析

    static func parse(_ text: String) -> [Block] {
        var lines = text.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n")
        while let last = lines.last, LineParser.isBlank(last) { lines.removeLast() }
        var parser = LineParser(lines: lines)
        return parser.parseBlocks().enumerated().map { Block(id: $0.offset, content: $0.element) }
    }

    /// 行内解析（公开：表格单元格 / 列表项正文等独立入口）
    static func parseInline(_ text: String) -> [InlineNode] {
        InlineParser.parse(text)
    }

    // MARK: - 行内 → AttributedString

    /// 行内节点 → AttributedString（样式走 SwiftUI 内建行内语义 + 品牌色；`highlight`
    /// 命中片段加底色，与 `highlightedSegment` 同色）
    static func attributed(_ nodes: [InlineNode], highlight: String = "") -> AttributedString {
        var result = AttributedString()
        for node in nodes { result.append(attributedNode(node)) }
        let query = highlight.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty, !result.characters.isEmpty else { return result }
        // 按字符偏移定位（AttributedString.Index 与 String.Index 同为字素簇计数，可换算）
        let flattened = String(result.characters)
        let ns = flattened as NSString
        var location = 0
        while location < ns.length {
            let found = ns.range(of: query, options: [.caseInsensitive, .diacriticInsensitive], range: NSRange(location: location, length: ns.length - location))
            guard found.location != NSNotFound, found.length > 0 else { break }
            if let swiftRange = Range(found, in: flattened) {
                let lower = flattened.distance(from: flattened.startIndex, to: swiftRange.lowerBound)
                let upper = flattened.distance(from: flattened.startIndex, to: swiftRange.upperBound)
                let characters = result.characters
                result[characters.index(result.startIndex, offsetBy: lower)..<characters.index(result.startIndex, offsetBy: upper)]
                    .backgroundColor = T.accent.opacity(0.24)
            }
            location = found.location + found.length
        }
        return result
    }

    private static func attributedNode(_ node: InlineNode) -> AttributedString {
        switch node {
        case .text(let string):
            return AttributedString(string)
        case .lineBreak:
            return AttributedString("\n")
        case .code(let string):
            var attributed = AttributedString(string)
            attributed.font = T.mono(13)
            attributed.foregroundColor = T.accentText
            attributed.backgroundColor = T.bgCode
            return attributed
        case .strong(let children):
            return applying(.stronglyEmphasized, to: attributed(children))
        case .emphasis(let children):
            return applying(.emphasized, to: attributed(children))
        case .strike(let children):
            return applying(.strikethrough, to: attributed(children))
        case .link(let children, let url):
            var attributed = attributed(children)
            if let target = linkURL(url) {
                for range in attributed.runs.map(\.range) {
                    attributed[range].link = target
                    attributed[range].foregroundColor = T.blue
                }
            }
            return attributed
        case .image(let alt, let url):
            var attributed = AttributedString("🖼 ")
            attributed.append(attributedNode(.link([.text(alt.isEmpty ? url : alt)], url: url)))
            return attributed
        }
    }

    /// 行内语义并集（嵌套时保留内层语义：粗体里的斜体两个都要）
    private static func applying(_ intent: InlinePresentationIntent, to source: AttributedString) -> AttributedString {
        var attributed = source
        for range in attributed.runs.map(\.range) {
            attributed[range].inlinePresentationIntent =
                (attributed[range].inlinePresentationIntent ?? []).union(intent)
        }
        return attributed
    }

    /// 链接目标解析：含空格/非 ASCII 的地址先做百分号编码，解析不出（无协议等）则不挂 link 属性
    static func linkURL(_ raw: String) -> URL? {
        if let url = URL(string: raw), url.scheme != nil { return url }
        let encoded = raw.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed)
        return encoded.flatMap { URL(string: $0) }.flatMap { $0.scheme == nil ? nil : $0 }
    }
}

// MARK: - 块级行扫描

private struct LineParser {
    let lines: [String]
    var index = 0

    // MARK: 行工具

    static func isBlank(_ line: String) -> Bool {
        line.allSatisfy { $0 == " " || $0 == "\t" }
    }

    /// 行首缩进列数（制表符按 4 列计）
    static func indent(of line: String) -> Int {
        var columns = 0
        for ch in line {
            if ch == " " { columns += 1 } else if ch == "\t" { columns += 4 - columns % 4 } else { break }
        }
        return columns
    }

    /// 去掉行首空白后的正文（标记判定用——标记只认 4 列以内缩进）
    static func body(of line: String) -> String {
        String(line.drop(while: { $0 == " " || $0 == "\t" }))
    }

    /// 去掉行首至多 `columns` 列空白（制表符按 4 列计；其余内容原样——代码块不变形）
    static func strippingIndent(_ line: String, _ columns: Int) -> String {
        var remaining = columns
        var out = Substring(line)
        while remaining > 0, let first = out.first {
            if first == " " {
                remaining -= 1
                out = out.dropFirst()
            } else if first == "\t" {
                let consumed = min(remaining, 4)
                remaining -= consumed
                if consumed < 4 {
                    var expanded = String(repeating: " ", count: 4 - consumed)
                    expanded += out.dropFirst()
                    out = Substring(expanded)
                } else {
                    out = out.dropFirst()
                }
            } else {
                break
            }
        }
        return String(out)
    }

    // MARK: 标记识别

    struct ListMarker {
        let ordered: Bool
        let start: Int
        /// 标记 + 其后空格的长度（= 内容起始列相对标记行的偏移）
        let prefixLength: Int
    }

    /// 列表标记：`-` / `*` / `+` 或 `1.` / `1)`（其后须为空格或行尾；`1.foo` 不是列表）
    static func listMarker(_ body: String) -> ListMarker? {
        guard let first = body.first else { return nil }
        if "-*+".contains(first) {
            let rest = body.dropFirst()
            guard rest.isEmpty || rest.first == " " || rest.first == "\t" else { return nil }
            let spaces = rest.prefix { $0 == " " || $0 == "\t" }.count
            return ListMarker(ordered: false, start: 1, prefixLength: 1 + min(spaces, 4))
        }
        if first.isNumber {
            var digits = 0
            var cursor = body.startIndex
            while cursor < body.endIndex, body[cursor].isNumber, digits < 9 {
                digits += 1
                cursor = body.index(after: cursor)
            }
            guard digits >= 1, cursor < body.endIndex, body[cursor] == "." || body[cursor] == ")",
                  let start = Int(body[body.startIndex..<cursor]) else { return nil }
            let after = body.index(after: cursor)
            let spaces = body[after...].prefix { $0 == " " || $0 == "\t" }.count
            guard after == body.endIndex || spaces >= 1 else { return nil }
            return ListMarker(ordered: true, start: start, prefixLength: digits + 1 + min(spaces, 4))
        }
        return nil
    }

    struct Fence {
        let char: Character
        let length: Int
        /// 语言标记（取 info 串首词；多余词忽略）
        let language: String?
    }

    /// 围栏标记（``` 或 ~~~，≥3 个；反引号围栏的 info 串不得再含反引号）
    static func fence(_ body: String) -> Fence? {
        guard let first = body.first, first == "`" || first == "~" else { return nil }
        var length = 0
        for ch in body {
            if ch == first { length += 1 } else { break }
        }
        guard length >= 3 else { return nil }
        let info = body.dropFirst(length).trimmingCharacters(in: .whitespaces)
        if first == "`" && info.contains("`") { return nil }
        let language = info.split(whereSeparator: { $0 == " " || $0 == "\t" }).first.map(String.init)
        return Fence(char: first, length: length, language: language?.isEmpty == false ? language : nil)
    }

    static func closesFence(_ body: String, _ fence: Fence) -> Bool {
        guard let candidate = Self.fence(body), candidate.char == fence.char,
              candidate.length >= fence.length, candidate.language == nil else { return false }
        // 闭合行只允许同字符本身（fence() 已保证首字符；此处排除 info 串非空的行）
        return body.drop(while: { $0 == fence.char }).trimmingCharacters(in: .whitespaces).isEmpty
    }

    static func heading(_ body: String) -> (level: Int, text: String)? {
        var level = 0
        var cursor = body.startIndex
        while cursor < body.endIndex, body[cursor] == "#", level < 6 {
            level += 1
            cursor = body.index(after: cursor)
        }
        guard level >= 1, cursor == body.endIndex || body[cursor] == " " || body[cursor] == "\t" else { return nil }
        var text = body[cursor...].trimmingCharacters(in: .whitespaces)
        // 去掉闭合 # 序列（前面须有空格）；整行只有 # 时为空标题
        if let closed = text.range(of: " +#+\\s*$", options: .regularExpression) {
            text = String(text[..<closed.lowerBound]).trimmingCharacters(in: .whitespaces)
        } else if text.allSatisfy({ $0 == "#" }) {
            text = ""
        }
        return (level, text)
    }

    /// 分割线：≥3 个 `-` / `*` / `_`，其间可夹空白
    static func isRule(_ body: String) -> Bool {
        guard let first = body.first, "-*_".contains(first) else { return false }
        var count = 0
        for ch in body {
            if ch == first { count += 1 } else if ch == " " || ch == "\t" { continue } else { return false }
        }
        return count >= 3
    }

    /// 引用行：`>` 可带 0–3 列缩进，其后可跟一个空格
    static func strippingQuoteMarker(_ line: String) -> String? {
        guard indent(of: line) <= 3 else { return nil }
        let body = body(of: line)
        guard body.hasPrefix(">") else { return nil }
        var rest = body.dropFirst()
        if rest.first == " " { rest = rest.dropFirst() }
        return String(rest)
    }

    /// 该行是否另起新块（段落/引用/列表的懒续行判定）
    static func startsNewBlock(_ line: String) -> Bool {
        guard indent(of: line) < 4 else { return false }
        let body = body(of: line)
        return fence(body) != nil || heading(body) != nil || isRule(body)
            || body.hasPrefix(">") || listMarker(body) != nil
    }

    // MARK: 表格

    /// 表格起始 = 表头行 + 分隔行（每格 `---`，可带首尾冒号）
    static func tableStart(_ header: String, _ delimiter: String) -> Bool {
        guard indent(of: header) < 4, indent(of: delimiter) < 4,
              let heads = tableCells(header), let delimiters = tableCells(delimiter),
              !heads.isEmpty, heads.count == delimiters.count else { return false }
        return delimiters.allSatisfy { $0.range(of: "^:?-+:?$", options: .regularExpression) != nil }
    }

    /// 管道行切格：首尾管道可选；`\|` 转义与代码段内的 `|` 不切列；无管道符 = 不是表格行
    static func tableCells(_ line: String) -> [String]? {
        let chars = Array(line.trimmingCharacters(in: .whitespaces))
        guard !chars.isEmpty else { return nil }
        var cells: [String] = []
        var current = ""
        var sawPipe = false
        var i = 0
        while i < chars.count {
            let c = chars[i]
            if c == "\\", i + 1 < chars.count, chars[i + 1] == "|" {
                current.append("|")
                i += 2
                continue
            }
            if c == "`" {
                var run = 0
                while i + run < chars.count, chars[i + run] == "`" { run += 1 }
                if let closeEnd = backtickRunEnd(chars, run: run, from: i + run) {
                    current.append(contentsOf: chars[i..<closeEnd])
                    i = closeEnd
                } else {
                    current.append(contentsOf: chars[i..<(i + run)])
                    i += run
                }
                continue
            }
            if c == "|" {
                sawPipe = true
                // 首位 / 末位管道只是边界，不切出空格（`| a | b |` → a、b）
                if i > 0, i < chars.count - 1 {
                    cells.append(current.trimmingCharacters(in: .whitespaces))
                    current = ""
                }
                i += 1
                continue
            }
            current.append(c)
            i += 1
        }
        cells.append(current.trimmingCharacters(in: .whitespaces))
        guard sawPipe else { return nil }
        return cells
    }

    private static func backtickRunEnd(_ chars: [Character], run: Int, from: Int) -> Int? {
        var j = from
        while j < chars.count {
            guard chars[j] == "`" else { j += 1; continue }
            var length = 0
            while j + length < chars.count, chars[j + length] == "`" { length += 1 }
            if length == run { return j + length }
            j += length
        }
        return nil
    }

    static func alignment(of delimiterCell: String) -> TinyMarkdown.Alignment {
        let leading = delimiterCell.hasPrefix(":")
        let trailing = delimiterCell.hasSuffix(":")
        if leading && trailing { return .center }
        return trailing ? .trailing : .leading
    }

    // MARK: 主循环

    mutating func parseBlocks() -> [TinyMarkdown.BlockNode] {
        var out: [TinyMarkdown.BlockNode] = []
        while index < lines.count {
            let line = lines[index]
            if Self.isBlank(line) {
                index += 1
                continue
            }
            let indent = Self.indent(of: line)
            let body = Self.body(of: line)
            // 4 列及以上缩进不参与块标记判定（缩进代码块不做：聊天输出里更常见的是误缩进的正文）
            if indent < 4, let fence = Self.fence(body) {
                out.append(parseFence(fence))
                continue
            }
            if indent < 4, let heading = Self.heading(body) {
                index += 1
                out.append(.heading(level: heading.level, inlines: TinyMarkdown.parseInline(heading.text)))
                continue
            }
            if indent < 4, Self.isRule(body) {
                index += 1
                out.append(.rule)
                continue
            }
            if indent < 4, body.hasPrefix(">") {
                out.append(parseQuote())
                continue
            }
            if indent < 4, Self.listMarker(body) != nil {
                out.append(parseList())
                continue
            }
            if index + 1 < lines.count, Self.tableStart(line, lines[index + 1]) {
                out.append(parseTable())
                continue
            }
            out.append(parseParagraph())
        }
        return out
    }

    private mutating func parseFence(_ fence: Fence) -> TinyMarkdown.BlockNode {
        index += 1
        var code: [String] = []
        while index < lines.count {
            let line = lines[index]
            if Self.indent(of: line) < 4, Self.closesFence(Self.body(of: line), fence) {
                index += 1
                break
            }
            code.append(line)
            index += 1
        }
        return .code(language: fence.language, code: code.joined(separator: "\n"))
    }

    private mutating func parseQuote() -> TinyMarkdown.BlockNode {
        var inner: [String] = []
        while index < lines.count {
            let line = lines[index]
            if Self.isBlank(line) { break }
            if let stripped = Self.strippingQuoteMarker(line) {
                inner.append(stripped)
                index += 1
                continue
            }
            // 懒续行：未带 > 的普通文本行并入引用（空行或新块才结束）
            if Self.startsNewBlock(line) { break }
            inner.append(line.trimmingCharacters(in: .whitespaces))
            index += 1
        }
        var parser = LineParser(lines: inner)
        return .blockquote(parser.parseBlocks())
    }

    private mutating func parseList() -> TinyMarkdown.BlockNode {
        let first = lines[index]
        let firstIndent = Self.indent(of: first)
        guard let firstMarker = Self.listMarker(Self.body(of: first)) else { return .paragraph([]) }
        let ordered = firstMarker.ordered
        var items: [TinyMarkdown.ListItem] = []
        var current: (content: [String], contentIndent: Int)? = nil
        while index < lines.count {
            let line = lines[index]
            let indent = Self.indent(of: line)
            if Self.isBlank(line) {
                // 空行：其后仍有属于本列表的行（项内缩进续行 / 同级新项）则不结束列表
                var continues = false
                if index + 1 < lines.count {
                    let next = lines[index + 1]
                    let nextIndent = Self.indent(of: next)
                    if !Self.isBlank(next), let item = current, nextIndent >= item.contentIndent {
                        continues = true
                    } else if let marker = Self.listMarker(Self.body(of: next)),
                              marker.ordered == ordered, nextIndent <= firstIndent + 3 {
                        continues = true
                    }
                }
                guard continues else { break }
                if let item = current, index + 1 < lines.count,
                   Self.indent(of: lines[index + 1]) >= item.contentIndent {
                    current?.content.append("")
                }
                index += 1
                continue
            }
            // 缩进到达当前项内容列 = 续行 / 嵌套内容（含嵌套列表的标记行）
            if let item = current, indent >= item.contentIndent {
                current?.content.append(Self.strippingIndent(line, item.contentIndent))
                index += 1
                continue
            }
            // 同级新项（嵌套项的标记行缩进 ≥ 内容列，已被上一分支收走）
            if let marker = Self.listMarker(Self.body(of: line)), marker.ordered == ordered,
               indent <= firstIndent + 3 {
                if let item = current { items.append(Self.makeItem(item.content)) }
                current = (content: [String(Self.body(of: line).dropFirst(marker.prefixLength))],
                           contentIndent: indent + marker.prefixLength)
                index += 1
                continue
            }
            guard current != nil else { break }
            // 懒续行：未缩进的非新块文本行并入当前项
            if Self.startsNewBlock(line) { break }
            current?.content.append(line.trimmingCharacters(in: .whitespaces))
            index += 1
        }
        if let item = current { items.append(Self.makeItem(item.content)) }
        return .list(ordered: ordered, start: firstMarker.start, items: items)
    }

    /// 列表项正文：首段作为项标题行，其余子块缩进挂在项下；任务标记 `- [ ]` / `- [x]` 单独识别
    private static func makeItem(_ content: [String]) -> TinyMarkdown.ListItem {
        var checked: Bool? = nil
        var work = content
        if var first = work.first {
            var marker: (checked: Bool, length: Int)? = nil
            if first.hasPrefix("[ ] ") || first == "[ ]" {
                marker = (false, first == "[ ]" ? 3 : 4)
            } else if first.lowercased().hasPrefix("[x] ") || first.lowercased() == "[x]" {
                marker = (true, first.lowercased() == "[x]" ? 3 : 4)
            }
            if let parsed = marker {
                checked = parsed.checked
                first = String(first.dropFirst(parsed.length))
                work[0] = first
            }
        }
        var parser = LineParser(lines: work)
        var children = parser.parseBlocks()
        var inlines: [TinyMarkdown.InlineNode] = []
        if case .paragraph(let firstInlines)? = children.first {
            inlines = firstInlines
            children.removeFirst()
        }
        return TinyMarkdown.ListItem(inlines: inlines, checked: checked, children: children)
    }

    private mutating func parseTable() -> TinyMarkdown.BlockNode {
        let header = Self.tableCells(lines[index]) ?? []
        let delimiters = Self.tableCells(lines[index + 1]) ?? []
        let aligns = delimiters.map(Self.alignment(of:))
        index += 2
        var rows: [[String]] = []
        while index < lines.count, !Self.isBlank(lines[index]) {
            guard let cells = Self.tableCells(lines[index]), !cells.isEmpty else { break }
            var row = Array(cells.prefix(header.count))
            while row.count < header.count { row.append("") }
            rows.append(row)
            index += 1
        }
        return .table(TinyMarkdown.Table(header: header, aligns: aligns, rows: rows))
    }

    private mutating func parseParagraph() -> TinyMarkdown.BlockNode {
        var texts: [String] = []
        while index < lines.count {
            let line = lines[index]
            if Self.isBlank(line) { break }
            if !texts.isEmpty {
                if Self.startsNewBlock(line) { break }
                // Setext 标题：段落下一行是 `===` / `---`
                let body = Self.body(of: line)
                if Self.indent(of: line) < 4, !body.isEmpty,
                   body.allSatisfy({ $0 == "=" }) || body.allSatisfy({ $0 == "-" }) {
                    index += 1
                    return .heading(level: body.first == "=" ? 1 : 2, inlines: Self.join(texts))
                }
            }
            texts.append(line.trimmingCharacters(in: .whitespaces))
            index += 1
        }
        return .paragraph(Self.join(texts))
    }

    /// 段落各行以换行节点相连（软换行保留）
    private static func join(_ texts: [String]) -> [TinyMarkdown.InlineNode] {
        var out: [TinyMarkdown.InlineNode] = []
        for (offset, text) in texts.enumerated() {
            if offset > 0 { out.append(.lineBreak) }
            out.append(contentsOf: TinyMarkdown.parseInline(text))
        }
        return out
    }
}

// MARK: - 行内扫描

private enum InlineParser {
    /// 括号链接 `[label](url)` / 图片 `![alt](url)`；`at` = `[` 的下标
    private static func bracketLink(_ chars: [Character], at open: Int) -> (label: String, url: String, end: Int)? {
        var depth = 0
        var cursor = open
        var close: Int? = nil
        while cursor < chars.count {
            let c = chars[cursor]
            if c == "\\" {
                cursor += 2
                continue
            }
            if c == "[" { depth += 1 } else if c == "]" {
                depth -= 1
                if depth == 0 { close = cursor; break }
            }
            cursor += 1
        }
        guard let close, close + 1 < chars.count, chars[close + 1] == "(" else { return nil }
        var url = ""
        var urlDepth = 1
        var k = close + 2
        while k < chars.count {
            let c = chars[k]
            if c == "\\", k + 1 < chars.count, chars[k + 1] == "(" || chars[k + 1] == ")" {
                url.append(chars[k + 1])
                k += 2
                continue
            }
            if c == "(" { urlDepth += 1 } else if c == ")" {
                urlDepth -= 1
                if urlDepth == 0 { break }
            }
            url.append(c)
            k += 1
        }
        guard k < chars.count, urlDepth == 0 else { return nil }
        let target = url.split(separator: " ", maxSplits: 1).first.map(String.init) ?? ""
        guard !target.isEmpty else { return nil }
        return (String(chars[(open + 1)..<close]), target, k + 1)
    }

    /// 尖括号自动链接 `<https://…>`（邮件形态不接——会话流里不识别邮件地址）
    private static func angleAutolink(_ chars: [Character], at open: Int) -> (url: String, end: Int)? {
        guard let close = chars[(open + 1)...].firstIndex(of: ">"), close - open <= 2_048,
              close > open + 1 else { return nil }
        let inner = String(chars[(open + 1)..<close])
        guard let first = inner.first, first.isLetter, first.isASCII else { return nil }
        guard inner.dropFirst().prefix(while: { $0.isLetter || $0.isNumber || $0 == "+" || $0 == "." || $0 == "-" }).count >= 1,
              inner.contains(":"), !inner.contains(where: { $0.isWhitespace || $0 == "<" }) else { return nil }
        return (inner, close + 1)
    }

    private static func backtickRunEnd(_ chars: [Character], run: Int, from: Int) -> Int? {
        var j = from
        while j < chars.count {
            guard chars[j] == "`" else { j += 1; continue }
            var length = 0
            while j + length < chars.count, chars[j + length] == "`" { length += 1 }
            if length == run { return j + length }
            j += length
        }
        return nil
    }

    /// 等长反引号串的闭合位置（多反引号代码段）
    private static func findTildeClose(_ chars: [Character], from: Int) -> Int? {
        var j = from
        while j + 1 < chars.count {
            if chars[j] == "~", chars[j + 1] == "~" { return j }
            j += 1
        }
        return nil
    }

    private static let bareURLPattern = try! NSRegularExpression(
        pattern: "(?<![A-Za-z0-9_@])((?:https?://|www\\.)[^\\s<>\\[\\]「」『』【】《》，。；：！？、]+)",
        options: [.caseInsensitive])

    /// 纯文本里的裸链接 → 链接节点（尾随标点归还正文；括号成对时不吞）
    private static func linkify(_ text: String) -> [TinyMarkdown.InlineNode] {
        let ns = text as NSString
        let matches = bareURLPattern.matches(in: text, options: [], range: NSRange(location: 0, length: ns.length))
        guard !matches.isEmpty else { return [.text(text)] }
        var out: [TinyMarkdown.InlineNode] = []
        var cursor = 0
        for match in matches {
            let range = match.range(at: 1)
            guard range.location >= cursor else { continue }
            var url = ns.substring(with: range)
            // 尾随标点不属于链接
            while let last = url.last, ".,;:!?、。，；：！？".contains(last) {
                url.removeLast()
            }
            if url.hasSuffix("(") { url.removeLast() }
            guard url.count > "https://".count else { continue }
            if range.location > cursor {
                out.append(.text(ns.substring(with: NSRange(location: cursor, length: range.location - cursor))))
            }
            out.append(.link([.text(url)], url: url.lowercased().hasPrefix("www.") ? "https://" + url : url))
            cursor = range.location + url.count
        }
        if cursor < ns.length {
            out.append(.text(ns.substring(from: cursor)))
        }
        return out
    }

    static func parse(_ text: String) -> [TinyMarkdown.InlineNode] {
        let chars = Array(text)
        var out: [TinyMarkdown.InlineNode] = []
        var buffer = ""
        var stack: [(char: Character, strong: Bool, nodes: [TinyMarkdown.InlineNode])] = []

        func emit(_ node: TinyMarkdown.InlineNode) {
            if stack.isEmpty { out.append(node) } else { stack[stack.count - 1].nodes.append(node) }
        }
        func flush() {
            guard !buffer.isEmpty else { return }
            for node in linkify(buffer) { emit(node) }
            buffer = ""
        }

        var i = 0
        while i < chars.count {
            let c = chars[i]
            switch c {
            case "\\" where i + 1 < chars.count && "\\`*_{}[]()#+-.!|~>".contains(chars[i + 1]):
                buffer.append(chars[i + 1])
                i += 2
            case "`":
                var run = 0
                while i + run < chars.count, chars[i + run] == "`" { run += 1 }
                if let end = backtickRunEnd(chars, run: run, from: i + run) {
                    flush()
                    var content = String(chars[(i + run)..<(end - run)])
                    if content.count >= 2, content.hasPrefix(" "), content.hasSuffix(" "),
                       content.contains(where: { $0 != " " }) {
                        content = String(content.dropFirst().dropLast())
                    }
                    emit(.code(content))
                    i = end
                } else {
                    buffer.append(contentsOf: chars[i..<(i + run)])
                    i += run
                }
            case "!" where i + 1 < chars.count && chars[i + 1] == "[":
                if let (label, url, end) = bracketLink(chars, at: i + 1) {
                    flush()
                    emit(.image(alt: label, url: url))
                    i = end
                } else {
                    buffer.append(c)
                    i += 1
                }
            case "[":
                if let (label, url, end) = bracketLink(chars, at: i) {
                    flush()
                    emit(.link(parse(label), url: url))
                    i = end
                } else {
                    buffer.append(c)
                    i += 1
                }
            case "<":
                if let (url, end) = angleAutolink(chars, at: i) {
                    flush()
                    emit(.link([.text(url)], url: url))
                    i = end
                } else {
                    buffer.append(c)
                    i += 1
                }
            case "~" where i + 1 < chars.count && chars[i + 1] == "~":
                if let close = findTildeClose(chars, from: i + 2), close > i + 2 {
                    flush()
                    emit(.strike(parse(String(chars[(i + 2)..<close]))))
                    i = close + 2
                } else {
                    buffer.append("~~")
                    i += 2
                }
            case "*", "_":
                var run = 0
                while i + run < chars.count, chars[i + run] == c { run += 1 }
                let next: Character? = i + run < chars.count ? chars[i + run] : nil
                let previous: Character? = i > 0 ? chars[i - 1] : nil
                var canOpen = !(next?.isWhitespace ?? true)
                var canClose = !(previous?.isWhitespace ?? true)
                if c == "_" {
                    // 词内下划线不成斜体（snake_case_name）
                    if let p = previous, p.isLetter || p.isNumber { canOpen = false }
                    if let n = next, n.isLetter || n.isNumber { canClose = false }
                }
                // 闭合优先：同一位置既是左侧又是右侧定界符时（如 `**粗体**、`——粗体后紧跟
                // 标点），栈上有匹配的起始定界符就按闭合处理（CommonMark 规则 3 的简化：
                // 不按「能否闭合」排除，只认栈上有无同强度同字符的起始）
                var matched: Int? = nil
                if canClose {
                    let exact = stack.lastIndex { $0.char == c && $0.strong == (run >= 2) }
                    matched = exact ?? stack.lastIndex { $0.char == c }
                }
                if let matched {
                    flush()
                    while stack.count - 1 > matched {
                        // 夹在中间的未闭合起始定界符：内容并入外层（定界符本身丢弃）
                        let orphan = stack.removeLast()
                        stack[stack.count - 1].nodes.append(contentsOf: orphan.nodes)
                    }
                    let open = stack.removeLast()
                    emit(open.strong ? .strong(open.nodes) : .emphasis(open.nodes))
                    i += run
                } else if canOpen {
                    flush()
                    stack.append((c, strong: run >= 2, nodes: []))
                    i += run
                } else {
                    buffer.append(contentsOf: chars[i..<(i + run)])
                    i += run
                }
            default:
                buffer.append(c)
                i += 1
            }
        }
        flush()
        while let orphan = stack.popLast() {
            // 未闭合的起始定界符按字面量回灌
            out.append(.text(String(repeating: orphan.char, count: orphan.strong ? 2 : 1)))
            out.append(contentsOf: orphan.nodes)
        }
        return out
    }
}

/// 代码块：bg-code 底、12px mono、头部 44px 带复制
struct CodeBlockView: View {
    let language: String?
    let code: String
    /// 默认 nil：跟随全局 CodePreviewSettings（F9，不双重缩放）；显式传值时覆写
    var fontSize: CGFloat? = nil
    var showHeader: Bool = true

    @State private var copied = false

    var body: some View {
        let preview = CodePreviewSettingsState.shared.values
        let effectivePx = fontSize ?? preview.fontSizePx
        let wrap = preview.wrapLongLines
        return VStack(spacing: 0) {
            if showHeader {
                HStack(spacing: T.sp2) {
                    Text(language?.uppercased() ?? "CODE")
                        .font(T.mono(10, .semibold))
                        .foregroundColor(T.codeLab)
                    Spacer()
                    CodeWrapTogglePill(identifier: "09-code-wrap", compact: true)
                    Button {
                        UIPasteboard.general.string = code
                        copied = true
                        DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) { copied = false }
                    } label: {
                        Label(copied ? String(localized: "已复制") : String(localized: "复制"), systemImage: copied ? "checkmark" : "doc.on.doc")
                            .font(T.font(11, .medium))
                            .foregroundColor(copied ? T.accentText : T.text3)
                            .frame(minWidth: 44, minHeight: 44)
                    }
                    .accessibilityIdentifier("09-code-copy")
                }
                .padding(.horizontal, T.sp3)
                .frame(height: 44)
            }
            if wrap {
                codeText(effectivePx: effectivePx, wrap: true)
                    .padding(T.sp3)
                    .frame(maxWidth: .infinity, alignment: .leading)
            } else {
                // 不自动换行时横向滚动：溢出侧渐隐（长行硬切在卡缘看不出还能横滑——
                // 与表格横滚同一容器；r22 渲染走查清查）
                EdgeFadedHorizontalStrip {
                    codeText(effectivePx: effectivePx, wrap: false)
                        .padding(.vertical, T.sp3)
                        .frame(minWidth: max(120, UIScreen.main.bounds.width - 96), alignment: .leading)
                }
                .padding(.horizontal, 16)
            }
        }
        .background(T.bgCode)
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.border, lineWidth: 1))
    }

    private func codeText(effectivePx: CGFloat, wrap: Bool) -> some View {
        // P-005 轻量语法高亮（关键词/字符串/注释/数字四类；未知语言原样）
        Text(TinySyntax.highlight(code, language: language, color: { kind in
            switch kind {
            case .keyword: return T.codeKw
            case .string: return T.green
            case .comment: return T.text3
            case .number: return T.orange
            }
        }))
        .font(T.fixedMono(effectivePx))
        .foregroundColor(T.text2)
        .lineSpacing(4)
        .fixedSize(horizontal: !wrap, vertical: true)
    }
}

// MARK: - 块渲染

struct MarkdownBlockView: View {
    let block: TinyMarkdown.Block
    var codeFontSize: CGFloat = 12
    var searchHighlight: String = ""

    var body: some View {
        MarkdownNodeView(node: block.content, codeFontSize: codeFontSize, searchHighlight: searchHighlight)
    }
}

/// 块节点渲染（递归：列表项 / 引用块内再排子块）
struct MarkdownNodeView: View {
    let node: TinyMarkdown.BlockNode
    var codeFontSize: CGFloat = 12
    var searchHighlight: String = ""
    /// 列表嵌套深度（0 = 顶层；决定项目符号形态）
    var listDepth: Int = 0

    /// 字阶只用 8 档（10/11/12/13/14/15/17/22）
    static func headingSize(_ level: Int) -> CGFloat {
        switch level {
        case 1: return 22
        case 2: return 17
        case 3, 4: return 15
        default: return 13
        }
    }

    var body: some View {
        switch node {
        case .heading(let level, let inlines):
            Text(TinyMarkdown.attributed(inlines, highlight: searchHighlight))
                .font(T.font(Self.headingSize(level), level <= 3 ? .bold : .semibold))
                .foregroundColor(T.text)
                .padding(.top, level <= 2 ? T.sp2 : T.sp1)
        case .paragraph(let inlines):
            Text(TinyMarkdown.attributed(inlines, highlight: searchHighlight))
                .font(T.font(15))
                .foregroundColor(T.text)
                .lineSpacing(4)
        case .list(let ordered, let start, let items):
            VStack(alignment: .leading, spacing: T.sp1 + 2) {
                ForEach(Array(items.enumerated()), id: \.offset) { offset, item in
                    MarkdownListRow(
                        item: item,
                        marker: ordered ? "\(start + offset)." : nil,
                        depth: listDepth, codeFontSize: codeFontSize, searchHighlight: searchHighlight)
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("05-md-list")
        case .blockquote(let children):
            HStack(alignment: .top, spacing: T.sp2) {
                RoundedRectangle(cornerRadius: 1)
                    .fill(T.accent.opacity(0.55))
                    .frame(width: 2)
                VStack(alignment: .leading, spacing: T.sp2) {
                    ForEach(Array(children.enumerated()), id: \.offset) { _, child in
                        MarkdownNodeView(
                            node: child, codeFontSize: codeFontSize,
                            searchHighlight: searchHighlight, listDepth: listDepth)
                    }
                }
                .padding(.vertical, 1)
            }
        case .code(let language, let code):
            CodeBlockView(language: language, code: code, fontSize: codeFontSize)
        case .table(let table):
            MarkdownTableView(table: table, searchHighlight: searchHighlight)
        case .rule:
            Rectangle()
                .fill(T.border)
                .frame(height: 1)
                .padding(.vertical, T.sp2)
        }
    }
}

/// 列表项：标记列 + 正文 + 缩进的子块（嵌套列表 / 项内段落）
private struct MarkdownListRow: View {
    let item: TinyMarkdown.ListItem
    /// 有序列表序号（`nil` = 无序）
    let marker: String?
    let depth: Int
    var codeFontSize: CGFloat = 12
    var searchHighlight: String = ""

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: T.sp2) {
            markerView
            VStack(alignment: .leading, spacing: T.sp2) {
                if !item.inlines.isEmpty {
                    Text(TinyMarkdown.attributed(item.inlines, highlight: searchHighlight))
                        .font(T.font(15))
                        .foregroundColor(T.text)
                        .lineSpacing(4)
                }
                ForEach(Array(item.children.enumerated()), id: \.offset) { _, child in
                    MarkdownNodeView(
                        node: child, codeFontSize: codeFontSize,
                        searchHighlight: searchHighlight, listDepth: depth + 1)
                        .padding(.leading, T.sp1)
                }
            }
        }
    }

    @ViewBuilder
    private var markerView: some View {
        if let checked = item.checked {
            Image(systemName: checked ? "checkmark.square.fill" : "square")
                .font(.system(size: 13))
                .foregroundColor(checked ? T.accent : T.text3)
                .padding(.bottom, 2.5)
        } else if let marker {
            Text(marker)
                .font(T.font(13, .medium))
                .monospacedDigit()
                .foregroundColor(T.text3)
                .frame(minWidth: 20, alignment: .trailing)
        } else if depth % 2 == 0 {
            Circle()
                .fill(T.accentText)
                .frame(width: 5, height: 5)
                .padding(.bottom, 3.5)
        } else {
            Circle()
                .stroke(T.text3, lineWidth: 1)
                .frame(width: 5, height: 5)
                .padding(.bottom, 3.5)
        }
    }
}

/// 管道表格：真正的网格——各列按内容定宽（表头与各行同列同宽，窄屏放不下时横向滚动），
/// 列间竖线 + 行间横线分隔（用户报障「没有竖线区分不开」；web 端 HTML 表格靠列对齐
/// 分隔、只有横线，手机窄屏上竖线是必要的第二重线索）。
struct MarkdownTableView: View {
    let table: TinyMarkdown.Table
    var searchHighlight: String = ""
    @State private var availableWidth: CGFloat = 0

    static let cellHPadding: CGFloat = 8
    static let cellVPadding: CGFloat = 6
    static let separatorWidth: CGFloat = 1

    private var columns: [CGFloat] {
        let fallback = UIScreen.main.bounds.width - 96
        let available = max(availableWidth > 0 ? availableWidth : fallback, 120)
        return Self.columnWidths(table, available: available)
    }

    var body: some View {
        let widths = columns
        let total = widths.reduce(0, +) + CGFloat(max(widths.count - 1, 0)) * Self.separatorWidth
        EdgeFadedHorizontalStrip {
            VStack(alignment: .leading, spacing: 0) {
                Self.row(cells: table.header, widths: widths, aligns: table.aligns,
                         header: true, highlight: searchHighlight)
                ForEach(Array(table.rows.enumerated()), id: \.offset) { _, cells in
                    Rectangle()
                        .fill(T.border)
                        .frame(width: total, height: Self.separatorWidth)
                    Self.row(cells: cells, widths: widths, aligns: table.aligns,
                             header: false, highlight: searchHighlight)
                }
            }
        }
        .background(T.bgCard)
        .background {
            GeometryReader { proxy in
                Color.clear
                    .onChange(of: proxy.size.width, initial: true) { _, width in
                        availableWidth = width
                    }
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.border, lineWidth: 1))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-md-table")
    }

    private static func row(
        cells: [String], widths: [CGFloat], aligns: [TinyMarkdown.Alignment],
        header: Bool, highlight: String
    ) -> some View {
        HStack(alignment: .top, spacing: 0) {
            ForEach(Array(widths.enumerated()), id: \.offset) { column, width in
                cell(
                    cells[safe: column] ?? "", width: width,
                    align: aligns[safe: column] ?? .leading, header: header, highlight: highlight)
                if column < widths.count - 1 {
                    // 竖向分隔线撑满行高
                    Rectangle()
                        .fill(T.border)
                        .frame(width: separatorWidth)
                        .frame(maxHeight: .infinity)
                }
            }
        }
        .background(header ? T.bgCode : Color.clear)
    }

    private static func cell(
        _ text: String, width: CGFloat, align: TinyMarkdown.Alignment,
        header: Bool, highlight: String
    ) -> some View {
        return Text(TinyMarkdown.attributed(TinyMarkdown.parseInline(text), highlight: highlight))
            .font(T.font(13, header ? .semibold : .regular))
            .foregroundColor(header ? T.text : T.text2)
            .lineSpacing(2)
            .fixedSize(horizontal: false, vertical: true)
            .multilineTextAlignment(align.textAlignment)
            .padding(.horizontal, cellHPadding)
            .padding(.vertical, cellVPadding)
            .frame(width: width, alignment: Alignment(horizontal: align.horizontal, vertical: .top))
    }

    /// 各列宽度：取该列（表头 + 各行）内容自然宽度的最大值，长单元格封顶后自动换行；
    /// 总宽不足可用宽度时余量均分（撑满，web `min-w-full` 同义），超出则保持自然宽横向滚动
    static func columnWidths(_ table: TinyMarkdown.Table, available: CGFloat) -> [CGFloat] {
        let count = table.columnCount
        let multiplier = UiFontSize.multiplier
        let headerFont = UIFont.systemFont(ofSize: 13 * multiplier, weight: .semibold)
        let bodyFont = UIFont.systemFont(ofSize: 13 * multiplier, weight: .regular)
        let cap = max(72, available * 0.6)
        var widths: [CGFloat] = []
        for column in 0..<count {
            var width = measure(plain(table.header[safe: column] ?? ""), font: headerFont, cap: cap)
            for row in table.rows {
                width = max(width, measure(plain(row[safe: column] ?? ""), font: bodyFont, cap: cap))
            }
            widths.append(min(width + cellHPadding * 2, cap))
        }
        let separators = CGFloat(max(count - 1, 0)) * separatorWidth
        let total = widths.reduce(0, +) + separators
        if total >= available { return widths }
        let extra = (available - total) / CGFloat(count)
        return widths.map { $0 + extra }
    }

    private static func measure(_ text: String, font: UIFont, cap: CGFloat) -> CGFloat {
        guard !text.isEmpty else { return 0 }
        let bounds = NSAttributedString(string: text, attributes: [.font: font]).boundingRect(
            with: CGSize(width: max(cap - cellHPadding * 2, 24), height: .greatestFiniteMagnitude),
            options: [.usesLineFragmentOrigin, .usesFontLeading],
            context: nil)
        return ceil(bounds.width) + 1
    }

    /// 量宽用纯文本：行内标记符呈样式、不占这些字符
    private static func plain(_ cell: String) -> String {
        cell.replacingOccurrences(of: "\\|", with: "|")
            .replacingOccurrences(of: "**", with: "")
            .replacingOccurrences(of: "~~", with: "")
            .replacingOccurrences(of: "`", with: "")
    }
}

private extension TinyMarkdown.Alignment {
    var horizontal: HorizontalAlignment {
        switch self {
        case .leading: .leading
        case .center: .center
        case .trailing: .trailing
        }
    }

    var textAlignment: TextAlignment {
        switch self {
        case .leading: .leading
        case .center: .center
        case .trailing: .trailing
        }
    }
}

extension TinyMarkdown {
    /// 构建可带关键词底色高亮的 Text 片段（大小写不敏感）。
    static func highlightedSegment(
        _ text: String,
        highlight: String,
        isBold: Bool = false,
        isCode: Bool = false
    ) -> Text {
        let query = highlight.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty, !text.isEmpty,
              text.range(of: query, options: [.caseInsensitive]) != nil else {
            return styledLeaf(text, highlighted: false, isBold: isBold, isCode: isCode)
        }
        var out = Text("")
        var cursor = text.startIndex
        while cursor < text.endIndex {
            if let match = text.range(of: query, options: [.caseInsensitive], range: cursor..<text.endIndex) {
                if cursor < match.lowerBound {
                    out = out + styledLeaf(
                        String(text[cursor..<match.lowerBound]),
                        highlighted: false, isBold: isBold, isCode: isCode)
                }
                out = out + styledLeaf(
                    String(text[match]),
                    highlighted: true, isBold: isBold, isCode: isCode)
                cursor = match.upperBound
            } else {
                out = out + styledLeaf(
                    String(text[cursor..<text.endIndex]),
                    highlighted: false, isBold: isBold, isCode: isCode)
                break
            }
        }
        return out
    }

    private static func styledLeaf(
        _ slice: String,
        highlighted: Bool,
        isBold: Bool,
        isCode: Bool
    ) -> Text {
        var chunk: Text
        if highlighted {
            var attr = AttributedString(slice)
            attr.backgroundColor = T.accent.opacity(0.24)
            chunk = Text(attr)
        } else {
            chunk = Text(slice)
        }
        if isBold { chunk = chunk.bold() }
        if isCode {
            chunk = chunk
                .font(T.mono(13))
                .foregroundColor(T.accentText)
        }
        return chunk
    }
}
