package cn.zhupi.android.app.ui.screen

import cn.zhupi.android.app.testing.ResourceStrings
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [tokenUsageLine] 回归门（iOS `TaskOutputView.tokenUsageLine` 同口径，2026-12-20 走查）：
 * 逐段本地化 + 千分位分组，段内标签与数值以不换行空格相连（折行只在「·」两侧）。
 * 词面取自仓库资源 XML（[ResourceStrings]），不在这里复述一份文案。
 */
class TaskOutputUsageLineTest {

    private val previousLocale = Locale.getDefault()

    @AfterTest
    fun restoreLocale() {
        Locale.setDefault(previousLocale)
    }

    @Test
    fun zhSegmentsAreGroupedAndJoinedWithNoBreakSpace() {
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        val line = tokenUsageLine(ResourceStrings.zh(), input = 100_000, output = 23_456, total = 123_456)
        assertEquals("输\u2060入\u00A0100,000 · 输\u2060出\u00A023,456 · 合\u2060计\u00A0123,456", line)
    }

    @Test
    fun enSegmentsFollowTheSameShape() {
        Locale.setDefault(Locale.US)
        val line = tokenUsageLine(ResourceStrings.en(), input = 100_000, output = 23_456, total = 123_456)
        assertEquals("Input\u00A0100,000 · Output\u00A023,456 · Total\u00A0123,456", line)
    }

    @Test
    fun cjkLabelCharactersAreGluedWithWordJoiner() {
        // 「合计」两字之间是折行点：须插词连接符；标签与数值间为不换行空格（iOS 同口径）
        assertEquals("合\u2060计\u00A0123,456", unbreakableSegment("合计 123,456"))
        assertEquals("Total\u00A0123,456", unbreakableSegment("Total 123,456"))
    }

    @Test
    fun everySegmentIsUnbreakable() {
        Locale.setDefault(Locale.US)
        val segments = tokenUsageLine(ResourceStrings.zh(), input = 12, output = 34, total = 56).split(" · ")
        assertEquals(3, segments.size)
        segments.forEach { segment ->
            assertTrue('\u00A0' in segment, "段内须有不换行空格：$segment")
            assertFalse(' ' in segment, "段内不得留普通空格（会被折行拆开）：$segment")
        }
    }
}
