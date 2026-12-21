import XCTest
@testable import ZhupiMobile

/// Markdown 解析器（2026-12-21 重写）：以两端共用的渲染样张（`RenderSample.markdown`）为基准
/// 逐块断言结构——表格列对齐/转义管道、粗体不漏星号、有序/嵌套/任务列表、嵌套引用、
/// 分割线、软换行、链接；另附定向用例。
final class TinyMarkdownTests: XCTestCase {

    private func nodes(_ text: String) -> [TinyMarkdown.BlockNode] {
        TinyMarkdown.parse(text).map(\.content)
    }

    /// 行内节点摊平成纯文本（不含换行）
    private func plain(_ nodes: [TinyMarkdown.InlineNode]) -> String {
        nodes.map { node -> String in
            switch node {
            case .text(let string): return string
            case .code(let string): return string
            case .strong(let children), .emphasis(let children), .strike(let children),
                 .link(let children, _):
                return plain(children)
            case .image(let alt, _): return alt
            case .lineBreak: return "\n"
            }
        }.joined()
    }

    private func plain(_ node: TinyMarkdown.BlockNode) -> String {
        switch node {
        case .heading(_, let inlines), .paragraph(let inlines): return plain(inlines)
        case .list(_, _, let items): return items.map { plain($0.inlines) }.joined(separator: "|")
        case .blockquote(let children): return children.map(plain).joined(separator: "|")
        case .code(_, let code): return code
        case .table(let table): return (table.header + table.rows.flatMap { $0 }).joined(separator: "|")
        case .rule: return "---"
        }
    }

    // MARK: - 渲染样张整体结构

    func testRenderSampleBlockStructure() {
        let blocks = nodes(RenderSample.markdown)
        XCTAssertGreaterThanOrEqual(blocks.count, 13, "样张至少 13 个顶层块，实际 \(blocks.count)")

        // 四级标题，# 不残留
        for (offset, level) in [1, 2, 3, 4].enumerated() {
            guard case .heading(let parsed, let inlines) = blocks[offset] else {
                return XCTFail("第 \(offset) 块应为标题，实际 \(blocks[offset])")
            }
            XCTAssertEqual(parsed, level)
            XCTAssertFalse(plain(inlines).contains("#"), "标题正文不得残留 #")
        }

        // 行内样式段
        guard case .paragraph(let inlineParagraph) = blocks[4] else { return XCTFail("第 4 块应为段落") }
        XCTAssertEqual(inlineParagraph.first, .text("普通段落，含 "))
        XCTAssertTrue(inlineParagraph.contains(.strong([.text("粗体")])), "**粗体** 须成粗体且不漏星号")
        XCTAssertTrue(inlineParagraph.contains(.emphasis([.text("斜体")])))
        XCTAssertTrue(inlineParagraph.contains(.strike([.text("删除线")])))
        XCTAssertTrue(inlineParagraph.contains(.code("行内代码")))
        XCTAssertEqual(inlineParagraph.filter { if case .strong = $0 { return true }; return false }.count, 3,
                       "粗体 / 粗斜体 / 嵌套外层粗体共 3 段 strong")
        // 嵌套：strong 里含 emphasis
        let nested = inlineParagraph.contains { node in
            guard case .strong(let children) = node else { return false }
            return children.contains(.emphasis([.text("斜体")]))
        }
        XCTAssertTrue(nested, "**粗体里的 *斜体* 到此结束** 须嵌套")
        let paragraphText = plain(inlineParagraph)
        XCTAssertTrue(paragraphText.contains("*不是斜体*"), "转义星号按字面量呈现")
        XCTAssertFalse(paragraphText.replacingOccurrences(of: "*不是斜体*", with: "").contains("*"),
                       "除转义外不得残留任何星号，实际：\(paragraphText)")
        XCTAssertTrue(paragraphText.contains("snake_case_name"))
        XCTAssertTrue(inlineParagraph.contains(.lineBreak), "段落内软换行须保留为换行节点")

        // 链接段
        guard case .paragraph(let links) = blocks[5] else { return XCTFail("第 5 块应为链接段") }
        XCTAssertTrue(links.contains(.link([.text("链接文字")], url: "https://example.com/docs")))
        XCTAssertTrue(links.contains(.link([.text("https://github.com/zai-org/ZCode")], url: "https://github.com/zai-org/ZCode")),
                      "裸链接须识别为链接")
        XCTAssertTrue(links.contains(.image(alt: "示意图", url: "https://example.com/seal.png")))

        // 无序 + 嵌套 + 项内段落
        guard case .list(let ordered, _, let items) = blocks[6] else { return XCTFail("第 6 块应为无序列表") }
        XCTAssertFalse(ordered)
        XCTAssertEqual(items.count, 3, "两个嵌套项归属第二项，顶层三项")
        XCTAssertEqual(plain(items[0].inlines), "无序列表项一")
        XCTAssertEqual(plain(items[1].inlines), "无序列表项二，含 代码 与 粗体")
        guard case .list(false, _, let nestedItems)? = items[1].children.first else {
            return XCTFail("第二项下应挂嵌套无序列表")
        }
        XCTAssertEqual(nestedItems.count, 2)
        XCTAssertEqual(nestedItems[1].children.map(plain), ["子段落属于上一项（缩进四空格）"],
                       "缩进四空格的段落属于上一个嵌套项")
        XCTAssertEqual(plain(items[2].inlines), "无序列表项三")

        // 有序 + 嵌套有序
        guard case .list(true, let start, let orderedItems) = blocks[7] else { return XCTFail("第 7 块应为有序列表") }
        XCTAssertEqual(start, 1)
        XCTAssertEqual(orderedItems.map { plain($0.inlines) }, ["有序列表第一步", "有序列表第二步", "有序列表第三步"])
        guard case .list(true, 1, let inner)? = orderedItems[1].children.first else {
            return XCTFail("有序第二项下应挂嵌套有序列表")
        }
        XCTAssertEqual(inner.count, 2)

        // 任务列表
        guard case .list(false, _, let tasks) = blocks[8] else { return XCTFail("第 8 块应为任务列表") }
        XCTAssertEqual(tasks.map(\.checked), [false, true])
        XCTAssertEqual(tasks.map { plain($0.inlines) }, ["待办：未完成", "待办：已完成"])

        // 嵌套引用
        guard case .blockquote(let quoted) = blocks[9] else { return XCTFail("第 9 块应为引用块") }
        XCTAssertEqual(quoted.count, 2, "引用块 = 段落 + 嵌套引用")
        XCTAssertEqual(plain(quoted[0]), "引用块第一行\n引用块第二行，含 粗体")
        guard case .blockquote(let innerQuote) = quoted[1] else { return XCTFail("二级引用须嵌套") }
        XCTAssertEqual(innerQuote.map(plain), ["嵌套引用"])

        // 分割线
        XCTAssertEqual(blocks[10], .rule)

        // 表格 1：四列、对齐、转义管道
        guard case .table(let table) = blocks[11] else { return XCTFail("第 11 块应为表格") }
        XCTAssertEqual(table.header, ["接口", "方法", "用途", "状态"])
        XCTAssertEqual(table.aligns, [.leading, .center, .leading, .trailing])
        XCTAssertEqual(table.rows.count, 3)
        XCTAssertEqual(table.rows[2], ["文件", "read|Text", "管道符转义 a | b", "✓"], "转义管道不得切列")

        // 表格 2：七列宽表
        guard case .table(let wide) = blocks[12] else { return XCTFail("第 12 块应为宽表") }
        XCTAssertEqual(wide.columnCount, 7)
        XCTAssertEqual(wide.rows.first?.count, 7)

        // 代码块
        guard case .code(let language, let code) = blocks[13] else { return XCTFail("第 13 块应为代码块") }
        XCTAssertEqual(language, "swift")
        XCTAssertTrue(code.contains("struct Seal {"))

        XCTAssertEqual(blocks[14], .paragraph([.text("结束段落。")]))
    }

