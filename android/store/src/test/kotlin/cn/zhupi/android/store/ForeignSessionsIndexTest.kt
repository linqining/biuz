package cn.zhupi.android.store

// 跨工作区 sessions-index 订阅单测（2026-11-26「桌面两会话进行中 App 只有一个转圈」根修）：
// - 表面：外区快照/增量对既有行字段级刷新（phase=转圈真值源），不建行；
//   外区 removed 撤活性不删行（web mapSessionSummaryToTaskMeta.ts:5-6 口径）；
// - overlay：连接区快照/兜底整表替换后外区实时活性重放（转圈不随快照闪断）；
// - 闭环：ensureForeignSessionsIndexSubscriptions 跳过连接区 scope、逐外区
//   subscribeSessionsIndexV4（topic/workspacePath/runtimePolicy 逐字段），
//   帧 handler 先于订阅注册（§5-3），注帧后行 phase 即时刷新。
//
// 【上游真值】web 侧栏逐 workspace 订阅 sessions-index（useWorkspaceSessionsIndexItems +
// sessionsIndexRegistry）、转圈只认实时 phase（taskListRowActivity.ts:41-44）；task-index
// 行 status 只写终态（taskIndexRepo rowToMeta cli_last_outcome ∈ completed/interrupted/
// error，无 running 通路）——跨项目运行中会话的第二圈只有本链能点亮。

