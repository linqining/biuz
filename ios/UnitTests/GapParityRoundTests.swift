import XCTest
@testable import ZhupiMobile

// MARK: - 缺口补齐轮单测（2026-11-25，design/web-gap-list.md G25/G21/G23/G33/G49/G28/G50）
//
// 覆盖本轮七块新逻辑的解析/派生纯函数面：
// ① parseWorkflowRun G25 新字段（血缘/终态/用量/并发对象形态）
// ② parseInteraction G21 freeText / G23 pluginInstall / G33 autoResolution
// ③ Conversation.pendingCountdownProgress（G33 静默期/snoozed 不画环）
// ④ ChatScrollMemory LRU 200（G49 容量/touch）
// ⑤ SubagentAvatarItem.badge（G28 停止/失败不回退 Running）
// ⑥ stopReasonText 词表（G25）
// ⑦ 草稿持久化 roundtrip（G50）

final class GapParityRoundTests: XCTestCase {

    // MARK: ① parseWorkflowRun G25 新字段【实证·上游仓 workflow-runs.ts:419-583】

    func testParseWorkflowRunG25Fields() {
        let json = JSONValue.object([
            "runId": .string("run-g25"),
            "name": .string("对齐审查"),
            "status": .string("errored"),
            "stopReason": .string("provider"),
            "resumedFrom": .string("run-parent"),
            "supersededBy": .string("run-child"),
            "error": .string("boom: provider unavailable"),
            "resultPreview": .string("预览文本"),
            "usage": .object(["spentTokens": .int(1200), "nodesUsed": .int(4)]),
            "concurrency": .object([
                "cap": .int(8), "ceiling": .int(16),
                "limit": .int(4), "cooldownMs": .int(30000),
            ]),
            "failureCode": .string("script_missing"),
            "nodes": .array([]),
            "actors": .array([.object([
                "siteId": .string("s1"), "ordinal": .int(1),
                "status": .string("running"), "subagentType": .string("explore"),
            ])]),
        ])
        let run = RemoteConversationStore.parseWorkflowRun(json)
        XCTAssertNotNil(run)
        XCTAssertEqual(run?.resumedFrom, "run-parent")
        XCTAssertEqual(run?.supersededBy, "run-child")
        XCTAssertEqual(run?.error, "boom: provider unavailable")
        XCTAssertEqual(run?.resultPreview, "预览文本")
        XCTAssertEqual(run?.usageNodesUsed, 4)
        XCTAssertEqual(run?.concurrencyCap, 8)
        XCTAssertEqual(run?.concurrencyCooldownMs, 30000)
        XCTAssertNotNil(run?.concurrencyCooldownUntil)
        XCTAssertEqual(run?.concurrencyLimit, 4)
        XCTAssertEqual(run?.failureCode, "script_missing")
    }

    func testParseWorkflowRunG25FieldsAbsentOnLegacyDesktop() {
        // 旧桌面缺键 → 全 nil，冷却不渲染（UI 分支不渲染承载）
        let json = JSONValue.object([
            "runId": .string("run-old"),
            "status": .string("completed"),
            "nodes": .array([]),
            "actors": .array([.object([
                "siteId": .string("s1"), "ordinal": .int(1), "status": .string("completed"),
            ])]),
        ])
        let run = RemoteConversationStore.parseWorkflowRun(json)
        XCTAssertNotNil(run)
        XCTAssertNil(run?.error)
        XCTAssertNil(run?.resultPreview)
        XCTAssertNil(run?.resumedFrom)
        XCTAssertNil(run?.supersededBy)
        XCTAssertNil(run?.usageNodesUsed)
        XCTAssertNil(run?.concurrencyCap)
        XCTAssertNil(run?.concurrencyCooldownMs)
        XCTAssertNil(run?.concurrencyCooldownUntil)
    }

    // MARK: ⑥ stopReason 文案词表（web WorkflowRunSidePaneSections.tsx:432-440 同表）

    func testStopReasonTextVocabulary() {
        XCTAssertEqual(WorkflowRunSummary.stopReasonText("user"), String(localized: "手动停止"))
        XCTAssertEqual(WorkflowRunSummary.stopReasonText("model"), String(localized: "模型停止"))
        XCTAssertEqual(WorkflowRunSummary.stopReasonText("provider"), String(localized: "供应商中断"))
        XCTAssertEqual(WorkflowRunSummary.stopReasonText("interrupted"), String(localized: "已中断"))
        XCTAssertEqual(WorkflowRunSummary.stopReasonText("superseded"), String(localized: "已被新运行替代"))
        XCTAssertNil(WorkflowRunSummary.stopReasonText(nil))
        XCTAssertNil(WorkflowRunSummary.stopReasonText(""))
        // 词表外原词透传（不猜）
        XCTAssertEqual(WorkflowRunSummary.stopReasonText("weird"), "weird")
    }

    // MARK: ② parseInteraction G21/G23/G33

    func testParseInteractionPermissionFreeTextFlag() {
        let json = JSONValue.object([
            "interactionId": .string("i1"),
            "kind": .string("permission"),
            "payload": .object(["freeText": .bool(true), "command": .string("git push")]),
        ])
        let interaction = RemoteConversationStore.parseInteraction(json)
        XCTAssertEqual(interaction?.permissionFreeText, true)
        XCTAssertFalse(interaction?.isPluginInstall ?? true)
    }

    func testParseInteractionPermissionFreeTextAbsentDefaultsFalse() {
        let json = JSONValue.object([
            "interactionId": .string("i2"),
            "kind": .string("permission"),
            "payload": .object([:]),
        ])
        XCTAssertEqual(RemoteConversationStore.parseInteraction(json)?.permissionFreeText, false)
    }

    func testParseInteractionPluginInstallFields() {
        // schema=pluginInstall.ts pluginInstallRequestPayloadSchema【实证·上游仓】
        let json = JSONValue.object([
            "interactionId": .string("i3"),
            "kind": .string("pluginInstall"),
            "payload": .object([
                "kind": .string("pluginInstall"),
                "pluginId": .string("ccgithub"),
                "name": .string("ccgithub"),
                "displayName": .string("CC GitHub"),
                "description": .string("GitHub 集成"),
                "reason": .string("模型请求安装"),
                "action": .string("install"),
                "scope": .string("workspace"),
                "toolCallId": .string("t1"),
            ]),
        ])
        let interaction = RemoteConversationStore.parseInteraction(json)
        XCTAssertNotNil(interaction)
        XCTAssertTrue(interaction?.isPluginInstall ?? false)
        XCTAssertEqual(interaction?.pluginName, "CC GitHub")
        XCTAssertEqual(interaction?.pluginDescription, "GitHub 集成")
        XCTAssertEqual(interaction?.pluginReason, "模型请求安装")
        XCTAssertEqual(interaction?.pluginAction, "install")
        XCTAssertEqual(interaction?.pluginScope, "workspace")
    }