    // MARK: - 表格

    func testTableDelimiterVariants() {
        // 首尾管道可选；分隔行冒号定对齐
        let table = nodes("a | b | c\n:--- | :-: | ---:\n1 | 2 | 3")
        guard case .table(let parsed) = table[0] else { return XCTFail("应为表格") }
        XCTAssertEqual(parsed.header, ["a", "b", "c"])
        XCTAssertEqual(parsed.aligns, [.leading, .center, .trailing])
        XCTAssertEqual(parsed.rows, [["1", "2", "3"]])

        // 代码段内的管道不切列；行短于表头补空格、长于表头截断
        let code = nodes("| x | y |\n|---|---|\n| `a|b` | |\n| only |")
        guard case .table(let mixed) = code[0] else { return XCTFail("应为表格") }
        XCTAssertEqual(mixed.rows, [["`a|b`", ""], ["only", ""]])
    }

    func testTableIsNotTableWithoutDelimiterRow() {
        // 单独的管道行（无分隔行）不成表格
        XCTAssertTrue(nodes("| a | b |")[0].isParagraph)
    }

    func testColumnWidthsFillAvailableAndKeepNaturalWhenOverflow() {
        let narrow = TinyMarkdown.Table(header: ["a", "b"], aligns: [.leading, .leading], rows: [["1", "2"]])
        let filled = MarkdownTableView.columnWidths(narrow, available: 320)
        XCTAssertEqual(filled.count, 2)
        XCTAssertEqual(filled.reduce(0, +) + 1, 320, accuracy: 0.5, "总宽不足时余量均分撑满")

        let wide = TinyMarkdown.Table(
            header: ["列一列一列一", "列二列二列二", "列三列三列三"], aligns: [.leading, .leading, .leading],
            rows: [["内容内容内容内容", "内容内容内容内容", "内容内容内容内容"]])
        let natural = MarkdownTableView.columnWidths(wide, available: 200)
        XCTAssertGreaterThan(natural.reduce(0, +), 200, "放不下时保持自然宽横向滚动")

        // 长单元格封顶（≤ 可用宽的 60%），超出部分换行
        let long = TinyMarkdown.Table(
            header: ["短", "很长很长很长很长很长很长很长很长很长很长很长很长的表头"],
            aligns: [.leading, .leading], rows: [])
        // 封顶后总宽装得下 → 余量均分撑满（长列不会独占整行，短列也分到宽度）
        let capped = MarkdownTableView.columnWidths(long, available: 300)
        XCTAssertEqual(capped[0] + capped[1] + 1, 300, accuracy: 0.5)
        XCTAssertLessThan(capped[1], 300 * 0.85)
    }

