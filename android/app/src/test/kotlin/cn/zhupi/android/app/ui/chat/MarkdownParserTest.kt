package cn.zhupi.android.app.ui.chat

import cn.zhupi.android.teststub.StubRenderSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Markdown 块级解析（对位 iOS TinyMarkdown.swift 的解析口径；两端同一份渲染样张把门） */
class MarkdownParserTest {

    private fun blocks(text: String): List<MdBlock> = MarkdownParser.parse(text)

    /** 行内节点摊平成纯文本 */
    private fun plain(nodes: List<MdInline>): String = nodes.joinToString("") { node ->
        when (node) {
            is MdInline.Text -> node.text
            is MdInline.Code -> node.code
            is MdInline.Strong -> plain(node.children)
            is MdInline.Emphasis -> plain(node.children)
            is MdInline.Strike -> plain(node.children)
            is MdInline.Link -> plain(node.children)
            is MdInline.Image -> node.alt
            MdInline.LineBreak -> "\n"
        }
    }

    private fun plain(block: MdBlock): String = when (block) {
        is MdBlock.Heading -> plain(block.inlines)
        is MdBlock.Paragraph -> plain(block.inlines)
        is MdBlock.ListBlock -> block.items.joinToString("|") { plain(it.inlines) }
        is MdBlock.Blockquote -> block.children.joinToString("|") { plain(it) }
        is MdBlock.Code -> block.code
        is MdBlock.Table -> (block.header + block.rows.flatten()).joinToString("|")
        MdBlock.Rule -> "---"
    }

    @Test
    fun headingsLevelsAndParagraphs() {
        assertEquals(
            listOf(
                MdBlock.Heading(1, listOf(MdInline.Text("一级"))),
                MdBlock.Heading(2, listOf(MdInline.Text("二级"))),
                MdBlock.Heading(3, listOf(MdInline.Text("三级"))),
                MdBlock.Paragraph(listOf(MdInline.Text("正文一行"))),
            ),
            blocks("# 一级\n## 二级\n### 三级\n\n正文一行"),
        )
    }

    @Test
    fun paragraphKeepsSoftLineBreaks() {
        // 同一段落的相邻行以换行节点相连（旧版拆成两段）
        assertEquals(
            listOf(MdInline.Text("第一行"), MdInline.LineBreak, MdInline.Text("第二行")),
            (blocks("第一行\n第二行")[0] as MdBlock.Paragraph).inlines,
        )
    }

    @Test
    fun fencedCodeKeepsLanguageAndContent() {
        val parsed = blocks("说明\n\n```kotlin\nval a = 1\nval b = 2\n```\n\n尾行")
        assertEquals(3, parsed.size)
        val code = parsed[1] as MdBlock.Code
        assertEquals("kotlin", code.language)
        assertEquals("val a = 1\nval b = 2", code.code)
        assertEquals(MdBlock.Paragraph(listOf(MdInline.Text("尾行"))), parsed[2])
    }

    @Test
    fun unclosedFenceSwallowsRestAsCode() {
        val parsed = blocks("```python\nprint(1)\nprint(2)")
        assertEquals(1, parsed.size)
        val code = parsed[0] as MdBlock.Code
        assertEquals("python", code.language)
        assertEquals("print(1)\nprint(2)", code.code)
    }

    @Test
    fun tableWithHeaderSeparatorAndRows() {
        val parsed = blocks("| 名称 | 值 |\n|---|:--:|\n| a | 1 |\n| b | 2 |")
        assertEquals(1, parsed.size)
        val table = parsed[0] as MdBlock.Table
        assertEquals(listOf("名称", "值"), table.header)
        assertEquals(listOf(MdAlignment.Leading, MdAlignment.Center), table.aligns)
        assertEquals(listOf(listOf("a", "1"), listOf("b", "2")), table.rows)
    }

    @Test
    fun tableWithoutSeparatorDegradesToParagraphs() {
        assertEquals(listOf(MdBlock.Paragraph(listOf(MdInline.Text("| a | b |")))), blocks("| a | b |"))
    }

    @Test
    fun listsBulletsAndBlankLines() {
        val parsed = blocks("- 一\n* 二\n\n- 三")
        assertEquals(listOf(MdBlock.ListBlock(false, 1, listOf("一", "二", "三").map { MdListItem(listOf(MdInline.Text(it))) })), parsed)
    }

    @Test
    fun emptyAndWhitespaceOnlyYieldNoBlocks() {
        assertTrue(MarkdownParser.parse("").isEmpty())
        assertTrue(MarkdownParser.parse("\n\n   \n").isEmpty())
    }

    // MARK: - 渲染样张整体结构（与 iOS TinyMarkdownTests 同一份样张、同一组断言）