    func testParseInteractionAutoResolutionBothStates() {
        // 两态【实证·上游仓 snapshot.ts:329-341】：hiddenGrace/visibleCountdown 带
        // deadlineAt/visibleAt；snoozed 只带 snoozedAt
        let json = JSONValue.object([
            "interactionId": .string("i4"),
            "kind": .string("userInput"),
            "payload": .object([
                "prompt": .string("继续吗？"),
                "autoResolution": .object([
                    "state": .string("visibleCountdown"),
                    "startedAt": .int(1_700_000_000_000),
                    "visibleAt": .int(1_700_000_000_000),
                    "deadlineAt": .int(1_700_000_030_000),
                ]),
            ]),
        ])
        let interaction = RemoteConversationStore.parseInteraction(json)
        XCTAssertEqual(interaction?.autoResolutionState, "visibleCountdown")
        XCTAssertNotNil(interaction?.autoResolutionDeadline)
        XCTAssertNotNil(interaction?.autoResolutionVisibleAt)
        XCTAssertEqual(interaction?.canSnoozeCountdown, true)

        let snoozed = JSONValue.object([
            "interactionId": .string("i5"),
            "kind": .string("userInput"),
            "payload": .object([
                "prompt": .string("继续吗？"),
                "autoResolution": .object([
                    "state": .string("snoozed"),
                    "startedAt": .int(1_700_000_000_000),
                    "snoozedAt": .int(1_700_000_010_000),
                ]),
            ]),
        ])
        let snoozedInteraction = RemoteConversationStore.parseInteraction(snoozed)
        XCTAssertEqual(snoozedInteraction?.autoResolutionState, "snoozed")
        XCTAssertNil(snoozedInteraction?.autoResolutionDeadline)
        XCTAssertNil(snoozedInteraction?.countdownProgress)
    }

    // MARK: ③ Conversation.pendingCountdownProgress（G33）

    func testPendingCountdownProgressStates() {
        func conversation(deadline: Date?, visible: Date?, snoozed: Date?,
                          kind: String = "userInput") -> Conversation {
            var c = Conversation(
                id: "c1", title: "t", summary: "", directory: "",
                updatedAt: Date())
            c.pendingInteractionKind = kind
            c.pendingInteractionDeadline = deadline
            c.pendingInteractionVisibleAt = visible
            c.pendingInteractionSnoozedAt = snoozed
            return c
        }
        let now = Date()
        let visible = now.addingTimeInterval(-60)
        let deadline = now.addingTimeInterval(60)
        // 正常倒计时：remaining/span = 60/120 = 0.5
        let progress = conversation(deadline: deadline, visible: visible, snoozed: nil)
            .pendingCountdownProgress
        XCTAssertNotNil(progress)
        XCTAssertEqual(progress!, 0.5, accuracy: 0.01)
        // 静默期（visibleAt 在未来）→ nil（web :44-58 静默期不画环）
        XCTAssertNil(
            conversation(deadline: deadline, visible: now.addingTimeInterval(60), snoozed: nil)
                .pendingCountdownProgress)
        // snoozed → nil
        XCTAssertNil(
            conversation(deadline: deadline, visible: visible, snoozed: now).pendingCountdownProgress)
        // permission → nil（web :21-31 恒 false）
        XCTAssertNil(
            conversation(deadline: deadline, visible: visible, snoozed: nil, kind: "permission")
                .pendingCountdownProgress)
    }

    // MARK: ④ ChatScrollMemory LRU（G49）

    @MainActor
    func testScrollMemoryLRUEvictionAndTouch() {
        let memory = ChatScrollMemory()
        // 填满 + 溢出 5
        for i in 0..<(ChatScrollMemory.capacity + 5) {
            memory.save(key: "k\(i)", messageId: "m\(i)")
        }
        // 最旧 5 个被驱逐
        XCTAssertNil(memory.load(key: "k0"))
        XCTAssertNil(memory.load(key: "k4"))
        // 新的还在
        XCTAssertEqual(memory.load(key: "k\(ChatScrollMemory.capacity + 4)"), "m\(ChatScrollMemory.capacity + 4)")
        // 读即 touch：k5 读过后再灌 1 条，k5 不被驱逐（k6 才是）
        _ = memory.load(key: "k5")
        memory.save(key: "fresh", messageId: "mf")
        XCTAssertEqual(memory.load(key: "k5"), "m5")
        XCTAssertNil(memory.load(key: "k6"))
    }

    @MainActor
    func testScrollMemoryKeyUsesIdentityOverPath() {
        func workspace(identity: String?, path: String) -> ServerWorkspaceInfo {
            ServerWorkspaceInfo(path: path, label: nil, workspaceIdentity: identity)
        }
        XCTAssertEqual(
            ChatScrollMemory.key(workspace: workspace(identity: "ident-1", path: "/a"), conversationID: "s1"),
            "ident-1::session:s1")
        XCTAssertEqual(
            ChatScrollMemory.key(workspace: workspace(identity: nil, path: "/a"), conversationID: "s1"),
            "/a::session:s1")
    }

    // MARK: ⑤ SubagentAvatarItem.badge（G28）

    func testAvatarBadgeStoppedDoesNotFallBackToRunning() {
        // web :1218-1224 注释同规：停止/失败不能回退 Running（否则画等待三点）
        XCTAssertEqual(
            SubagentAvatarItem(
                childSessionId: "a", name: "explore", status: .done, result: .completed
            ).badge, .done)
        XCTAssertEqual(
            SubagentAvatarItem(
                childSessionId: "b", name: "explore", status: .done, result: .stopped
            ).badge, .done)
        XCTAssertEqual(
            SubagentAvatarItem(
                childSessionId: "c", name: "explore", status: .failed, result: .failed
            ).badge, .failed)
        XCTAssertEqual(
            SubagentAvatarItem(
                childSessionId: "d", name: "explore", status: .running, result: nil
            ).badge, .running)
    }

    // MARK: ⑦ 草稿持久化（G50）