import cn.zhupi.android.protocol.EventSubscription
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.protocol.RPCChannelTransport
import cn.zhupi.android.protocol.RPCError
import cn.zhupi.android.protocol.RPCValue
import cn.zhupi.android.protocol.V4TopicFrame
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class ForeignSessionsIndexTest {

    private val ws = "/ws/current"
    private val foreignWs = "/ws/other-project"

    /** 外区运行中会话的 sessions-index 行形状（sessionSummarySchema 字段面）。 */
    private fun foreignRunningRow(
        sessionId: String,
        phase: String = "running",
        lastActivityAt: Long = 1_768_100_000_000L,
    ): JSONValue = testObj(
        "sessionId" to JSONValue.Str(sessionId),
        "title" to JSONValue.Str("外区运行会话"),
        "phase" to JSONValue.Str(phase),
        "lastActivityAt" to testNum(lastActivityAt),
        "hasBackgroundWork" to JSONValue.Bool(false),
    )

    /** task-index 行形状（无 phase；上游 rowToMeta status 只写终态词表）。 */
    private fun taskIndexRow(sessionId: String, path: String = foreignWs): JSONValue = testObj(
        "taskId" to JSONValue.Str(sessionId),
        "title" to JSONValue.Str("外区会话"),
        "workspacePath" to JSONValue.Str(path),
        "updatedAt" to testNum(1_768_000_000_000L),
    )

    // MARK: 表面（字段级刷新 / 不建行 / removed 撤活性不删行）

    @Test
    fun foreignSnapshot_updatesExistingRowPhase_andNeverCreatesRows() = runBlocking {
        val table = SessionMergeTable()
        table.mergeTaskIndexRows(listOf(taskIndexRow("sess-a")))
        val applied = table.applyForeignSnapshot(
            testObj(
                "logEpoch" to JSONValue.Str("epoch-f"),
                "sessions" to JSONValue.Arr(
                    listOf(foreignRunningRow("sess-a"), foreignRunningRow("sess-ghost")),
                ),
            ),
        )
        assertEquals(1, applied, "外区行只刷既有行（web 左表 join 纪律）：幽灵行不进表")
        val rows = table.toConversations()
        assertEquals(1, rows.size)
        assertTrue(rows.single().isRunning, "外区实时 phase=running → 转圈合成（修复面）")
        assertTrue(rows.single().isActive, "排序运行层同步点亮")
    }

    @Test
    fun foreignRemoved_revertsLiveness_butKeepsPersistentRow() = runBlocking {
        val table = SessionMergeTable()
        table.mergeTaskIndexRows(listOf(taskIndexRow("sess-a")))
        table.applyForeignSnapshot(
            testObj("sessions" to JSONValue.Arr(listOf(foreignRunningRow("sess-a")))),
        )
        assertTrue(table.toConversations().single().isRunning)
        assertTrue(table.applyForeignDelta(testObj("op" to JSONValue.Str("session.removed"), "sessionId" to JSONValue.Str("sess-a"))))
        val rows = table.toConversations()
        assertEquals(1, rows.size, "持久行删除归 task-index tombstone——removed 不删行")
        assertFalse(rows.single().isRunning, "实时 detail 撤除 → 不再转圈（web session.removed 同规）")
        assertFalse(rows.single().isActive)
    }

    @Test
    fun foreignLastActivityAt_newerWins_olderDoesNotRegress() = runBlocking {
        val table = SessionMergeTable()
        table.mergeTaskIndexRows(listOf(taskIndexRow("sess-a")))
        table.applyForeignSnapshot(
            testObj("sessions" to JSONValue.Arr(listOf(foreignRunningRow("sess-a", lastActivityAt = 1_768_200_000_000L)))),
        )
        assertEquals(1_768_200_000_000L, table.toConversations().single().updatedAt, "新者赢")
        table.applyForeignSnapshot(
            testObj("sessions" to JSONValue.Arr(listOf(foreignRunningRow("sess-a", phase = "completedSuccess", lastActivityAt = 1_768_100_000_000L)))),
        )
        assertEquals(1_768_200_000_000L, table.toConversations().single().updatedAt, "旧时间不回退（防排序抖动）")
    }

    // MARK: overlay（快照整表替换后外区活性重放）

    @Test
    fun foreignOverlay_replaysAfterCurrentWorkspaceSnapshotReplacement() = runBlocking {
        val table = SessionMergeTable()
        table.mergeTaskIndexRows(listOf(taskIndexRow("sess-foreign")))
        table.applyForeignSnapshot(
            testObj("sessions" to JSONValue.Arr(listOf(foreignRunningRow("sess-foreign")))),
        )
        assertTrue(table.toConversations().single().isRunning)
        // 连接区快照整表替换（只含连接区行——外区行被 clear 清掉）
        table.applySessionsSnapshot(
            testObj(
                "logEpoch" to JSONValue.Str("epoch-cur"),
                "sessions" to JSONValue.Arr(
                    listOf(
                        testObj(
                            "sessionId" to JSONValue.Str("sess-current"),
                            "title" to JSONValue.Str("连接区会话"),
                            "phase" to JSONValue.Str("completedSuccess"),
                            "lastActivityAt" to testNum(1_768_100_000_000L),
                        ),
                    ),
                ),
            ),
        )
        // 快照清掉外区行 → retainedTaskIndexItems 重放重建行 → overlay 重放实时活性
        val ids = table.toConversations().map { it.id }.sorted()
        assertEquals(listOf("sess-current", "sess-foreign"), ids, "外区行经留存重放回到表")
        val foreign = table.toConversations().first { it.id == "sess-foreign" }
        assertTrue(foreign.isRunning, "外区实时 phase 经 overlay 重放——转圈不随连接区快照闪断")
        assertTrue(!table.toConversations().first { it.id == "sess-current" }.isRunning)
    }

    // MARK: 幽灵行防线（外区帧不反盖连接区快照权威）

    @Test
    fun foreignFrame_neverOverridesCurrentSnapshotCoveredSessions() = runBlocking {
        val table = SessionMergeTable()
        // 连接区快照：sess-cur 运行中（连接区流权威）
        table.applySessionsSnapshot(
            testObj(
                "logEpoch" to JSONValue.Str("epoch-c1"),
                "sessions" to JSONValue.Arr(
                    listOf(
                        testObj(
                            "sessionId" to JSONValue.Str("sess-cur"),
                            "title" to JSONValue.Str("连接区会话"),
                            "phase" to JSONValue.Str("running"),
                            "lastActivityAt" to testNum(1_768_100_000_000L),
                        ),
                    ),
                ),
            ),
        )
        // 外区帧对同 id 送幽灵行（乙-6 历史幽灵：陈旧终态 phase + 旧时间）
        val applied = table.applyForeignSnapshot(
            testObj(
                "sessions" to JSONValue.Arr(
                    listOf(
                        foreignRunningRow("sess-cur", phase = "completedSuccess", lastActivityAt = 1_768_000_000_000L),
                    ),
                ),
            ),
        )
        assertEquals(0, applied, "快照覆盖 id 的外区帧被守卫跳过")
        assertTrue(table.toConversations().single().isRunning, "连接区权威 phase 不被外区幽灵行反盖")
    }

    // MARK: 订阅闭环（scope 枚举 / 参数面 / 帧注水）

    /** 订阅回执按 topic 出不同 subscriptionId（多流独立凭据断言）。 */
    private class ForeignTransport : RPCChannelTransport {
        val calls = CopyOnWriteArrayList<Pair<String, JSONValue?>>()
        val listenArgs = CopyOnWriteArrayList<Pair<String, JSONValue?>>()

        override suspend fun call(
            channel: String,
            command: String,
            arg: RPCValue,
            timeout: kotlin.time.Duration,
        ): RPCValue {
            calls.add(command to arg.jsonValue)
            if (command == "subscribeSessionsIndexV4") {
                val topic = arg.jsonValue?.objectValue?.get("topic")?.stringValue ?: ""
                return RPCValue.json(
                    testObj(
                        "ack" to testObj(
                            "subscriptionId" to JSONValue.Str("sub-$topic"),
                            "mode" to JSONValue.Str("snapshot"),
                        ),
                    ),
                )
            }
            if (command == "listTaskList" || command == "listSessions" ||
                command == "listPinnedTasks" || command == "listArchivedTasks"
            ) {
                return RPCValue.json(testObj("items" to JSONValue.Arr(emptyList())))
            }
            throw RPCError(message = "fake: unhandled $command", name = "ErrorObj")
        }

        override suspend fun listen(
            channel: String,
            event: String,
            arg: RPCValue,
            handler: (RPCValue) -> Unit,
            onError: ((RPCError) -> Unit)?,
        ): EventSubscription {
            listenArgs.add(event to arg.jsonValue)
            return EventSubscription { }
        }

        override suspend fun disconnect() {}
    }

    /** 记录 ensureForeignSessionsIndexStream 调用 + topic handler 的帧面替身。 */
    private class RecordingFrameSurface : ConversationFrameSurface {
        val foreignStreams = CopyOnWriteArrayList<Triple<String, String?, String>>()
        val frameHandlers = LinkedHashMap<String, (V4TopicFrame) -> Unit>()
        val dropKeys = CopyOnWriteArrayList<String>()

        override suspend fun ensureConversationFrameStream(workspacePath: String, workspaceIdentity: String?) {}
        override fun setFrameHandler(topic: String, handler: (V4TopicFrame) -> Unit) {
            frameHandlers[topic] = handler
        }
        override fun removeFrameHandler(topic: String) {
            frameHandlers.remove(topic)
        }
        override fun setFrameDropHandler(key: String, handler: () -> Unit) {
            dropKeys.add(key)
        }
        override suspend fun ensureForeignSessionsIndexStream(
            workspacePath: String,
            workspaceIdentity: String?,
            topic: String,
        ) {
            foreignStreams.add(Triple(workspacePath, workspaceIdentity, topic))
        }
    }

    @Test
    fun ensureForeignSubscriptions_skipCurrentScope_subscribeForeignScopesAndApplyFrames() = runBlocking {
        val transport = ForeignTransport()
        val surface = RecordingFrameSurface()
        val index = RemoteSessionsIndexStore(transport, StoreWorkspaceInfo(ws))
        val store = RemoteConversationStore(
            transport = transport,
            frameSurface = surface,
            workspace = StoreWorkspaceInfo(ws),
            sessionsIndex = index,
            clientId = "test-client-foreign",
        )
        store.allWorkspaces = listOf(
            StoreWorkspaceInfo(ws),
            StoreWorkspaceInfo(foreignWs),
        )
        // 外区行先经 task-index 回填进表（跨项目行的既有到达路径）；另一行的归属
        // 项目不在 allWorkspaces（桌面 tabs 之外正在跑会话的项目——行归属第三 scope 源）
        val tabsMissingWs = "/ws/tab-missing-project"
        index.mergeTaskIndexRows(
            listOf(taskIndexRow("sess-a"), taskIndexRow("sess-b", path = tabsMissingWs)),
        )

        store.ensureForeignSessionsIndexSubscriptions()

        // 外区 scope 订阅面：allWorkspaces 内的外区项目 + 回填行派生的 tab 外项目
        assertEquals(2, surface.foreignStreams.size, "外区 scope 逐项目一订阅（清单源 ∪ 行归属源）")
        val subscribedPaths = surface.foreignStreams.map { it.first }.sorted()
        assertEquals(listOf(foreignWs, tabsMissingWs).sorted(), subscribedPaths, "行归属第三源生效")
        assertEquals("sessions-index/$foreignWs", surface.foreignStreams.first { it.first == foreignWs }.third)
        // subscribeSessionsIndexV4 逐字段（topic 键 = identity||path；existing-only 被动订阅）
        val subscribe = transport.calls
            .filter { it.first == "subscribeSessionsIndexV4" }
            .map { it.second?.objectValue }
            .first { it?.get("workspacePath")?.stringValue == foreignWs }
        assertEquals("sessions-index/$foreignWs", subscribe?.get("topic")?.stringValue)
        assertEquals(foreignWs, subscribe?.get("workspacePath")?.stringValue)
        assertEquals("existing-only", subscribe?.get("runtimePolicy")?.stringValue)
        assertTrue(subscribe?.get("workspaceIdentity") == null, "identity 缺席不携键")
        // §5-3：帧 handler 先于订阅注册（handler 在 frameSurface 已登记）
        assertTrue(surface.frameHandlers.containsKey("sessions-index/$foreignWs"))
        assertTrue(surface.dropKeys.contains("sessions/$foreignWs"), "丢帧自愈按流独立注册")

        // 注外区快照帧 → 行 phase 即时刷新（第二个转圈点亮）
        val frame = V4TopicFrame(
            topic = "sessions-index/$foreignWs",
            subscriptionId = "sub-sessions-index/$foreignWs",
            fromSeq = 0,
            toSeq = 1,
            sentAt = null,
            snapshot = testObj(
                "logEpoch" to JSONValue.Str("epoch-f"),
                "sessions" to JSONValue.Arr(listOf(foreignRunningRow("sess-a"))),
            ),
            deltas = emptyList(),
        )
        surface.frameHandlers["sessions-index/$foreignWs"]?.invoke(frame)
        awaitUntilSuspend("外区帧应用后行 phase 刷新") {
            index.currentConversations().singleOrNullById("sess-a")?.isRunning == true
        }
        assertTrue(
            index.currentConversations().singleOrNullById("sess-a")?.isRunning == true,
            "外区 sessions-index 帧 phase=running → 行转圈（修复面闭环）",
        )

        // 幂等：再次 ensure 零新增订阅（已订面零 RPC）
        val callsBefore = transport.calls.size
        store.ensureForeignSessionsIndexSubscriptions()
        assertEquals(callsBefore, transport.calls.size, "幂等——已订 scope 不重订")
    }

    private fun List<cn.zhupi.android.protocol.Conversation>.singleOrNullById(id: String) =
        firstOrNull { it.id == id }
}