    @Test
    fun renderSampleBlockStructure() {
        val parsed = blocks(StubRenderSample.MARKDOWN)
        assertTrue(parsed.size >= 13, "样张至少 13 个顶层块，实际 ${parsed.size}")

        // 四级标题，# 不残留
        for ((offset, level) in listOf(1, 2, 3, 4).withIndex()) {
            val heading = parsed[offset] as MdBlock.Heading
            assertEquals(level, heading.level)
            assertFalse(plain(heading.inlines).contains("#"), "标题正文不得残留 #")
        }

        // 行内样式段
        val inlineParagraph = (parsed[4] as MdBlock.Paragraph).inlines
        assertEquals(MdInline.Text("普通段落，含 "), inlineParagraph.first())
        assertTrue(MdInline.Strong(listOf(MdInline.Text("粗体"))) in inlineParagraph, "**粗体** 须成粗体且不漏星号")
        assertTrue(MdInline.Emphasis(listOf(MdInline.Text("斜体"))) in inlineParagraph)
        assertTrue(MdInline.Strike(listOf(MdInline.Text("删除线"))) in inlineParagraph)
        assertTrue(MdInline.Code("行内代码") in inlineParagraph)
        assertEquals(3, inlineParagraph.count { it is MdInline.Strong }, "粗体 / 粗斜体 / 嵌套外层粗体共 3 段")
        assertTrue(inlineParagraph.any { node -> node is MdInline.Strong && MdInline.Emphasis(listOf(MdInline.Text("斜体"))) in node.children })
        val paragraphText = plain(inlineParagraph)
        assertTrue(paragraphText.contains("*不是斜体*"), "转义星号按字面量呈现")
        assertFalse(paragraphText.replace("*不是斜体*", "").contains("*"), "除转义外不得残留任何星号：$paragraphText")
        assertTrue(paragraphText.contains("snake_case_name"))
        assertTrue(MdInline.LineBreak in inlineParagraph, "段落内软换行须保留为换行节点")

        // 链接段
        val links = (parsed[5] as MdBlock.Paragraph).inlines
        assertTrue(MdInline.Link(listOf(MdInline.Text("链接文字")), "https://example.com/docs") in links)
        assertTrue(
            MdInline.Link(listOf(MdInline.Text("https://github.com/zai-org/ZCode")), "https://github.com/zai-org/ZCode") in links,
            "裸链接须识别为链接",
        )
        assertTrue(MdInline.Image("示意图", "https://example.com/seal.png") in links)

        // 无序 + 嵌套 + 项内段落
        val unordered = parsed[6] as MdBlock.ListBlock
        assertFalse(unordered.ordered)
        assertEquals(3, unordered.items.size, "两个嵌套项归属第二项，顶层三项")
        assertEquals("无序列表项二，含 代码 与 粗体", plain(unordered.items[1].inlines))
        val nested = unordered.items[1].children.first() as MdBlock.ListBlock
        assertEquals(2, nested.items.size)
        assertEquals(listOf("子段落属于上一项（缩进四空格）"), nested.items[1].children.map { plain(it) })
        assertEquals("无序列表项三", plain(unordered.items[2].inlines))

        // 有序 + 嵌套有序
        val ordered = parsed[7] as MdBlock.ListBlock
        assertTrue(ordered.ordered)
        assertEquals(1, ordered.start)
        assertEquals(listOf("有序列表第一步", "有序列表第二步", "有序列表第三步"), ordered.items.map { plain(it.inlines) })
        val inner = ordered.items[1].children.first() as MdBlock.ListBlock
        assertTrue(inner.ordered)
        assertEquals(2, inner.items.size)

        // 任务列表
        val tasks = parsed[8] as MdBlock.ListBlock
        assertEquals(listOf(false, true), tasks.items.map { it.checked })
        assertEquals(listOf("待办：未完成", "待办：已完成"), tasks.items.map { plain(it.inlines) })

        // 嵌套引用
        val quoted = (parsed[9] as MdBlock.Blockquote).children
        assertEquals(2, quoted.size, "引用块 = 段落 + 嵌套引用")
        assertEquals("引用块第一行\n引用块第二行，含 粗体", plain(quoted[0]))
        assertEquals(listOf("嵌套引用"), (quoted[1] as MdBlock.Blockquote).children.map { plain(it) })

        assertEquals(MdBlock.Rule, parsed[10])

        // 表格 1：四列、对齐、转义管道
        val table = parsed[11] as MdBlock.Table
        assertEquals(listOf("接口", "方法", "用途", "状态"), table.header)
        assertEquals(listOf(MdAlignment.Leading, MdAlignment.Center, MdAlignment.Leading, MdAlignment.Trailing), table.aligns)
        assertEquals(3, table.rows.size)
        assertEquals(listOf("文件", "read|Text", "管道符转义 a | b", "✓"), table.rows[2], "转义管道不得切列")

        // 表格 2：七列宽表
        val wide = parsed[12] as MdBlock.Table
        assertEquals(7, wide.columnCount)
        assertEquals(7, wide.rows.first().size)

        // 代码块
        val code = parsed[13] as MdBlock.Code
        assertEquals("swift", code.language)
        assertTrue(code.code.contains("struct Seal {"))

        assertEquals(MdBlock.Paragraph(listOf(MdInline.Text("结束段落。"))), parsed[14])
    }