    func testDraftPersistenceRoundTrip() {
        let id = "draft-test-\(UUID().uuidString)"
        defer { UserDefaults.standard.removeObject(forKey: "zcode.composer.draft.v1.\(id)") }
        XCTAssertTrue(ChatViewModel.loadPersistedDraft(conversationID: id).isEmpty)
        ChatViewModel.persistDraft("草稿草稿", conversationID: id)
        XCTAssertEqual(ChatViewModel.loadPersistedDraft(conversationID: id), "草稿草稿")
        // 空白即删键（web composerDraftStore.ts:389-393 同口径）
        ChatViewModel.persistDraft("   ", conversationID: id)
        XCTAssertTrue(ChatViewModel.loadPersistedDraft(conversationID: id).isEmpty)
    }

@MainActor
func testCommandCenterHistoryRoundTripAndDedup() {
    let workspace = ServerWorkspaceInfo(path: "/ws/g38", label: nil, workspaceIdentity: "ident-g38")
    let key = CommandCenterHistory.key(workspace: workspace)
    // 键词面：prefix + identity（ChatScrollMemory.key 同推导，不带 conversation 段）
    XCTAssertTrue(key.hasPrefix("zcode-command-center-search-history:"))
    XCTAssertTrue(key.contains("ident-g38"))
    defer { UserDefaults.standard.removeObject(forKey: key) }

    XCTAssertTrue(CommandCenterHistory.read(workspace: workspace).isEmpty)
    // 记录三条 → 最新在前
    CommandCenterHistory.record(.init(scope: "all", query: "登录", updatedAt: 1), workspace: workspace)
    CommandCenterHistory.record(.init(scope: "files", query: "main.swift", updatedAt: 2), workspace: workspace)
    CommandCenterHistory.record(.init(scope: "all", query: "重连", updatedAt: 3), workspace: workspace)
    let entries = CommandCenterHistory.read(workspace: workspace)
    XCTAssertEqual(entries.count, 3)
    XCTAssertEqual(entries.first?.query, "重连")
    XCTAssertEqual(entries.last?.query, "登录")
    // 同 scope+query 去重置顶（不产生重复行）
    CommandCenterHistory.record(.init(scope: "all", query: "登录", updatedAt: 4), workspace: workspace)
    let deduped = CommandCenterHistory.read(workspace: workspace)
    XCTAssertEqual(deduped.count, 3)
    XCTAssertEqual(deduped.first?.query, "登录")
    XCTAssertEqual(deduped.first?.updatedAt, 4)
}

@MainActor
func testCommandCenterHistoryLimit20() {
    let workspace = ServerWorkspaceInfo(path: "/ws/g38-limit", label: nil, workspaceIdentity: nil)
    let key = CommandCenterHistory.key(workspace: workspace)
    defer { UserDefaults.standard.removeObject(forKey: key) }
    for i in 0..<25 {
        CommandCenterHistory.record(
            .init(scope: "all", query: "query-\(i)", updatedAt: Double(i)),
            workspace: workspace)
    }
    let entries = CommandCenterHistory.read(workspace: workspace)
    XCTAssertEqual(entries.count, CommandCenterHistory.limit)
    XCTAssertEqual(entries.first?.query, "query-24") // 最新在前
    XCTAssertEqual(entries.last?.query, "query-5")   // 最旧 5 条被挤出
}

// MARK: 置顶跨区行注入 + 置顶区运行优先（2026-11-26「web 已置顶 App 看不到」根修）

/// membership（listPinnedTasks / host kind=pinned 专查）行此前只收 id 整批丢弃——跨项目
/// 置顶会话的行在 kind=timeline 里不存在（SQL 排除 pinned），id 在而表无行 → 置顶区
/// 永不渲染该会话。web 权威口径 taskListMembershipSets.ts:265-271：pinned 行是侧栏
/// 左表的一部分。本例锁定：行注入 → 表内有行 → isPinned 投影 → 置顶区运行优先排序。
@MainActor
func testMembershipRowsInjectCrossWorkspacePinnedSessions() async {
    let store = await RemoteConversationStore(
        connection: ZCodeServerConnection(),
        workspace: ServerWorkspaceInfo(path: "/tmp/ws", label: nil, workspaceIdentity: nil))
    await store.setPinnedTaskIdsForTest(["sess-pin-running", "sess-pin-idle"])
    // host kind=pinned 专查回执行形态（zcodeTaskMetaSchema：taskId/title/workspacePath/
    // updatedAt/status；sessions-index 行才带 phase——task-index 行无 phase，
    // running 态由 status 合成，sortedConversations 双源合成既有口径）
    await store.mergeMembershipIndexRows([
        .object([
            "taskId": .string("sess-pin-running"),
            "title": .string("同步 bpt-web 代码并走查 UIUX"),
            "workspacePath": .string("/tmp/bpt-web"),
            "updatedAt": .int(1_768_000_000_000),
            "status": .string("running"),
        ]),
        .object([
            "taskId": .string("sess-pin-idle"),
            "title": .string("已完成置顶"),
            "workspacePath": .string("/tmp/other"),
            "updatedAt": .int(1_768_100_000_000), // 更新时间更晚，但非运行层 → 排运行行之后
        ]),
    ])
    let stream = await store.observeConversations()
    var rows: [Conversation] = []
    for await event in stream {
        if case .conversationsReplaced(let list) = event { rows = list }
        break
    }
    XCTAssertEqual(rows.map(\.id), ["sess-pin-running", "sess-pin-idle"],
                   "置顶区内运行优先（web kind=pinned → compareProjectTaskRows 同构）")
    XCTAssertTrue(rows.allSatisfy { $0.isPinned }, "membership id 集 → isPinned 投影")
    XCTAssertEqual(rows.first?.directory, "/tmp/bpt-web",
                   "跨项目行自带归属（行注入真源，非连接区兜底）")
    XCTAssertEqual(rows.first?.isRunning, true, "task-index 行 status=running → 转圈合成")
}
}

// MARK: 跨工作区 sessions-index 订阅（2026-11-26「桌面两会话进行中 App 只有一个转圈」根修）
//
// 【上游真值】web 侧栏逐 workspace 订阅 sessions-index（useWorkspaceSessionsIndexItems）、
// 转圈只认实时 phase（taskListRowActivity.ts:41-44）；task-index 行 status 只写终态
// （taskIndexRepo rowToMeta：cli_last_outcome ∈ completed/interrupted/error，上游无写
// running 通路）——跨项目运行中会话的第二圈只有逐区订阅帧能点亮。本组用例锁定：
// 外区帧字段级刷新（不建行）/ removed 撤活性不删行 / overlay 跨快照重放 / scope 枚举。

