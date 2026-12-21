package cn.zhupi.android.app

import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.teststub.E2EStubServer
import cn.zhupi.android.teststub.StubRenderSample
import cn.zhupi.android.teststub.StubV4Frames
import cn.zhupi.android.teststub.stubNum
import cn.zhupi.android.teststub.stubObj
import java.io.File

/**
 * 替身服务器活体宿主（模拟器/真机链路验证专用，非常规单测）：
 * 在宿主机起 E2EStubServer → 注水「置顶/运行转圈/等待确认」三行 sessions-index 快照 +
 * 主会话界面渲染组件样张会话（与 iOS 替身 `sess-e2e-*` 逐一镜像）→
 * 把端口写 /tmp/m2ui-stub-port → 阻塞等 /tmp/m2ui-stub-stop 哨兵（UI 侧验证完写哨兵收尾）。
 * **默认禁用**（普通套件零开销跳过；否则它会阻塞 10 分钟）——手工启用方式：
 *   gradle -p android :app:testDebugUnitTest --tests cn.zhupi.android.app.StubLiveServerTest
 *        -Dzhupi.stubLive=true
 * 模拟器内以 10.0.2.2:<port> 手动连接（宿主机回环映射）。
 */
class StubLiveServerTest {

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "zhupi.stubLive", matches = "true")
    fun hostStubUntilSentinel() {
        // 模拟器可达绑定：0.0.0.0（模拟器 10.0.2.2 → 宿主 loopback 对 HttpURLConnection
        // 间歇不可达实机实证，LAN IP 直连为既有已验路径——2026-11-21 ghost hint UI 轮）
        val server = E2EStubServer(host = "0.0.0.0")
        // 3.17.2 输入预测：Host 能力宣告 + 回执注水（模拟器 ghost hint 冒烟）
        server.serverCapabilities["inputPrediction"] = JSONValue.Bool(true)
        server.methodHandlers["conversationInputPredictionV4"] = { args ->
            stubObj(
                "decision" to JSONValue.Str("show"),
                "candidates" to JSONValue.Arr(
                    listOf(stubObj("text" to JSONValue.Str(" 替身预测续写文本"), "confidence" to JSONValue.Double(0.9))),
                ),
                "topConfidence" to JSONValue.Double(0.9),
                "requestId" to JSONValue.Str(args?.get("requestId")?.stringValue ?: ""),
            )
        }
        renderSessions().forEach { (sessionId, rows, pending) ->
            server.seedConversationRows(sessionId, rows)
            server.setConversationSnapshot(sessionId, conversationSnapshot(sessionId, rows, pending))
        }
        val port = server.start()
        server.setSessionsIndexSnapshot(snapshot(server.workspacePath))
        File(PORT_FILE).writeText(port.toString())
        println("STUB-LIVE port=$port workspace=${server.workspacePath}")
        // 存活窗可配置（-Dzhupi.stubLiveMinutes；缺省 10min——模拟器 UI 链路验证轮延长到 60）
        val minutes = System.getProperty("zhupi.stubLiveMinutes")?.toLongOrNull() ?: 10L
        val deadline = System.currentTimeMillis() + minutes * 60_000L
        while (System.currentTimeMillis() < deadline && !File(STOP_SENTINEL).exists()) {
            Thread.sleep(500)
        }
        server.stop()
        File(PORT_FILE).delete()
        println("STUB-LIVE stopped")
    }

    // MARK: 渲染组件样张会话（iOS E2ELoginStubServer.swift `sess-e2e-*` 镜像，行形逐字段同构）

    /** 会话 → (历史行, 挂起交互)；挂起交互进快照 state.pendingInteractions（键级整替口径） */
    private fun renderSessions(): List<Triple<String, List<JSONValue>, List<JSONValue>>> {
        val renderRows = listOf(
            StubV4Frames.userRow(1, "turn-render-1", StubRenderSample.USER_PROMPT, "cmd-render-1", 1),
            StubV4Frames.assistantRow(2, "turn-render-1", StubRenderSample.MARKDOWN, 2),
        )
        return listOf(
            // Markdown 样张（主会话界面 Markdown 渲染组件固定样本；两端同一份文本）
            Triple(StubRenderSample.SESSION_ID, renderRows, emptyList()),
            // 工具卡 + 权限审批卡（iOS sess-e2e-1）
            Triple(
                "sess-e2e-1",
                listOf(
                    userRow(1, "更早的问题：把网关重试参数梳理一下"),
                    assistantRow(2, "替身助手：更早页 · 重试参数已梳理"),
                    toolRow(3, "tool-e2e-0", "Read", "{\"file_path\":\"gateway.ts\"}", "read 120 lines"),
                    userRow(4, "帮我把登录超时问题定位一下"),
                    assistantRow(5, "替身助手：历史行链路正常"),
                    toolRow(6, "tool-e2e-1", "Bash", "{\"command\":\"grep -rn timeout server/\"}", "1 match: gateway.ts:42"),
                ),
                listOf(
                    stubObj(
                        "id" to JSONValue.Str("int-e2e-perm-1"),
                        "kind" to JSONValue.Str("permission"),
                        "title" to JSONValue.Str("Bash"),
                        "command" to JSONValue.Str("rm -rf /Users/e2e/zcode-workspace/build"),
                        "path" to JSONValue.Str("/Users/e2e/zcode-workspace"),
                        "impact" to JSONValue.Str("删除构建产物目录 build/（约 40MB，可重新生成）"),
                    ),
                ),
            ),
            // 六类行全 kind：userInput / assistantText / reasoning / toolCall / subagent / artifact
            Triple(
                "sess-e2e-3",
                listOf(
                    userRow(1, "生成一份六类行渲染基线"),
                    assistantRow(2, "替身助手：六类行渲染基线已就绪"),
                    row(3, "turn-3", "reasoning", "text" to JSONValue.Str("先核对投影映射再生成产物"), "state" to JSONValue.Str("complete")),
                    // 裸文本入参（非 JSON）：覆盖 ToolDisplayModel 的 loose 回退——命令按原文呈现
                    toolRow(4, "tool-six-0", "Bash", "swift build", "Build complete"),
                    row(5, "turn-3", "subagent", "subagentType" to JSONValue.Str("reviewer"), "summaryText" to JSONValue.Str("六类行渲染复查通过")),
                    row(6, "turn-3", "artifact", "displayName" to JSONValue.Str("六类行基线.md"), "artifactType" to JSONValue.Str("file")),
                ),
                emptyList(),
            ),
            // 流程面板 plan 行 + 计划审批挂起交互（上游真实形态：kind=userInput、
            // plan_approval 在 payload.schema.interaction、计划正文在 payload.input.plan）
            Triple(
                "sess-e2e-plan",
                listOf(
                    userRow(1, "把登录超时修复拆成计划执行"),
                    row(
                        2, "turn-plan", "plan",
                        "items" to JSONValue.Arr(
                            listOf(
                                planItem("plan-e2e-1", "梳理登录超时复现路径", "completed"),
                                planItem("plan-e2e-2", "修补会话重连竞态", "in_progress"),
                                planItem("plan-e2e-3", "补回归测试并归档", "pending"),
                            ),
                        ),
                    ),
                    assistantRow(3, "替身助手：计划已生成，按步推进"),
                ),
                listOf(
                    stubObj(
                        "id" to JSONValue.Str("int-e2e-plan-1"),
                        "kind" to JSONValue.Str("userInput"),
                        "payload" to stubObj(
                            "kind" to JSONValue.Str("userInput"),
                            "prompt" to JSONValue.Str("Review this implementation plan."),
                            "toolName" to JSONValue.Str("ExitPlanMode"),
                            "schema" to stubObj("interaction" to JSONValue.Str("plan_approval"), "toolName" to JSONValue.Str("ExitPlanMode")),
                            "input" to stubObj(
                                "plan" to JSONValue.Str("第一步：梳理登录超时复现路径\n第二步：修补会话重连竞态\n第三步：补回归测试并归档"),
                            ),
                        ),
                    ),
                ),
            ),
            // 思考折叠：complete 态 reasoning 行（默认折叠，点开展开正文）
            Triple(
                "sess-e2e-think",
                listOf(
                    userRow(1, "解释一下会话重连的退避策略"),
                    row(
                        2, "turn-think", "reasoning",
                        "text" to JSONValue.Str("推理行：先核对退避基数 500ms 与上限 10s，再对照重连计数上限 6 次"),
                        "state" to JSONValue.Str("complete"),
                    ),
                    assistantRow(3, "替身助手：退避为 min(10s, 500ms·2^n)，最多 6 次"),
                ),
                emptyList(),
            ),
            // 用户选区引用卡：userInput 行携带官方 userselect 尾部块
            Triple(
                "sess-e2e-usel",
                listOf(
                    userRow(
                        1,
                        "\n看看这些引用的上下文\n\n# userselect:\n```userselect\n" +
                            "[{\"text\":\"挂起 20 项的分类和细分逻辑——纯对话引用\"}," +
                            "{\"text\":\"文件内选中的片段\",\"path\":\"/Users/e2e/zcode_mobile/Sources/ChatView.swift\"}]\n```\n",
                    ),
                    assistantRow(2, "替身助手：引用上下文已收到"),
                ),
                emptyList(),
            ),
            // ExitPlanMode 计划预览卡：toolCall 行 inputText 为官方 input schema JSON
            Triple(
                "sess-e2e-exitplan",
                listOf(
                    userRow(1, "把登录超时修复拆成计划执行"),
                    row(
                        2, "turn-exitplan", "toolCall",
                        "toolCallId" to JSONValue.Str("tool-exitplan-0"),
                        "toolName" to JSONValue.Str("ExitPlanMode"),
                        "inputText" to JSONValue.Str(
                            "{\"allowedPrompts\":[{\"prompt\":\"run swift build\",\"tool\":\"Bash\"}]," +
                                "\"plan\":\"# E2E 计划标题\\n\\n## 背景\\n\\n替身注入的计划正文，验证计划预览卡与全文 sheet。\"}",
                        ),
                        "status" to JSONValue.Str("success"),
                        "output" to outputText("plan approved"),
                    ),
                    assistantRow(3, "替身助手：计划已按步推进"),
                ),
                emptyList(),
            ),
            // 提问卡（多题 + options + 自由输入）
            Triple(
                "sess-e2e-ask",
                listOf(userRow(1, "请帮我确认模型和补充说明"), assistantRow(2, "替身助手：我先确认两个问题。")),
                listOf(
                    stubObj(
                        "id" to JSONValue.Str("int-e2e-ask-1"),
                        "kind" to JSONValue.Str("userInput"),
                        "payload" to stubObj(
                            "kind" to JSONValue.Str("userInput"),
                            "prompt" to JSONValue.Str("请确认以下问题"),
                            "freeText" to JSONValue.Bool(true),
                            "questions" to JSONValue.Arr(
                                listOf(
                                    question("选择模型", "模型", "glm" to "GLM", "kimi" to "Kimi"),
                                    question("补充说明", "说明"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
    }

    /** 会话快照：骨架 + 历史行尾窗对象形 + 挂起交互进 state.pendingInteractions */
    private fun conversationSnapshot(sessionId: String, rows: List<JSONValue>, pending: List<JSONValue>): JSONValue {
        val base = StubV4Frames.defaultConversationSnapshot(sessionId, rows, StubV4Frames.DEFAULT_REVISION)
        val fields = base.objectValue ?: error("snapshot must be an object")
        val state = fields["state"]?.objectValue ?: error("snapshot.state must be an object")
        return JSONValue.Obj(
            fields + ("state" to JSONValue.Obj(state + ("pendingInteractions" to JSONValue.Arr(pending)))),
        )
    }

    private fun row(rowId: Int, turnId: String, kind: String, vararg extra: Pair<String, JSONValue?>): JSONValue = stubObj(
        "rowId" to JSONValue.Int(rowId),
        "turnId" to JSONValue.Str(turnId),
        "createdAt" to stubNum(System.currentTimeMillis()),
        "createdAtSeq" to JSONValue.Int(rowId),
        "kind" to JSONValue.Str(kind),
        *extra,
    )

    private fun userRow(rowId: Int, text: String): JSONValue = row(rowId, "turn-$rowId", "userInput", "text" to JSONValue.Str(text))

    private fun assistantRow(rowId: Int, text: String): JSONValue =
        row(rowId, "turn-$rowId", "assistantText", "text" to JSONValue.Str(text), "state" to JSONValue.Str("complete"))

    /** toolCall.output 真实 wire = 对象 `{text}`（协议文档 §10 行模型；上游 rows.ts toolOutputSchema）——
     *  此前给成块数组 `[{text}]`，store 投影读不到 → 展开态输出块整段缺失（2026-12-21 走查实拍） */
    private fun outputText(text: String): JSONValue = stubObj("text" to JSONValue.Str(text))

    /** 工具行：inputText 用真实 wire 形态（上游 rows.ts toolCall.inputText = 入参对象的 JSON 串） */
    private fun toolRow(rowId: Int, toolCallId: String, toolName: String, inputText: String, output: String): JSONValue = row(
        rowId, "turn-$rowId", "toolCall",
        "toolCallId" to JSONValue.Str(toolCallId),
        "toolName" to JSONValue.Str(toolName),
        "inputText" to JSONValue.Str(inputText),
        "status" to JSONValue.Str("success"),
        "output" to outputText(output),
    )

    private fun planItem(id: String, content: String, status: String): JSONValue = stubObj(
        "id" to JSONValue.Str(id),
        "content" to JSONValue.Str(content),
        "status" to JSONValue.Str(status),
    )

    private fun question(text: String, header: String, vararg options: Pair<String, String>): JSONValue = stubObj(
        "question" to JSONValue.Str(text),
        "header" to JSONValue.Str(header),
        "options" to JSONValue.Arr(options.map { (value, label) -> stubObj("value" to JSONValue.Str(value), "label" to JSONValue.Str(label)) }),
    )

    /** sessions-index 注水（形状 = E2EStubServer.defaultSessionsIndexSnapshot 同构 + pinned/pending 键宽容读）。 */
    private fun snapshot(workspacePath: String): JSONValue {
        val now = System.currentTimeMillis()
        fun session(
            sessionId: String,
            title: String,
            minutesAgo: Long,
            preview: String,
            pendingPermissions: Int = 0,
            pendingInputs: Int = 0,
            pinned: Boolean = false,
        ): JSONValue = stubObj(
            "sessionId" to JSONValue.Str(sessionId),
            "title" to JSONValue.Str(title),
            "phase" to JSONValue.Str(if (sessionId == "sess-ui-run" || sessionId == "sess-ui-wait") "running" else "completedSuccess"),
            "lastActivityAt" to stubNum(now - minutesAgo * 60_000L),
            "lastAssistantPreview" to JSONValue.Str(preview),
            "workspacePath" to JSONValue.Str(workspacePath),
            "pendingInteractionSummary" to stubObj(
                "permissionCount" to stubNum(pendingPermissions.toLong()),
                "userInputCount" to stubNum(pendingInputs.toLong()),
            ),
            "pinned" to JSONValue.Bool(pinned),
        )
        return stubObj(
            "logEpoch" to JSONValue.Str("e2e-live"),
            "sessions" to JSONValue.Arr(
                listOf(
                    // 置顶行（pinned 行字段宽容读 → isPinned=true；26h 前 = 昨天/更早组）
                    session("sess-ui-pinned", "置顶 · 组织态读 membership", 26 * 60, "置顶行样张。", pinned = true),
                    // 运行行（phase=running → 双源合成 isRunning → 行转圈）
                    session("sess-ui-run", "运行中 · 冒烟验收", 0, "替身端持续输出中…"),
                    // 等待确认行（pendingInteractionSummary → pendingApprovalCount → 橙标 + 转圈）
                    session("sess-ui-wait", "等待确认 · 审批在场", 1, "等待你的确认。", pendingPermissions = 2),
                    // 渲染组件样张会话（近到远；打开即见各类卡片与 Markdown 样张）
                    session(StubRenderSample.SESSION_ID, StubRenderSample.TITLE, 30, "结束段落。"),
                    session("sess-e2e-ask", "替身会话 · 提问卡", 45, "我先确认两个问题。", pendingInputs = 1),
                    session("sess-e2e-exitplan", "替身会话 · 计划预览卡", 45, "计划已按步推进。"),
                    session("sess-e2e-usel", "替身会话 · 选区引用卡", 60, "引用上下文已收到。"),
                    session("sess-e2e-think", "替身会话 · 思考折叠投影", 150, "退避策略说明完成。"),
                    session("sess-e2e-plan", "替身会话 · 流程面板投影", 90, "计划已生成。", pendingInputs = 1),
                    session("sess-e2e-3", "替身会话 · 六类行投影", 60, "产物已生成。"),
                    session("sess-e2e-1", "替身会话 · 工具卡与审批", 10, "历史行链路正常", pendingPermissions = 1),
                ),
            ),
        )
    }

    private companion object {
        const val PORT_FILE = "/tmp/m2ui-stub-port"
        const val STOP_SENTINEL = "/tmp/m2ui-stub-stop"
    }
}
