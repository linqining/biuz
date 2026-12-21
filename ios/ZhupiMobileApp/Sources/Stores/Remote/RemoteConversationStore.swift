import Foundation

// MARK: - 远端会话存储：sessions-index 订阅 + conversation v4 行模型 → Store 协议

/// 真实实现：ConversationStore 协议按 mappingToApp 逐项落地。
/// - conversations()/observeConversations() ← subscribeSessionsIndexV4("sessions-index/<workspaceId>")
/// - messages(in:) ← subscribeConversationV4 + conversationRowsRangeV4
/// - 命令面（v3 纠偏口径）：send/answerQuestion/createConversation(firstInput)/
///   resolveInteractionRaw 均为「客户端发命令、桌面代执行」，真实下发（ReadOnlyGate
///   对 applyFileRewind 等文件直写类保持出口拦截）；置顶/归档/未读/重命名走
///   zcode-task 元数据写双写，远端失败回滚本地态。
actor RemoteConversationStore: @preconcurrency ConversationStore {

    weak var connection: ZCodeServerConnection?
    let workspace: ServerWorkspaceInfo

    /// v4 会话域 RPC 的 workspace 目标（对齐 Web 客户端 wire 形状：扁平
    /// `workspacePath` + `workspaceIdentity?`；桌面端代理派生
    /// `workspaceKey = identity || path` 并自行组装信封——嵌套 `workspace:{...}`
    /// 会被参数规范化丢弃，触发 ZCodeProtocolClientError）。
    /// **按会话归属 workspace 寻址**【实证·上游仓 zcodeAgentService.subscribeConversationV4：
    /// `getReadOnlyClient(params)` 以 params.workspacePath 选 CLI 进程承接订阅，冷订阅并把
    /// 该 workspace 作为会话恢复的权威身份】——此前恒用连接 workspace，中继桥绑定桌面当前
    /// 窗口 workspace（本例 poker_protocol）而会话建在另一 workspace（zcode_mobile）时，
    /// 订阅落在错误 workspace 的 CLI 上：历史快照能读（全局 db 冷恢复），运行中 turn 的
    /// 行增量永不抵达 → 真机报障 2026-10-07「手机端没有回复」（桌面 18:36:41 已完成回复，
    /// 手机侧订阅流静默）。归属未知（深链冷启 sessions 表未填）回退连接 workspace = 旧口径。
    func applySessionTarget(_ builder: inout JSONObjectBuilder, sessionID: String?) {
        if let sessionID {
            builder.set("sessionId", sessionID)
        }
        let target = workspaceTarget(for: sessionID, overridePath: nil)
        builder.set("workspacePath", target.path)
        if let identity = target.identity, !identity.isEmpty {
            builder.set("workspaceIdentity", identity)
        }
    }

    nonisolated var isReadOnly: Bool { true }

    var sessions: [String: SessionSummary] = [:]
    var continuations: [UUID: AsyncStream<ConversationEvent>.Continuation] = [:]
    /// 跨区任务索引聚合节流时间戳（P0：30s TTL，见 mergeGlobalTaskIndex）
    var globalIndexMergedAt: Date?
    /// 跨区任务索引行留存（真机反馈 2026-11-26「会话列表不全」根修）：sessions-index
    /// 快照/listSessions 兜底都只覆盖**当前 workspace**（topic 按区派发），整表替换会把
    /// host-scope 回填带来的跨区行一并清掉——列表退化回单区直至下一轮 30s 聚合。
    /// 与 bootstrapTasksJSON 同纪律：留存并在快照/兜底替换后重放（Android
    /// RemoteSessionMerge.retainedTaskIndexItems 同构）
    var retainedTaskIndexItems: [JSONValue] = []
    /// membership（listPinnedTasks/listArchivedTasks + host kind=pinned/archived 专查）
    /// 行留存：置顶/归档跨区行**只此一源**（mergeGlobalTaskIndex 的 kind=timeline 不含
    /// 组织态行），不留存则 sessions-index 快照/兜底整表替换一到，跨项目置顶行即被清掉。
    /// 快照/兜底替换后与 retainedTaskIndexItems 同序重放（2026-11-26 置顶区缺行根修）。
    var retainedMembershipIndexItems: [JSONValue] = []

    /// 会话行模型（rowId 键控）与派生消息
    var rows: [String: [Int: RowRecord]] = [:]
    /// 快照尾窗全序首行 rowId（2026-11-26 长会话首帧根修）：上游 wire 真值 = 快照
    /// `rows` 为**尾窗对象形** `{window:[…], totalCount, firstRowId}`【实证·上游仓
    /// snapshot.ts:511-520 rowsWindowSchema；v3.14.3 起即对象形，v4.0.0 部署基线同】。
    /// `window 首行 rowId == firstRowId ⇔ 已到顶`（web conversationProjectionStore.
    /// hasOlderRows :255-260 同判定），是「还有更早历史」的权威判定。生命周期与 rows
    /// 表同；键缺省 = 快照未携（旧桌面/平数组形）→ hasOlderRows(in:) 回 nil（探针语义）。
    var conversationFirstRowIds: [String: Int] = [:]
    var messages: [String: [ChatMessage]] = [:]
    var snapshotState: [String: JSONValue] = [:] // state.updated patch 合并目标
    /// 会话 state revision（快照/state.updated 各自携带；switchModelConfig/pauseGoal 等
    /// CAS 类命令信封必须携带，缺失被桌面端拒收 "CAS command require base revision"）
    var conversationStateRevisions: [String: Int] = [:]
    /// 会话加载失败文本（read 面透出：订阅/历史拉取失败此前只落 diag 键，UI 完全
    /// 不可见——真机报障「二级页面消息区空白且无提示」2026-10-06 现场实证：sub ERR
    /// 桥退化重建（rpc-transport-fault）+ rowsRange ERR SendFailed 双失败即空白）。
    /// 键级覆盖：任一环节成功即清除；订阅与拉取都成功而行为空 = 正常空会话（nil）。
    var loadFailures: [String: String] = [:]
    /// 会话列表级失败（M1：sessions-index 订阅失败——列表拉取失败与真空不可区分；
    /// 成功订阅/有 bootstrap 缓存时为 nil，UI 据此出错误页或「缓存横幅」）
    var listLoadFailure: String?
    /// 桌面 workflow run 最新负载（要求 5：快照/workflowRun.updated 带内事件双通道；
    /// workflowRunFetched 记录 RPC 兜底已尝试，失败不重复请求）
    var workflowRunStates: [String: JSONValue] = [:]
    var workflowRunFetched: Set<String> = []
    /// 产物/计划 API 取证一次性门槛（diag 专用）
    var workflowApiDiagDone: Set<String> = []
    /// state.workflowRuns 间歇缺席的一次性全量 resync 门槛
    var workflowResyncTriggered: Set<String> = []
    /// 订阅回执竞态屏障（官方 ackActivationBarrier 镜像）：订阅回执前到达的帧
    /// 先暂存、subId 落库后原序回放；订阅失败整体丢弃——「快照帧先于回执」竞态的
    /// 确定性收口（v1.21 的 handler 先注册是其弱形式，本屏障补齐激活语义）
    let frameBarrier = AckActivationBarrier()
    /// forceFullResync（base=null）已发出、下一帧快照按全量语义整表替换的会话集
    /// （此前 merge 残留幽灵行——桌面已移除的行在全量 resync 后仍显示，P2）
    var fullResyncSnapshotsPending: Set<String> = []
    /// keep-warm 退订定时器（2026-11-25 批5，design-spec §3.5）：closeConversation 不再
    /// 立即真退订——置 30s 定时器，窗口内重开（messages(in:)）取消即缓存命中零 RPC；
    /// 到期 disposeConversation（保 rows/messages 缓存，重开=重订阅+快照权威替换）。
    /// web sessionDataLayer.ts:31/149-159 同构；用户裁决「镜像 web 的 30s keep-warm」
    /// （2026-10-08「每次点击会话都要请求一次很慢」）此前只落注释未落实现。
    var keepWarmTasks: [String: Task<Void, Never>] = [:]
    /// 行缓存 LRU 访问序（touchLRU 维护；上限 12，超出淘汰最久未访问且未订阅的会话）
    var conversationAccessOrder: [String] = []
    static let keepWarmNanos: UInt64 = 30_000_000_000
    static let maxCachedConversations = 12

    /// 按 Web 构造取证缺失 API 的真实响应（conversationWorkflowRunArtifactsV4 /
    /// ArtifactDataV4 / conversationPlansV4；Web: {...workspace, sessionId, runId}）。
    /// runId 为空时退化为 RPC limit 变体 + workflow 工具卡行样本取证
    func workflowApiDiagDump(conversationID: String, runId: String) async {
        guard let connection else { return }
        if runId.isEmpty {
            // ① RPC limit 变体（不带 limit 返回空 → 怀疑服务端缺省 0）
            for (tag, extra) in [("nolimit", false), ("limit50", true)] {
                var b = JSONObjectBuilder()
                applySessionTarget(&b, sessionID: conversationID)
                if extra { b.set("limit", 50) }
                if let r = try? await connection.call(
                    "zcode-agent", "conversationWorkflowRunsV4", .json(.object(b.fields))) {
                    UserDefaults.standard.set(
                        "\(tag): \(String(describing: r.jsonValue).prefix(1600))",
                        forKey: "diag.wf.rpc.\(tag)")
                }
            }
            // ② 消息行里的 workflow 工具卡样本（Web 对齐渲染的数据源候选）
            let table = rows[conversationID] ?? [:]
            let wfRow = table.values.sorted { $0.rowId < $1.rowId }.first { record in
                guard let d = record.json.objectValue,
                      d["kind"]?.stringValue == "toolCall" else { return false }
                let name = (d["toolName"]?.stringValue ?? "") + (d["inputText"]?.stringValue ?? "")
                    + (d["display"]?.objectValue?["title"]?.stringValue ?? "")
                return name.localizedCaseInsensitiveContains("workflow") || name.contains("工作流")
            }
            if let wfRow {
                UserDefaults.standard.set(
                    "workflow toolCall 行: \(String(describing: wfRow.json).prefix(2400))",
                    forKey: "diag.wf.toolrow")
            } else {
                UserDefaults.standard.set("行内无 workflow toolCall（table=\(table.count)）", forKey: "diag.wf.toolrow")
            }
            // ③ plans 取证
            var pb = JSONObjectBuilder()
            applySessionTarget(&pb, sessionID: conversationID)
            if let rp = try? await connection.call(
                "zcode-agent", "conversationPlansV4", .json(.object(pb.fields))) {
                UserDefaults.standard.set(
                    String(describing: rp.jsonValue).prefix(2200), forKey: "diag.wf.plans")
            } else {
                UserDefaults.standard.set("RPC 失败", forKey: "diag.wf.plans")
            }
            return
        }
        var b = JSONObjectBuilder()
        applySessionTarget(&b, sessionID: conversationID)
        b.set("runId", runId)
        if let result = try? await connection.call(
            "zcode-agent", "conversationWorkflowRunArtifactsV4", .json(.object(b.fields))) {
            UserDefaults.standard.set(
                String(describing: result.jsonValue).prefix(2200), forKey: "diag.wf.artifacts")
            let arts = result.jsonValue?["artifacts"]?.arrayValue
                ?? result.jsonValue?["result"]?.objectValue?["artifacts"]?.arrayValue ?? []
            if let first = arts.first?.objectValue,
               let artId = first["artifactId"]?.stringValue ?? first["id"]?.stringValue {
                var b2 = JSONObjectBuilder()
                applySessionTarget(&b2, sessionID: conversationID)
                b2.set("runId", runId)
                b2.set("artifactId", artId)
                b2.set("limit", 3)
                if let r2 = try? await connection.call(
                    "zcode-agent", "conversationWorkflowRunArtifactDataV4", .json(.object(b2.fields))) {
                    UserDefaults.standard.set(
                        "artifactId=\(artId) · \(String(describing: r2.jsonValue).prefix(1400))",
                        forKey: "diag.wf.artdata")
                }
            }
        } else {
            UserDefaults.standard.set("RPC 失败", forKey: "diag.wf.artifacts")
        }
        var pb = JSONObjectBuilder()
        applySessionTarget(&pb, sessionID: conversationID)
        if let rp = try? await connection.call(
            "zcode-agent", "conversationPlansV4", .json(.object(pb.fields))) {
            UserDefaults.standard.set(
                String(describing: rp.jsonValue).prefix(2200), forKey: "diag.wf.plans")
        } else {
            UserDefaults.standard.set("RPC 失败", forKey: "diag.wf.plans")
        }
    }
    /// G-008 通路 B：conversation state.workflowRuns（workflowRunsStateSchema {revision, runs[]}）。
    /// 冷快照必带（snapshot.ts:497-499）、state.updated 键级整体替换（delta.ts:50）、
    /// workflowRun.updated/removed 增量（delta.ts:122/140，header/条目整替换，绝无字段级深合并）
    var workflowRunTables: [String: (revision: Int, runs: [JSONValue])] = [:]
    /// reasoning 行流式计时（消息ID → 流式开始时刻；streaming→done 时换算 duration）。
    /// 历史快照一次性到达的 done 行无开始时刻（首见即 done），UI 退化为仅字数摘要。
    var reasoningStartedAt: [String: Date] = [:]
    var reasoningDuration: [String: TimeInterval] = [:]
    /// 「显示思考过程」设置镜像（web isConversationReasoningRowVisible 同口径；
    /// ChatView 随 AppSettings 变更写入，rebuildMessages 每轮收敛 reasoning 呈现）
    var showThinkingProcess = true

    var pendingInteractions: [String: JSONValue] = [:]
    /// 会话级模型选择（state.modelSelection 键级替换；桌面 composer 变更随 delta 到达）
    var sessionModelSelections: [String: JSONValue] = [:] // sessionId → 最新 pendingInteractions 数组
    /// 会话协作模式投影（state.config.mode 键级替换；上游 product-projection.ts:3785
    /// onSessionModeChanged → state.updated patch 顶层 config{mode, planEnabled}，
    /// 命令面与 plan 工具路径 enterPlanMode/exitPlanMode 共用该投影——web
    /// SessionPane 同读 config.mode 口径）
    var sessionCollaborationModes: [String: String] = [:]
    var conversationSubscriptions: [String: EventSubscription] = [:]
    /// v4 订阅回执 subscriptionId（assembler dropped 时发 resyncConversationV4 的凭据）
    var conversationSubscriptionIds: [String: String] = [:]
    /// conversation 订阅水位（快照 logEpoch + toSeq；resync base，缺 logEpoch 时传 null 全量）
    var conversationWatermarks: [String: (logEpoch: String?, seq: Int)] = [:]
    var sessionsIndexSubscription: EventSubscription?
    var sessionsIndexSubscriptionId: String?
    /// sessions-index 订阅在途句柄（actor 重入防线——见 ensureSessionsIndexSubscribed）
    var sessionsIndexSubscribeTask: Task<Void, Never>?
    var sessionsIndexWatermark: (logEpoch: String?, seq: Int) = (nil, 0)
    var localPinnedOverrides: [String: Bool] = [:]
    var localArchivedOverrides: [String: Bool] = [:]
    /// 重命名/未读的本地即时反馈 override（renameTask/setTaskUnread 写失败回滚）
    var localTitleOverrides: [String: String] = [:]
    var localUnreadFlags: [String: Bool] = [:]
    /// 乐观回显的在途用户消息（conversationID → [消息ID: (文本, 锚点=发送时已知行数,
    /// commandId=本次 sendText 信封 id)]）；服务端 userInput 行带 sourceCommandId
    /// 【实证·上游仓 rows.ts userInputRowSchema sourceCommandId「realUser/guided 必带」】
    /// 时按 id 精确消费（同文本多次发送不互吞），旧行无此键回退同文本匹配
    var pendingLocalSends: [String: [String: (text: String, anchor: Int, commandId: String)]] = [:]
    /// 本地归档动作缓存（archiveTask/unarchiveTask 写后的即时呈现；listArchivedTasks 合并）
    var localArchivedCache: [String: Conversation] = [:]
    /// 归档行自带的归属工作区（listArchivedTasks 行 workspacePath 字段；unarchiveTask
    /// 写目标以行归属为准——web 同款 `{taskId, workspacePath: 行.workspacePath,
    /// workspaceIdentity?}`，不得以当前连接工作区冒充，⑥ 2026-10-06）
    var archivedTaskWorkspaces: [String: (path: String, identity: String?)] = [:]
    /// 发送后活跃会话的元数据兜底刷新（2026-10-08 报障「新会话标题不回填」）：桌面
    /// 自动命名随 sessions-index/task_title_changed 增量到达，但增量偶发不抵达且列表
    /// 返场不重拉——sendText 成功后登记刷新窗口，conversations() 到期单区 listSessions
    /// 拉一次做字段级回填；标题落定或窗口过期即停。只占位标题（"新会话"/空）登记。
    var metaRefreshNextTry: [String: Date] = [:]
    var metaRefreshDeadline: [String: Date] = [:]
    /// membership 拉取节流戳（conversations() 每次调用都会触发；返场重拉后须节流）
    var membershipRefreshedAt: Date?
    /// bootstrap.tasks 派生的工作区清单（⑥归档拉取范围 + 写目标身份反查；setBootstrapTasks
    /// 时经 AppSession.deriveBootstrapWorkspaces 派生，与切换器枚举同源同公式）
    var bootstrapWorkspaces: [ServerWorkspaceInfo] = []
    // MARK: tasks-index membership join（用户报障 2026-10-07「置顶 4 项只见 1 项/归档第三次丢失」
    // 根因修复）：上游 sessionSummarySchema【实证·上游仓 zcode-protocol-v4/sessions-index.ts】
    // **不含 pinned/archived 字段**——sessions-index 行永不携带组织态，此前 dict["pinned"]/
    // dict["archived"] 恒 nil，置顶只剩内存 override（重启即丢）。web 权威口径【实证·上游仓
    // taskListMembershipSets.ts】："tasks-index.sqlite 提供行集合和 membership，sessions-index
    // 只补实时 activity/detail"——listPinnedTasks/listArchivedTasks 逐 scope 并发拉取后客户端 join
    var pinnedTaskIds: Set<String> = []
    var archivedTaskIds: Set<String> = []
    /// 最近一次归档/取消归档写失败原文（空串 = 无；列表页如实提示，写面禁止静默）
    var _lastArchiveFailureText = ""
    /// 任务元数据写（置顶/改名/未读/删除）最近一次失败原文（§11.2 写面禁静默——
    /// 此前三处 catch 只回滚 override 不上屏，用户「点了没反应」无从分诊）
    var _lastTaskWriteFailureText = ""
    func lastTaskWriteFailureText() async -> String { _lastTaskWriteFailureText }
    func lastArchiveFailureText() async -> String { _lastArchiveFailureText }
    /// workspace-config / model-selection 只读投影（连接态数据源）
    var workspaceConfigState = WorkspaceConfigInfo()
    /// 模型 → 可用思考档（workspace-config configOptions 的对象形态 values；
    /// web 端 _ce schema 同源，chips 思考菜单词表）
    var workspaceConfigThoughtByModel: [String: [String]] = [:]
    var workspaceConfigHandlerRegistered = false
    var modelSelectionCache: ModelSelectionInfo?
    var modelSelectionSubscribed = false
    var modelSelectionSubscription: EventSubscription?
    var modelSelectionContinuations: [UUID: AsyncStream<ModelSelectionInfo?>.Continuation] = [:]

    struct RowRecord {
        var rowId: Int
        var json: JSONValue
    }

    struct SessionSummary {
        var sessionId: String
        var title: String
        var phase: String
        var lastActivityAt: Date?
        var lastAssistantPreview: String?
        var pendingPermissionCount: Int = 0
        var pendingUserInputCount: Int = 0
        // G33 行内待批徽标（sessions-index pendingInteraction 轻量投影；缺席 = nil）
        var pendingInteractionId: String?
        var pendingInteractionKind: String?
        var pendingInteractionToolName: String?
        var pendingInteractionDeadline: Date?
        var pendingInteractionVisibleAt: Date?
        var pendingInteractionSnoozedAt: Date?
        /// sessions-index 投影（setTaskPinned/archiveTask 写后的服务端回推；缺席 = 未投影）
        var pinned: Bool?
        var archived: Bool?
        /// task-index 行状态（ZCodeTaskMeta.status【实证·上游仓 zcode-task-types-core.ts:173,331，
        /// 词表 running|completed|error，「记录最后一次 prompt 的结果」】；tasks-index 持久层
        /// task_status 列 2026-10-09 本机实测三值在案）。sessions-index 行无此键（phase 才是
        /// 它的活性词表）——nil = 行未携带。
        var taskStatus: String?
        // G40 行元数据身份标记（web isCronTask/isOffPeakTask 同源——zcode-task-types.ts:56-64
        // 【实证·上游仓】：cronAutomationId‖automationId / offPeakTaskId；缺席 = nil 不画图标）
        var isCron = false
        var isOffPeak = false
        // G40 残面：worktree 根（tasks-index worktree_root，docs/git/worktree.md §3.7）
        // + 远端设备显示名（serverDisplayName；UUID 片段禁上屏——web taskSourceAttribution.ts:19-24 同规）
        var worktreeRoot: String?
        var serverDisplayName: String?
        /// 行内是否真实携带 phase 键（缺省回填 "completedSuccess" 与真实终态不可辨——
        /// 合成 isRunning 时缺 phase 行才能采纳 taskStatus，实携终态 phase 的行以
        /// sessions-index 实时值为准，防 task-index 迟到 running 压过实时已收口）
        var phaseExplicit: Bool = false
        /// 会话自带归属工作区（行内 workspacePath/workspace 字段；要求 4 分组键真源——
        /// 桌面侧栏多项目并存，不得以当前连接的 workspace 兜底，nil = 无法判定归属 → 列表归「其它」组）
        var workspacePath: String?
        /// 通路 A（G-007）：行自带 workflowActivity（sessions-index.ts:44 sessionWorkflowActivitySchema，
        /// 随既有订阅到达零新增订阅）；原始 JSON 保存，投影解析见 parseWorkflowActivity
        var workflowActivity: JSONValue?
        /// 3.16.2 sessions-index 新字段
        var titleSource: String?
        var lastOutcome: String?
        var hasBackgroundWork: Bool = false
        var hasCompactWork: Bool = false
        var activeInputClientId: String?
        var goalStatus: String?
    }

    /// 帧入队 FIFO 路由（M7：替代非结构化 `Task { await ... }` 乱序派发，保证同一 topic 下
    /// 快照与连续 delta 严格按线缆到达序进入 actor）。
    enum IncomingFrame: Sendable {
        case conversation(String, V4TopicFrame)
        case sessionsIndex(V4TopicFrame)
        case foreignSessionsIndex(String, V4TopicFrame)
    }

    private let frameQueueContinuation: AsyncStream<IncomingFrame>.Continuation

    /// 附件预览实例级缓存（M10：actor 隔离 + 换服/重连随 Store 重建自动清空，消除 static var 数据竞争）
    var attachmentPreviewCache: [String: AttachmentPreview] = [:]
    var attachmentPreviewCacheOrder: [String] = []
    /// M7：每会话单飞订阅任务 + 世代号（防并发订阅泄漏句柄及迟到回执覆写新世代）
    var inFlightConversationSubscriptions: [String: Task<Void, Never>] = [:]
    var conversationSubscriptionGeneration: [String: Int] = [:]
    /// M8：每会话单飞向上翻页任务（防滚动抖动并发打重游标）
    var inFlightLoadOlder: [String: Task<Bool, Never>] = [:]
    /// P-01：常驻会话索引本地通知状态机（冷启首帧快照仅建基线，增量/重同步帧触发待批/完成/失败）
    var notificationTracker = SessionNotificationTracker()
    var hasSeededPrimaryNotificationSnapshot = false
    var seededForeignNotificationTopics: Set<String> = []

    init(connection: ZCodeServerConnection, workspace: ServerWorkspaceInfo) {
        self.connection = connection
        self.workspace = workspace
        let (stream, continuation) = AsyncStream<IncomingFrame>.makeStream()
        self.frameQueueContinuation = continuation
        Task { [weak self] in
            for await item in stream {
                guard let self else { break }
                await self.dispatchQueuedFrame(item)
            }
        }
    }

    deinit {
        frameQueueContinuation.finish()
    }

    nonisolated func enqueueFrame(_ item: IncomingFrame) {
        frameQueueContinuation.yield(item)
    }

    private func dispatchQueuedFrame(_ item: IncomingFrame) async {
        switch item {
        case .conversation(let conversationID, let frame):
            await routeConversationFrame(conversationID, frame: frame)
        case .sessionsIndex(let frame):
            handleSessionsIndexFrame(frame)
        case .foreignSessionsIndex(let topicKey, let frame):
            handleForeignSessionsIndexFrame(topicKey, frame)
        }
    }

    // MARK: 跨扩展共享状态（从子域切分上提）

    var lastYieldedMessages: [String: [ChatMessage]] = [:]
    /// 最近一次 sendText 桌面拒因（sendRejectionText 协议读面；成功发送即清除）
    var sendRejections: [String: String] = [:]
    /// held 态待确认标记（§11.2：拒因 heldQueueDispositionRequired /
    /// guard.heldQueueConfirmationStale 时置位，确认重发成功/新发送清除）
    var heldQueuePending: [String: Bool] = [:]
    /// 在途创建去重账本（键见 createConversation；任务自清）
    var inFlightCreates: [String: Task<Conversation, Never>] = [:]
    /// 最近一次 createConversation 失败原文（空串 = 无；连接态新建失败行数据源——
    /// requirement 方法实现，any 存在类型下经协议动态分派到达）
    var _lastCreateFailureText = ""
    /// 最近一次 sendCommand 传输层失败原文（RPCError.message / 本地拒发描述；成功即清）。
    /// 供调用方把「未送达」类笼统文案换成真实拒因（§5-12 写面禁静默吞错）。
    var _lastCommandErrorText = ""
    /// 无水位全量 resync（服务端重发全量快照，含 state.workflowRuns）
    /// 重连 pending 兜底去重（每会话每次连接期最多一次全量补拉）
    var pendingRecoveryRequested: Set<String> = []
    /// workspace hook 审核补拉去重（同口径：每会话每次连接期最多一次
    /// requestWorkspaceHookReview 主动补拉）
    var hookReviewRecoveryRequested: Set<String> = []
    /// 主动全量 resync（服务端重发快照含 state.workflowRuns；amend 停旧换新后拉新 run 用，
    /// 5s 节流防抖）
    var lastResyncAt: [String: Date] = [:]

    // MARK: 会话列表

    /// bootstrap-response 的 tasks 清单（跨工作区全量任务索引，2026-10-06 实测
    /// 250 行/26 个 distinct workspacePath——web「所有项目目录」的真实数据源）。
    /// AppSession 装配时经 actor 回写口注入。
    var bootstrapTasksJSON: JSONValue?

    /// actor 隔离回写口（AppSession 装配时调用）。注入后立即合并——列表首跑
    /// （conversations()）早于装配 Task 的竞态在此收口，合并完推流刷新
    func setBootstrapTasks(_ json: JSONValue?) {
        bootstrapTasksJSON = json
        bootstrapWorkspaces = AppSession.deriveBootstrapWorkspaces(json)
        mergeBootstrapTaskIndex()
        yieldConversationsReplaced()
    }

    func conversations() async -> [Conversation] {
        await ensureSessionsIndexSubscribed()
        await mergeBootstrapTaskIndex()
        await mergeGlobalTaskIndex()
        // 发送后活跃会话的标题/预览兜底刷新。
        //
        // 2026-11-28 首屏 await 链瘦身（根修「后台回来卡正在同步会话要等很久」）：
        // 本方法是**串行 await 链、每环默认 30s 超时**（专题诊断量化：26 工作区
        // 仅跨区订阅一段就 ≈13 分钟），而列表页 `isLoading` 唯一摘除点在其返回之后。
        // 这里把只影响**增强信息**（标题刷新、跨区转圈、meta 补齐）的两段移出首屏：
        // 改后台 fire-and-forget，结果经既有 conversationsReplaced 事件二次刷新。
        // 首屏只保留「拿到行」的必需 RPC。范式照抄下方 membership 段（2026-11-26 同法）。
        Task { [weak self] in
            guard let self else { return }
            await self.refreshDueSessionMeta()
            await self.yieldConversationsReplaced()
        }
        // membership join 后台刷新（置顶/归档组织态；不阻塞首屏——完成后经
        // conversationsReplaced 事件二次刷新。sessions-index 行无 pinned/archived 字段，
        // 不拉 tasks-index 则桌面置顶/归档在移动端永久失明，用户报障 2026-10-07）。
        // 30s 节流（v1.31：列表 onAppear 返场重拉使本方法调用频次上升——逐 scope
        // RPC 突发与刚打开会话的订阅/帧处理抢同一 actor，进详情审批卡晚到）
        if membershipRefreshedAt == nil
            || Date().timeIntervalSince(membershipRefreshedAt!) >= 30 {
            membershipRefreshedAt = Date()
            Task { [weak self] in
                guard let self else { return }
                await self.refreshTaskMembership()
                await self.yieldConversationsReplaced()
            }
        }
        // workspace 事件订阅（幂等）：桌面置顶/归档/增删任务推 workspace_task_list_changed
        // → 立即刷新 membership（含行注入）；30s 轮询只是兜底口径（web useProjectTree
        // .ts:385-386 同款推送即拉；此前该事件只有 RemoteTaskStore 消费，会话列表听不到，
        // 用户坐在列表页时桌面刚置顶的会话永不出现）
        await ensureWorkspaceEventSubscriptions()
        // 跨工作区 sessions-index 逐区订阅（幂等，已订面零 RPC）：跨项目运行中会话的
        // 实时 phase 到达路径——task-index 回填行 status 无 running 词表（上游
        // rowToMeta 只写 cli_last_outcome 终态），第二个转圈只有这条链能点亮
        // （web useWorkspaceSessionsIndexItems 同款逐区订阅 + phase-only 转圈）
        // 跨工作区 sessions-index 逐区订阅：同样只影响「跨区转圈」这一增强面，
        // 且是逐区串行（N 区 × 30s）。移出首屏 await 链，幂等订阅照常建立。
        Task { [weak self] in
            guard let self else { return }
            await self.ensureForeignSessionsIndexSubscriptions()
        }
        let list = sortedConversations()
        // 诊断：仅在显式开启 diag.wf.mode 时落盘会话清单，避免生产环境把私密标题写进 UserDefaults
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            let dump = list.prefix(12).map { "\($0.id)=\($0.title.prefix(16))" }
                .joined(separator: " | ")
            UserDefaults.standard.set("total=\(list.count) · " + dump, forKey: "diag.sessions")
        }
        return list
    }

    /// tasks-index membership（pin/archive 组织态权威源）逐 scope **并发**拉取
    /// 【实证·上游仓 taskListMembershipSets.ts：`e.scopes.map(...)` 并发 + 单区失败跳过】；
    /// 完成后写 pinnedTaskIds/archivedTaskIds 供 sortedConversations join。scope 清单
    /// 与归档拉取同源（连接层采集 ∪ bootstrap 派生 ∪ 当前工作区保底）。
    ///
    /// **行注入（2026-11-26「web 已置顶 App 看不到」根修）**：membership 拉回的
    /// pinned/archived **行**此前被整批丢弃（只留 id）——跨项目会话的行在
    /// mergeGlobalTaskIndex 的 kind=timeline 里**不存在**（SQL 排除 pinned/archived，
    /// web ProjectTaskRows kind 同源），id 在而表无行 → sortedConversations 渲染不出
    /// 该会话，置顶区永久缺行。web 权威口径 taskListMembershipSets.ts:265-271：行是
    /// 侧栏左表的一部分（`task 行现在是所有侧栏列表的左表`，active+pinned+archived
    /// 三分区并集）。修法 = 行并入会话表（applyTaskIndexItems 字段级回填语义）+
    /// 留存 [retainedMembershipIndexItems]（快照/兜底整表替换后重放）。
    func refreshTaskMembership() async {
        guard let connection else { return }
        let scopes = Self.membershipScopes(
            all: allWorkspaces, bootstrap: bootstrapWorkspaces, current: workspace)
        var pinned: Set<String> = []
        var archived: Set<String> = []
        var pinnedSucceeded = 0
        var archivedSucceeded = 0
        var membershipRows: [JSONValue] = []
        // ① host-scope 专查优先（跨项目置顶/归档；与 timeline 同源口径）——逐区枚举只能覆盖
        // 桌面当前打开的 tabs，非当前项目的置顶/归档永远拿不到（与 Android 2026-11-24 同修）
        for (kind, isPinned) in [("pinned", true), ("archived", false)] {
            var builder = JSONObjectBuilder()
            builder.set("kind", kind)
            builder.set("workspaceScopes", .string("host"))
            builder.set("sortBy", "updated")
            if let result = try? await connection.call(
                "zcode-task", "listTaskList", .json(.object(builder.fields))) {
                let items = result.jsonValue?["items"]?.arrayValue
                    ?? result.jsonValue?.arrayValue ?? []
                membershipRows.append(contentsOf: items)
                let ids = items.compactMap {
                    $0.objectValue?["taskId"]?.stringValue
                        ?? $0.objectValue?["sessionId"]?.stringValue
                }
                if isPinned {
                    pinnedSucceeded += 1
                    pinned.formUnion(ids)
                } else {
                    archivedSucceeded += 1
                    archived.formUnion(ids)
                }
            }
        }
        await withTaskGroup(of: (Bool, Bool, [String], [JSONValue]).self) { group in
            for scope in scopes {
                let method = scope.pinned ? "listPinnedTasks" : "listArchivedTasks"
                group.addTask { [connection] in
                    var builder = JSONObjectBuilder()
                    builder.set("workspacePath", scope.path)
                    if let identity = scope.identity, !identity.isEmpty {
                        builder.set("workspaceIdentity", identity)
                    }
                    do {
                        let result = try await connection.call(
                            "zcode-task", method, .json(.object(builder.fields)))
                        let dict = result.jsonValue?.objectValue ?? [:]
                        let items = dict["items"]?.arrayValue ?? dict["tasks"]?.arrayValue
                            ?? result.jsonValue?.arrayValue ?? []
                        let ids = items.compactMap {
                            $0.objectValue?["taskId"]?.stringValue
                                ?? $0.objectValue?["sessionId"]?.stringValue
                        }
                        return (scope.pinned, true, ids, items)
                    } catch {
                        return (scope.pinned, false, [], []) // 单区失败跳过（web 同构）
                    }
                }
            }
            for await (isPinned, ok, ids, items) in group {
                guard ok else { continue }
                membershipRows.append(contentsOf: items)
                if isPinned {
                    pinnedSucceeded += 1
                    pinned.formUnion(ids)
                } else {
                    archivedSucceeded += 1
                    archived.formUnion(ids)
                }
            }
        }
        // M10：仅在对应集合至少有一次 RPC 成功时才覆盖，全区瞬断保留上次成功集合不清空
        if pinnedSucceeded > 0 { pinnedTaskIds = pinned }
        if archivedSucceeded > 0 { archivedTaskIds = archived }
        // 行注入 + 留存（整批替换语义：本轮重新拉全量 membership，旧行已被本轮覆盖；
        // 全空 = 本轮拉取全失败，保旧留存不倒退）
        mergeMembershipIndexRows(membershipRows)
    }

    /// membership 行注入会话表 + 留存（refreshTaskMembership 收尾；internal 供单测直调——
    /// CompletenessUnitTests.handleWorkspaceConfigFrame 先例同款）。
    func mergeMembershipIndexRows(_ rows: [JSONValue]) {
        guard !rows.isEmpty else { return }
        var seen = Set<String>()
        _ = applyTaskIndexItems(rows, seenWorkspaces: &seen)
        retainedMembershipIndexItems = rows
    }

    /// 单测面：membership id 集直设（actor 隔离内写——@MainActor 测试不能跨隔离直改属性）。
    func setPinnedTaskIdsForTest(_ ids: Set<String>) {
        pinnedTaskIds = ids
    }

    /// 单测注帧口（2026-11-26 快照尾窗对象形解析用）：绕过连接/订阅直入帧应用
    /// （Android 测试 frameSurface.emit 同位）。subId 缺省帧不过滤（帧过滤①）。
    func applyConversationFrameForTest(_ conversationID: String, frame: V4TopicFrame) {
        handleConversationFrame(conversationID, frame: frame)
    }

    /// 单测纯缓存读（messages(in:) 会触发订阅/兜底拉取副作用——单测无连接面）。
    func currentMessagesForTest(_ conversationID: String) -> [ChatMessage] {
        messages[conversationID] ?? []
    }

    /// 单测测试辅助：预置订阅集合（用于验证 touchLRU 全在订时不死循环）。
    func markSubscribedForTest(_ ids: [String]) {
        for id in ids {
            conversationSubscriptions[id] = EventSubscription(onCancel: {})
        }
    }

    /// 单测测试辅助：标记会话正等待 forceFullResync 权威快照，用于验证 M2 旁路。
    func markFullResyncPendingForTest(_ conversationID: String) {
        fullResyncSnapshotsPending.insert(conversationID)
    }

    /// 单测测试辅助：读取当前水位 seq。
    func watermarkSeqForTest(_ conversationID: String) -> Int? {
        conversationWatermarks[conversationID]?.seq
    }

    // MARK: workspace 事件推送（置顶/归档/增删任务的即时到达路径）

    /// 逐工作区 `zcode-task.onDynamicWorkspaceEvent` 订阅面（key = workspace path）。
    /// 桌面按 workspacePath 分 emitter 派发——连接区单订阅收不到其它项目的置顶变更，
    /// 逐区订阅是 web useProjectTree 的同款形态（新工作区随下次 conversations() 补订）。
    var workspaceEventSubscriptions: [String: EventSubscription] = [:]
    /// 在途工作区事件订阅（actor 重入防线：`await listen` 悬挂点前落占位）
    var workspaceEventSubscribing: Set<String> = []
    /// 最近一次事件触发的立即刷新时刻（10s 合并窗——running 会话高频
    /// task_status_changed 事件不逐条重拉，下一事件到达自然续期）。
    var workspaceEventRefreshedAt: Date?

    /// 幂等建立逐工作区事件订阅（入参 `{workspacePath, workspaceIdentity?}`——
    /// RemoteTaskStore.ensureWorkspaceEventsSubscribed 同 wire 形状；帧 handler
    /// 先于 eventListen 帧写出，ChannelClient.listen :255-271 实证 eventHandlers
    /// 先落表——§5-3）。
    func ensureWorkspaceEventSubscriptions() async {
        guard connection != nil else { return }
        for (path, identity, _) in Self.membershipScopes(
            all: allWorkspaces, bootstrap: bootstrapWorkspaces, current: workspace) {
            // 在途占位：簿记此前写在 `await listen` 之后，并发 `conversations()` 两次进入
            // 时同一路事件各挂一次（2026-12-19 替身 E2E 实证：onDynamicWorkspaceEvent
            // 监听 ×2/scope）
            guard workspaceEventSubscriptions[path] == nil,
                  !workspaceEventSubscribing.contains(path) else { continue }
            workspaceEventSubscribing.insert(path)
            defer { workspaceEventSubscribing.remove(path) }
            var builder = JSONObjectBuilder()
            builder.set("workspacePath", path)
            if let identity, !identity.isEmpty {
                builder.set("workspaceIdentity", identity)
            }
            if let handle = await connection?.listen(
                "zcode-task", "onDynamicWorkspaceEvent", .json(.object(builder.fields)),
                handler: { [weak self] payload in
                    guard let self else { return }
                    Task { await self.handleWorkspaceTaskListChanged(payload) }
                }) {
                workspaceEventSubscriptions[path] = handle
            } else {
                // 连接不在了：不落占位，下次 conversations() 重订
                workspaceEventSubscriptions.removeValue(forKey: path)
                break
            }
        }
    }

    /// `workspace_task_list_changed` 处理：10s 合并窗内**绕过 30s 节流**立即刷
    /// membership（refreshTaskMembership 现同时注入 pinned/archived 行），完成后回推
    /// 列表替换（30s 轮询降级为兜底口径）。
    func handleWorkspaceTaskListChanged(_ payload: RPCValue) async {
        guard let dict = payload.jsonValue?.objectValue,
              dict["type"]?.stringValue == "workspace_task_list_changed" else { return }
        if let last = workspaceEventRefreshedAt,
           Date().timeIntervalSince(last) < 10 { return }
        workspaceEventRefreshedAt = Date()
        // 新出现的 workspace scope 立即补订跨区 sessions-index（该区运行中会话的
        // phase 推送级到达；幂等——已订面零 RPC）
        await ensureForeignSessionsIndexSubscriptions()
        await refreshTaskMembership()
        yieldConversationsReplaced()
    }

    // MARK: 跨工作区 sessions-index 订阅（2026-11-26「两个转圈只显一个」根修）

    /// 跨区订阅簿记（key = topicKey = identity||path；Android foreignSessionsSubscriptionIds
    /// 同构）：订阅回执 subscriptionId + 丢帧自愈水位——每流独立凭据（连接区 resync
    /// 不覆盖跨区流）。
    struct ForeignSessionsIndexSubscription {
        var topic: String
        var workspacePath: String
        var workspaceIdentity: String?
        var subscriptionId: String?
        var watermarkLogEpoch: String?
        var watermarkSeq: Int = 0
    }

    /// 跨工作区 sessions-index 订阅面。上游真值【实证·上游仓】：web 侧栏逐 workspace
    /// 订阅 sessions-index（useWorkspaceSessionsIndexItems + sessionsIndexRegistry）、
    /// 转圈只认实时 phase（taskListRowActivity.ts:41-44「只采信 sessions-index 的实时
    /// phase；tasks-index 残留 status=running 不能置顶历史任务」）；task-index 行 status
    /// 只写终态（taskIndexRepo rowToMeta cli_last_outcome ∈ completed/interrupted/
    /// error，**上游无写 running 通路**）——跨项目运行中会话的 phase 只有逐区订阅能到，
    /// 这是「桌面两会话进行中 App 只有一个转圈」的根因。
    var foreignSessionsIndexSubscriptions: [String: ForeignSessionsIndexSubscription] = [:]

    /// 幂等建立逐工作区（非连接区）sessions-index 订阅。internal = 单测直调面
    /// （mergeMembershipIndexRows 先例）。
    func ensureForeignSessionsIndexSubscriptions() async {
        guard connection != nil else { return }
        let currentKey = sessionsIndexTopicKey
        // scope 三源（Android 同构）：清单源（allWorkspaces ∪ bootstrap ∪ current）
        // ∪ **会话表已回填行归属**——host-scope 回填行自带 workspacePath，桌面 tabs
        // 之外正在跑会话的项目不在 workspace-list（web 侧栏 scope 含 directory roots，
        // workspace-list 只有 tabs——行归属是该项目的移动端唯一线索）；
        // identity 反查 all/bootstrap，查不到按 path 键订阅。
        var scopes = Self.foreignSessionsIndexScopes(
            all: allWorkspaces, bootstrap: bootstrapWorkspaces, current: workspace)
        let rowPaths = Set(sessions.values.compactMap { $0.workspacePath }.filter { !$0.isEmpty })
        for path in rowPaths.sorted() where !scopes.contains(where: { $0.path == path }) {
            let identity = allWorkspaces.first { $0.path == path }?.workspaceIdentity
                ?? bootstrapWorkspaces.first { $0.path == path }?.workspaceIdentity
            scopes.append((path: path, identity: identity))
        }
        for (path, identity) in scopes {
            let topicKey = identity?.trimmingCharacters(in: .whitespaces).isEmpty == false
                ? identity!.trimmingCharacters(in: .whitespaces)
                : path
            if topicKey == currentKey { continue } // 连接区建行面由自有订阅承载（快照整行替换）
            guard foreignSessionsIndexSubscriptions[topicKey] == nil else { continue }
            let topic = "sessions-index/\(topicKey)"
            // 簿记先于**首个悬挂点**建立（actor 重入防线）：此前占位写在三段 await 之后，
            // 并发 `conversations()` 两次进入时都看到「未订」而各挂一路帧流、各订一次
            // （2026-12-19 替身 E2E 实证：每个 scope「帧流已挂」×2、订阅 ×2——桌面多
            // 工作区时订阅突发翻倍）。占位先行即互斥；失败路径撤 handler + 撤簿记，下轮
            // conversations() 幂等重试。中继快照帧可先于回执到达（§5-3 同动因），
            // 回执只补 subscriptionId。
            foreignSessionsIndexSubscriptions[topicKey] = ForeignSessionsIndexSubscription(
                topic: topic,
                workspacePath: path,
                workspaceIdentity: identity,
                subscriptionId: nil)
            // §5-3：帧 handler 先于订阅注册（M7：FIFO 队列保序进入 actor）
            await connection?.setFrameHandler(topic: topic) { [weak self] frame in
                self?.enqueueFrame(.foreignSessionsIndex(topicKey, frame))
            }
            let topicKeyForDrop = topicKey
            await connection?.setFrameDropHandler(key: "sessions/\(topicKeyForDrop)") { [weak self] in
                guard let self else { return }
                Task { await self.resyncForeignSessionsIndex(topicKeyForDrop) }
            }
            await connection?.ensureForeignSessionsIndexStream(
                workspacePath: path, workspaceIdentity: identity, topic: topic)
            var builder = JSONObjectBuilder()
            builder.set("topic", topic)
            builder.set("workspacePath", path)
            if let identity, !identity.isEmpty {
                builder.set("workspaceIdentity", identity)
            }
            builder.set("runtimePolicy", "existing-only")
            do {
                let reply = try await connection?.call(
                    "zcode-agent", "subscribeSessionsIndexV4", .json(.object(builder.fields)))
                // 回执形态 {ack:{subscriptionId,…}}（连接区订阅同款宽容）；取不到 subId =
                // 丢帧自愈链不可用——撤面重试，不当成功记账（§5-7 同判）
                let ack = reply?.jsonValue?["ack"]?.objectValue ?? reply?.jsonValue?.objectValue
                guard let subscriptionId = ack?["subscriptionId"]?.stringValue
                    ?? reply?.jsonValue?["subscriptionId"]?.stringValue else {
                    await connection?.removeFrameHandler(topic: topic)
                    foreignSessionsIndexSubscriptions.removeValue(forKey: topicKey)
                    await connection?.log(.info, "跨区 sessions-index 订阅回执缺 subscriptionId · \(topicKey)")
                    continue
                }
                foreignSessionsIndexSubscriptions[topicKey]?.subscriptionId = subscriptionId
                await connection?.log(.ok, "subscribeSessionsIndexV4 · 跨区 \(topicKey)")
            } catch {
                // 增强通道失败不劫持列表失败态（listLoadFailure 不写）——跨区行退回
                // task-index 回填口径；下轮 conversations() 幂等重试
                await connection?.removeFrameHandler(topic: topic)
                foreignSessionsIndexSubscriptions.removeValue(forKey: topicKey)
                await connection?.log(.info, "跨区 sessions-index 订阅失败 · \(topicKey) · \(Self.loadFailureText(verb: "订阅", error: error))")
            }
        }
    }

    /// 跨区流帧应用：subscriptionId/水位校验 + 快照/增量进会话表（字段级刷新，不建行）+ 列表替换。
    func handleForeignSessionsIndexFrame(_ topicKey: String, _ frame: V4TopicFrame) {
        guard var sub = foreignSessionsIndexSubscriptions[topicKey] else { return }
        if let knownSubId = sub.subscriptionId,
           !frame.subscriptionId.isEmpty, frame.subscriptionId != knownSubId {
            return
        }
        if frame.snapshot == nil, sub.watermarkLogEpoch != nil {
            if frame.toSeq <= sub.watermarkSeq { return }
            if frame.fromSeq != sub.watermarkSeq && frame.fromSeq != 0 {
                Task { await self.resyncForeignSessionsIndex(topicKey) }
                return
            }
        }
        let previousEpoch = sub.watermarkLogEpoch
        let nextEpoch = frame.snapshot?.objectValue?["logEpoch"]?.stringValue ?? previousEpoch
        if let nextEpoch, let previousEpoch, nextEpoch == previousEpoch {
            sub.watermarkSeq = max(frame.toSeq, sub.watermarkSeq)
        } else {
            sub.watermarkSeq = frame.toSeq
        }
        sub.watermarkLogEpoch = nextEpoch
        foreignSessionsIndexSubscriptions[topicKey] = sub
        if let snapshot = frame.snapshot {
            let isInitial = !seededForeignNotificationTopics.contains(topicKey)
            seededForeignNotificationTopics.insert(topicKey)
            applyForeignSessionsSnapshot(snapshot, isInitialSnapshot: isInitial)
        }
        for delta in frame.deltas {
            applyForeignSessionsDelta(delta)
        }
        yieldConversationsReplaced()
    }

    /// 跨区流丢帧自愈：resyncSessionsIndexV4 按**该流自己的** subscriptionId + 水位。
    func resyncForeignSessionsIndex(_ topicKey: String) async {
        guard let sub = foreignSessionsIndexSubscriptions[topicKey],
              let subscriptionId = sub.subscriptionId,
              let connection else { return }
        var builder = JSONObjectBuilder()
        builder.set("subscriptionId", subscriptionId)
        if let logEpoch = sub.watermarkLogEpoch {
            builder.set("base", .object(["logEpoch": .string(logEpoch), "seq": .int(sub.watermarkSeq)]))
        } else {
            builder.set("base", JSONValue.null)
        }
        builder.set("runtimePolicy", "existing-only")
        _ = try? await connection.call(
            "zcode-agent", "resyncSessionsIndexV4", .json(.object(builder.fields)))
    }

    /// 跨区订阅 scope 枚举（去重；与 membershipScopes 同路径源，只取 (path, identity?)）。
    /// internal = 单测直调面（mergeMembershipIndexRows 先例）。
    nonisolated static func foreignSessionsIndexScopes(
        all: [ServerWorkspaceInfo], bootstrap: [ServerWorkspaceInfo],
        current: ServerWorkspaceInfo) -> [(path: String, identity: String?)] {
        var seen: Set<String> = []
        var out: [(path: String, identity: String?)] = []
        for (path, identity, _) in membershipScopes(all: all, bootstrap: bootstrap, current: current)
        where seen.insert(path).inserted {
            out.append((path, identity))
        }
        return out
    }

    /// 外区实时活性 overlay（sessionId → 最近一次外区帧解析行）：快照/兜底整表替换
    /// 只重建连接区行 + task-index 留存行，外区行的实时 phase/hasBackgroundWork/
    /// 待交互投影不在任何留存源里——不重放则转圈随下一次连接区快照集体闪断
    /// （订阅还在、帧不重发，只能本地重放）。
    var foreignSessionsOverlay: [String: SessionSummary] = [:]

    /// 最近一次连接区快照/兜底读覆盖的 sessionId 集：外区 overlay 重放跳过这些 id——
    /// 连接区行的 phase 权威在连接区快照（整行替换），外区帧对同 id 只可能是历史幽灵
    /// 行（乙-6 上游 seedTaskMetaIfMissing 旧伤），不得反盖实时值。
    var lastCurrentScopeSnapshotIds: Set<String> = []

    /// 跨区 sessions-index 快照 → 既有行字段级刷新。web 真值【实证·上游仓】：
    /// applyProjectTaskActivities（project-sidebar/view.ts:35-41）只对 tasks-index
    /// 持久行（左表）map 附着 activity——sessions-index 行**不建列表行**。
    func applyForeignSessionsSnapshot(_ snapshot: JSONValue, isInitialSnapshot: Bool = true) {
        guard case .object(let dict) = snapshot else { return }
        var notificationRows: [SessionNotificationRowSnapshot] = []
        for item in dict["sessions"]?.arrayValue ?? [] {
            if let updated = applyForeignSessionsRow(item) {
                notificationRows.append(makeNotificationRowSnapshot(for: updated, fallbackTitle: updated.title))
            }
        }
        if !notificationRows.isEmpty {
            let events = notificationTracker.ingest(notificationRows, isInitialSnapshot: isInitialSnapshot)
            dispatchSessionNotificationEvents(events)
        }
    }

    /// 跨区 sessions-index 单条增量：`session.upserted` 刷新既有行；`session.removed`
    /// 只撤实时活性（overlay 撤除 + phase 回终态默认），**不删行**（web session.removed
    /// 只移除实时 detail，持久行删除归 task-index tombstone——mapSessionSummaryToTaskMeta
    /// .ts:5-6 注释口径）。
    func applyForeignSessionsDelta(_ delta: JSONValue) {
        guard case .object(let dict) = delta else { return }
        switch dict["op"]?.stringValue {
        case "session.upserted":
            if let sessionJSON = dict["session"],
               let updated = applyForeignSessionsRow(sessionJSON) {
                let events = notificationTracker.ingest(
                    [makeNotificationRowSnapshot(for: updated, fallbackTitle: updated.title)],
                    isInitialSnapshot: false)
                dispatchSessionNotificationEvents(events)
            }
        case "session.removed":
            if let sessionId = dict["sessionId"]?.stringValue {
                foreignSessionsOverlay.removeValue(forKey: sessionId)
                notificationTracker.removeSession(sessionId)
                if sessions[sessionId] != nil {
                    sessions[sessionId]?.phase = "completedSuccess"
                    sessions[sessionId]?.phaseExplicit = false
                    sessions[sessionId]?.hasBackgroundWork = false
                }
            }
        default:
            break
        }
    }

    /// 快照/兜底整表替换后重放外区实时活性（只刷既有行；行尚未回填则等下轮）。
    /// 连接区快照覆盖的 id 跳过（幽灵行防线，不反盖连接区权威 phase）。
    func replayForeignSessionsOverlay() {
        let snapshotIds = lastCurrentScopeSnapshotIds
        for (sessionId, summary) in foreignSessionsOverlay where !snapshotIds.contains(sessionId) {
            _ = applyForeignSessionsSummaryRow(summary)
        }
    }

    /// 外区行字段级刷新（web 左表纪律：只动既有行，不建行）。刷新字段 =
    /// sessions-index 实时权威面：phase/phaseExplicit（转圈真值源）、lastActivityAt
    /// （新者赢——web mergeTaskListMembershipFields updatedAt = activity.lastActivityAt
    /// 同构）、hasBackgroundWork（排序运行层第二源）、待交互投影块（upserted=全量对象，
    /// 缺席即无挂起——整块替换）、preview（非空回填）。**不动** title/workspacePath/
    /// taskStatus（归属与持久态权威在 task-index 侧）。
    @discardableResult
    func applyForeignSessionsRow(_ item: JSONValue) -> SessionSummary? {
        guard let summary = SessionSummary.parse(item) else { return nil }
        if applyForeignSessionsSummaryRow(summary) {
            foreignSessionsOverlay[summary.sessionId] = summary
            return sessions[summary.sessionId]
        }
        return nil
    }

    func applyForeignSessionsSummaryRow(_ summary: SessionSummary) -> Bool {
        guard sessions[summary.sessionId] != nil else { return false }
        // 幽灵行防线：连接区快照覆盖的 id 权威在连接区流（整行替换）；外区帧对同
        // id 只能是乙-6 历史幽灵行，帧时即跳过（不反盖实时 phase/活性）
        guard !lastCurrentScopeSnapshotIds.contains(summary.sessionId) else { return false }
        var updated = sessions[summary.sessionId]!
        updated.phase = summary.phase
        updated.phaseExplicit = true
        updated.hasBackgroundWork = summary.hasBackgroundWork
        updated.pendingPermissionCount = summary.pendingPermissionCount
        updated.pendingUserInputCount = summary.pendingUserInputCount
        updated.pendingInteractionId = summary.pendingInteractionId
        updated.pendingInteractionKind = summary.pendingInteractionKind
        updated.pendingInteractionToolName = summary.pendingInteractionToolName
        updated.pendingInteractionDeadline = summary.pendingInteractionDeadline
        updated.pendingInteractionVisibleAt = summary.pendingInteractionVisibleAt
        updated.pendingInteractionSnoozedAt = summary.pendingInteractionSnoozedAt
        if let incomingAt = summary.lastActivityAt,
           updated.lastActivityAt == nil || incomingAt > updated.lastActivityAt! {
            updated.lastActivityAt = incomingAt
        }
        if let preview = summary.lastAssistantPreview,
           !preview.isEmpty, preview != updated.lastAssistantPreview {
            updated.lastAssistantPreview = preview
        }
        sessions[summary.sessionId] = updated
        return true
    }

    /// membership/归档拉取的 scope 清单（去重；pin 与 archive 各半——web 两集合同 scope 面）
    nonisolated static func membershipScopes(
        all: [ServerWorkspaceInfo], bootstrap: [ServerWorkspaceInfo],
        current: ServerWorkspaceInfo) -> [(path: String, identity: String?, pinned: Bool)] {
        var paths: [String] = []
        var seen: Set<String> = []
        for ws in all where !seen.contains(ws.path) {
            seen.insert(ws.path); paths.append(ws.path)
        }
        for ws in bootstrap where !seen.contains(ws.path) {
            seen.insert(ws.path); paths.append(ws.path)
        }
        if !seen.contains(current.path) { paths.append(current.path) }
        // 每个路径两问：listPinnedTasks + listArchivedTasks（pin 在前）
        return paths.flatMap { path -> [(path: String, identity: String?, pinned: Bool)] in
            var identity = all.first { $0.path == path }?.workspaceIdentity
                ?? bootstrap.first { $0.path == path }?.workspaceIdentity
            if identity == nil, path == current.path {
                identity = current.workspaceIdentity
            }
            return [
                (path, identity, true),
                (path, identity, false),
            ]
        }
    }

    /// 纯内存会话摘要（P0 缓存先行）：合并表即时投影，零 RPC——ChatView 首屏
    /// 标题用；跨区聚合与实时订阅仍由 conversations()/后台链负责
    func cachedConversation(_ conversationID: String) -> Conversation? {
        sortedConversations().first { $0.id == conversationID }
    }

    /// P-04：当前内存中是否确有非空会话缓存可浏览（供断线/重连闸门判定是否渲染「查看离线缓存」按钮）
    func hasNonEmptyCachedConversations() -> Bool {
        !sortedConversations().isEmpty
    }

    private func makeNotificationRowSnapshot(
        for summary: SessionSummary,
        fallbackTitle: String? = nil
    ) -> SessionNotificationRowSnapshot {
        let overrideTitle = localTitleOverrides[summary.sessionId]
        let trimmedSummaryTitle = summary.title.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedTitle = overrideTitle
            ?? (trimmedSummaryTitle.isEmpty ? (fallbackTitle ?? "") : summary.title)
        let pending = summary.pendingPermissionCount + summary.pendingUserInputCount
        let detail = pending > 0
            ? (summary.pendingInteractionToolName ?? summary.lastAssistantPreview)
            : summary.lastAssistantPreview
        return SessionNotificationRowSnapshot(
            sessionID: summary.sessionId,
            title: resolvedTitle,
            phase: summary.phase,
            pendingApprovalCount: pending,
            pendingInteractionID: summary.pendingInteractionId,
            detailSummary: detail
        )
    }

    private func dispatchSessionNotificationEvents(_ events: [SessionNotificationEvent]) {
        guard !events.isEmpty else { return }
        Task { @MainActor in
            for event in events {
                NotificationService.shared.handleTaskStatusChange(
                    taskID: event.sessionID,
                    taskTitle: event.title,
                    status: event.status,
                    changeSummary: event.summary,
                    requestID: event.requestID
                )
            }
        }
    }

    /// 会话列表级失败文本（M1 读面如实呈现：nil = 正常；非 nil = UI 出错误页/横幅）
    func conversationsLoadFailure() -> String? {
        listLoadFailure
    }

    /// bootstrap.tasks 直接入会话表（行形状与 listTaskList items 同源：taskId/title/
    /// workspacePath/lastActivityAt——web Nxe 去重逻辑同款字段）。跨工作区无需 scope
    /// RPC；只补缺（sessions-index/listTaskList 行优先，不覆盖既有）。
    func mergeBootstrapTaskIndex() {
        guard let items = bootstrapTasksJSON?.arrayValue, !items.isEmpty else { return }
        var merged = 0
        var wsSeen = Set<String>()
        for item in items {
            guard var d = item.objectValue else { continue }
            if d["sessionId"] == nil, let taskId = d["taskId"]?.stringValue {
                d["sessionId"] = .string(taskId)
            }
            if let ws = d["workspacePath"]?.stringValue { wsSeen.insert(ws) }
            guard let summary = SessionSummary.parse(.object(d)) else { continue }
            if sessions[summary.sessionId] == nil {
                sessions[summary.sessionId] = summary
                merged += 1
            } else {
                if sessions[summary.sessionId]?.workspacePath == nil, let ws = summary.workspacePath {
                    sessions[summary.sessionId]?.workspacePath = ws
                }
                // task-index 是 status 字段的权威源（行携带即回填——运行/失败态跨刷新保留）
                if let status = summary.taskStatus {
                    sessions[summary.sessionId]?.taskStatus = status
                }
            }
        }
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            UserDefaults.standard.set(
                "rows=\(items.count) merged=\(merged) totalSessions=\(sessions.count) distinctWs=\(wsSeen.count)",
                forKey: "diag.tasks.bootstrap")
            UserDefaults.standard.synchronize()
        }
    }

    /// 多 workspace 合并（v1.5 取证：桌面桥对配对客户端回 workspace-list-response，
    /// 全部工作区清单经 ConnectSummary → ServerRemoteInfo.workspaces 到达装配层——
    /// 此前只取 activeWorkspaceKey，清单一直在路上而被丢弃）。对清单内每个工作区
    /// 逐个 listTaskList 聚合（workspace-list 页同源口径；无清单时回退单 workspace 基线）。
    /// 行的 workspacePath 为归属权威（分组用它）。失败逐区静默（其余区不劣化）。
    /// AppSession 装配后回写（连接期 ChannelClient 采集）。
    /// actor 隔离回写口（AppSession 装配时调用）
    func setAllWorkspaces(_ list: [ServerWorkspaceInfo]) {
        self.allWorkspaces = list
    }

    /// P1 重连缓存迁移：可跨 actor 传递的缓存快照（值类型均已跨 actor 返回过）
    struct ExportedCaches: Sendable {
        var sessions: [String: SessionSummary]
        var rows: [String: [Int: RowRecord]]
        var messages: [String: [ChatMessage]]
        var snapshotState: [String: JSONValue]
        var allWorkspaces: [ServerWorkspaceInfo]
        var bootstrapTasksJSON: JSONValue?
    }

    /// 导出缓存（旧 store 实例上调用）：重连同工作区重建 Store 时行/消息投影与
    /// 会话合并表不丢——重连后首开命中缓存即渲染，不等订阅与全量拉取。
    /// M6：故意不导出 conversationStateRevisions（无对应 logEpoch 水位时迁移旧 revision
    /// 会令 ensureStateRevision 误判已就绪并触发本地 CAS 拒发）。
    func exportCaches() -> ExportedCaches {
        ExportedCaches(
            sessions: sessions, rows: rows, messages: messages,
            snapshotState: snapshotState,
            allWorkspaces: allWorkspaces,
            bootstrapTasksJSON: bootstrapTasksJSON)
    }

    /// 采纳缓存（新 store 实例上调用，M6 仅补缺不覆新）：
    /// - 订阅簿记与 conversationStateRevisions 均不迁移（新连接需重订阅拿新水位与 revision）；
    /// - 所有已采纳行缓存会话记入 fullResyncSnapshotsPending，保证重连后首帧权威快照整表替换
    ///   旧行（不残留断连期间已被删除/rewind 的幽灵行）。
    func adoptCaches(_ caches: ExportedCaches) {
        for (id, summary) in caches.sessions where sessions[id] == nil {
            sessions[id] = summary
        }
        for (id, table) in caches.rows where rows[id] == nil {
            rows[id] = table
            if !table.isEmpty {
                fullResyncSnapshotsPending.insert(id)
            }
        }
        for (id, list) in caches.messages where messages[id] == nil {
            messages[id] = list
        }
        for (id, state) in caches.snapshotState where snapshotState[id] == nil {
            snapshotState[id] = state
        }
        if allWorkspaces.isEmpty {
            allWorkspaces = caches.allWorkspaces
        }
        if bootstrapTasksJSON == nil {
            bootstrapTasksJSON = caches.bootstrapTasksJSON
        }
    }

    var allWorkspaces: [ServerWorkspaceInfo] = [] {
        didSet {
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
                UserDefaults.standard.set(
                    "all=\(allWorkspaces.count) [\(allWorkspaces.map(\.path).joined(separator: ", "))]",
                    forKey: "diag.ws.list")
                UserDefaults.standard.synchronize()
            }
        }
    }

    func mergeGlobalTaskIndex() async {
        guard let connection else { return }
        // P0 节流（会话打开提速）：ChatView 首屏与列表刷新都触发本聚合（每区一次
        // listTaskList，26 区串行秒级）。30s 内不重打——新会话仍由 bootstrap 与
        // sessions-index 订阅实时补充，聚合只补归属/排序类字段
        if let mergedAt = globalIndexMergedAt,
           Date().timeIntervalSince(mergedAt) < 30 { return }
        globalIndexMergedAt = Date()
        let connected = workspace.path
        // 聚合范围：全工作区清单（去重保序，active 在前）；空则退化为连接 workspace
        var scopePaths: [String] = []
        var scopeIdentities: [String: String?] = [:]
        for ws in allWorkspaces where !scopePaths.contains(ws.path) {
            scopePaths.append(ws.path)
            scopeIdentities[ws.path] = ws.workspaceIdentity
        }
        if scopePaths.isEmpty {
            scopePaths = [connected]
            scopeIdentities[connected] = workspace.workspaceIdentity
        } else if !scopePaths.contains(connected) {
            // 连接 workspace 保底（清单缺失该区时索引仍可能有会话）
            scopePaths.append(connected)
            scopeIdentities[connected] = workspace.workspaceIdentity
        }

        var totalMerged = 0
        var totalBackfilled = 0
        var allWorkspacesSeen = Set<String>()
        // ① host-scope 单调用优先（2026-11-25 用户报「会话项目不全」根修）：
        // 此前只按 `allWorkspaces` 逐区枚举，而 workspace-list-request 只回桌面**当前打开
        // 的 tabs**（上游 rootPlatformWorkspaceSync.ts:75-95）——桌面没开着的项目整块缺席，
        // 真机表现为列表只有一个项目分区。host-scope 由存储 owner 决定全部范围
        // （zcodeTaskListTypes.ts:15；web useGlobalTaskList 同源），一次调用拿全量且每行
        // 自带 workspacePath（分组键）。老桌面（≤3.16）不认该形态 → 抛错回落逐区。
        var hostScopedItems: [JSONValue]? = nil
        do {
            var hostBuilder = JSONObjectBuilder()
            hostBuilder.set("kind", "timeline")
            hostBuilder.set("workspaceScopes", .string("host"))
            hostBuilder.set("sortBy", "updated")
            let result = try await connection.call(
                "zcode-task", "listTaskList", .json(.object(hostBuilder.fields)))
            let items = result.jsonValue?["items"]?.arrayValue
                ?? result.jsonValue?.arrayValue ?? []
            if !items.isEmpty { hostScopedItems = items }
        } catch {
            hostScopedItems = nil // 老桌面无 host 语义 → 逐区回退
        }
        let sources: [String?] = hostScopedItems != nil ? [nil] : scopePaths.map { Optional($0) }
        // 本轮聚合行留存（快照/listSessions 兜底整表替换后重放——见 retainedTaskIndexItems）
        var batchItems: [JSONValue] = []
        for sourcePath in sources {
            let items: [JSONValue]
            if let hostItems = hostScopedItems, sourcePath == nil {
                items = hostItems
            } else {
                let path = sourcePath ?? connected
                var builder = JSONObjectBuilder()
                builder.set("kind", "timeline")
                var scope: [String: JSONValue] = ["workspacePath": .string(path)]
                if let identity = scopeIdentities[path] ?? nil, !identity.isEmpty {
                    scope["workspaceIdentity"] = .string(identity)
                }
                builder.set("workspaceScopes", .array([.object(scope)]))
                do {
                    let result = try await connection.call(
                        "zcode-task", "listTaskList", .json(.object(builder.fields)))
                    items = result.jsonValue?["items"]?.arrayValue
                        ?? result.jsonValue?.arrayValue ?? []
                } catch {
                    continue
                }
            }
            batchItems += items
        }
        if !batchItems.isEmpty { retainedTaskIndexItems = batchItems }
        let (merged, backfilled) = applyTaskIndexItems(batchItems, seenWorkspaces: &allWorkspacesSeen)
        totalMerged += merged
        totalBackfilled += backfilled
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            UserDefaults.standard.set(
                "scopes=\(scopePaths.count) merged=\(totalMerged) backfilled=\(totalBackfilled) totalSessions=\(sessions.count) workspaces=\(allWorkspacesSeen.sorted().joined(separator: ","))",
                forKey: "diag.tasks.merge")
            UserDefaults.standard.synchronize()
        }
    }

    /// task-index 行并入会话表（parse + 字段级回填；mergeGlobalTaskIndex 与快照/兜底
    /// 重放共用——重放语义与 Android mergeTaskIndexRows 相同：新行种入、既有行只回填
    /// 服务端权威字段，绝不整行替换）。
    func applyTaskIndexItems(
        _ items: [JSONValue], seenWorkspaces: inout Set<String>) -> (merged: Int, backfilled: Int) {
        var parsed: [(String, SessionSummary)] = []
        for item in items {
            guard var d = item.objectValue else { continue }
            // 任务行主键是 taskId；统一成 sessions-index 的 sessionId 口径
            if d["sessionId"] == nil, let taskId = d["taskId"]?.stringValue {
                d["sessionId"] = .string(taskId)
            }
            if let ws = d["workspacePath"]?.stringValue {
                seenWorkspaces.insert(ws)
            }
            guard let summary = SessionSummary.parse(.object(d)) else { continue }
            parsed.append((summary.sessionId, summary))
        }
        var merged = 0
        var backfilled = 0
        for (sessionId, summary) in parsed {
            if sessions[sessionId] == nil {
                sessions[sessionId] = summary
                merged += 1
            } else {
                // 已有行字段级回填（2026-10-08 报障「新建会话列表恒显占位标题
                // 新会话」）：本地种行（createConversation 占位标题）之后，桌面
                // 自动命名只随 task-index 与连接 workspace 的 sessions-index
                // 通道到达——非连接区行此处是唯一刷新点。只回填服务端权威的
                // 三个字段，不整行替换（task-index 行无 preview/workflowActivity
                // 等富字段，整行替换会剥掉 sessions-index 已到达的投影）。
                // 标题让位本地改名 override（显示层 sortedConversations 同让位）；
                // 活跃时间仅缺值时补（sessions-index 实时值不回退 task-index，
                // 防排序抖动）
                var existing = sessions[sessionId]!
                if localTitleOverrides[sessionId] == nil,
                   !summary.title.isEmpty, summary.title != existing.title {
                    existing.title = summary.title
                    backfilled += 1
                }
                if let ws = summary.workspacePath, existing.workspacePath != ws {
                    existing.workspacePath = ws
                }
                // task-index 是 status 权威源：行携带即覆盖（含 running→completed
                // 收口推进；缺席不动——不剥掉既有值）
                if let status = summary.taskStatus {
                    existing.taskStatus = status
                }
                // G40：cron/off-peak 标记回填（缺席不动——防剥既有值）
                if summary.isCron {
                    existing.isCron = true
                }
                if summary.isOffPeak {
                    existing.isOffPeak = true
                }
                // G40 残面：worktree/远端标签回填（缺席不动）
                if let ws = summary.worktreeRoot, !ws.isEmpty {
                    existing.worktreeRoot = ws
                }
                if let name = summary.serverDisplayName, !name.isEmpty {
                    existing.serverDisplayName = name
                }
                if existing.lastActivityAt == nil {
                    existing.lastActivityAt = summary.lastActivityAt
                }
                sessions[sessionId] = existing
            }
        }
        return (merged, backfilled)
    }

    /// `nonisolated` 是数据竞争防线（2026-12-20 走查 dk 轮启动即崩根因）：
    /// `ConversationStore.observeConversations()` 是**同步**协议要求，actor 以
    /// `@preconcurrency` 实现时该 witness 不经 actor 执行器、直接在调用方线程跑——
    /// 调用方全是 MainActor 视图，等于在主线程改 actor 状态 `continuations`；与此同时
    /// actor 执行器上的 `yieldConversationsReplaced()` 正在迭代 `continuations.values`
    /// （`doesNotRecognizeSelector` on `__CocoaDictionary.Iterator`，IPS 实证）。构建闭包
    /// 内只做与隔离无关的事，登记与首帧快照一律经 Task 跳回 actor（AsyncStream 缓冲，
    /// 消费方开始迭代时首帧不丢）。同型四处：本方法 / observeModelSelection /
    /// RemoteTaskStore.observeTasks / RemoteFileStore.observeFileTreeChanges。
    nonisolated func observeConversations() -> AsyncStream<ConversationEvent> {
        AsyncStream { continuation in
            let key = UUID()
            continuation.onTermination = { _ in
                Task { await self.removeContinuation(key) }
            }
            Task { await self.registerContinuation(key, continuation: continuation) }
        }
    }

    func registerContinuation(
        _ key: UUID, continuation: AsyncStream<ConversationEvent>.Continuation
    ) {
        continuations[key] = continuation
        continuation.yield(.conversationsReplaced(sortedConversations()))
    }

    func removeContinuation(_ key: UUID) {
        continuations.removeValue(forKey: key)
    }

    func sortedConversations() -> [Conversation] {
        sessions.values
            .map { summary in
                var conversation = Conversation(
                    id: summary.sessionId,
                    title: localTitleOverrides[summary.sessionId] ?? summary.title,
                    summary: summary.lastAssistantPreview ?? String(localized: "暂无输出"),
                    // 要求 4 修复：分组键用每个会话自带的工作区字段（sessions-index 行携带），
                    // 不再以当前连接的 workspace.path 兜底——兜底曾使全部会话挤进同一项目组
                    // （真机实测：多项目只显示 mtt_mobile 一组）。无法判定归属 → 空串 → 「其它」组
                    directory: summary.workspacePath ?? "",
                    updatedAt: summary.lastActivityAt ?? Date.distantPast)
                // 运行态双源合成（2026-10-09 用户报障「进行中的列表没有转圈」根因：
                // 跨工作区行只来自 task-index，其行携带 status=running 而无 phase——
                // 只认 phase 时全库运行行恒不转）。上游口径 buildTaskListResultFromSessions
                // .ts:68 `status: sessionTask.status ?? taskIndexTask.status`、侧栏转圈
                // taskListRowActivity.ts:43 phase running/prewarming——两源 OR 合成；
                // 实携终态 phase 的行以 sessions-index 实时值为准（task-index 迟到的
                // running 不压过实时收口），phase 缺席行才采纳 taskStatus
                let phaseActive = summary.phase == "running" || summary.phase == "prewarming"
                let phaseTerminal = summary.phaseExplicit
                    && ["completedSuccess", "completedInterrupted", "error", "draft"]
                        .contains(summary.phase)
                conversation.isRunning = phaseActive
                    || (summary.taskStatus == "running" && !phaseTerminal)
                // 失败任务（桌面侧栏失败任务带「清理」；phase 词表 completedError 族宽容）
                conversation.isFailed = summary.phase.lowercased().contains("error")
                    || summary.phase.lowercased().contains("failed")
                    || summary.taskStatus == "error"
                conversation.hasBackgroundWork = summary.hasBackgroundWork
                conversation.goalStatus = summary.goalStatus
                conversation.titleSource = summary.titleSource
                conversation.lastOutcome = summary.lastOutcome
                // G-007 通路 A：行迷你轨道数据（无 run 时 nil，行不渲染占位）
                conversation.workflowActivity = Self.parseWorkflowActivity(summary.workflowActivity)
                // 来源过滤（G-006）数据口径：连接态会话均来自当前桌面端（局域网/云中继
                // 均属"我的 Mac"）；云端沙盒执行端尚无会话数据源（档位在无 cloud 数据时置灰）
                conversation.source = "mac"
                // 组织态三源 join【实证·上游仓 taskListMembershipSets】：本地 override（操作
                // 即时反馈）→ tasks-index membership（listPinnedTasks/listArchivedTasks 拉取，
                // sessions-index 行不含 pinned/archived 字段——schema 冻结）→ 行字段（宽容
                // 兼容未来服务端投影，缺席不碍事）
                conversation.isPinned = localPinnedOverrides[summary.sessionId]
                    ?? (pinnedTaskIds.contains(summary.sessionId) ? true : nil)
                    ?? summary.pinned ?? false
                conversation.isArchived = localArchivedOverrides[summary.sessionId]
                    ?? (archivedTaskIds.contains(summary.sessionId) ? true : nil)
                    ?? summary.archived ?? false
                let pending = summary.pendingPermissionCount + summary.pendingUserInputCount
                // 服务端挂起审批数（行「等待确认」绿标数据源；桌面侧栏同口径）
                conversation.pendingApprovalCount = pending
                // G33 行内待批徽标数据（轻量投影逐字段透传）
                conversation.pendingInteractionId = summary.pendingInteractionId
                conversation.pendingInteractionKind = summary.pendingInteractionKind
                conversation.pendingInteractionToolName = summary.pendingInteractionToolName
                conversation.pendingInteractionDeadline = summary.pendingInteractionDeadline
                conversation.pendingInteractionVisibleAt = summary.pendingInteractionVisibleAt
                conversation.pendingInteractionSnoozedAt = summary.pendingInteractionSnoozedAt
                // G40 行身份透传（task-index merge 回填后经 SessionSummary 到行）
                conversation.isCronTask = summary.isCron
                conversation.isOffPeakTask = summary.isOffPeak
                conversation.worktreeRoot = summary.worktreeRoot ?? conversation.worktreeRoot
                conversation.serverDisplayName = summary.serverDisplayName
                    ?? conversation.serverDisplayName
                // 未读 = 待交互数；「标记未读」本地置位（服务端无未读投影时仍可呈现）
                conversation.unreadCount = localUnreadFlags[summary.sessionId] == true
                    ? max(pending, 1) : pending
                if summary.pendingPermissionCount > 0 {
                    conversation.taskProgress = nil
                    conversation.todoSummary = String(localized: "\(summary.pendingPermissionCount) 项待审批")
                }
                return conversation
            }
            .filter { !$0.isArchived }
            .sorted { lhs, rhs in
                if lhs.isPinned != rhs.isPinned { return lhs.isPinned }
                // 置顶区内运行优先（web ProjectTaskRows kind=pinned → compareProjectTaskRows
                // → compareZCodeTaskListItems：运行层恒在非运行之上；Android
                // conversationRowOrder 同构——此前只按 updatedAt，运行中的置顶会话不居首）
                if lhs.isPinned {
                    let lhsActive = lhs.isRunning || lhs.hasBackgroundWork
                    let rhsActive = rhs.isRunning || rhs.hasBackgroundWork
                    if lhsActive != rhsActive { return lhsActive }
                }
                return lhs.updatedAt > rhs.updatedAt
            }
    }

    func yieldConversationsReplaced() {
        let event = ConversationEvent.conversationsReplaced(sortedConversations())
        for continuation in continuations.values {
            continuation.yield(event)
        }
    }

    // MARK: sessions-index 订阅

    /// sessions-index 帧 topic 键（2026-10-08 回归审核轮 §11.2）：服务端按
    /// resolveWorkspaceKey = identity || path 派发（zcodeAgentService.ts:5519-5521、
    /// sessionsIndexTopic(target.workspaceIdentity?.trim() || target.workspacePath)
    /// ——agentSessionsIndexTransport.ts:70-82）——identity 型工作区（remote/SSH/
    /// WSL）帧 topic 是 identity 而非 path，此前恒用 path 注册 handler，
    /// 该类工作区快照/增量全部静默丢弃（列表退化为 30s 聚合）。
    var sessionsIndexTopicKey: String {
        if let identity = workspace.workspaceIdentity, !identity.isEmpty {
            return identity
        }
        return workspace.path
    }

    func ensureSessionsIndexSubscribed() async {
        // actor 重入防线（2026-12-19 根修「待批收件箱恒空 / 会话列表只剩回填行」）：
        // `conversations()` 是会话列表、待批收件箱等多个挂载面的并发入口——两次调用
        // 在下方 `await connection.call` 悬挂点交错时，双方都看到
        // `sessionsIndexSubscription == nil` 而各订一次：后到者覆写簿记，先到者的
        // EventSubscription 被释放 → deinit → disposeSessionsIndex()，把共享 topic 的
        // 帧 handler 摘掉并发退订，随后到达的快照/增量帧全部静默丢弃。替身 E2E 实证：
        // 订阅→订阅→退订 6ms 内发生，首帧快照 267ms 后到达即丢，列表只剩 task-index/
        // membership 回填行。并发调用方等在途订阅落定后返回：不重复订阅，也不在快照
        // 落地前空手而归。
        if let ongoing = sessionsIndexSubscribeTask {
            await ongoing.value
            return
        }
        guard sessionsIndexSubscription == nil, let connection else { return }
        let task = Task { await self.subscribeSessionsIndexOnce(connection: connection) }
        sessionsIndexSubscribeTask = task
        await task.value
        sessionsIndexSubscribeTask = nil
    }

    /// sessions-index 订阅单飞实体（仅经 ensureSessionsIndexSubscribed 进入）
    private func subscribeSessionsIndexOnce(connection: ZCodeServerConnection) async {
        let topic = "sessions-index/\(sessionsIndexTopicKey)"
        do {
            // 服务端签名要求 topic + workspacePath（zcodeAgentPluginParams.ts:8-11）；
            // runtimePolicy=existing-only（被动订阅禁拉起 Agent——zcodeAgentService.ts:5494-5497
            // 注释口径，此前缺省落入 start-if-needed，打开列表即可能为该区拉起 CLI）
            let arg = RPCValue.jsonObject { builder in
                builder.set("topic", topic)
                builder.set("workspacePath", workspace.path)
                if let identity = workspace.workspaceIdentity, !identity.isEmpty {
                    builder.set("workspaceIdentity", identity)
                }
                builder.set("runtimePolicy", "existing-only")
            }
            // handler 先于订阅注册（M7：FIFO 队列保序进入 actor）
            await connection.setFrameHandler(topic: topic) { [weak self] frame in
                self?.enqueueFrame(.sessionsIndex(frame))
            }
            await connection.setFrameDropHandler(key: "sessions") { [weak self] in
                guard let self else { return }
                Task { await self.resyncSessionsIndex() }
            }
            let reply = try await connection.call("zcode-agent", "subscribeSessionsIndexV4", arg)
            // 回执形态：{ack:{subscriptionId,mode,logEpoch}}（中继桥实测）；顶层兼容局域网。
            // 取不到 subId = 丢帧自愈（resyncSessionsIndex）全链路失效——视为订阅
            // 失败走 listSessions 兜底，不得静默落 nil 仍走成功路径（AGENTS §5-7）
            let ack = reply.jsonValue?["ack"]?.objectValue ?? reply.jsonValue?.objectValue
            guard let subscriptionId = ack?["subscriptionId"]?.stringValue
                ?? reply.jsonValue?["subscriptionId"]?.stringValue else {
                listLoadFailure = String(localized: "会话实时同步订阅失败 · 回执缺 subscriptionId（自愈链不可用）")
                await connection.log(.info, "subscribeSessionsIndexV4 回执缺 subscriptionId：\(String(describing: reply.jsonValue).prefix(200))")
                await fallbackListSessions()
                return
            }
            sessionsIndexSubscriptionId = subscriptionId
            await connection.log(.ok, "subscribeSessionsIndexV4 · \(subscriptionId)")
            sessionsIndexSubscription = EventSubscription { [weak self] in
                guard let self else { return }
                Task {
                    await self.disposeSessionsIndex()
                }
            }
            listLoadFailure = nil
        } catch {
            // 订阅失败兜底（named gap「订阅失败列表恒空」）：listSessions 只读拉一次列表。
            // 快照覆盖语义：订阅成功后帧仍以快照为准。拒因走 loadFailureText
            // （RPCError.name+message——localizedDescription 对 RPCError 丢真实拒因，§5-12）
            let failureText = Self.loadFailureText(verb: String(localized: "订阅会话列表"), error: error)
            await connection.log(.info, "subscribeSessionsIndexV4 失败，回退 listSessions：\(failureText)")
            listLoadFailure = failureText
            await fallbackListSessions()
        }
    }

    /// listSessions 兜底读（zcode-agent.listSessions，workspacePath 界定范围）。
    /// 回执宽容解析：顶层数组或 {sessions:[…]} 两种形态。
    func fallbackListSessions() async {
        guard let connection else { return }
        var builder = JSONObjectBuilder()
        builder.set("workspacePath", workspace.path)
        do {
            let result = try await connection.call("zcode-agent", "listSessions", .json(.object(builder.fields)))
            let items = result.jsonValue?.arrayValue
                ?? result.jsonValue?["sessions"]?.arrayValue
                ?? []
            var next: [String: SessionSummary] = [:]
            for item in items {
                if let summary = SessionSummary.parse(item) {
                    next[summary.sessionId] = summary
                }
            }
            guard !next.isEmpty else { return }
            sessions = next
            lastCurrentScopeSnapshotIds = Set(next.keys)
            // 兜底读同样只覆盖当前 workspace（workspacePath 界定范围）：跨区行重放 +
            // 归属保全（applySessionsSnapshot 同口径）
            if !retainedTaskIndexItems.isEmpty {
                var seen = Set<String>()
                _ = applyTaskIndexItems(retainedTaskIndexItems, seenWorkspaces: &seen)
            }
            // membership 行重放（置顶/归档跨区行只此一源——不清则快照替换后置顶区缺行）
            if !retainedMembershipIndexItems.isEmpty {
                var seen = Set<String>()
                _ = applyTaskIndexItems(retainedMembershipIndexItems, seenWorkspaces: &seen)
            }
            // 外区实时活性重放（整表替换同样清掉外区行的 phase/后台工作）
            replayForeignSessionsOverlay()
            let isInitial = !hasSeededPrimaryNotificationSnapshot
            hasSeededPrimaryNotificationSnapshot = true
            let notificationRows = next.keys.compactMap { id in
                sessions[id].map { makeNotificationRowSnapshot(for: $0, fallbackTitle: $0.title) }
            }
            let events = notificationTracker.ingest(notificationRows, isInitialSnapshot: isInitial)
            dispatchSessionNotificationEvents(events)
            yieldConversationsReplaced()
        } catch {
            // 兜底亦失败：列表保持空态（离线可用的兜底由装配层负责）
        }
    }

    /// assembler dropped → resyncSessionsIndexV4（subscriptionId + 水位 base；无 logEpoch 传 null 全量）
    func resyncSessionsIndex() async {
        guard let connection, let subscriptionId = sessionsIndexSubscriptionId else { return }
        var builder = JSONObjectBuilder()
        builder.set("subscriptionId", subscriptionId)
        if let logEpoch = sessionsIndexWatermark.logEpoch {
            builder.set("base", .object(["logEpoch": .string(logEpoch), "seq": .int(sessionsIndexWatermark.seq)]))
        } else {
            builder.set("base", JSONValue.null)
        }
        builder.set("runtimePolicy", "existing-only")
        _ = try? await connection.call(
            "zcode-agent", "resyncSessionsIndexV4", .json(.object(builder.fields)))
    }

    func disposeSessionsIndex() async {
        guard let connection, sessionsIndexSubscription != nil else { return }
        await connection.removeFrameHandler(topic: "sessions-index/\(sessionsIndexTopicKey)")
        sessionsIndexSubscription = nil
        let subscriptionId = sessionsIndexSubscriptionId
        sessionsIndexSubscriptionId = nil
        let arg = RPCValue.jsonObject { builder in
            builder.set("topic", "sessions-index/\(sessionsIndexTopicKey)")
            builder.set("workspacePath", workspace.path)
            // 同 disposeConversation：退订按 subscriptionId 精确匹配，必带（§11.1#2）
            if let subscriptionId {
                builder.set("subscriptionId", subscriptionId)
            }
        }
        _ = try? await connection.call("zcode-agent", "unsubscribeSessionsIndexV4", arg)
    }

    func handleSessionsIndexFrame(_ frame: V4TopicFrame) {
        if let knownSubId = sessionsIndexSubscriptionId,
           !frame.subscriptionId.isEmpty, frame.subscriptionId != knownSubId {
            return
        }
        if frame.snapshot == nil, sessionsIndexWatermark.logEpoch != nil {
            if frame.toSeq <= sessionsIndexWatermark.seq { return }
            if frame.fromSeq != sessionsIndexWatermark.seq && frame.fromSeq != 0 {
                Task { await self.resyncSessionsIndex() }
                return
            }
        }
        let previousEpoch = sessionsIndexWatermark.logEpoch
        let nextEpoch = frame.snapshot?.objectValue?["logEpoch"]?.stringValue ?? previousEpoch
        if let nextEpoch, let previousEpoch, nextEpoch == previousEpoch {
            sessionsIndexWatermark.seq = max(frame.toSeq, sessionsIndexWatermark.seq)
        } else {
            sessionsIndexWatermark.seq = frame.toSeq
        }
        sessionsIndexWatermark.logEpoch = nextEpoch
        if let snapshot = frame.snapshot {
            applySessionsSnapshot(snapshot)
        }
        for delta in frame.deltas {
            guard case .object(let dict) = delta else { continue }
            switch dict["op"]?.stringValue {
            case "session.upserted":
                if let sessionJSON = dict["session"],
                   var summary = SessionSummary.parse(sessionJSON) {
                    // sessions-index 行不携 status：整行替换前保住 task-index 已回填的
                    // 状态（丢掉则运行行在两源交替推送间闪断）
                    if summary.taskStatus == nil {
                        summary.taskStatus = sessions[summary.sessionId]?.taskStatus
                    }
                    // 归属同口径保全：增量行无 workspacePath，覆写会把 task-index 已回填
                    // 的项目归属抹成空（分组塌「其它」；Android applySessionDelta :511-513
                    // 同构——此前 iOS 漏配）
                    let fallbackTitle = sessions[summary.sessionId]?.title
                    if summary.workspacePath == nil {
                        summary.workspacePath = sessions[summary.sessionId]?.workspacePath
                    }
                    sessions[summary.sessionId] = summary
                    let events = notificationTracker.ingest(
                        [makeNotificationRowSnapshot(for: summary, fallbackTitle: fallbackTitle)],
                        isInitialSnapshot: false)
                    dispatchSessionNotificationEvents(events)
                }
            case "session.removed":
                if let sessionId = dict["sessionId"]?.stringValue {
                    sessions.removeValue(forKey: sessionId)
                    notificationTracker.removeSession(sessionId)
                }
            default:
                break
            }
        }
        yieldConversationsReplaced()
    }

    /// internal = 单测直调面（外区 overlay 重放断言需直接投快照；mergeMembershipIndexRows
    /// 先例同款）。
    func applySessionsSnapshot(_ snapshot: JSONValue) {
        guard case .object(let dict) = snapshot else { return }
        let previous = sessions
        var next: [String: SessionSummary] = [:]
        for item in dict["sessions"]?.arrayValue ?? [] {
            if var summary = SessionSummary.parse(item) {
                if summary.taskStatus == nil {
                    summary.taskStatus = previous[summary.sessionId]?.taskStatus
                }
                // 归属跨快照保全：行 schema 无 workspacePath（只有 workspaceId），整行
                // 替换时沿用既有归属，否则分组随每次快照丢失（Android applySessionsSnapshot
                // :479-481 同构；此前 iOS 漏配——快照一到该项目分组即塌「其它」）
                if summary.workspacePath == nil {
                    summary.workspacePath = previous[summary.sessionId]?.workspacePath
                }
                next[summary.sessionId] = summary
            }
        }
        sessions = next
        lastCurrentScopeSnapshotIds = Set(next.keys)
        // 跨区行重放（快照只覆盖当前 workspace topic；重放走字段级回填，与 Android
        // retainedTaskIndexItems 同构——否则 host 回填的跨区行被 clear 清掉，列表
        // 退化回单区直至下一轮 30s 聚合）
        if !retainedTaskIndexItems.isEmpty {
            var seen = Set<String>()
            _ = applyTaskIndexItems(retainedTaskIndexItems, seenWorkspaces: &seen)
        }
        // membership 行重放（置顶/归档跨区行只此一源——不清则快照替换后置顶区缺行）
        if !retainedMembershipIndexItems.isEmpty {
            var seen = Set<String>()
            _ = applyTaskIndexItems(retainedMembershipIndexItems, seenWorkspaces: &seen)
        }
        // 跨区 sessions-index 活性重放（快照整表替换会把外区行的实时 phase/
        // hasBackgroundWork 一并清掉——转圈随连接区快照闪断；Android 同构）
        replayForeignSessionsOverlay()
        let isInitial = !hasSeededPrimaryNotificationSnapshot
        hasSeededPrimaryNotificationSnapshot = true
        let notificationRows = next.keys.compactMap { id in
            sessions[id].map { makeNotificationRowSnapshot(for: $0, fallbackTitle: previous[id]?.title) }
        }
        let events = notificationTracker.ingest(notificationRows, isInitialSnapshot: isInitial)
        dispatchSessionNotificationEvents(events)
    }

}