extension GapParityRoundTests {

    /// 外区运行中会话的 sessions-index 行形状（sessionSummarySchema 字段面）。
    private func foreignRunningRow(
        _ sessionId: String, phase: String = "running", lastActivityAt: Int = 1_768_100_000_000
    ) -> JSONValue {
        .object([
            "sessionId": .string(sessionId),
            "title": .string("外区运行会话"),
            "phase": .string(phase),
            "lastActivityAt": .int(lastActivityAt),
            "hasBackgroundWork": .bool(false),
        ])
    }

    /// task-index 行形状（无 phase；上游 rowToMeta status 只写终态词表）。
    private func taskIndexRow(_ sessionId: String, path: String) -> JSONValue {
        .object([
            "taskId": .string(sessionId),
            "title": .string("外区会话"),
            "workspacePath": .string(path),
            "updatedAt": .int(1_768_000_000_000),
        ])
    }

    private func currentProjection(_ store: RemoteConversationStore) async -> [Conversation] {
        let stream = await store.observeConversations()
        var rows: [Conversation] = []
        for await event in stream {
            if case .conversationsReplaced(let list) = event { rows = list }
            break
        }
        return rows
    }

    func testForeignSessionsSnapshotUpdatesExistingRowPhaseAndNeverCreatesRows() async {
        let store = await RemoteConversationStore(
            connection: ZCodeServerConnection(),
            workspace: ServerWorkspaceInfo(path: "/tmp/ws", label: nil, workspaceIdentity: nil))
        // 跨项目行先经 task-index 回填进表（跨区行的既有到达路径）
        await store.mergeMembershipIndexRows([taskIndexRow("sess-a", path: "/tmp/other")])
        await store.applyForeignSessionsSnapshot(.object([
            "logEpoch": .string("epoch-f"),
            "sessions": .array([
                foreignRunningRow("sess-a"),
                foreignRunningRow("sess-ghost"),
            ]),
        ]))
        let rows = await currentProjection(store)
        XCTAssertEqual(rows.count, 1, "外区行只刷既有行（web applyProjectTaskActivities 左表纪律）：幽灵行不进表")
        XCTAssertTrue(rows.first?.isRunning ?? false,
                      "外区实时 phase=running → 转圈合成（第二个转圈的点亮面）")
        XCTAssertEqual(rows.first?.directory, "/tmp/other", "归属不被外区行改写")
    }

    func testForeignSessionsRemovedRevertsLivenessButKeepsPersistentRow() async {
        let store = await RemoteConversationStore(
            connection: ZCodeServerConnection(),
            workspace: ServerWorkspaceInfo(path: "/tmp/ws", label: nil, workspaceIdentity: nil))
        await store.mergeMembershipIndexRows([taskIndexRow("sess-a", path: "/tmp/other")])
        await store.applyForeignSessionsSnapshot(
            .object(["sessions": .array([foreignRunningRow("sess-a")])]))
        var rows = await currentProjection(store)
        XCTAssertTrue(rows.first?.isRunning ?? false)
        await store.applyForeignSessionsDelta(.object([
            "op": .string("session.removed"),
            "sessionId": .string("sess-a"),
        ]))
        rows = await currentProjection(store)
        XCTAssertEqual(rows.count, 1, "持久行删除归 task-index tombstone——removed 不删行")
        XCTAssertEqual(rows.first?.isRunning, false, "实时 detail 撤除 → 不再转圈（web session.removed 同规）")
    }

    func testForeignSessionsOverlaySurvivesCurrentWorkspaceSnapshotReplacement() async {
        let store = await RemoteConversationStore(
            connection: ZCodeServerConnection(),
            workspace: ServerWorkspaceInfo(path: "/tmp/ws", label: nil, workspaceIdentity: nil))
        await store.mergeMembershipIndexRows([taskIndexRow("sess-foreign", path: "/tmp/other")])
        await store.applyForeignSessionsSnapshot(
            .object(["sessions": .array([foreignRunningRow("sess-foreign")])]))
        // 连接区快照整表替换（只含连接区行——外区行被 clear 清掉）
        await store.applySessionsSnapshot(.object([
            "logEpoch": .string("epoch-cur"),
            "sessions": .array([.object([
                "sessionId": .string("sess-current"),
                "title": .string("连接区会话"),
                "phase": .string("completedSuccess"),
                "lastActivityAt": .int(1_768_100_000_000),
            ])]),
        ]))
        let rows = await currentProjection(store)
        XCTAssertEqual(rows.map(\.id).sorted(), ["sess-current", "sess-foreign"],
                       "外区行经 task-index 留存重放回到表")
        let foreign = rows.first { $0.id == "sess-foreign" }
        XCTAssertEqual(foreign?.isRunning, true,
                       "外区实时 phase 经 overlay 重放——转圈不随连接区快照闪断")
        let current = rows.first { $0.id == "sess-current" }
        XCTAssertEqual(current?.isRunning, false, "连接区终态行不受外区 overlay 影响")
    }

    // MARK: 连接区 sessions-index 订阅单飞（2026-12-19 根修「待批收件箱恒空 / 列表只剩回填行」）

    /// `conversations()` 是会话列表页与待批收件箱的并发入口：actor 在 `await` 悬挂点可
    /// 重入，两次调用都看到「未订阅」而各订一次——先到者的 EventSubscription 被后到者覆写
    /// 后释放，deinit 触发 disposeSessionsIndex() 摘掉共享 topic 的帧 handler 并退订，
    /// 随后到达的快照帧全部静默丢弃。并发调用须合并为一次订阅尝试（以连接日志里的订阅
    /// 行计数为证；无连接时该次尝试失败并留一行失败日志）。
    func testSessionsIndexSubscribeIsSingleFlightUnderConcurrentCallers() async {
        // ZCodeServerConnection 是 @MainActor：无连接实例仅作日志与帧 handler 记账面
        let connection = await MainActor.run { ZCodeServerConnection() }
        let store = await RemoteConversationStore(
            connection: connection,
            workspace: ServerWorkspaceInfo(path: "/tmp/ws", label: nil, workspaceIdentity: nil))
        async let first: Void = store.ensureSessionsIndexSubscribed()
        async let second: Void = store.ensureSessionsIndexSubscribed()
        async let third: Void = store.ensureSessionsIndexSubscribed()
        _ = await (first, second, third)
        let attempts = await MainActor.run {
            connection.logs.filter { $0.text.contains("subscribeSessionsIndexV4") }.count
        }
        XCTAssertEqual(attempts, 1, "并发调用方须共享同一次订阅尝试")
    }