    // MARK: - 行内

    func testInlineBoldDoesNotLeakAsterisks() {
        XCTAssertEqual(TinyMarkdown.parseInline("**粗体**、后面"), [.strong([.text("粗体")]), .text("、后面")])
        XCTAssertEqual(TinyMarkdown.parseInline("前**粗体**后"), [.text("前"), .strong([.text("粗体")]), .text("后")])
        XCTAssertEqual(plain(TinyMarkdown.parseInline("***粗斜体***")), "粗斜体")
        XCTAssertFalse(plain(TinyMarkdown.parseInline("***粗斜体***")).contains("*"))
    }

    func testInlineUnclosedMarkersStayLiteral() {
        XCTAssertEqual(TinyMarkdown.parseInline("2 * 3 * 4"), [.text("2 * 3 * 4")])
        XCTAssertEqual(plain(TinyMarkdown.parseInline("**未闭合")), "**未闭合")
        XCTAssertEqual(TinyMarkdown.parseInline("a_b_c"), [.text("a_b_c")], "词内下划线不成斜体")
    }

    func testInlineCodeLinksAndEscapes() {
        XCTAssertEqual(TinyMarkdown.parseInline("`a\\b`")[0], .code("a\\b"), "代码段内反斜杠原样")
        XCTAssertEqual(TinyMarkdown.parseInline("[x](https://a.b/c)"), [.link([.text("x")], url: "https://a.b/c")])
        XCTAssertEqual(TinyMarkdown.parseInline("\\[not\\](link)"), [.text("[not](link)")])
        XCTAssertEqual(TinyMarkdown.parseInline("看 https://a.b/x。 后"), [
            .text("看 "), .link([.text("https://a.b/x")], url: "https://a.b/x"), .text("。 后"),
        ])
        XCTAssertEqual(TinyMarkdown.parseInline("<https://a.b>"), [.link([.text("https://a.b")], url: "https://a.b")])
    }

    func testAttributedStringCarriesIntentAndHighlight() {
        let attributed = TinyMarkdown.attributed([.strong([.text("甲")]), .text("乙")], highlight: "甲")
        XCTAssertEqual(String(attributed.characters), "甲乙")
        let strongRun = attributed.runs.first { $0.inlinePresentationIntent?.contains(.stronglyEmphasized) == true }
        XCTAssertNotNil(strongRun, "粗体段须带 stronglyEmphasized 语义")
        let highlighted = attributed.runs.first { $0.backgroundColor != nil }
        XCTAssertNotNil(highlighted, "搜索命中段须带底色")

        let strike = TinyMarkdown.attributed([.strike([.text("删")])])
        XCTAssertTrue(strike.runs.contains { $0.inlinePresentationIntent?.contains(.strikethrough) == true })
    }

    // MARK: - 块级细目

    func testBlocksFenceQuoteRuleAndSetext() {
        let blocks = nodes("标题\n===\n\n```python\nprint(1)\n```\n\n> 引用\n> 续行\n\n* * *\n\n---")
        XCTAssertEqual(blocks[0], .heading(level: 1, inlines: [.text("标题")]), "Setext 一级标题")
        XCTAssertEqual(blocks[1], .code(language: "python", code: "print(1)"))
        XCTAssertEqual(blocks[2], .blockquote([.paragraph([.text("引用"), .lineBreak, .text("续行")])]))
        XCTAssertEqual(blocks[3], .rule)
        XCTAssertEqual(blocks[4], .rule)

        // 未闭合围栏：其后全部按代码块处理（流式半截文本不丢内容）
        let streaming = nodes("正文\n\n```swift\nlet a = 1")
        XCTAssertEqual(streaming.count, 2)
        XCTAssertEqual(streaming[1], .code(language: "swift", code: "let a = 1"))
    }

    func testClosingHeadingHashesStripped() {
        XCTAssertEqual(nodes("## 标题 ##")[0], .heading(level: 2, inlines: [.text("标题")]))
        XCTAssertEqual(nodes("###### 六级")[0], .heading(level: 6, inlines: [.text("六级")]))
        XCTAssertTrue(nodes("####### 七个井号不是标题")[0].isParagraph)
    }

    func testParseCacheReparsesOnlyWhenTextChanges() {
        let cache = TinyMarkdown.ParseCache()
        let first = cache.blocks(for: "a\n\nb")
        XCTAssertEqual(first, cache.blocks(for: "a\n\nb"), "同一文本复用同一份解析结果")
        XCTAssertNotEqual(first, cache.blocks(for: "a\n\nc"), "文本变化须重新解析")
    }
}

private extension TinyMarkdown.BlockNode {
    var isParagraph: Bool {
        if case .paragraph = self { return true }
        return false
    }
}
