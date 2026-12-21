package cn.zhupi.android.app.ui.screen

import cn.zhupi.android.app.ui.chat.ChatMentionHandoffBox
import cn.zhupi.android.app.ui.chat.TurnGrouping
import cn.zhupi.android.app.ui.chat.formatCountdownMmSs
import cn.zhupi.android.connection.DesktopSettingsRow
import cn.zhupi.android.protocol.ChatMessage
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.protocol.MessageRole
import cn.zhupi.android.protocol.MessageStatus
import cn.zhupi.android.protocol.ToolCall
import cn.zhupi.android.protocol.ToolCallStatus
import cn.zhupi.android.protocol.ToolKind
import cn.zhupi.android.store.parseSavedWorkflowsResponse
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Phase1UxParityTest {

    @Test
    fun inChatSearchKeepsFullTimelineAndComputesExactStepTargets() {
        val messages = listOf(
            ChatMessage(
                id = "row-1",
                role = MessageRole.user,
                text = "帮我检查登录超时逻辑",
                status = MessageStatus.done,
                turnIndex = 0,
                rowKind = "userText",
                timestamp = 1_000L,
            ),
            ChatMessage(
                id = "row-2",
                role = MessageRole.agent,
                text = "",
                status = MessageStatus.done,
                turnIndex = 0,
                rowKind = "toolUse",
                toolCall = ToolCall(
                    id = "tc-1",
                    kind = ToolKind.read,
                    target = "src/auth/AuthTimeoutHandler.kt",
                    status = ToolCallStatus.done,
                    output = "const val DEFAULT_TIMEOUT_MS = 15000",
                ),
                timestamp = 1_100L,
            ),
            ChatMessage(
                id = "row-3",
                role = MessageRole.agent,
                text = "已确认默认超时为 15 秒。",
                status = MessageStatus.done,
                turnIndex = 0,
                rowKind = "assistantText",
                timestamp = 1_200L,
            ),
            ChatMessage(
                id = "row-4",
                role = MessageRole.user,
                text = "顺便看看样式配置",
                status = MessageStatus.done,
                turnIndex = 1,
                rowKind = "userText",
                timestamp = 2_000L,
            ),
            ChatMessage(
                id = "row-5",
                role = MessageRole.agent,
                text = "样式配置一切正常。",
                status = MessageStatus.done,
                turnIndex = 1,
                rowKind = "assistantText",
                timestamp = 2_100L,
            ),
            ChatMessage(
                id = "row-6",
                role = MessageRole.user,
                text = "再改一下 AuthTimeoutHandler 的重试次数",
                status = MessageStatus.done,
                turnIndex = 2,
                rowKind = "userText",
                timestamp = 3_000L,
            ),
            ChatMessage(
                id = "row-7",
                role = MessageRole.agent,
                text = "已调整重试上限。",
                status = MessageStatus.done,
                turnIndex = 2,
                rowKind = "assistantText",
                timestamp = 3_100L,
            ),
        )

        // U-08：搜索激活时不过滤时间线，全量 3 个 TurnUnit 完整保留
        val turnUnits = TurnGrouping.group(messages)
        assertEquals(3, turnUnits.size)

        // 搜索 "AuthTimeoutHandler" 命中第 0 回合（工具卡 target）和第 2 回合（用户消息），跳过第 1 回合
        val matches = computeInChatSearchMatches(turnUnits, "authtimeouthandler")
        assertEquals(listOf(0, 2), matches)
        // currentHit / totalHits 与命中下标长度严格一致（不再出现 2 vs 3 的错位）
        val totalHits = matches.size
        assertEquals(2, totalHits)
        assertEquals(0, matches[0])
        assertEquals(2, matches[1])

        // 零命中时返回空列表，但原始 turnUnits 仍保留全部 3 个回合上下文
        val noMatches = computeInChatSearchMatches(turnUnits, "non_existent_keyword_xyz")
        assertTrue(noMatches.isEmpty())
        assertEquals(3, turnUnits.size)
    }

    @Test
    fun questionCountdownFormatsExactMinutesAndSeconds() {
        assertEquals("05:00", formatCountdownMmSs(300_000L))
        assertEquals("01:05", formatCountdownMmSs(65_000L))
        assertEquals("00:01", formatCountdownMmSs(250L))
        assertEquals("00:00", formatCountdownMmSs(0L))
        assertEquals("00:00", formatCountdownMmSs(-1_500L))
    }

    @Test
    fun pendingApprovalsAutoExpandsFirstPrewarmsSecondAndAutoAdvances() {
        val ids = listOf("sess-a", "sess-b", "sess-c")

        // 初次进入：默认展开第 1 条，后台预热第 2 条（最多 2 路并发订阅）
        val (initialExpanded, initialPrewarm) = planPendingApprovalSubscriptions(
            inlineIds = ids,
            currentExpandedId = null,
            userCollapsedAll = false,
        )
        assertEquals("sess-a", initialExpanded)
        assertEquals("sess-b", initialPrewarm)

        // 用户手动展开第 2 条时，预热自动顺延到第 3 条
        val (secondExpanded, secondPrewarm) = planPendingApprovalSubscriptions(
            inlineIds = ids,
            currentExpandedId = "sess-b",
            userCollapsedAll = false,
        )
        assertEquals("sess-b", secondExpanded)
        assertEquals("sess-c", secondPrewarm)

        // 用户手动全部收起时，不强行重新展开
        val (collapsedExpanded, collapsedPrewarm) = planPendingApprovalSubscriptions(
            inlineIds = ids,
            currentExpandedId = null,
            userCollapsedAll = true,
        )
        assertNull(collapsedExpanded)
        assertNull(collapsedPrewarm)

        // 盖章并完成 700ms 停驻后：从第 1 条自动流转到第 2 条；若完成的是末尾条则回卷到首条剩余项；最后一条完成归 null
        assertEquals("sess-b", resolveNextPendingSessionId(ids, "sess-a"))
        assertEquals("sess-c", resolveNextPendingSessionId(ids, "sess-b"))
        assertEquals("sess-a", resolveNextPendingSessionId(ids, "sess-c"))
        assertNull(resolveNextPendingSessionId(listOf("sess-only"), "sess-only"))
    }

    @Test
    fun chatMentionHandoffDrainsOncePerSession() {
        ChatMentionHandoffBox.clear()
        val beforeVersion = ChatMentionHandoffBox.version.value
        ChatMentionHandoffBox.deposit("sess-1", "@\"src/App.kt\"")
        ChatMentionHandoffBox.deposit("sess-1", "@\"README.md\"")
        ChatMentionHandoffBox.deposit("sess-2", "@\"other.kt\"")

        assertTrue(ChatMentionHandoffBox.version.value > beforeVersion)
        assertEquals(listOf("@\"src/App.kt\"", "@\"README.md\""), ChatMentionHandoffBox.drain("sess-1"))
        assertTrue(ChatMentionHandoffBox.drain("sess-1").isEmpty())
        assertEquals(listOf("@\"other.kt\""), ChatMentionHandoffBox.drain("sess-2"))
        ChatMentionHandoffBox.clear()
    }

    @Test
    fun savedWorkflowsResponseParsesAndDeduplicates() {
        val payload = JSONValue.Obj(
            mapOf(
                "entries" to JSONValue.Arr(
                    listOf(
                        JSONValue.Obj(
                            mapOf(
                                "name" to JSONValue.Str("daily-review"),
                                "scope" to JSONValue.Str("project"),
                                "meta" to JSONValue.Obj(mapOf("description" to JSONValue.Str("每日代码巡检"))),
                            ),
                        ),
                        JSONValue.Obj(
                            mapOf(
                                "name" to JSONValue.Str("daily-review"),
                                "scope" to JSONValue.Str("project"),
                            ),
                        ),
                        JSONValue.Obj(
                            mapOf(
                                "name" to JSONValue.Str("release-check"),
                                "scope" to JSONValue.Str("global"),
                                "description" to JSONValue.Str("发版前核对"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val parsed = parseSavedWorkflowsResponse(payload)
        assertEquals(2, parsed.size)
        assertEquals("daily-review", parsed[0].name)
        assertEquals("project", parsed[0].scope)
        assertEquals("每日代码巡检", parsed[0].description)
        assertEquals("release-check", parsed[1].name)
        assertEquals("global", parsed[1].scope)
    }

    @Test
    fun desktopSettingsPrunesPureElectronKeysAndGatesDevOpsKeys() {
        val mustBePruned = listOf(
            "closeToTrayOnWindows",
            "desktopZoomLevel",
            "desktopChromiumHardwareAccelerationEnabled",
            "terminalFontFamily",
            "httpProxyCaCertPath",
            "terminalInheritSystemProfile",
            "integratedTerminalShell",
            "embeddedBrowserAllowInsecureCertificates",
            "embeddedBrowserViewportPreference",
            "fileTreeHtmlClickOpensBrowser",
            "computerUseComposerEntryHidden",
            "messageStreamShowReasoning",
            "messageStreamShowTodos",
        )
        mustBePruned.forEach { forbidden ->
            assertFalse(
                forbidden in keyNameRes,
                "纯桌面/重复设置键 `$forbidden` 应已从移动端 DesktopSettingsScreen 白名单移除",
            )
        }

        val sampleFetched = listOf(
            DesktopSettingsRow("closeToTrayOnWindows", JSONValue.Bool(true), readonly = false),
            DesktopSettingsRow("desktopZoomLevel", JSONValue.Int(100), readonly = false),
            DesktopSettingsRow("httpProxy", JSONValue.Str("http://127.0.0.1:7890"), readonly = false),
            DesktopSettingsRow("dataBaseDir", JSONValue.Str("/Users/mac/.zcode"), readonly = true),
            DesktopSettingsRow("keepAwakeWhileRunning", JSONValue.Bool(true), readonly = false),
            DesktopSettingsRow("memoryEnabled", JSONValue.Bool(true), readonly = false),
        )

        val normalVisible = filterVisibleDesktopSettings(sampleFetched, developerMode = false).map { it.key }
        assertEquals(listOf("keepAwakeWhileRunning", "memoryEnabled"), normalVisible)

        val devVisible = filterVisibleDesktopSettings(sampleFetched, developerMode = true).map { it.key }
        assertEquals(listOf("keepAwakeWhileRunning", "memoryEnabled", "httpProxy", "dataBaseDir"), devVisible)
    }

    @Test
    fun bilingualStringsXmlHaveIdenticalKeySets() {
        val resRoot = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
            File("android/app/src/main/res"),
        ).firstOrNull { it.isDirectory } ?: return

        val zhFile = File(resRoot, "values/strings.xml")
        val enFile = File(resRoot, "values-en/strings.xml")
        assertTrue(zhFile.isFile, "Missing values/strings.xml")
        assertTrue(enFile.isFile, "Missing values-en/strings.xml")

        fun extractStringKeys(xmlFile: File): Set<String> {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
            val nodes = doc.getElementsByTagName("string")
            val keys = LinkedHashSet<String>()
            for (i in 0 until nodes.length) {
                val name = nodes.item(i).attributes?.getNamedItem("name")?.nodeValue
                if (!name.isNullOrEmpty()) keys.add(name)
            }
            return keys
        }

        val zhKeys = extractStringKeys(zhFile)
        val enKeys = extractStringKeys(enFile)
        val missingInEn = zhKeys - enKeys
        val missingInZh = enKeys - zhKeys
        assertTrue(
            missingInEn.isEmpty() && missingInZh.isEmpty(),
            "values/strings.xml 与 values-en/strings.xml 键集必须 100% 对等！\n" +
                "missingInEn=$missingInEn\nmissingInZh=$missingInZh",
        )
    }
}