    func testForeignSessionsIndexScopesDedupeAndCarryIdentity() {
        let all = [
            ServerWorkspaceInfo(path: "/ws/a", label: nil, workspaceIdentity: "id-a"),
            ServerWorkspaceInfo(path: "/ws/b", label: nil, workspaceIdentity: "id-b"),
        ]
        let bootstrap = [ServerWorkspaceInfo(path: "/ws/b", label: nil, workspaceIdentity: "id-b")]
        let current = ServerWorkspaceInfo(path: "/ws/cur", label: nil, workspaceIdentity: "cur-i")
        let scopes = RemoteConversationStore.foreignSessionsIndexScopes(
            all: all, bootstrap: bootstrap, current: current)
        XCTAssertEqual(scopes.map(\.path), ["/ws/a", "/ws/b", "/ws/cur"], "路径去重 + 清单∪bootstrap∪current")
        XCTAssertEqual(scopes.first?.identity, "id-a", "identity 反查随行")
        let topicKeys = scopes.map { scope in
            let id = scope.identity?.trimmingCharacters(in: .whitespaces)
            return (id?.isEmpty == false) ? id! : scope.path
        }
        // 连接区 topicKey = identity||path：枚举含连接区 scope 时由 ensure 内 skip（对位断言）
        XCTAssertTrue(topicKeys.contains("cur-i"), "identity 型工作区 topicKey 用 identity（§11.2）")
    }

    // MARK: 快照尾窗对象形解析 + firstRowId 精确判定（2026-11-26 长会话首帧根修）

    /// 上游 wire 真值 = 快照 rows 尾窗对象形 `{window,totalCount,firstRowId}`
    /// 【实证·上游仓 snapshot.ts:511-520 + materialization/index.ts
    /// conversationWireSnapshot slice(-snapshotTailWindowRows=60)】。旧实现按数组读恒
    /// nil → 快照行从未上表，每次进会话白等 600ms 再兜底 rowsRange(200) 双拉
    /// （「长会话加载慢」根因）。本例锁：对象形行上表 + firstRowId 精确判定
    /// （window 首行 == firstRowId ⇔ 已到顶；window 首行 > firstRowId ⇔ 有更早）。
    func testConversationSnapshotRowsWindowObjectFormParsesRows() async {
        let store = await RemoteConversationStore(
            connection: ZCodeServerConnection(),
            workspace: ServerWorkspaceInfo(path: "/tmp/ws", label: nil, workspaceIdentity: nil))
        func windowRow(_ rowId: Int, text: String) -> JSONValue {
            .object(["rowId": .int(rowId), "kind": .string("userInput"),
                     "text": .string(text)])
        }
        // 快照（对象形）：window [100..102]、firstRowId=100 ⇔ 已到顶
        await store.applyConversationFrameForTest("sess-win", frame: V4TopicFrame(
            topic: "conversation/sess-win", subscriptionId: "", fromSeq: 1, toSeq: 5,
            sentAt: nil,
            snapshot: .object([
                "sessionId": .string("sess-win"),
                "logEpoch": .string("epoch-1"),
                "seq": .int(5),
                "revision": .int(1),
                "rows": .object([
                    "window": .array([windowRow(100, text: "a"), windowRow(101, text: "b"),
                                      windowRow(102, text: "c")]),
                    "totalCount": .int(3),
                    "firstRowId": .int(100),
                ]),
            ]),
            deltas: []))
        let messages = await store.currentMessagesForTest("sess-win")
        XCTAssertEqual(messages.count, 3, "快照尾窗对象形行应上表（旧实现恒 0）")
        let hasOlder = await store.hasOlderRows(in: "sess-win")
        XCTAssertEqual(hasOlder, false, "window 首行 == firstRowId ⇔ 已到顶（web hasOlderRows 同判定）")
    }

    /// firstRowId < window 首行 ⇔ 有更早；平数组形（替身/旧桌面）⇔ nil 探针语义。
    func testHasOlderRowsPreciseAndProbeFallback() async {
        let store = await RemoteConversationStore(
            connection: ZCodeServerConnection(),
            workspace: ServerWorkspaceInfo(path: "/tmp/ws", label: nil, workspaceIdentity: nil))
        func row(_ rowId: Int) -> JSONValue {
            .object(["rowId": .int(rowId), "kind": .string("userInput"), "text": .string("x")])
        }
        // 对象形：window 首行 100 > firstRowId 90 ⇔ 还有更早
        await store.applyConversationFrameForTest("sess-deep", frame: V4TopicFrame(
            topic: "conversation/sess-deep", subscriptionId: "", fromSeq: 1, toSeq: 3,
            sentAt: nil,
            snapshot: .object([
                "sessionId": .string("sess-deep"),
                "logEpoch": .string("epoch-1"),
                "seq": .int(3),
                "rows": .object([
                    "window": .array([row(100), row(101)]),
                    "totalCount": .int(12),
                    "firstRowId": .int(90),
                ]),
            ]),
            deltas: []))
        let hasOlder = await store.hasOlderRows(in: "sess-deep")
        XCTAssertEqual(hasOlder, true, "window 首行 100 > firstRowId 90 ⇔ 有更早历史")
        // 平数组形（另一会话）：firstRowId 不在场 → nil（UI 回退探针语义）
        await store.applyConversationFrameForTest("sess-flat", frame: V4TopicFrame(
            topic: "conversation/sess-flat", subscriptionId: "", fromSeq: 1, toSeq: 2,
            sentAt: nil,
            snapshot: .object([
                "sessionId": .string("sess-flat"),
                "logEpoch": .string("epoch-1"),
                "seq": .int(2),
                "rows": .array([row(10), row(11)]),
            ]),
            deltas: []))
        let flatMessages = await store.currentMessagesForTest("sess-flat")
        XCTAssertEqual(flatMessages.count, 2, "平数组形行照常上表（双形态宽容）")
        let flatHasOlder = await store.hasOlderRows(in: "sess-flat")
        XCTAssertEqual(flatHasOlder, nil, "firstRowId 缺席 = 未知 → 探针语义")
        // 空会话（无行表）：false（无历史可翻）
        let emptyHasOlder = await store.hasOlderRows(in: "sess-none")
        XCTAssertEqual(emptyHasOlder, false)
    }