    // MARK: - 块级细目

    @Test
    fun tableCellVariants() {
        // 代码段内的管道不切列；行短于表头补空格
        val mixed = (blocks("| x | y |\n|---|---|\n| `a|b` | |\n| only |")[0] as MdBlock.Table)
        assertEquals(listOf(listOf("`a|b`", ""), listOf("only", "")), mixed.rows)
        // 首尾管道可选
        val bare = (blocks("a | b | c\n:--- | :-: | ---:\n1 | 2 | 3")[0] as MdBlock.Table)
        assertEquals(listOf("a", "b", "c"), bare.header)
        assertEquals(listOf(MdAlignment.Leading, MdAlignment.Center, MdAlignment.Trailing), bare.aligns)
    }

    @Test
    fun fenceQuoteRuleAndSetext() {
        val parsed = blocks("标题\n===\n\n```python\nprint(1)\n```\n\n> 引用\n> 续行\n\n* * *\n\n---")
        assertEquals(MdBlock.Heading(1, listOf(MdInline.Text("标题"))), parsed[0], "Setext 一级标题")
        assertEquals(MdBlock.Code("python", "print(1)"), parsed[1])
        assertEquals(MdBlock.Blockquote(listOf(MdBlock.Paragraph(listOf(MdInline.Text("引用"), MdInline.LineBreak, MdInline.Text("续行"))))), parsed[2])
        assertEquals(MdBlock.Rule, parsed[3])
        assertEquals(MdBlock.Rule, parsed[4])
    }

    @Test
    fun closingHeadingHashesStripped() {
        assertEquals(MdBlock.Heading(2, listOf(MdInline.Text("标题"))), blocks("## 标题 ##")[0])
        assertEquals(6, (blocks("###### 六级")[0] as MdBlock.Heading).level)
        assertTrue(blocks("####### 七个井号不是标题")[0] is MdBlock.Paragraph)
    }
}

/** 行内标记（**粗体** / `行内代码`）—— iOS `inline(_:)` 同口径扫描 */
class InlineMarkdownTest {

    @Test
    fun boldSpanApplied() {
        val annotated = inlineAnnotated("前 **粗体** 后")
        assertEquals("前 粗体 后", annotated.text)
        val bold = annotated.spanStyles.filter { it.item.fontWeight == androidx.compose.ui.text.font.FontWeight.Bold }
        assertEquals(1, bold.size)
        assertEquals("粗体", annotated.text.substring(bold[0].start, bold[0].end))
    }

    @Test
    fun inlineCodeSpanApplied() {
        val annotated = inlineAnnotated("跑 `pnpm test` 看看")
        assertEquals("跑 pnpm test 看看", annotated.text)
        val mono = annotated.spanStyles.filter { it.item.fontFamily != null }
        assertEquals(1, mono.size)
        assertEquals("pnpm test", annotated.text.substring(mono[0].start, mono[0].end))
    }

    @Test
    fun unclosedMarkersKeptLiteral() {
        assertEquals("2 * 3 = 6", inlineAnnotated("2 * 3 = 6").text)
        assertEquals("反引号 `未闭合", inlineAnnotated("反引号 `未闭合").text)
        assertTrue(inlineAnnotated("2 * 3 = 6").spanStyles.isEmpty())
    }

    @Test
    fun emptyPairNotTreatedAsMarkup() {
        assertEquals("a**b", inlineAnnotated("a**b").text)
    }
}

/** 中文斜体回归（真机实测星号外露） */
class InlineItalicRegressionTest {
    @Test
    fun chineseItalicStripsStars() {
        val annotated = inlineAnnotated("提醒一下：*工作流刚经历一次供应商网络抖动*，不需要你做任何操作。")
        assertEquals("提醒一下：工作流刚经历一次供应商网络抖动，不需要你做任何操作。", annotated.text)
        assertEquals(1, annotated.spanStyles.size)
    }

    @Test
    fun boldInSameLine() {
        val annotated = inlineAnnotated("前 **加粗** 后 *斜体* 尾")
        assertEquals("前 加粗 后 斜体 尾", annotated.text)
        assertEquals(2, annotated.spanStyles.size)
    }

    @Test
    fun searchHighlightMarksCaseInsensitiveHitsAcrossSpans() {
        val annotated = inlineAnnotated("Check **Batch4** and `batch4_api`", highlightQuery = "batch4")
        assertEquals("Check Batch4 and batch4_api", annotated.text)
        val highlighted = annotated.spanStyles.filter { it.item.background != androidx.compose.ui.graphics.Color.Unspecified }
        assertTrue(highlighted.size >= 2, "命中加粗与代码片段都应高亮")
        val plain = plainHighlightedAnnotated("Alpha beta alpha", highlightQuery = "ALPHA")
        assertEquals(2, plain.spanStyles.size)
    }
}