extension RemoteConversationStore.SessionSummary {
    /// 时间字段宽容解析：sessions-index 行 lastActivityAt（毫秒数优先，ISO 字符串
    /// 兜底；中继快照实测 1791040344222 / 替身 ISO 双形态）；bootstrap.tasks /
    /// listTaskList 行上游 zcodeTaskMetaSchema **无 lastActivityAt**，携带
    /// updatedAt/createdAt（int 毫秒，validation.ts 实证）——缺此回退曾落
    /// distantPast，列表渲染「2025年前」（真机报障 2026-10-07）
    static func parseLastActivityAt(_ dict: [String: JSONValue]) -> Date? {
        for key in ["lastActivityAt", "updatedAt", "createdAt"] {
            if let ms = dict[key]?.intValue, ms > 0 {
                return Date(timeIntervalSince1970: Double(ms) / 1000)
            }
            if let iso = dict[key]?.stringValue {
                let formatter = ISO8601DateFormatter()
                formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
                if let date = formatter.date(from: iso) { return date }
                if let date = ISO8601DateFormatter().date(from: iso) { return date }
            }
        }
        return nil
    }

    static func parse(_ json: JSONValue) -> RemoteConversationStore.SessionSummary? {
        guard let dict = json.objectValue,
              let sessionId = dict["sessionId"]?.stringValue else { return nil }
        var summary = RemoteConversationStore.SessionSummary(
            sessionId: sessionId,
            title: dict["title"]?.stringValue ?? String(localized: "未命名会话"),
            phase: dict["phase"]?.stringValue ?? "completedSuccess",
            lastActivityAt: parseLastActivityAt(dict),
            lastAssistantPreview: dict["lastAssistantPreview"]?.stringValue)
        summary.phaseExplicit = dict["phase"]?.stringValue != nil
        // task-index 状态键（canonical "status"【实证·上游仓 ZCodeTaskMeta.status】；
        // taskStatus/task_status 序列化变体宽容）。词表外值不采（防把无关通道的
        // status 键——如认证态——误读为任务状态）
        if let candidate = dict["status"]?.stringValue
            ?? dict["taskStatus"]?.stringValue
            ?? dict["task_status"]?.stringValue,
            ["running", "completed", "error"].contains(candidate) {
            summary.taskStatus = candidate
        }
        // G40 行身份标记（cron 两代字段名兼容——「运行态派发/旧链路 automationId」
        // 同判，web isCronTask :59 注释同规）
        summary.isCron = dict["cronAutomationId"]?.stringValue?.isEmpty == false
            || dict["automationId"]?.stringValue?.isEmpty == false
        summary.isOffPeak = dict["offPeakTaskId"]?.stringValue?.isEmpty == false
        summary.worktreeRoot = dict["worktreeRoot"]?.stringValue
            ?? dict["worktree_root"]?.stringValue
        summary.serverDisplayName = dict["serverDisplayName"]?.stringValue
        if let pending = dict["pendingInteractionSummary"]?.objectValue {
            summary.pendingPermissionCount = pending["permissionCount"]?.intValue ?? 0
            summary.pendingUserInputCount = pending["userInputCount"]?.intValue ?? 0
        }
        // G33 行内待批徽标：pendingInteraction 轻量投影（zcode-task-types-core.ts:262-268
        // 【实证·上游仓】；缺席 = 行不渲染倒计时）。时间字段毫秒/ISO 双形态宽容。
        if let light = dict["pendingInteraction"]?.objectValue,
           let interactionId = light["interactionId"]?.stringValue, !interactionId.isEmpty,
           let kind = light["kind"]?.stringValue, ["permission", "userInput"].contains(kind) {
            summary.pendingInteractionId = interactionId
            summary.pendingInteractionKind = kind
            summary.pendingInteractionToolName = light["toolName"]?.stringValue
            if let auto = light["autoResolution"]?.objectValue {
                summary.pendingInteractionDeadline =
                    RemoteConversationStore.workflowRunTimestamp(auto, "deadlineAt")
                summary.pendingInteractionVisibleAt =
                    RemoteConversationStore.workflowRunTimestamp(auto, "visibleAt")
                summary.pendingInteractionSnoozedAt =
                    RemoteConversationStore.workflowRunTimestamp(auto, "snoozedAt")
            }
        } else {
            summary.pendingInteractionId = nil
            summary.pendingInteractionKind = nil
        }
        // 3.16.2 sessions-index 新字段（optional 兼容旧 frame）
        summary.titleSource = dict["titleSource"]?.stringValue
        summary.lastOutcome = dict["lastOutcome"]?.stringValue
        summary.hasBackgroundWork = dict["hasBackgroundWork"]?.boolValue ?? false
        summary.hasCompactWork = dict["hasCompactWork"]?.boolValue ?? false
        summary.activeInputClientId = dict["activeInputClientId"]?.stringValue
        summary.goalStatus = dict["goalStatus"]?.stringValue
        // setTaskPinned/archiveTask 的 sessions-index 投影（缺席 = 服务端未投影，本地 override 兜底）
        summary.pinned = dict["pinned"]?.boolValue
        summary.archived = dict["archived"]?.boolValue ?? dict["isArchived"]?.boolValue
        // 要求 4：会话自带归属工作区（宽容多键：workspacePath / workspace 字符串 / workspace.path 嵌套；
        // listArchivedTasks 行已有 workspacePath 字段先例）。relay 下发的 sessions-index 行实测只带
        // workspaceId（2026-10-05 全键取证）——它即工作区路径型 id，作为分组键兜底。
        // 缺席 = 无法判定归属 → nil → 「其它」组
        summary.workspacePath = dict["workspacePath"]?.stringValue
            ?? dict["workspace"]?.stringValue
            ?? dict["workspace"]?.objectValue?["path"]?.stringValue
            ?? dict["workspaceId"]?.stringValue
        // G-007 通路 A：行自带 workflowActivity（sessionWorkflowActivitySchema；无 run 时缺席）
        summary.workflowActivity = dict["workflowActivity"]
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            let raw = dict["workflowActivity"].map { String(describing: $0).prefix(700) } ?? "缺席"
            UserDefaults.standard.set(
                "session=\(sessionId.prefix(20)) workspaceId=\(dict["workspaceId"]?.stringValue ?? "缺席") workflowActivity=\(raw) · 全键=\(dict.keys.sorted().prefix(16))",
                forKey: "diag.wf.activity.\(sessionId.prefix(14))")
        }
        return summary
    }
}