    // MARK: ⑧ 回合工时投影（turnHeader → TurnWorkStatus；web
    // conversationTurnWorkSegments.ts:11-48 逐条对齐，2026-11-28）

    func testParseTurnWorkPrefersActiveMsOverWallClock() {
        // activeMs 是权威工时（排除权限等待）——必须优先于 endedAt-startedAt
        let row: [String: JSONValue] = [
            "kind": .string("turnHeader"),
            "state": .string("completedSuccess"),
            "startedAt": .double(1_700_000_000_000),
            "endedAt": .double(1_700_000_100_000),  // 墙钟 100s
            "activeMs": .int(42_000),                // 真实工时 42s
        ]
        let work = RemoteConversationStore.parseTurnWork(row)
        XCTAssertEqual(work?.state, .completed)
        XCTAssertEqual(work?.durationMs, 42_000, "activeMs 优先于 endedAt-startedAt")
    }

    func testParseTurnWorkFallsBackToWallClockSpan() {
        // 缺 activeMs → endedAt - startedAt（web resolveConversationTurnWorkDurationMs 同口径）
        let row: [String: JSONValue] = [
            "kind": .string("turnHeader"),
            "state": .string("completedSuccess"),
            "startedAt": .double(1_700_000_000_000),
            "endedAt": .double(1_700_000_007_500),
        ]
        XCTAssertEqual(RemoteConversationStore.parseTurnWork(row)?.durationMs, 7_500)
    }

    func testParseTurnWorkCompletedNeverUsesCurrentClock() {
        // 完成态缺 activeMs/endedAt → durationMs 为 nil（文案退化为「已处理」），
        // 绝不按当前时钟求差——否则历史「已工作」会随时间增长（web 同注释）
        let row: [String: JSONValue] = [
            "kind": .string("turnHeader"),
            "state": .string("completedSuccess"),
            "startedAt": .double(1_700_000_000_000),
        ]
        XCTAssertNil(RemoteConversationStore.parseTurnWork(row)?.durationMs)
    }

    func testParseTurnWorkRunningKeepsStartedAtForTick() {
        // 运行中且无 durationMs：保留 startedAt 供 UI 求差，状态 running
        let row: [String: JSONValue] = [
            "kind": .string("turnHeader"),
            "state": .string("running"),
            "startedAt": .double(1_700_000_000_000),
        ]
        let work = RemoteConversationStore.parseTurnWork(row)
        XCTAssertEqual(work?.state, .running)
        XCTAssertEqual(work?.startedAt, 1_700_000_000_000)
        XCTAssertNil(work?.durationMs)
    }

    func testParseTurnWorkInterruptedAndFailed() {
        for raw in ["completedInterrupted", "failed"] {
            let row: [String: JSONValue] = [
                "kind": .string("turnHeader"), "state": .string(raw),
                "startedAt": .double(0), "endedAt": .double(3_000),
            ]
            XCTAssertEqual(RemoteConversationStore.parseTurnWork(row)?.state, .interrupted,
                           "\(raw) 应归并为 interrupted（web 三态）")
        }
    }

    func testParseTurnWorkControlOnlySuppressed() {
        // controlOnly（/compact、modelChange 等）不显工时——否则会冒莫名计时
        let row: [String: JSONValue] = [
            "kind": .string("turnHeader"),
            "state": .string("completedSuccess"),
            "executionKind": .string("controlOnly"),
            "startedAt": .double(0), "endedAt": .double(9_000),
        ]
        XCTAssertNil(RemoteConversationStore.parseTurnWork(row))
    }

    func testParseTurnWorkNoWorkInfoIsNil() {
        // 既非运行、也无任何时长 → nil（不画空状态行；web hasWork 同判）
        XCTAssertNil(RemoteConversationStore.parseTurnWork([
            "kind": .string("turnHeader"), "state": .string("completedSuccess"),
        ]))
    }

    // MARK: ⑨ 工时文案格式（web workDuration.ts 两套逐条对齐）

    func testFormatRunningWorkDurationAlwaysShowsMinutesOncePastAMinute() {
        // 运行中：向下取整、到分后恒显分钟（省略零段会让宽度每秒跳）
        XCTAssertEqual(ComposerBar.formatRunningWorkDuration(0), "0 秒")
        XCTAssertEqual(ComposerBar.formatRunningWorkDuration(9_900), "9 秒")
        XCTAssertEqual(ComposerBar.formatRunningWorkDuration(60_000), "1 分 0 秒")
        XCTAssertEqual(ComposerBar.formatRunningWorkDuration(125_000), "2 分 5 秒")
        XCTAssertEqual(ComposerBar.formatRunningWorkDuration(3_600_000), "1 时 0 分 0 秒")
    }

    func testFormatWorkedDurationKeepsAtMostTwoUnits() {
        // 完成态：只写非零段、最多两段、秒向最近取整且至少 1 秒
        XCTAssertEqual(ComposerBar.formatWorkedDuration(0), "1 秒", "至少 1 秒（不写 0 秒）")
        XCTAssertEqual(ComposerBar.formatWorkedDuration(400), "1 秒", "向最近取整")
        XCTAssertEqual(ComposerBar.formatWorkedDuration(42_000), "42 秒")
        XCTAssertEqual(ComposerBar.formatWorkedDuration(102_000), "1 分 42 秒")
        XCTAssertEqual(ComposerBar.formatWorkedDuration(3_780_000), "1 时 3 分", "超过两段截断，不写秒")
        XCTAssertEqual(ComposerBar.formatWorkedDuration(90_061_000), "1 天 1 时")
    }

    // MARK: ⑩ 会话投影错误（control.lastError → SessionErrorInfo；web
    // SessionPane.tsx:506-523 + ChatErrorBanner.tsx 同源，2026-11-29）

