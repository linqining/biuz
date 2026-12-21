package cn.zhupi.android.app.ui.screen

import cn.zhupi.android.app.testing.ResourceStrings
import cn.zhupi.android.app.ui.PendingApprovalWakePolicy
import cn.zhupi.android.app.ui.Routes
import cn.zhupi.android.app.ui.chat.QuickSealPhrases
import cn.zhupi.android.app.ui.common.AppStringsHolder
import cn.zhupi.android.app.ui.common.CronHumanizer
import cn.zhupi.android.app.ui.common.PathFormatter
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiColors
import cn.zhupi.android.app.ui.theme.ZhupiDarkPalette
import cn.zhupi.android.app.ui.theme.ZhupiFont
import cn.zhupi.android.app.ui.theme.ZhupiLightPalette
import cn.zhupi.android.app.ui.theme.CodePreviewScale
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.connection.parseAutomationRuns
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 2（品牌灵魂与移动超能力）单测门禁：
 * 覆盖宋体令牌 (V-03)、响应式色板 (V-12)、CronHumanizer (P-14)、PathFormatter (V-11/P-11)、
 * 待批唤醒横幅策略 (P-12)、快捷朱批短语 (P-12)、窄屏默认自动换行 (U-09) 与自动化运行会话跳转解析 (P-14)。
 */
class Phase2BrandAndSuperpowersTest {

    init {
        // CronHumanizer 文案已收口资源（strings_walk_nonui.xml 单一真相源）：JVM 无 Android
        // 资源，装 zh 解析器使断言中文词面继续成立（断言本身未改）。
        AppStringsHolder.install(ResourceStrings.zh())
    }

    @Test
    fun serifTokenAndReactivePaletteSwitchCleanly() {
        val style = ZhupiFont.serifTitle(15.sp)
        assertEquals(FontFamily.Serif, style.fontFamily)
        assertEquals(0.94f, ZhupiAlpha.stampFace, absoluteTolerance = 0.001f)

        val original = ZhupiColors.current
        try {
            ZhupiColors.current = ZhupiDarkPalette
            assertTrue(ZhupiColors.current.isDark)
            ZhupiColors.current = ZhupiLightPalette
            assertFalse(ZhupiColors.current.isDark)
        } finally {
            ZhupiColors.current = original
        }
    }

    @Test
    fun cronHumanizerTranslatesCommonSchedules() {
        assertEquals("--", CronHumanizer.describe(null))
        assertEquals("--", CronHumanizer.describe("   "))
        assertEquals("每 15 分钟", CronHumanizer.describe("*/15 * * * *"))
        assertEquals("工作日 09:00", CronHumanizer.describe("0 9 * * 1-5"))
        assertEquals("周末 21:30", CronHumanizer.describe("30 21 * * 0,6"))
        assertEquals("每月 1 日 08:00", CronHumanizer.describe("0 8 1 * *"))
        assertEquals("complex-expr", CronHumanizer.describe("complex-expr"))
    }

    @Test
    fun pathFormatterMiddleTruncatesAndExtractsParent() {
        val deep = "packages/ui/src/components/approvals/PlanCard.tsx"
        assertEquals(
            "packages/…/approvals/PlanCard.tsx",
            PathFormatter.middleTruncate(deep, maxSegments = 3),
        )
        val (parent, file) = PathFormatter.parentAndFile("android/app/src/main/Theme.kt")
        assertEquals("main", parent)
        assertEquals("Theme.kt", file)

        val (rootParent, rootFile) = PathFormatter.parentAndFile("AGENTS.md")
        assertNull(rootParent)
        assertEquals("AGENTS.md", rootFile)
    }

    @Test
    fun pendingApprovalWakePolicyRulesMatchSpec() {
        // 已在待批页时不弹唤醒横幅
        assertFalse(
            PendingApprovalWakePolicy.shouldPresentOnForegroundReturn(
                pendingCount = 2,
                currentRouteName = Routes.PENDING_APPROVALS,
                activeChatSessionId = null,
                pendingSessionIds = setOf("s1", "s2"),
            ),
        )
        // 当前已在唯一有待批的会话内时不重复弹窗
        assertFalse(
            PendingApprovalWakePolicy.shouldPresentOnForegroundReturn(
                pendingCount = 1,
                currentRouteName = Routes.CHAT,
                activeChatSessionId = "s1",
                pendingSessionIds = setOf("s1"),
            ),
        )
        // 回前台发现跨会话待批时弹出
        assertTrue(
            PendingApprovalWakePolicy.shouldPresentOnForegroundReturn(
                pendingCount = 2,
                currentRouteName = Routes.SESSIONS,
                activeChatSessionId = null,
                pendingSessionIds = setOf("s1", "s2"),
            ),
        )
        // 待批计数递增时弹出，递减时不弹
        assertTrue(
            PendingApprovalWakePolicy.shouldPresentOnCountChange(
                previousCount = 1,
                newCount = 2,
                currentRouteName = Routes.SETTINGS,
                activeChatSessionId = null,
                pendingSessionIds = setOf("s1", "s2"),
            ),
        )
        assertFalse(
            PendingApprovalWakePolicy.shouldPresentOnCountChange(
                previousCount = 3,
                newCount = 2,
                currentRouteName = Routes.SETTINGS,
                activeChatSessionId = null,
                pendingSessionIds = setOf("s1", "s2"),
            ),
        )
    }

    @Test
    fun quickSealPhrasesDefaultWrapAndAutomationSessionId() {
        assertTrue(QuickSealPhrases.defaultZh.size >= 4)
        assertTrue(CodePreviewScale.current.wrapLongLines)
        assertTrue(CodePreviewScale.defaultWrapForScreenWidthDp(390))
        assertFalse(CodePreviewScale.defaultWrapForScreenWidthDp(768))

        val runs = parseAutomationRuns(
            JSONValue.Obj(
                mapOf(
                    "runs" to JSONValue.Arr(
                        listOf(
                            JSONValue.Obj(
                                mapOf(
                                    "runId" to JSONValue.Str("r-1"),
                                    "status" to JSONValue.Str("success"),
                                    "sessionId" to JSONValue.Str("sess_auto_123"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(1, runs.size)
        assertEquals("sess_auto_123", runs.first().sessionId)
    }
}
