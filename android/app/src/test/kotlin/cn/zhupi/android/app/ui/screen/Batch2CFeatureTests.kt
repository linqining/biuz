package cn.zhupi.android.app.ui.screen

import cn.zhupi.android.app.ui.chat.ChatViewModel
import cn.zhupi.android.app.ui.chat.questionAnswersAnswer
import cn.zhupi.android.app.ui.chat.resolveQueueReorderAnchor
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.connection.parseDesktopSettingEntries
import cn.zhupi.android.protocol.DiffLineKind
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.store.RemoteFileStore
import cn.zhupi.android.protocol.RemoteInteractionOption
import cn.zhupi.android.protocol.RemoteInteractionQuestion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Batch 2C 双端回归门（F2 / F6 / F7 / F8 / U6 / U7 / U8）。 */
class Batch2CFeatureTests {

    @Test
    fun parsePatchSkipsFileHeadersBeforePlusMinus() {
        val patch = """
            diff --git a/src/a.kt b/src/a.kt
            index 111..222 100644
            --- a/src/a.kt
            +++ b/src/a.kt
            @@ -10,2 +10,2 @@
             unchanged
            -oldLine
            +newLine
        """.trimIndent()
        val lines = RemoteFileStore.parsePatch(patch)
        assertEquals(4, lines.size, "+++ / --- / diff / index 文件头必须被过滤")
        assertEquals(DiffLineKind.hunk, lines[0].kind)
        assertEquals(DiffLineKind.ctx, lines[1].kind)
        assertEquals(10, lines[1].oldNumber)
        assertEquals(10, lines[1].newNumber)
        assertEquals(DiffLineKind.del, lines[2].kind)
        assertEquals(11, lines[2].oldNumber)
        assertEquals(DiffLineKind.add, lines[3].kind)
        assertEquals(11, lines[3].newNumber)
    }

    @Test
    fun dataBaseDirIsForcedReadOnly() {
        val entries = parseDesktopSettingEntries(
            JSONValue.Obj(
                mapOf(
                    "dataBaseDir" to JSONValue.Str("/Users/mac/.zcode"),
                    "messageStreamShowTodos" to JSONValue.Bool(false),
                ),
            ),
        )
        val dataBaseDir = entries.first { it.key == "dataBaseDir" }
        assertTrue(dataBaseDir.readonly, "托管桌面端 dataBaseDir 必须只读")
    }

    @Test
    fun codingPlanCandidatesAndRemainingPercentFormula() {
        val settings = mapOf(
            "providerFamilyDomain" to JSONValue.Str("bigmodel"),
            "providerFamilyConnectionSelections" to JSONValue.Obj(
                mapOf(
                    "bigmodel" to JSONValue.Obj(
                        mapOf(
                            "kind" to JSONValue.Str("team-coding-plan"),
                            "organizationId" to JSONValue.Str("org-1"),
                            "projectId" to JSONValue.Str("proj-1"),
                        ),
                    ),
                ),
            ),
        )
        val candidates = AppSession.buildCodingPlanCandidates(settings)
        assertEquals("account:bigmodel-team-coding-plan", candidates.first().providerId)
        assertEquals("bigmodel", candidates.first().accountAccess["family"]?.stringValue)
        assertEquals("team-coding-plan", candidates.first().accountAccess["planKind"]?.stringValue)
        assertTrue(AppSession.isSameCodingPlanLimitCategory("CREDIT_LIMIT", "TOKENS_LIMIT"))

        val limitDict = mapOf(
            "type" to JSONValue.Str("CREDIT_LIMIT"),
            "unit" to JSONValue.Int(3),
            "number" to JSONValue.Int(5),
            "percentage" to JSONValue.Double(35.0),
            "remaining" to JSONValue.Double(100.0),
        )
        assertEquals(65.0, AppSession.codingPlanRemainingPercent(limitDict))
        assertNull(
            AppSession.codingPlanRemainingPercent(
                mapOf(
                    "unit" to JSONValue.Int(3),
                    "number" to JSONValue.Int(5),
                    "remaining" to JSONValue.Double(100.0),
                ),
            ),
        )
    }

    @Test
    fun singleSelectQuestionPrefersCustomTextOverOption() {
        val q = RemoteInteractionQuestion(
            question = "请选择策略",
            header = "模式",
            options = listOf(RemoteInteractionOption("opt-a", "A")),
            multiSelect = false,
        )
        val answer = questionAnswersAnswer(
            questions = listOf(q),
            selections = mapOf(0 to setOf("opt-a")),
            texts = mapOf(0 to "自定义策略"),
        )
        val content = answer["content"]?.objectValue
        assertEquals("自定义策略", content?.get("answer_0")?.stringValue)
        assertEquals("自定义策略", content?.get("answer")?.stringValue)
    }

    @Test
    fun queueReorderAnchorMovesDownwardToTail() {
        val ids = listOf("q1", "q2", "q3")
        assertEquals("q1", resolveQueueReorderAnchor(ids, draggedId = "q3", targetId = "q1"))
        assertEquals("q3", resolveQueueReorderAnchor(ids, draggedId = "q1", targetId = "q2"))
        assertNull(resolveQueueReorderAnchor(ids, draggedId = "q1", targetId = "q3"))
    }

    @Test
    fun composerMentionMarkdownAndTriggersAndCommandCenterPrefixes() {
        assertEquals(
            "[App.kt](./src/App.kt)",
            ChatViewModel.buildFileMentionMarkdown(
                path = "/ws/src/App.kt",
                label = "App.kt",
                isDirectory = false,
                workspaceRoot = "/ws",
            ),
        )
        assertEquals(
            "[components](./src/components/)",
            ChatViewModel.buildFileMentionMarkdown(
                path = "src/components",
                label = "components",
                isDirectory = true,
            ),
        )
        assertEquals('$' to "code-review", ChatViewModel.parseComposerTrigger("¥code-review"))
        assertEquals('$' to "skill:test", ChatViewModel.parseComposerTrigger("￥skill:test"))
        assertTrue(ChatViewModel.isCjkTriggerBoundary('看'))
        assertEquals("files" to "Main.kt", parseCommandCenterQuery("@Main.kt", "all"))
        assertEquals("conversations" to "登录", parseCommandCenterQuery("#登录", "all"))
    }

    @Test
    fun diffDecisionModeMatchesGitStageUnstageSemanticsAndDesktopSettingsDropsMobilePush() {
        assertEquals(DiffCardDecisionMode.STAGE_ONLY, diffDecisionModeFor(DiffSource.WorkspaceUnstaged))
        assertEquals(DiffCardDecisionMode.STAGE_ONLY, diffDecisionModeFor(DiffSource.Session))
        assertEquals(DiffCardDecisionMode.UNSTAGE_ONLY, diffDecisionModeFor(DiffSource.WorkspaceStaged))
        assertEquals(DiffCardDecisionMode.NONE, diffDecisionModeFor(DiffSource.Branch))
        assertTrue("mobilePushEnabled" !in keyNameRes, "移动端无承接的 mobilePushEnabled 必须自桌面设置展示表移除")
    }
}