    func testParseSessionErrorReadsControlLastError() {
        // 用户实机看到的形状：provider 侧 EPIPE 错误
        let control: [String: JSONValue] = [
            "lastError": .object([
                "code": .string("provider.connectionFailed"),
                "message": .string("Cannot connect to API: write EPIPE"),
                "detail": .string("at ProviderClient.send (provider.ts:412)"),
                "traceId": .string("trace-abc123"),
                "recoverable": .bool(true),
                "source": .string("provider"),
                "at": .double(1_700_000_000_000),
            ]),
        ]
        let error = RemoteConversationStore.parseSessionError(control)
        XCTAssertEqual(error?.message, "Cannot connect to API: write EPIPE")
        XCTAssertEqual(error?.code, "provider.connectionFailed")
        XCTAssertEqual(error?.detail, "at ProviderClient.send (provider.ts:412)")
        XCTAssertEqual(error?.traceId, "trace-abc123")
        XCTAssertEqual(error?.recoverable, true)
        XCTAssertEqual(error?.source, "provider")
        XCTAssertEqual(error?.at, 1_700_000_000_000)
    }

    func testParseSessionErrorNilWhenMessageEmpty() {
        // message 为空 = 无错误（不画空横幅）；空 control / 无 lastError 同样 nil
        XCTAssertNil(RemoteConversationStore.parseSessionError([
            "lastError": .object(["code": .string("x"), "message": .string("  ")]),
        ]))
        XCTAssertNil(RemoteConversationStore.parseSessionError([:]))
        XCTAssertNil(RemoteConversationStore.parseSessionError(nil))
    }

    func testParseSessionErrorBlankDetailAndTraceBecomeNil() {
        // 空串 detail/traceId → nil（web 据此隐藏「展开详情」钮）
        let error = RemoteConversationStore.parseSessionError([
            "lastError": .object([
                "message": .string("failed"),
                "detail": .string("   "),
                "traceId": .string(""),
            ]),
        ])
        XCTAssertEqual(error?.message, "failed")
        XCTAssertNil(error?.detail, "空白 detail 视为无详情")
        XCTAssertNil(error?.traceId, "空 traceId 视为无")
    }

    func testSessionErrorFingerprintMatchesWebFields() {
        // web createSessionErrorKey（SessionPane.tsx:483-495）：sessionId/code/at/message/traceId/detail
        let a = SessionErrorInfo(
            code: "c", message: "m", detail: "d", traceId: "t",
            recoverable: true, source: "provider", at: 100)
        let b = SessionErrorInfo(
            code: "c", message: "m", detail: "d", traceId: "t",
            recoverable: false, source: "tool", at: 100)
        XCTAssertEqual(a.fingerprint(sessionID: "s"), b.fingerprint(sessionID: "s"),
                       "指纹只看 code/at/message/traceId/detail 五件（recoverable/source 不参与）")
        var c = a
        c.at = 101
        XCTAssertNotEqual(a.fingerprint(sessionID: "s"), c.fingerprint(sessionID: "s"),
                          "at 变化即不同错误（新错误要能重新显示）")
    }

    func testParseApiRetryRequiresAttempt() {
        XCTAssertEqual(
            RemoteConversationStore.parseApiRetry([
                "apiRetry": .object([
                    "attempt": .int(2), "maxAttempts": .int(5),
                    "nextRetryAt": .double(1_700_000_030_000),
                    "reasonCode": .string("rateLimited"),
                ]),
            ])?.attempt,
            2)
        XCTAssertNil(RemoteConversationStore.parseApiRetry([
            "apiRetry": .object(["maxAttempts": .int(5)]),
        ]), "缺 attempt = 无重试态")
        XCTAssertNil(RemoteConversationStore.parseApiRetry(nil))
    }

    // MARK: Batch 2C 回归门（F2 / F6 / F8 / U6 / U7 / U8）

    func testParsePatchSkipsFileHeadersBeforePlusMinus() {
        let patch = """
        diff --git a/src/a.swift b/src/a.swift
        index 111..222 100644
        --- a/src/a.swift
        +++ b/src/a.swift
        @@ -10,2 +10,2 @@
         unchanged
        -oldLine
        +newLine
        """
        let lines = RemoteFileStore.parsePatch(patch)
        XCTAssertEqual(lines.count, 4, "+++ / --- / diff / index 文件头必须被过滤")
        XCTAssertEqual(lines[0].kind, .hunk)
        XCTAssertEqual(lines[1].kind, .ctx)
        XCTAssertEqual(lines[1].oldNumber, 10)
        XCTAssertEqual(lines[1].newNumber, 10)
        XCTAssertEqual(lines[2].kind, .del)
        XCTAssertEqual(lines[2].oldNumber, 11)
        XCTAssertEqual(lines[3].kind, .add)
        XCTAssertEqual(lines[3].newNumber, 11)
    }

    @MainActor
    func testCodingPlanCandidatesAndRemainingPercentFormula() {
        // F8：动态解析 BigModel / Team 源 + CREDIT_LIMIT 等价 + 只用 100 - percentage
        let settings: [String: JSONValue] = [
            "providerFamilyDomain": .string("bigmodel"),
            "providerFamilyConnectionSelections": .object([
                "bigmodel": .object([
                    "kind": .string("team-coding-plan"),
                    "organizationId": .string("org-1"),
                    "projectId": .string("proj-1"),
                ]),
            ]),
        ]
        let candidates = AppSession.buildCodingPlanCandidates(from: settings)
        XCTAssertEqual(candidates.first?.providerId, "account:bigmodel-team-coding-plan")
        XCTAssertEqual(candidates.first?.accountAccess["family"]?.stringValue, "bigmodel")
        XCTAssertEqual(candidates.first?.accountAccess["planKind"]?.stringValue, "team-coding-plan")
        XCTAssertTrue(AppSession.isSameCodingPlanLimitCategory("CREDIT_LIMIT", queryType: "TOKENS_LIMIT"))

        let limitDict: [String: JSONValue] = [
            "type": .string("CREDIT_LIMIT"),
            "unit": .int(3),
            "number": .int(5),
            "percentage": .double(35),
            "remaining": .double(100),
        ]
        XCTAssertEqual(AppSession.codingPlanRemainingPercent(limitDict), 65)
        // 缺 percentage 时绝不拿 remaining / number * 100 误算
        XCTAssertNil(AppSession.codingPlanRemainingPercent([
            "unit": .int(3), "number": .int(5), "remaining": .double(100),
        ]))
    }

    func testPermissionMatrixPreservesAllowSessionAndDeny() {
        // U6：CLI 下发 allowOnce + allowAlways + allowSession + deny + refine 均不丢失
        let matrix = PermissionOptionMatrix(options: [
            RemoteInteractionOption(id: "allowOnce", label: "允许一次", kind: "allowOnce"),
            RemoteInteractionOption(id: "allowAlways", label: "始终允许", kind: "allowAlways"),
            RemoteInteractionOption(id: "allowSession", label: "本会话允许", kind: "allowAlways"),
            RemoteInteractionOption(id: "deny", label: "拒绝", kind: "deny"),
            RemoteInteractionOption(id: "refine", label: "调整", kind: "custom"),
        ])
        XCTAssertEqual(matrix.allowOnce?.id, "allowOnce")
        XCTAssertEqual(matrix.allowAlways?.id, "allowAlways")
        XCTAssertEqual(matrix.rejectOnce?.id, "deny")
        XCTAssertEqual(matrix.rejectAlways?.id, "deny")
        XCTAssertEqual(matrix.customOptions.map(\.id), ["allowSession", "refine"])
    }

    func testQueueReorderAnchorMovesDownwardToTail() {
        let ids = ["q1", "q2", "q3"]
        // 向上拖：插到目标之前
        XCTAssertEqual(QueueBarView.resolveReorderAnchor(itemIds: ids, draggedId: "q3", targetId: "q1"), "q1")
        // 向下拖到中间：插到目标后一项之前
        XCTAssertEqual(QueueBarView.resolveReorderAnchor(itemIds: ids, draggedId: "q1", targetId: "q2"), "q3")
        // 向下拖到末尾：beforeQueueItemId == nil（队尾）
        XCTAssertNil(QueueBarView.resolveReorderAnchor(itemIds: ids, draggedId: "q1", targetId: "q3"))
    }

    func testComposerMentionMarkdownAndExtendedTriggers() {
        // U8：文件提及格式 [label](./relative/path) + 目录补斜杠
        XCTAssertEqual(
            ChatViewModel.buildFileMentionMarkdown(
                path: "/ws/src/App.swift",
                label: "App.swift",
                isDirectory: false,
                workspaceRoot: "/ws"),
            "[App.swift](./src/App.swift)")
        XCTAssertEqual(
            ChatViewModel.buildFileMentionMarkdown(
                path: "src/components",
                label: "components",
                isDirectory: true),
            "[components](./src/components/)")
        // 汉字后直接 @、¥/￥ 归一 $、query 允许 :
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("请看@foo:bar")?.symbol, "@")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("请看@foo:bar")?.query, "foo:bar")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("¥code-review")?.symbol, "$")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("￥skill:test")?.symbol, "$")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("￥skill:test")?.query, "skill:test")
        // F6：命令中心 @ / # 前缀解析
        let f = CommandCenterSheet.parseSearchQuery("@App.swift", fallbackScope: "all")
        XCTAssertEqual(f.scope, "files")
        XCTAssertEqual(f.term, "App.swift")
        let s = CommandCenterSheet.parseSearchQuery("#登录", fallbackScope: "all")
        XCTAssertEqual(s.scope, "conversations")
        XCTAssertEqual(s.term, "登录")
    }

    // MARK: Batch 2D 回归门（AckActivationBarrier 1024 / CommandSchemas v4.2.0 / ContextUsage / DesktopSettings enum）

    func testBatch2DAckBarrierAndCommandSchemasV420() throws {
        XCTAssertEqual(AckActivationBarrier.stagingLimit, 1024)
        XCTAssertTrue(CommandSchemas.knownTypes.contains("setHighspeedMetrics"))
        XCTAssertTrue(CommandSchemas.rowTargetingCommands.contains("setHighspeedMetrics"))
        XCTAssertFalse(CommandSchemas.commandsRequiringBaseRevision.contains("setHighspeedMetrics"))

        let payload: JSONValue = .object([
            "target": .object(["rowId": .int(10), "entityId": .string("row-10")]),
            "regularTps": .double(30),
            "outputTokens": .int(512),
            "durationMs": .double(2000),
            "highspeedTps": .double(120),
            "savedDurationMs": .double(1500),
        ])
        let schema = try XCTUnwrap(CommandSchemas.payloadSchema(for: "setHighspeedMetrics"))
        XCTAssertTrue(PValidator.validate(payload, schema: schema).isValid)

        for field in [
            "__zcodeTrustedV4Connection", "connectionId", "clientMode",
            "deliveryProfile", "subscriberScope", "workflowRunDeltas",
            "pluginDiscoveryUi", "historyFirst", "inputOrigin",
            "automationId", "toolDisallowlist",
        ] {
            XCTAssertTrue(CommandSchemas.trustedFieldDenyList.contains(field), "missing trusted field: \(field)")
        }
    }

    func testBatch2DDesktopSettingsEnumChoicesAndDeletedKeys() {
        XCTAssertNotNil(DesktopSettingsPage.enumChoices(for: "zcodeInteractionBehavior"))
        XCTAssertNotNil(DesktopSettingsPage.enumChoices(for: "toolSearchMode"))
        XCTAssertNotNil(DesktopSettingsPage.enumChoices(for: "dynamicWorkflowMode"))
        XCTAssertNotNil(DesktopSettingsPage.enumChoices(for: "providerFamilyDomain"))
        XCTAssertNotNil(DesktopSettingsPage.enumChoices(for: "locale"))
        XCTAssertNotNil(DesktopSettingsPage.enumChoices(for: "localePreference"))
        XCTAssertNotNil(DesktopSettingsPage.enumChoices(for: "taskAutoArchiveOlderThanDays"))
        XCTAssertNil(DesktopSettingsPage.enumChoices(for: "httpProxy"))

        let entries = DesktopSettingsPage.parseEntries(.object([
            "toolGroupingExploreEnabled": .bool(true),
            "toolGroupingTerminalEnabled": .bool(true),
            "toolGroupingChangesEnabled": .bool(true),
            "toolSearchMode": .string("auto"),
        ]))
        XCTAssertEqual(entries.map(\.key), ["toolSearchMode"], "已删除的 toolGrouping* 不再进入桌面设置列表")
    }

    func testBatch2DContextUsageRetainsThresholdAndCumulative() {
        let cumulative = ContextCumulativeUsage(
            inputTokens: 120_000,
            outputTokens: 15_000,
            cacheReadTokens: 3_000_000_000,
            cacheWriteTokens: 4_000)
        let usage = ContextUsageInfo(
            used: 64_000,
            size: 200_000,
            autoCompactThresholdTokens: 160_000,
            cumulative: cumulative)
        XCTAssertEqual(usage.autoCompactThresholdTokens, 160_000)
        XCTAssertEqual(usage.cumulative?.totalTokens, 3_000_139_000)
    }
}
