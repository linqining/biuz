import SwiftUI

/// 队列项编辑锁归属（web resolveEditLockOwner 三态；self 为 Swift 保留字改 mine）
enum QueueEditLockOwner {
    case mine
    case other
}

/// 盖章停驻载荷（motion-spec：ACK 权威成功后卡面落印并停驻 700ms 再收卡）。
/// 2026-11-25 从 ChatViewModel 嵌套提升为顶层：待批页（ApprovalSessionModel）与
/// 会话页共用同一落印链路（design/design-spec.md §3.1）。
struct StampHold {
    let interaction: RemotePendingInteraction
    let approved: Bool
}

/// 决议卡处理协议（2026-11-25 待批 tab 批2）：ChatView 四张决议卡与盖章 overlay
/// 原先硬绑 ChatViewModel；抽本协议后会话页（ChatViewModel）与待批页
/// （ApprovalSessionModel）共用同一套卡组件、决议命令与落印停驻，口径不分叉。
/// 命令面与失败口径（U-5：未送达/拒绝如实回显、权威成功才落印）与 ChatViewModel
/// 逐字同构，store 调用是唯一出口。
@MainActor
protocol InteractionDeciding: AnyObject {
    /// 盖章停驻（id → 交互 + 印向；ApprovalStampOverlay 据此落印）
    var stampHolds: [String: StampHold] { get }
    /// 「稍后处理」反馈行（3s 自动清除）
    var snoozeFeedback: String? { get }
    /// 旧桌面端无 snooze 命令（回执宽容判定）→ 按钮降级纯关闭
    var snoozeUnsupported: Bool { get }

    /// G21：feedback = 拒绝时可选反馈原文（非空才携带 answer.freeText）
    func decide(
        _ interaction: RemotePendingInteraction, optionId: String, approved: Bool,
        feedback: String?) async -> String?
    func decidePlan(
        _ interaction: RemotePendingInteraction, action: String, feedback: String?
    ) async -> String?
    func resolveUserInput(_ interaction: RemotePendingInteraction, answer: JSONValue) async -> String?
    @discardableResult
    func snoozeInteraction(_ interaction: RemotePendingInteraction) async -> String?
    func dismissInteractionLocally(_ interaction: RemotePendingInteraction) async
}

extension InteractionDeciding {
    func decidePlan(_ interaction: RemotePendingInteraction, action: String) async -> String? {
        await decidePlan(interaction, action: action, feedback: nil)
    }
}

@MainActor
@Observable
final class ChatViewModel: InteractionDeciding {
    let conversationID: String
    private let store: ConversationStore

    var conversation: Conversation?
    var messages: [ChatMessage] = []
    /// G50：草稿持久化（didSet 写 UserDefaults；web composerDraftStore 同构——
    /// 正文空白即删键、附件不入草稿【上游裁决 composerDraftStore.ts:9-10】；
    /// E2E reset 启动禁用防用例串扰）
    var draft: String = "" {
        didSet { Self.persistDraft(draft, conversationID: conversationID) }
    }
    var isLoading = true

    // MARK: G50 草稿持久化（键 zcode.composer.draft.v1.<conversationID>，值 = 草稿原文）

    nonisolated static var draftPersistenceEnabled: Bool {
        !ProcessInfo.processInfo.arguments.contains("-ZCodeE2EResetState")
    }

    nonisolated private static func draftKey(_ conversationID: String) -> String {
        "zcode.composer.draft.v1.\(conversationID)"
    }

    nonisolated static func loadPersistedDraft(conversationID: String) -> String {
        guard draftPersistenceEnabled else { return "" }
        return UserDefaults.standard.string(forKey: draftKey(conversationID)) ?? ""
    }

    nonisolated static func persistDraft(_ text: String, conversationID: String) {
        guard draftPersistenceEnabled else { return }
        let key = draftKey(conversationID)
        if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            UserDefaults.standard.removeObject(forKey: key)
        } else {
            UserDefaults.standard.set(text, forKey: key)
        }
    }

    /// 3.17.2 输入预测 ghost hint（接在草稿后的续写灰字；nil = 无）。仅连接态 +
    /// Host 能力门 inputPrediction 开启时产生；点按采纳拼到 draft 尾部（不 trim）。
    /// 任何异常 / 非 show 决策 = nil，不提示用户【实证·上游仓 mobile-input-prediction.md】。
    var inputHint: String?
    /// 预测请求号（自增；迟到回包 requestId 失配即丢弃）与防抖任务句柄
    private var predictionRequestId = 0
    private var predictionDebounce: Task<Void, Never>?
    /// observe() 收到本会话实时消息事件时递增，用于区分「预填旧缓存」与「实时流已超前」
    private var liveMessageMutationGeneration = 0

    /// 会话加载失败文本（连接态订阅/历史行拉取失败的 UI 透出面；nil = 无失败——
    /// 含「订阅/拉取都成功但行为空」的正常空会话，空/载/失败三态据此区分。
    /// 真机报障「二级页面消息区空白且无提示」2026-10-06 修复面）
    var loadFailure: String?

    /// 内联失败横幅（读面三态纪律 §5-12 的补全：有 last-good 消息时同步失败不再
    /// 被折叠成正常态，与内容共存呈现；控制面拒因〔如 retryTurn〕也走此通道）
    var inlineFailureText: String?
    /// U-11：最近一次可重放的控制命令（点「同步并重试」时先 triggerResync 再自动重放）
    var lastRetryableCommand: (() async -> Void)?
    var isRecoveringInlineFailure = false

    /// 会话投影错误（`state.control.lastError`；web `ChatErrorBanner` 同源）。
    ///
    /// 用户报障「执行错误在 app 端无显示」（web 有「ⓘ Cannot connect to API: write EPIPE」
    /// 整条横幅带展开详情/复制/反馈/关闭，App 全静默）。双端此前从未读这个键——
    /// 快照白名单里被整体保存但零消费点。
    var sessionError: SessionErrorInfo?
    /// 已被用户关掉的错误指纹（web `dismissedErrorKeys` :5794-5800 同语义：
    /// `control.lastError` 是投影事实，关横幅不改投影，只记指纹防同一条立刻顶回来）
    private var dismissedErrorFingerprints: [String] = []
    /// provider 重试态（`state.control.apiRetry`）
    var apiRetry: ApiRetryState?

    /// 当前应展示的错误（被关掉的指纹不再展示；新错误 at/message 变化仍显示）
    var visibleSessionError: SessionErrorInfo? {
        guard let error = sessionError else { return nil }
        return dismissedErrorFingerprints.contains(
            error.fingerprint(sessionID: conversationID)) ? nil : error
    }

    /// 关闭错误横幅（只记指纹，不动投影——web 同纪律）
    func dismissSessionError() {
        guard let error = sessionError else { return }
        let key = error.fingerprint(sessionID: conversationID)
        guard !dismissedErrorFingerprints.contains(key) else { return }
        // 只留最近 20 条（web `keys.slice(-19)` 同量级）
        if dismissedErrorFingerprints.count >= 20 {
            dismissedErrorFingerprints.removeFirst()
        }
        dismissedErrorFingerprints.append(key)
    }

    /// 从 store 重读投影错误与重试态（快照/state.updated 后调用）
    func refreshSessionError() async {
        sessionError = await store.sessionError(in: conversationID)
        apiRetry = await store.apiRetryState(in: conversationID)
    }

    /// 向上分页失败文案（nil=正常；失败时保留「加载更早」入口供再试——此前失败
    /// 与「没有更早」不可区分，入口静默消失）
    var olderLoadFailureText: String?

    /// 待发附件（P1-1：相册/拍照/文件三来源；会话维度实例。演示态 UI 不出附件
    /// 入口——「非连接态 📎 不渲染」，本服务仅连接态被触达）
    let uploads: AttachmentUploadService

    /// 新建会话交接的会话前模型选择（nil = 无；随首条 sendText.modelSelection
    /// 下发后清除，发送失败保留重试——见 handoff 消费处注释）
    var pendingNewSessionSelection: NewSessionModelSelection?

    /// 连接态数据源（chips / 向上分页 / 待审批交互）。演示态全部保持 nil/false，
    /// 工具行沿用本机设置，演示交互完全不变。
    var modelSelection: ModelSelectionInfo?
    /// 模型/思考切换失败或未知态常驻错误行（nil = 无在案；区别于 3s switchHint——
    /// 「选了没有变化」报障的另一面：拒因 3s 闪过用户根本看不到）。清除时机 =
    /// 下次权威成功切换 / state.modelSelection 投影对未知态定案
    var modelSwitchFailureText: String?
    /// 乐观切换收敛护栏（防 ack 权威成功后、state.modelSelection 增量到达前，
    /// 旧投影/旧 workspace getView 把 chip 回闪成旧值——真机 14:08 实证忙 turn
    /// 期间增量可滞后「分钟」级；协作模式 lastLocalModeSwitch 同款口径）
    var lastLocalModelSwitch: (model: String, thought: String?, at: Date)?
    /// 未知态回执（status 缺席/词表外）的待定标记：state.modelSelection 投影命中
    /// 即定案并清失败行——桌面实际已受理与否由投影说话
    var pendingUnknownModelSelection = false
    var workspaceConfig: WorkspaceConfigInfo?
    var canLoadOlder = false
    var isLoadingOlder = false
    /// 会话上下文用量（G-021：连接态真实值；演示态 Mock 动态值；nil=不渲染）
    var contextUsage: ContextUsageInfo?

    /// 连接态数据源标记（mock 演示恒为 false）：chips / 向上分页 / 待审批卡数据仅连接态提供
    var isReadOnly: Bool { store.isReadOnly }

    /// 会话关闭释放订阅（2026-10-08 回归审核轮 §11.1#2）：@StateObject 随导航栈弹出
    /// 销毁时机触发真退订（远程实现携 subscriptionId + 回收帧 handler/水位/revision）；
    /// 重进由 ensureConversationSubscribed 幂等重订。演示/Mock 实现为空操作。
    deinit {
        let closingID = conversationID
        let closingStore = store
        Task { await closingStore.closeConversation(closingID) }
    }

    /// 待处理交互投影（连接态 conversation state.pendingInteractions；
    /// permission 类渲染审批卡，其余类型暂以折叠卡呈现）
    var pendingInteractions: [RemotePendingInteraction] = []

    /// 盖章停驻（motion-spec：ACK 权威成功后卡面落印并停驻 700ms 再收卡）。
    /// id → 停驻中的交互 + 印向；refreshPendingInteractions 对「投影已撤、停驻
    /// 未满」的卡以本地副本顶住（snooze 遮罩同款口径），期满摘除 Task 收卡。
    var stampHolds: [String: StampHold] = [:]

    /// 运行时初始化态（3.16.2 snapshot.runtimeInitialization；nil = 旧桌面未投影）
    var runtimeInitialization: RuntimeInitializationInfo?

    /// G24 工作区 MCP 待审核快照（state.workspaceMcpAdmission；nil/零 = 不渲染）
    var workspaceMcpAdmission: WorkspaceMcpAdmissionState?
    /// G24 「忽略」本地内存态（会话 id 集；web renderer reminderStates 同口径——
    /// 不写 store 持久层、不改桌面态，进程内有效）
    var mcpAdmissionDismissedIds: Set<String> = []

    /// 桌面 workflow 运行进度（要求 5 · 多 run：活 run 优先、stale 仲裁降级；
    /// 演示态运行中会话提供演示 run）
    var workflowRuns: [WorkflowRunSummary] = []
    /// 主 run（活优先首个；chips 徽标与 diag 用）
    var workflowRun: WorkflowRunSummary? { workflowRuns.first }

    // MARK: 会话面板投影（goal/plan/btw/side；连接态 state.* 只读投影，空 = 不渲染）
    var goalSummary: RemoteGoalSummary?
    var planPanel: PlanPanelSummary?
    var backgroundWorks: [BackgroundWorkSummary] = []
    var subagentSessions: [SubagentSessionSummary] = []
    /// G28 头像叠组数据源（v4 state.subagents 完整投影 running/ended）
    var subagentProjection: SubagentProjectionState?
    /// v4.0.0 活动摘要忽略集
    var activitySummaryDismissed: ActivitySummaryDismissed?
    /// v4.2.0 活动计数与头像组共用边界
    var activityAvatarDismissed: ActivitySummaryDismissed?
    /// 本轮 Hook 汇总（`hookInvocation` 行派生；行为与桌面同口径不进消息流，只给详情入口）
    var hookInvocations: [HookInvocationInfo] = []
    /// `state.completedActivityCount`（v4.0.0）：完整历史成功 child + Workflow 数；nil = 缺席
    var completedActivityCount: Int?
    /// `state.latestFileChanges`（v4.2.0）：最近一轮文件变更摘要；nil = 缺席/无变更
    var latestFileChanges: TurnFileChanges?

    /// 活动摘要视图模型（Android `ActivitySummaryModel` 同构）
    var activitySummaryModel: ActivitySummaryModel {
        ActivitySummaryModel.build(
            backgroundWorks: backgroundWorks,
            workflowRuns: workflowRuns,
            subagentProjection: subagentProjection,
            dismissed: activitySummaryDismissed,
            avatarDismissed: activityAvatarDismissed,
            completedActivityCount: completedActivityCount
        )
    }

    /// 按 turnHeader 行游标拉取单轮文件改动明细（`conversationFileChangesV4`）
    func loadTurnFileChanges(for changes: TurnFileChanges) async throws -> [TurnFileChangeItem] {
        guard let rowId = changes.targetRowId,
              let entityId = changes.targetEntityId, !entityId.isEmpty else {
            return []
        }
        return try await store.turnFileChanges(
            in: conversationID,
            targetRowId: rowId,
            targetEntityId: entityId
        )
    }

    /// 是否存在任一面板数据（chips / 活动摘要 / 变更胶囊渲染门槛）
    var hasAnyPanel: Bool {
        goalSummary != nil || planPanel != nil || !workflowRuns.isEmpty
            || !backgroundWorks.isEmpty || !subagentSessions.isEmpty
            || !hookInvocations.isEmpty
            || activitySummaryModel.visible
            || latestFileChanges != nil
    }

    /// 面板投影刷新（panelStateUpdated 事件与 load/任意事件后的轻量全量重读；
    /// 全部为内存读，成本可忽略）。不再按 isReadOnly 门控：演示态（Mock）的后台
    /// 工作投影同样需要装配（v1.25 起 mock c1 提供演示 works）——mock 各投影
    /// 除 works 外均走协议默认空实现，远端口径不变。
    func refreshPanels() async {
        goalSummary = await store.goalSummary(in: conversationID)
        planPanel = await store.planPanel(in: conversationID)
        backgroundWorks = await store.backgroundWorks(in: conversationID)
        subagentSessions = await store.subagentSessions(in: conversationID)
        // G28：头像叠组数据源（subagentProjection running/ended——ended 的 status 词表
        // success/failed/cancelled 是头像徽标判定的关键，SessionSummary 投影没有）
        subagentProjection = await store.subagentProjection(in: conversationID)
        activitySummaryDismissed = await store.activitySummaryDismissed(in: conversationID)
        activityAvatarDismissed = await store.activityAvatarDismissed(in: conversationID)
        completedActivityCount = await store.completedActivityCount(in: conversationID)
        latestFileChanges = await store.latestFileChanges(in: conversationID)
        hookInvocations = await store.hookInvocations(in: conversationID)
        queueInfo = await store.queueInfo(in: conversationID)
    }

    /// G28 头像叠组（web ConversationStatusPanel.tsx:1312-1399 简化同构——Android
    /// ActivitySummaryModel avatarAgents 同规则移植；最多 3 枚由 UI take(3)）：
    /// ① 运行中的子代理全部入列（Running）；
    /// ② 有运行项或整体完成 → 追加成功结束的子代理（Done）；
    /// ③ 否则（全结束且失败/停止）→ 失败标 Failed、取消标 Done。
    /// workflowChildren（工作流子代理）排除不在本函数做——iOS subagentProjection.ended
    /// 已不含工作流 child（store 侧 subagentProjection 解析同 Android 口径）。
    var avatarSubagents: [SubagentAvatarItem] {
        var items: [SubagentAvatarItem] = []
        let runningList = subagentProjection?.running ?? []
        let endedList = subagentProjection?.ended ?? []
        let runningWorks = backgroundWorks.filter(\.isRunning)
        for sub in runningList {
            items.append(SubagentAvatarItem(
                childSessionId: sub.childSessionId,
                name: sub.subagentType,
                status: .running,
                result: nil))
        }
        let overallFailed = subagentSessions.contains { $0.status == .failed }
            || backgroundWorks.contains { $0.rawStatus == "failed" }
        let avatarDismissedIds = Set(activityAvatarDismissed?.subagentIds ?? [])
        if !runningWorks.isEmpty || !overallFailed {
            for sub in endedList where sub.status == "success"
                && !avatarDismissedIds.contains(sub.childSessionId) {
                items.append(SubagentAvatarItem(
                    childSessionId: sub.childSessionId,
                    name: sub.subagentType,
                    status: .done,
                    result: .completed))
            }
        } else {
            let summaryDismissed = activitySummaryDismissed
            let summaryDismissedIds = Set(summaryDismissed?.subagentIds ?? [])
            let dismissedAt = summaryDismissed?.at ?? 0
            for sub in endedList where !summaryDismissedIds.contains(sub.childSessionId)
                || (sub.endedAt ?? 0) > dismissedAt {
                if overallFailed, sub.status == "failed" {
                    items.append(SubagentAvatarItem(
                        childSessionId: sub.childSessionId,
                        name: sub.subagentType,
                        status: .failed,
                        result: .failed))
                } else if !overallFailed, sub.status == "cancelled" {
                    items.append(SubagentAvatarItem(
                        childSessionId: sub.childSessionId,
                        name: sub.subagentType,
                        status: .done,
                        result: .stopped))
                }
            }
        }
        return items
    }

    /// 目标暂停/继续（下发后随 state.updated 回流刷新；回执转人类可读反馈，nil = 成功静默）
    func toggleGoalPause() async -> String? {
        guard goalSummary != nil else { return String(localized: "当前会话没有可暂停的目标") }
        let ack = await store.setGoalPaused(!(goalSummary?.isPaused ?? false), conversationID: conversationID)
        recordControlDiag(goalSummary?.isPaused == true ? "resume-goal" : "pause-goal", workId: nil, ack: ack)
        return Self.controlFeedback(ack, verb: goalSummary?.isPaused == true ? "resume" : "pause")
    }

    /// P2-5 编辑目标 sheet 显隐（GoalEditSheet 挂 SessionPanelsView 根部；
    /// ✏️ 钮置位，sheet 内下发成功/取消经 dismiss 复位）
    var editingGoalActive = false

    /// 目标下发（sendGoalCommand；store 内 ensureStateRevision + sendCASWithRetry——
    /// 非 §7.2 CAS 权威全集成员但写 state.goal，按 CAS 预期处理，探针裁决）。
    /// 返回错误文案（nil = 成功；成功提示由面板反馈行承担，controlFeedback 口径）。
    /// 无既有目标也可设（web /goal 语义 = 设置/替换目标，非仅编辑——2026-10-06
    /// 斜杠命令面接线时放开原 goalSummary 门槛；失败由 controlFeedback 如实透出）
    func sendGoal(_ text: String) async -> String? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return String(localized: "内容不能为空") }
        let ack = await store.sendGoalCommand(conversationID, text: trimmed)
        recordControlDiag("send-goal", workId: nil, ack: ack)
        return Self.controlFeedback(ack, verb: "goal")
    }

    /// 子代理模型修改（amendWorkflowRunSettings；nil = 跟随主模型；workId 缺省 = 主 run）。
    /// 桌面端语义：对运行中 run 修改设置 = 停旧 run → 以新设置重启（新 runId），
    /// 故成功时也给出可见提示，避免「看起来没作用」
    func setSubagentModel(_ model: String?, workId: String? = nil) async -> String? {
        guard let run = workId.map({ id in workflowRuns.first { $0.workId == id || $0.id == id } })
            ?? workflowRun else { return nil }
        let ack = await store.amendWorkflowRunSettings(
            conversationID, workId: run.workId ?? run.id, subagentModel: .some(model), maxConcurrency: nil)
        recordControlDiag("model=\(model ?? "null")", workId: run.workId ?? run.id, ack: ack)
        scheduleRunRefresh(resync: true)
        return Self.controlFeedback(ack, verb: "settings")
            ?? String(localized: "已下发 · 桌面端将切换运行设置")
    }

    /// 并发 agent 数修改（amendWorkflowRunSettings；nil = 解除上限跟随默认；workId 缺省 = 主 run）
    func setMaxConcurrency(_ limit: Int?, workId: String? = nil) async -> String? {
        guard let run = workId.map({ id in workflowRuns.first { $0.workId == id || $0.id == id } })
            ?? workflowRun else { return nil }
        let ack = await store.amendWorkflowRunSettings(
            conversationID, workId: run.workId ?? run.id, subagentModel: nil, maxConcurrency: .some(limit))
        recordControlDiag("concurrency=\(limit.map(String.init) ?? "null")", workId: run.workId ?? run.id, ack: ack)
        scheduleRunRefresh(resync: true)
        return Self.controlFeedback(ack, verb: "settings")
            ?? String(localized: "已下发 · 桌面端将切换运行设置")
    }

    /// 主模型切换（switchModelConfig 三元组；thought 沿用当前档位）。
    /// `model` 接受面板行键「套餐|模型」（复合表权威解析 providerId）或裸模型名
    /// （当前绑定走 activeProviderId，其余回退裸名表）。权威成功回执：乐观落 chip
    /// （桌面 state.modelSelection 增量在忙 turn 期间可长时间滞后——2026-10-09 真机
    /// 14:08 实证 accepted 后 chip 恒旧值「选了没有变化」）+ 3s 护栏；失败/未知态：
    /// chip 不动，文案落常驻错误行（modelSwitchFailureText）。
    func switchModel(_ model: String, thoughtLevel: String? = nil) async -> String? {
        guard let selection = modelSelection else {
            let text = String(localized: "不在连接态，无法切换桌面端模型")
            modelSwitchFailureText = text
            return text
        }
        let provider = selection.provider(forRowKey: model, model: model) ?? ""
        // 解析不出 provider（getView 缺席且非当前模型）禁裸发：空串 provider 必被
        // 桌面 zod/处理器拒（providerId min 1 口径）——裸发只会换回 3s 闪过的拒因，
        // 用户观感「选了没反应」（真机报障 2026-10-09）
        guard !provider.isEmpty else {
            let text = String(localized: "模型提供商信息未就绪 · 点模型胶囊重新获取列表后再切换")
            modelSwitchFailureText = text
            return text
        }
        let thought = thoughtLevel ?? selection.activeThoughtLevel ?? ""
        let ack = await store.switchModelConfig(
            conversationID, provider: provider,
            model: selection.modelLabel(forRowKey: model), thought: thought)
        recordControlDiag("switchModel=\(model) thought=\(thought)", workId: nil, ack: ack)
        if let failure = Self.controlFeedback(ack, verb: "model") {
            modelSwitchFailureText = failure
            lastRetryableCommand = { [weak self] in
                _ = await self?.switchModel(model, thoughtLevel: thoughtLevel)
            }
            return failure
        }
        guard let ack, CommandAck(ack).isAuthoritativeSuccess else {
            // 未知态（status 缺席/词表外）不乐观落 chip——桌面可能已受理也可能没有，
            // 登记待定标记交 state.modelSelection 投影首个到达定案并清失败行
            pendingUnknownModelSelection = true
            let text = String(localized: "桌面回执状态未知（status 缺席）· 本机不落盘，以桌面实际选择为准")
            modelSwitchFailureText = text
            return text
        }
        // 权威成功（accepted/duplicate/noop）即乐观落 chip：不等桌面投影回流
        //（真机实证忙 turn 时增量可滞后到用户以为切换失败）；投影随后到达即确认值
        let label = selection.modelLabel(forRowKey: model)
        modelSelection?.activeProviderId = provider
        modelSelection?.activeModel = label
        if !thought.isEmpty {
            modelSelection?.activeThoughtLevel = thought
        }
        lastLocalModelSwitch = (model: label, thought: thought.isEmpty ? nil : thought, at: Date())
        modelSwitchFailureText = nil
        await refreshThoughtLevels()
        return nil
    }

    // MARK: P1-2 会话模式（plan/build）与投递模式（now/queue/guide）
    //
    // 状态单源在 ViewModel：胶囊 UI 态与 send() 的 requestedDelivery 实参同读此二值，
    // 不存在「UI 一张皮、发送另一张皮」。本地持久化走 ComposerModeStore（
    // 照抄执行目标先例）。协作模式显示源 = state.config.mode 桌面投影（上游
    // product-projection.ts:3785，命令面与 plan 工具路径共用；2026-10-09 前曾为
    // 纯本机态无读面——桌面改回/重置后手机恒显旧值，用户报障「计划模式丢失」），
    // 首屏先显本机偏好、投影到达即被桌面真值覆盖。

    /// 协作模式（"plan"|"build"；switchCollaborationMode CAS 成功后才落态+持久化）
    var collaborationMode: String = ComposerModeStore.collaborationDefault

    /// 协作模式切换失败/未知态常驻错误行（nil = 无在案；区别于 3s switchHint——
    /// 自动消失的提示用户根本看不到，「点了没反应」报障直接根因）
    var collaborationModeFailureText: String?
    /// 本地切换成功的收敛护栏（防 ack 与 state.config.mode 增量到达间隙内旧投影回闪）
    private var lastLocalModeSwitch: (value: String, at: Date)?
    /// 未知态回执（status 缺席/词表外）的切换目标值：state.config.mode 投影命中
    /// 即定案并清失败行——桌面实际已受理与否由投影说话
    private var pendingUnknownModeValue: String?

    /// 投递模式（移动端三档 "now"|"queue"|"guide"。A-2：now 为纯本机档——不下发
    /// setFollowupMode，send 恒携 requestedDelivery:"startNow"；queue/guide CAS
    /// 成功后落态+持久化，并即时驱动后续 send() 的 requestedDelivery 实参）
    var deliveryMode: String = ComposerModeStore.deliveryDefault

    /// 发送时随 sendText 携带的投递参数。A-2 修正：
    /// now 档恒携 requestedDelivery:"startNow"（web 立即语义的实证形态——
    /// sendText delivery 枚举 startNow|queue|guide，bundle 实证；web 默认
    /// followupMode=queue，now 档不下发命令后若不带键则桌面仍按 queue 处理）；
    /// queue 形态已探针活体验证；guide 属三路 admission 词表【移植】
    var requestedDeliveryKey: String? {
        deliveryMode == "now" ? "startNow" : deliveryMode
    }

    /// 协作模式切换（Plan/Build 胶囊；switchCollaborationMode CAS）。权威成功回执：
    /// 落态 + 持久化 + 返回 nil（UI 给选中震动）并清失败行；失败/未知态：chip 不动、
    /// 不落盘，文案同时落常驻错误行（collaborationModeFailureText）。
    /// 未知态（status 缺席/词表外）不再宽容落盘——落盘即与桌面真态脱钩且无读面时
    /// 永不自愈（2026-10-09「计划模式丢失」根因之一）；登记 pendingUnknownModeValue
    /// 交 state.config.mode 投影定案。
    func switchCollaborationMode(_ mode: String) async -> String? {
        let ack = await store.switchCollaborationMode(conversationID, mode: mode)
        recordControlDiag("collabMode=\(mode)", workId: nil, ack: ack)
        if let failure = Self.controlFeedback(ack, verb: "collaborationMode") {
            collaborationModeFailureText = failure
            lastRetryableCommand = { [weak self] in
                _ = await self?.switchCollaborationMode(mode)
            }
            return failure
        }
        guard let ack, CommandAck(ack).isAuthoritativeSuccess else {
            pendingUnknownModeValue = mode
            let text = String(localized: "桌面回执状态未知（status 缺席）· 本机不落盘，以桌面实际模式为准")
            collaborationModeFailureText = text
            return text
        }
        collaborationMode = mode
        lastLocalModeSwitch = (mode, Date())
        ComposerModeStore.setCollaborationMode(mode, conversationID: conversationID)
        collaborationModeFailureText = nil
        return nil
    }

    /// 工作流产物内容读取透传（完成卡详情 sheet 数据源；store 私有由此过桥）
    func workflowArtifactContent(
        _ request: WorkflowArtifactRequest
    ) async -> (data: Data, mediaType: String)? {
        await store.workflowArtifactContent(
            sessionID: request.sessionID,
            runId: request.card.runId,
            artifactId: request.artifact.id,
            version: request.artifact.version)
    }

    /// 协作模式桌面投影（state.config.mode 权威源，web SessionPane 同读口径）：
    /// 订阅快照/增量每事件覆盖——桌面改回、桌面端操作、工具路径 enterPlanMode/
    /// exitPlanMode 皆回流（上游投影注释明示两路共用），双端脱钩自愈。
    func refreshCollaborationModeProjection() async {
        guard isReadOnly,
              let projected = await store.sessionCollaborationMode(in: conversationID),
              ComposerModeStore.collaborationModes.contains(projected) else { return }
        // 未知态等待期：首个投影即定案（不管与请求值是否一致——桌面真态说话），
        // 清失败行后走统一覆盖
        if pendingUnknownModeValue != nil {
            pendingUnknownModeValue = nil
            collaborationModeFailureText = nil
        }
        // ack 已权威成功但 config.mode 增量未达：旧值投影不回闪（3s 内以本地为准）
        if let last = lastLocalModeSwitch,
           Date().timeIntervalSince(last.at) < 3, projected != last.value {
            return
        }
        guard projected != collaborationMode else { return }
        collaborationMode = projected
        ComposerModeStore.setCollaborationMode(projected, conversationID: conversationID)
    }

    /// 投递模式切换（立即/排队/引导）。A-2 修正：now 档不下发
    /// setFollowupMode（web 枚举仅 queue|guide，「立即」不是 followupMode 值——
    /// 下发必被拒），仅本地落态 + 持久化，立即语义由 send() 携
    /// requestedDelivery:"startNow" 承载；queue/guide 照常 CAS 下发，成功才落态。
    /// 返回 nil = 已生效（UI 给提示）；失败态不变并返回拒绝文案。
    func setDeliveryMode(_ mode: String) async -> String? {
        guard mode != "now" else {
            deliveryMode = mode
            ComposerModeStore.setDeliveryMode(mode, conversationID: conversationID)
            return nil
        }
        let ack = await store.setFollowupMode(conversationID, mode: mode)
        recordControlDiag("followupMode=\(mode)", workId: nil, ack: ack)
        if let failure = Self.controlFeedback(ack, verb: "followupMode") {
            return failure
        }
        deliveryMode = mode
        ComposerModeStore.setDeliveryMode(mode, conversationID: conversationID)
        return nil
    }

    // MARK: P2-7 上下文压缩（compact）

    /// 压缩进行中（确认后置位，完成/失败清除；composer 提示行据此显示「压缩中…」
    /// 且不自动消失——覆盖 switchHint 3s 清除口径）
    var isCompacting = false

    /// 压缩上下文（compact 非 CAS，普通信封直发）。回执 accepted 后等 contextUsage
    /// 回落（1s 轮询最多 5s）；U9：仅真实观察到用量下降时才报「压缩完成 · 上下文已释放」，
    /// noop 报无需压缩，超时未回落诚实提示后台处理中。
    func compactContextResult() async -> (succeeded: Bool, message: String) {
        guard !isCompacting else { return (false, String(localized: "压缩中…")) }
        isCompacting = true
        defer { isCompacting = false }
        let ack = await store.compact(conversationID)
        recordControlDiag("compact", workId: nil, ack: ack)
        if let failure = Self.controlFeedback(ack, verb: "compact") {
            return (false, failure)
        }
        if CommandAck(ack).status == "noop" {
            return (true, String(localized: "当前上下文无需压缩"))
        }
        var compacted = false
        if let before = contextUsage?.used {
            for _ in 0..<5 {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                contextUsage = await store.sessionContextUsage(in: conversationID)
                if let now = contextUsage?.used, now < before {
                    compacted = true
                    break
                }
            }
        }
        return (
            true,
            compacted
                ? String(localized: "压缩完成 · 上下文已释放")
                : String(localized: "已发送压缩指令（后台处理中）")
        )
    }

    func compactContext() async -> String {
        await compactContextResult().message
    }

    /// 思考强度切换（同三元组；model 沿用当前绑定）
    func switchThoughtLevel(_ level: String) async -> String? {
        guard let model = modelSelection?.activeModel else {
            let text = String(localized: "不在连接态，无法切换思考强度")
            modelSwitchFailureText = text
            return text
        }
        return await switchModel(model, thoughtLevel: level)
    }

    // MARK: P1-3 消息反馈与编辑重发（setAssistantFeedback / editUserQuery）

    /// 助手消息反馈回显（会话级内存：message.id → true=赞 / false=踩；命令 accepted
    /// 才写，再点同项 = 取消即移除，赞/踩天然互斥）。服务端读回已接线（用户实测
    /// 2026-10-06「点赞后重载丢失」——web 实证 bundle bX(row) 读行上 feedback
    /// "like"|"dislike"；行投影 → ChatMessage.feedback → syncFeedbackFromMessages
    /// 整替本字典，服务端为准；本地 write-through 仅覆盖命令 accepted → 行回流
    /// 前的窗口）。
    var assistantFeedback: [String: Bool] = [:]

    /// 服务端反馈态种子（每次消息流变化后整替——缺席即移除，与 web 纯行渲染同语义，
    /// 跨端取消/清反馈不残留陈旧高亮）
    private func syncFeedbackFromMessages() {
        var merged: [String: Bool] = [:]
        for message in messages where message.feedback != nil {
            merged[message.id] = message.feedback
        }
        assistantFeedback = merged
    }

    /// 点赞/点踩（setAssistantFeedback：CAS+row-target，store 侧 entityId 缺失拒发
    /// 返回 nil——UI 入口已按游标在场门槛渲染，此处兜底再查一次）。返回失败文案
    /// （nil = 成功静默，UI 自行高亮 + 震动）。
    /// fork 会话派生（web ConversationRowView:1479-1501 完成态 assistant 行同口径）：
    /// 显式行游标 forkAssistant CAS → ack.result.sessionId 即新会话 id。返回 (newSessionId, 失败文案)。
    func forkFromMessage(_ message: ChatMessage) async -> (sessionId: String?, failure: String?) {
        guard let rowId = Int(message.id.replacingOccurrences(of: "row-", with: "")),
              let entityId = message.entityId, !entityId.isEmpty else {
            return (nil, String(localized: "该行不支持 fork（缺行游标）"))
        }
        let newSessionId = await store.forkConversation(
            conversationID, explicitTarget: (rowId, entityId))
        guard let newSessionId else {
            return (nil, String(localized: "fork 未返回新会话（桌面端版本或行游标不支持）"))
        }
        return (newSessionId, nil)
    }

    /// 引用尾块构造（转发 store 纯函数；quote=整条消息文本，来源=assistant 行无 path）
    func selectionPrompt(for message: ChatMessage, question: String?) -> String {
        let prompt = RemoteConversationStore.buildPromptWithConversationSelections(
            visibleContent: question ?? "",
            selections: [(text: message.text, path: nil)])
        return prompt
    }

    /// 划词派生（web handleOpenSelectionSideConversationWithPrompt 同构）：
    /// createSelectionSideSession firstInput = 引用尾块 + 用户问题 → child sessionId
    func askInNewSession(_ message: ChatMessage, question: String) async -> String? {
        let prompt = selectionPrompt(for: message, question: question)
        return await store.createSelectionSideSession(conversationID, firstInputText: prompt)
    }

    /// 引用到当前输入框（返回尾块文本由页面追加 draft）
    func quoteToComposer(_ message: ChatMessage) -> String {
        return RemoteConversationStore.buildPromptWithConversationSelections(
            visibleContent: "",
            selections: [(text: message.text, path: nil)])
    }

    func setAssistantFeedback(_ message: ChatMessage, value: Bool?) async -> String? {
        guard let rowId = Self.messageRowId(message), let entityId = message.entityId, !entityId.isEmpty else {
            return String(localized: "该消息缺少行游标，无法反馈")
        }
        // 乐观落态（2026-11-25 用户报「点赞点击没反应」）：真机 diag 实证命令已发出
        // （feedback=true row=4369）但 ack=nil，UI 干等回执 + 3s 后错误行自清 → 观感
        // 就是「没反应」。改为点击即变；失败回滚并给**真实**拒因（RPCError 原文）。
        let previous = assistantFeedback[message.id]
        if let value {
            assistantFeedback[message.id] = value
        } else {
            assistantFeedback.removeValue(forKey: message.id)
        }
        let ack = await store.setAssistantFeedback(
            conversationID, rowId: rowId, entityId: entityId, value: value)
        recordControlDiag("feedback=\(value.map(String.init) ?? "clear") row=\(rowId)", workId: nil, ack: ack)
        if var failure = Self.controlFeedback(ack, verb: "feedback") {
            // 回滚到点击前
            if let previous {
                assistantFeedback[message.id] = previous
            } else {
                assistantFeedback.removeValue(forKey: message.id)
            }
            // 真实拒因优先于「未送达」笼统文案（§5-12）
            if let real = await store.lastCommandErrorText(), !real.isEmpty {
                failure = real
            }
            return failure
        }
        return nil
    }

    /// 编辑并重发（editUserQuery：rewind 后以新文本重发，与 retryTurn 同族
    /// CAS+row-target）。成功后不做乐观改动——消息流以桌面 rows 键级重建为准
    /// （「乐观不做」）。返回失败文案（nil = 成功，UI dismiss + 震动）。
    func editAndResend(_ message: ChatMessage, newText: String) async -> String? {
        let trimmed = newText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return String(localized: "内容不能为空") }
        guard let rowId = Self.messageRowId(message), let entityId = message.entityId, !entityId.isEmpty else {
            return String(localized: "该消息缺少行游标，无法重发")
        }
        let ack = await store.editUserQuery(
            conversationID, rowId: rowId, entityId: entityId, newText: trimmed)
        recordControlDiag("editResend row=\(rowId)", workId: nil, ack: ack)
        return Self.controlFeedback(ack, verb: "editResend")
    }

    /// 消息行 rowId（id 形如 "row-<n>"；本地回显 "local-send-*"/"state-todos" 等
    /// 非行合成 id 返回 nil）
    private static func messageRowId(_ message: ChatMessage) -> Int? {
        guard message.id.hasPrefix("row-") else { return nil }
        return Int(message.id.dropFirst(4))
    }

    // MARK: P2-7B 审批卡「稍后处理」（snoozeInteractionAutoResolution）

    /// 本地遮罩的交互 id（「稍后处理」accepted 后桌面 pendingInteractions 回流 >1s
    /// 未至的 UI 兜底——仅过滤投影，不改 store state 合并纪律；
    /// 降级路径「关闭」纯本地收起同用此遮罩）
    var snoozedInteractionIds: Set<String> = []

    /// 「稍后处理」反馈行（composer 上方卡片区间一行 hint，3s 自动清除——卡片可能
    /// 随即被回流撤下，提示需在卡片之外存活；switchHint 同款一行橙字口径）
    var snoozeFeedback: String?
    private var snoozeFeedbackTask: Task<Void, Never>?

    /// 旧桌面端无 snooze 命令（rejected 且 reasonCode/message 宽容匹配 unknown
    /// 【未取证降级判定】）→ 审批卡按钮降级为纯关闭
    var snoozeUnsupported = false

    /// 暂停提问卡自动提交倒计时（snoozeInteractionAutoResolution {interactionId}）。
    /// 仅对 AskUserQuestion/userInput 生效，作用是暂停 5 分钟自动提交定时器——**绝不本地隐藏卡片**
    /// （隐藏卡片会导致桌面端 Agent 永久阻塞且手机端无入口找回）。返回失败文案（nil = 成功）。
    @discardableResult
    func snoozeInteraction(_ interaction: RemotePendingInteraction) async -> String? {
        guard interaction.isUserInput else { return nil }
        let ack = await store.snoozeInteractionAutoResolution(
            conversationID, interactionId: interaction.id)
        recordControlDiag("snooze", workId: interaction.id, ack: ack)
        if let failure = Self.controlFeedback(ack, verb: "snooze") {
            let reason = (ack?["reasonCode"]?.stringValue ?? "")
                + " " + (ack?["message"]?.stringValue ?? "")
            snoozeUnsupported = reason.lowercased().contains("unknown")
            showSnoozeFeedback(String(localized: "暂停倒计时失败 · \(failure)"))
            return failure
        }
        showSnoozeFeedback(String(localized: "已暂停自动提交倒计时"))
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        await refreshPendingInteractions()
        return nil
    }

    /// 纯本地收起（降级路径「关闭」：仅 UI 遮罩，不下发命令、不改桌面挂起态）
    func dismissInteractionLocally(_ interaction: RemotePendingInteraction) async {
        snoozedInteractionIds.insert(interaction.id)
        await refreshPendingInteractions()
    }

    private func showSnoozeFeedback(_ text: String) {
        snoozeFeedbackTask?.cancel()
        snoozeFeedback = text
        snoozeFeedbackTask = Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !Task.isCancelled else { return }
            snoozeFeedback = nil
        }
    }

    /// 当前模型的可用思考档（workspace-config 词表；懒加载一次并随模型切换重查）
    var thoughtLevels: [String]?

    func refreshThoughtLevels() async {
        guard isReadOnly, let model = modelSelection?.activeModel else { return }
        let levels = await store.thoughtLevels(for: model)
        thoughtLevels = levels.isEmpty ? nil : levels
    }

    /// 排队队列（桌面 composer pending 队列；state.queue 投影，nil = 无排队）
    var queueInfo: ConversationQueueInfo?

    /// 队列动作统一反馈（成功静默；含 queue 键的 state.updated 会自动回流刷新）
    private func queueAction(_ verb: String, _ action: () async -> JSONValue?) async -> String? {
        let ack = await action()
        recordControlDiag("queue-\(verb)", workId: nil, ack: ack)
        return Self.controlFeedback(ack, verb: verb)
    }

    // MARK: prompt 历史（web ConversationComposer prompt 历史同构；触屏适配：
    // 「历史」chip 单向循环——pointer 走到头回空草稿重新开始。2026-11-26 起
    // 持久化到 PromptHistoryStore（Android PromptHistoryStore.kt 移植：UserDefaults
    // `zcode.prompt.history.v1`、cap 50、连续重复不入账）——进程重启后历史仍在，
    // 全局共享（跨会话页，Android 同口径）；cycle pointer 仍本会话页本地）

    private var promptHistory: [String] = PromptHistoryStore.load()
    var hasPromptHistory: Bool { !promptHistory.isEmpty }
    private var promptHistoryPointer: Int?

    private func recordPromptHistory(_ text: String) {
        // 演示态不入账（Mock 发送也走 delivered=true——持久化后不再随进程消失，
        // 不入账防演示文本污染真实历史；§5-13 口径）
        guard isReadOnly else { return }
        PromptHistoryStore.record(text)
        promptHistory = PromptHistoryStore.load()
        promptHistoryPointer = nil
    }

    /// 历史循环 chip：返回上一条发送文本（走到最早后回到空草稿重新循环）
    func cyclePromptHistory() -> String? {
        guard !promptHistory.isEmpty else { return nil }
        let next: Int
        if let pointer = promptHistoryPointer {
            next = pointer - 1
        } else {
            next = promptHistory.count - 1
        }
        if next < 0 {
            promptHistoryPointer = nil
            return ""
        }
        promptHistoryPointer = next
        return promptHistory[next]
    }

    // MARK: 队列编辑锁（web composer-edit-mode 同构【实证·上游仓 useComposerEditMode.ts
    // + ConversationQueuePanel.tsx:60-83】：editorId 归属 + 本端编辑态优先 + 其他端「解除」）

    /// 编辑器实例标识（web sessionStorage per 标签页；移动端 per 会话页生命周期，
    /// CLI 锁随进程死亡即丢，遗留锁由「解除」兜底）
    let queueEditorId = UUID().uuidString
    /// 本端正在行内编辑的队列项（lock ACK 早于投影时以本端编辑态为准
    /// 【实证·上游仓 ConversationQueuePanel.tsx:60-83 Bug 根因注记】）
    var activeEditQueueItemId: String?

    /// 锁归属三态（resolveEditLockOwner 逐字移植）：self=本端编辑中 / other=其他端持锁 / nil=未锁
    func editLockOwner(for item: RemoteQueueItem) -> QueueEditLockOwner? {
        let editingHere = activeEditQueueItemId == item.id
        guard let lock = item.editLock else {
            return editingHere ? .mine : nil
        }
        return (editingHere && lock.editorId == queueEditorId) ? .mine : .other
    }

    /// 进入行内编辑：先持锁（成功才进入编辑态；失败反馈不改行状态）
    func beginQueueItemEdit(_ queueItemId: String) async -> String? {
        let message = await queueAction("lock") {
            await store.lockQueueItemEdit(conversationID, queueItemId: queueItemId, editorId: queueEditorId)
        }
        if message == nil {
            activeEditQueueItemId = queueItemId
        }
        return message
    }

    /// 取消行内编辑：释放锁（payload 仅 queueItemId——无 editorId【实证·上游仓
    /// useComposerEditMode.ts:341】，CLI 释放该项锁）
    func cancelQueueItemEdit(_ queueItemId: String) async {
        activeEditQueueItemId = nil
        _ = await queueAction("release") {
            await store.releaseQueueItemEdit(conversationID, queueItemId: queueItemId)
        }
    }

    /// 保存行内编辑：goal 项守卫（web kind 不变守卫——goal 队列项必须保留 /goal
    /// 前缀【实证·上游仓 SessionPane.tsx:563-571】）+ 携 editorId（提交后同一命令释放锁）
    func finishQueueItemEdit(_ queueItemId: String, newText: String) async -> String? {
        guard let item = queueInfo?.items.first(where: { $0.id == queueItemId }) else {
            return String(localized: "排队项已不在队列中")
        }
        let trimmed = newText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            return String(localized: "内容不能为空")
        }
        if item.text.hasPrefix("/goal") && !trimmed.hasPrefix("/goal") {
            return String(localized: "goal 队列项需保留 /goal 前缀（命令形态不可变更）")
        }
        let holdsLocalLock = activeEditQueueItemId == queueItemId
            || item.editLock?.editorId == queueEditorId
        let message = await queueAction("edit") {
            await store.editQueueItem(
                conversationID, queueItemId: queueItemId, newText: newText,
                editorId: holdsLocalLock ? queueEditorId : nil)
        }
        if message == nil {
            activeEditQueueItemId = nil // editQueueItem 已释放锁（command.ts:280 注记）
        }
        return message
    }

    /// 解除其他端遗留锁（web「解除」同语义：release 仅 queueItemId）
    func releaseExternalEditLock(_ queueItemId: String) async -> String? {
        let message = await queueAction("releaseLock") {
            await store.releaseQueueItemEdit(conversationID, queueItemId: queueItemId)
        }
        return message
    }

    func sendQueuedNow(_ queueItemId: String) async -> String? {
        await queueAction("sendNow") { await store.sendQueuedNow(conversationID, queueItemId: queueItemId) }
    }

    func deleteQueueItem(_ queueItemId: String) async -> String? {
        await queueAction("delete") { await store.deleteQueueItem(conversationID, queueItemId: queueItemId) }
    }

    /// 队列条目上移（与前一位置交换 = reorder 到前一项之前）
    func moveQueueItemUp(_ queueItemId: String) async -> String? {
        guard let items = queueInfo?.items,
              let index = items.firstIndex(where: { $0.id == queueItemId }),
              index > 0 else { return nil }
        let before = items[index - 1].id
        return await queueAction("reorder") {
            await store.reorderQueueItem(conversationID, queueItemId: queueItemId, beforeQueueItemId: before)
        }
    }

    /// G13 队列拖排序（拖起项移到落点行之前；beforeId nil = 移到队尾——上游
    /// reorderQueueItem {queueItemId, beforeQueueItemId} CAS，sendCASWithRetry 同门）
    func reorderQueueItem(_ queueItemId: String, beforeQueueItemId: String?) async -> String? {
        await queueAction("reorder") {
            await store.reorderQueueItem(conversationID, queueItemId: queueItemId, beforeQueueItemId: beforeQueueItemId)
        }
    }

    func setAutoDrain(_ enabled: Bool) async -> String? {
        await queueAction("autoDrain") { await store.setAutoDrain(conversationID, enabled: enabled) }
    }

    var isRunning: Bool {
        conversation?.isRunning == true
            || messages.contains { $0.status == .streaming || $0.turnWork?.state == .running }
    }

    /// 停止当前运行中的 foreground turn（Composer 内嵌停止按钮）
    func stopTurn() async -> String? {
        let ack = await store.stopTurn(sessionId: conversationID)
        recordControlDiag("stop", workId: conversationID, ack: ack)
        scheduleRunRefresh()
        return Self.controlFeedback(ack, verb: "stop")
    }

    /// 停止指定运行中/parked 的后台子代理
    func stopSubagent(_ subagent: SubagentSessionSummary) async -> String? {
        guard let taskId = subagent.stopTaskId, !taskId.isEmpty,
              let executionId = subagent.stopExecutionId, !executionId.isEmpty else {
            return String(localized: "当前子代理缺少停止凭据")
        }
        let ack = await store.stopSubagent(conversationID, taskId: taskId, executionId: executionId)
        recordControlDiag("stopSubagent", workId: taskId, ack: ack)
        scheduleRunRefresh()
        return Self.controlFeedback(ack, verb: "stopSubagent")
    }

    /// 取消后台工作 / 恢复工作流运行（btw 面板与 workflow 卡控制面）
    func cancelWork(_ workId: String) async -> String? {
        let ack = await store.cancelWork(conversationID, workId: workId)
        recordControlDiag("cancel", workId: workId, ack: ack)
        scheduleRunRefresh()
        return Self.controlFeedback(ack, verb: "cancel")
    }

    func resumeWork(_ workId: String, name: String?) async -> String? {
        let ack = await store.resumeWorkflowRun(conversationID, workId: workId, name: name)
        recordControlDiag("resume", workId: workId, ack: ack)
        scheduleRunRefresh()
        return Self.controlFeedback(ack, verb: "resume")
    }

    // MARK: G25 工作流 run 保存（web 完成卡「保存/再次运行」移动端同构，2026-11-25）

    /// 这次 run 是否已有对应已保存工作流（nil = 未保存/查询失败——失败不挡保存）
    func savedWorkflowForRun(runId: String) async -> WorkflowRunSavedRef? {
        await store.savedWorkflowForRun(in: conversationID, runId: runId)
    }

    /// 从 run 保存工作流；返回错误文案（nil = 成功，含 targetExists 由调用方转覆盖确认）
    func saveWorkflowRun(
        runId: String, name: String, description: String, scope: String, overwrite: Bool
    ) async -> WorkflowRunSaveOutcome {
        await store.saveWorkflowRun(
            in: conversationID, runId: runId, name: name, description: description,
            scope: scope, overwrite: overwrite)
    }

    /// 再次运行（复用既有 startSavedWorkflow 信封命令；返回错误文案，nil = 成功）
    func rerunSavedWorkflow(name: String, scope: String) async -> String? {
        let ack = await store.startSavedWorkflow(nil, name: name, scope: scope, args: nil)
        recordControlDiag("rerun", workId: name, ack: ack)
        return Self.controlFeedback(ack, verb: "rerun")
    }

    /// G27 后台 bash 输出快照（works 面板「输出」下钻数据源；nil = 失败）
    func backgroundBashOutput(workId: String) async -> BackgroundBashOutputInfo? {
        await store.backgroundBashOutput(in: conversationID, workId: workId)
    }

    /// 命令回执 → 人类可读反馈（nil = 成功）。经 CommandAck 统一解析（六态词表 +
    /// reasonCode/message 原文——message 兼容普通 fault 文本与 zod issue 数组两种
    /// 形态，与 sendTextRejectionText 同一收口；此前只认 zod 数组形态，普通 fault
    /// 原文被丢弃）
    private static func controlFeedback(_ ack: JSONValue?, verb: String) -> String? {
        guard ack != nil else {
            return String(localized: "命令未送达（连接中断或不在连接态）")
        }
        return CommandAck(ack).failureText
    }

    /// UI 控制动作回执取证（diag.wf.control.ui；不限 diag 模式——用户手工测试的
    /// 拒绝原因也要能回查，键很小）
    private func recordControlDiag(_ verb: String, workId: String?, ack: JSONValue?) {
        UserDefaults.standard.set(
            "ui \(verb) workId=\(workId ?? "-") ack=\(String(describing: ack).prefix(600))",
            forKey: "diag.wf.control.ui")
        UserDefaults.standard.synchronize()
    }

    /// 控制动作后延迟回读 run（state 事件未及时到达时按钮态也能跟上）；
    /// 三段式——1.2s/3.7s 双次回读 + amend 类动作追加全量 resync（桌面端停旧换新，
    /// 新 run 可能只在重发快照的 state.workflowRuns 里）
    private func scheduleRunRefresh(resync: Bool = false) {
        Task {
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            workflowRuns = await store.workflowRuns(in: conversationID)
            if resync {
                await store.triggerResync(conversationID)
            }
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            workflowRuns = await store.workflowRuns(in: conversationID)
        }
    }

    /// U-08 会话内消息搜索：保留完整时间线上下文不过滤，仅计算有序命中消息 ID 与高亮关键词
    var searchQuery: String = ""
    var isSearchActive = false

    nonisolated static func messageMatchesSearch(_ message: ChatMessage, query: String) -> Bool {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        return message.text.localizedCaseInsensitiveContains(trimmed)
            || (message.toolCall?.kind.rawValue.localizedCaseInsensitiveContains(trimmed) ?? false)
            || (message.toolCall?.target.localizedCaseInsensitiveContains(trimmed) ?? false)
            || (message.toolCall?.output?.localizedCaseInsensitiveContains(trimmed) ?? false)
    }

    nonisolated static func matchedMessageIDs(in messages: [ChatMessage], query: String) -> [String] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return [] }
        return messages.compactMap { Self.messageMatchesSearch($0, query: trimmed) ? $0.id : nil }
    }

    var matchedMessageIDs: [String] {
        Self.matchedMessageIDs(in: messages, query: searchQuery)
    }

    var filteredMessages: [ChatMessage] {
        let query = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return messages }
        return messages.filter { Self.messageMatchesSearch($0, query: query) }
    }
    var searchHitCount: Int { matchedMessageIDs.count }

    /// U-11：CAS 水位失步或瞬态失败一键自愈（先向桌面请求会话快照 resync，再重放挂起命令或刷新会话）
    func recoverFromError(kind: HumanErrorRecoveryKind, retrySendIfNeeded: Bool = false) async {
        guard !isRecoveringInlineFailure else { return }
        isRecoveringInlineFailure = true
        defer { isRecoveringInlineFailure = false }
        if kind == .resyncAndRetry {
            await store.triggerResync(conversationID)
        }
        inlineFailureText = nil
        if retrySendIfNeeded {
            _ = await send()
            return
        }
        if let retryAction = lastRetryableCommand {
            lastRetryableCommand = nil
            await retryAction()
        } else {
            await load()
        }
    }

    /// U-11：查询派生新会话的人类可读标题（禁止向普通用户直打 sess_xxx UUID）
    func resolveForkDisplayTitle(for childSessionID: String) async -> String? {
        if let cached = await store.cachedConversation(childSessionID) {
            let clean = cached.displayTitle.trimmingCharacters(in: .whitespacesAndNewlines)
            if !clean.isEmpty, clean != childSessionID { return clean }
        }
        let all = await store.conversations()
        if let found = all.first(where: { $0.id == childSessionID }) {
            let clean = found.displayTitle.trimmingCharacters(in: .whitespacesAndNewlines)
            if !clean.isEmpty, clean != childSessionID { return clean }
        }
        let parentClean = conversation?.displayTitle.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return parentClean.isEmpty ? nil : parentClean
    }

    init(store: ConversationStore, conversationID: String) {
        self.store = store
        self.conversationID = conversationID
        self.uploads = AttachmentUploadService(store: store, sessionID: conversationID)
        // G50 草稿持久化恢复（web composerDraftStore 同构——进程死/切会话草稿不丢；
        // E2E reset 启动禁用防用例间串扰）
        self.draft = Self.loadPersistedDraft(conversationID: conversationID)
        // P1-2 模式偏好恢复（per-conversation → 全局默认；协作模式无桌面读面，
        // 首屏即本机偏好，点按切换才真实下发）
        self.collaborationMode = ComposerModeStore.collaborationMode(for: conversationID)
        self.deliveryMode = ComposerModeStore.deliveryMode(for: conversationID)
        // 诊断钩子：-ZCodeDiagPanelControl <pause|resume|cancel>（首条 workflowRun 到达后
        // 自动发一次控制命令；PTY 受限期间无点按路径的端到端验证入口）
        let args = ProcessInfo.processInfo.arguments
        if let i = args.firstIndex(of: "-ZCodeDiagPanelControl"),
           i + 1 < args.count {
            pendingPanelControl = args[i + 1]
        }
        // E2E 钩子：-ZCodeAttachFixturePath <file>（附件链路验收——系统相册/文件选择器
        // 无法被 XCUITest 驱动，注入真实文件字节到待发队列后走与用户路径完全相同的
        // Begin/Chunk/Commit 事务与 sendText 携带；不产生任何假数据/假成功，正式
        // 用户路径无此分支，AGENTS §5.12 口径不受影响。选定即上传语义对齐用户三通道：
        // add 成功即 startUploadIfNeeded——发送按钮 blocksSend 闸门依赖已 committed）
        if let i = args.firstIndex(of: "-ZCodeAttachFixturePath"),
           i + 1 < args.count,
           uploads.isEmpty {
            let path = args[i + 1]
            if let data = FileManager.default.contents(atPath: path), !data.isEmpty {
                let name = (path as NSString).lastPathComponent
                if uploads.add(
                    name: name,
                    mediaType: AttachmentUploadService.mediaType(
                        forFileExtension: (name as NSString).pathExtension),
                    data: data) {
                    Task { [uploads] in
                        // 连接就绪窗口内重试（冷启深链时 ChatView 装配早于 WS 握手；
                        // NotConnected 首败如实落失败态，重试窗口内自愈）
                        for _ in 0..<30 {
                            if await uploads.ensureAllCommitted() { return }
                            try? await Task.sleep(nanoseconds: 1_000_000_000)
                        }
                    }
                }
            }
        }
        // 新建会话附件/意图交接消费（NewConversationSheet draft 路径——附件需
        // sessionId 才能建上传事务，sheet 暂存经交接箱转本会话管线；与 fixture 注入
        // 同构：add 成功即 startUploadIfNeeded，发送闸门依赖已 committed。按目标
        // sessionId 键控，取走即清，一次性）
        if let handoff = NewConversationHandoffBox.take(for: conversationID) {
            draft = handoff.draftText
            // 会话前模型/思考选择（P0 修复 2026-10-07「新建会话的模型和思考强度没有
            // 带到会话页面」）：sheet 的选择此前在 draft 路径整段丢失——现暂存于此，
            // 随本会话首条 sendText 的 modelSelection 下发（上游 sendText schema
            // 实证通道），成功后清除；发送失败保留供重试。
            pendingNewSessionSelection = handoff.modelSelection
            for file in handoff.attachments {
                _ = uploads.add(name: file.name, mediaType: file.mediaType, data: file.data)
            }
            if !handoff.attachments.isEmpty {
                Task { [uploads] in
                    for _ in 0..<30 {
                        if await uploads.ensureAllCommitted() { return }
                        try? await Task.sleep(nanoseconds: 1_000_000_000)
                    }
                }
            }
        }
    }

    private var pendingPanelControl: String?

    func load() async {
        // 诊断旗标最先置位：订阅发生在 load 中段，晚了会漏掉订阅回执取证
        if ProcessInfo.processInfo.arguments.contains("-ZCodeDiagWorkflow") {
            UserDefaults.standard.set("1", forKey: "diag.wf.mode")
            // 清空上次启动残留（跨启动 stale 值污染取证），保留 mode 本身
            for (key, _) in UserDefaults.standard.dictionaryRepresentation() where key.hasPrefix("diag.") {
                UserDefaults.standard.removeObject(forKey: key)
            }
            UserDefaults.standard.set("1", forKey: "diag.wf.mode")
        }
        // —— P0 首屏段：缓存先行（keep-warm 窗口内及 LRU 保留会话立即呈现零白屏/零转圈），
        // 再按需订阅与增量对账 ——
        let preCached = await store.cachedMessages(in: conversationID)
        if liveMessageMutationGeneration == 0, !preCached.isEmpty, messages.isEmpty {
            messages = preCached
            syncFeedbackFromMessages()
            conversation = await store.cachedConversation(conversationID)
            isLoading = false
        }
        let genBeforeFetch = liveMessageMutationGeneration
        let snapshot = await store.messages(in: conversationID)
        // 竞态守卫：以 observe 实时事件世代（而非 `!messages.isEmpty`）判断实时流是否超前——
        // 既允许权威空快照合法清空过期 preCached，又防止 await 期间抵达的实时流被旧快照回卷。
        if liveMessageMutationGeneration == genBeforeFetch
            || (messages.isEmpty && !snapshot.isEmpty) {
            messages = snapshot
        }
        // 服务端反馈态种子（点赞重载丢失修复：行 feedback 字段回读）
        syncFeedbackFromMessages()
        // 失败透出（读面三态纪律补全 2026-10-07）：空列表 → 错误态；有 last-good
        // 消息 → 横幅与内容共存（此前有消息时同步失败被折叠成正常态）
        let storeFailure = await store.conversationLoadFailure(in: conversationID)
        loadFailure = messages.isEmpty ? storeFailure : nil
        inlineFailureText = messages.isEmpty ? nil : storeFailure
        // 标题等元数据先行取纯内存投影（零 RPC；后台段全量对账后回填）
        conversation = await store.cachedConversation(conversationID)
        // 投影错误首屏取一次（冷启进会话时 observe 可能晚于 load，不取则首帧无错误横幅）
        await refreshSessionError()
        // 协作模式桌面投影首屏同取一次（2026-12-20 走查 D32）：持久值只是「上次已知桌面
        // 真值」——桌面侧改过、而快照事件尚未流经 observe 时首帧胶囊显示旧值（英文轮三配置
        // 首张会话图「Plan mode」、打开面板后才成「Ask before changes」，与面板 ✓ 不一致）。
        // 纯内存读；Android 初载路径已同取（ChatViewModel.kt refreshCollaborationModeProjection）。
        await refreshCollaborationModeProjection()
        isLoading = false
        // 消息区自动恢复（切换失败回滚/中继瞬断兜底）：load 以失败收尾时退避自动重试，
        // 不必等用户点「重试」；成功收尾则复位预算并撤销挂起的重试
        if loadFailure != nil {
            scheduleAutoRetry()
        } else {
            autoRetryCount = 0
            autoRetryTask?.cancel()
        }
        // —— P0 伴生段：chips/审批/面板投影（多为内存快照读，不再阻塞消息区）——
        contextUsage = await store.sessionContextUsage(in: conversationID)
        // 要求 5：workflow 只读投影（带内缓存命中为纯内存读；无数据不渲染）
        workflowRuns = await store.workflowRuns(in: conversationID)
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            UserDefaults.standard.set(
                workflowRun.map { "name=\($0.name) status=\($0.rawStatus) nodes=\($0.nodes.count) actors=\($0.actors.count)" } ?? "nil",
                forKey: "diag.wf.result")
        }
        if isReadOnly, !messages.isEmpty {
            // 精确判定优先（快照尾窗 firstRowId【实证·上游仓 snapshot.ts:511-520】——
            // window 首行 == firstRowId ⇔ 已到顶，无更早即不显「加载更早」入口）；
            // nil（旧桌面/平数组形未携）回退探针语义 = 可能有更早，loadOlder 探测回收
            if let hasOlder = await store.hasOlderRows(in: conversationID) {
                canLoadOlder = hasOlder
            } else {
                canLoadOlder = true
            }
            modelSelection = await store.modelSelectionView()
            workspaceConfig = await store.workspaceConfig()
            await refreshThoughtLevels()
        }
        await refreshPendingInteractions()
        await refreshPanels()
        // —— P0 后台段：仅元数据未命中时才全量拉 conversations() 对账，避免每次进会话
        // 触发 26 区任务索引与跨区订阅风暴；已读上报照常后台执行 ——
        backgroundLoadTask?.cancel()
        let needConversationLookup = conversation == nil
        backgroundLoadTask = Task { [weak self] in
            guard let self else { return }
            if needConversationLookup {
                let all = await self.store.conversations()
                if let found = all.first(where: { $0.id == self.conversationID }) {
                    self.conversation = found
                }
            }
            await self.store.markRead(conversationID: self.conversationID)
        }
        // 诊断钩子：-ZCodeDiagLoadOlder 自动探测一次向上分页（「加载更早消息不生效」取证）
        // 在首帧补页之前跑（补页会占 loadOlder 单飞位，探测自身会 no-op 失真）
        if ProcessInfo.processInfo.arguments.contains("-ZCodeDiagLoadOlder"), isReadOnly, !messages.isEmpty {
            let before = messages.count
            await loadOlder()
            try? await Task.sleep(nanoseconds: 500_000_000) // messagesReplaced 经 observe 异步回灌
            UserDefaults.standard.set(
                "before=\(before) after=\(messages.count) canLoadOlder=\(canLoadOlder) isLoadingOlder=\(isLoadingOlder)",
                forKey: "diag.loadolder")
        }
        // 「最近 ~200 条先行」首帧后补一页（用户裁决 2026-11-26）：首帧 = 订阅快照尾窗
        // （上游 wire 恒 ≤60 行【实证·上游仓 snapshotTailWindowRows=60 + wire 快照
        // conversationWireSnapshot slice】），立即上屏；此处后台补拉一页 rowsRange
        // （limit≤200）凑满 ~200 行档——不阻塞首帧、loadOlder 单飞防重入、失败不弹错误
        // 态（上翻入口仍在）。此后历史交给上翻逐页（滚顶自动触发已在场 ChatView:744）。
        // 目标/计划/workflow/子代理/后台任务面板数据源 = 快照 state 投影（A 区顶层字段，
        // snapshot.ts:560-592），与 rows 尾窗独立——行窗口化不影响它们（refreshPanels
        // 全走 store state 快照读）；行派生组件（待办胶囊/回合分组/待办卡）只消费已加载窗口。
        if canLoadOlder, isReadOnly {
            Task { [weak self] in await self?.loadOlder() }
        }
    }

    // MARK: 消息区自动恢复（切换失败/瞬断兜底链）

    /// load 失败后的退避自动重试预算与挂起任务。场景：工作区切换在途会中断全部在途
    /// RPC（RelayChannelClient.switchBridgeWorkspace 按重连同口径失败）——切换失败
    /// 回滚虽会重发 eventListen（订阅存活则快照自动回流、loadFailure 随
    /// messagesReplaced 清除），但订阅本身在切换窗口被打断时无人重新触发订阅/rows
    /// 拉取，消息区只能停在错误态等手动重试；此处 1.2s/3s 两轮退避自动重入，仍失败
    /// 保持错误态供手动重试（AGENTS §5.8 中继瞬断 1.2s 退避重试同口径）。
    private var autoRetryCount = 0
    private var autoRetryTask: Task<Void, Never>?
    private let autoRetryLimit = 2

    /// 后台补齐任务（P0 首屏提速：跨区任务索引聚合 + 已读上报移出首屏链路；
    /// 重入 load 时取消旧任务避免重复聚合）
    private var backgroundLoadTask: Task<Void, Never>?

    private func scheduleAutoRetry() {
        guard isReadOnly, autoRetryCount < autoRetryLimit else { return }
        autoRetryCount += 1
        let delayNanos: UInt64 = autoRetryCount == 1 ? 1_200_000_000 : 3_000_000_000
        autoRetryTask?.cancel()
        autoRetryTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: delayNanos)
            guard let self, !Task.isCancelled else { return }
            // 已恢复（订阅回流清 loadFailure）或正在加载（新一轮 load 在途）则放弃
            guard self.loadFailure != nil, !self.isLoading else { return }
            await self.reloadAfterFailure()
        }
    }

    /// 错误态重试（消息区错误卡「重试」钮）：直重入 load()——store 侧订阅守卫对失败
    /// 态放行（仅成功订阅去重）、rows 空表重新分页拉取；期间 isLoading 置位呈加载态。
    /// 手动重试重置自动重试预算（用户显式要求 = 新一轮兜底）。
    /// 连接恢复换源（store 身份变化）由 ChatView .task(id:) 重建 VM 自动兜底。
    func retryLoad() async {
        guard loadFailure != nil else { return }
        autoRetryCount = 0
        await reloadAfterFailure()
    }

    /// 重入 load（手动/自动共用；自动路径不重置预算——重试仍失败继续按退避计次）
    private func reloadAfterFailure() async {
        loadFailure = nil
        isLoading = true
        await load()
    }

    /// 订阅数据层事件（流式输出逐字经此刷新）
    func observe() async {
        for await event in store.observeConversations() {
            // 会话级模型选择随 state delta 到达（便宜：内存字典读），逐事件覆盖
            await refreshSessionModelOverlay()
            // 协作模式桌面投影（state.config.mode）同口径逐事件覆盖
            await refreshCollaborationModeProjection()
            // 投影错误（control.lastError）与 provider 重试态逐事件覆盖——
            // 用户报障「执行错误在 app 端无显示」的直接接线点
            await refreshSessionError()
            switch event {
            case .conversationsReplaced(let list):
                if let match = list.first(where: { $0.id == conversationID }) {
                    conversation = match
                }
            case .conversationUpdated(let updated) where updated.id == conversationID:
                conversation = updated
            case .messagesReplaced(let id, let replaced) where id == conversationID:
                liveMessageMutationGeneration &+= 1
                messages = replaced
                // 服务端反馈态种子（行增量回流含 feedback 时刷新点赞高亮）
                syncFeedbackFromMessages()
                // 帧已抵达 = 订阅存活：清除失败态（重试成功/自动恢复共用此口）
                if !replaced.isEmpty { loadFailure = nil }
                if ProcessInfo.processInfo.arguments.contains("-ZCodeDiagLoadOlder") {
                    UserDefaults.standard.set("delivered \(replaced.count)", forKey: "diag.loadolder.delivered")
                }
                contextUsage = await store.sessionContextUsage(in: conversationID)
            case .messageAppended(let id, let message) where id == conversationID:
                liveMessageMutationGeneration &+= 1
                if !messages.contains(where: { $0.id == message.id }) {
                    messages.append(message)
                }
                // 新行 = revision 前进：仅清已显示 hint，不取消在途预测/防抖——取消会让
                // 有活动期间永远不出 hint（v1.39 E2E 实测）；在途结果仍受 requestId +
                // 草稿快照双重校验（spec「不是最新的就丢弃」由这两道守卫承担）
                clearInputHintDisplay()
            case .messageUpdated(let id, let message) where id == conversationID:
                liveMessageMutationGeneration &+= 1
                if let index = messages.firstIndex(where: { $0.id == message.id }) {
                    messages[index] = message
                    syncFeedbackFromMessages()
                }
            default:
                break
            }
            // 任意事件后轻量刷新待审批投影（state.updated 无独立事件语义）
            await refreshPendingInteractions()
            // workflowRun.updated 带内事件无独立语义，随事件轻量刷新（缓存命中为内存读）
            workflowRuns = await store.workflowRuns(in: conversationID)
            // 面板投影随事件轻量刷新（panelStateUpdated/快照/任意行事件统一口径）
            await refreshPanels()
            // diag：首条 workflowRun 到达后自动发一次面板控制命令（一发即止）
            if let action = pendingPanelControl, workflowRun != nil, isReadOnly {
                pendingPanelControl = nil
                await firePanelControl(action)
            }
        }
    }

    /// diag 控制命令实发（pause/resume/cancel/text）——回执落 diag.wf.control 供取证
    private func firePanelControl(_ action: String) async {
        guard let run = workflowRun else { return }
        var ack: JSONValue?
        var note = ""
        switch action {
        case "pause": ack = await store.setGoalPaused(true, conversationID: conversationID)
        case "resume": ack = await store.setGoalPaused(false, conversationID: conversationID)
        case "cancel": ack = await store.cancelWork(conversationID, workId: run.workId ?? run.id)
        case "text":
            let delivered = await store.send("[面板验证] envelope 链路回归 \(Int(Date().timeIntervalSince1970))", in: conversationID)
            note = "delivered=\(delivered)"
        case "switchmodel":
            // 零干扰 CAS 验证：默认切到当前模型+当前思考档（桌面无变化）；
            // -ZCodeDiagSwitchModelTo <model> / -ZCodeDiagSwitchThoughtTo <level> 可指定
            // 目标以复现真实切换的拒绝原因
            var current = modelSelection
            if current == nil {
                current = await store.modelSelectionView()
            }
            if let selection = current {
                let args = ProcessInfo.processInfo.arguments
                func argValue(_ flag: String) -> String? {
                    guard let i = args.firstIndex(of: flag), i + 1 < args.count else { return nil }
                    return args[i + 1]
                }
                let targetModel = argValue("-ZCodeDiagSwitchModelTo") ?? selection.activeModel ?? ""
                let provider = selection.provider(forRowKey: nil, model: targetModel) ?? ""
                let thought = argValue("-ZCodeDiagSwitchThoughtTo") ?? selection.activeThoughtLevel
                ack = await store.switchModelConfig(
                    conversationID,
                    provider: provider,
                    model: targetModel,
                    thought: thought)
                note = "target=\(targetModel) provider=\(provider) thought=\(thought ?? "nil") thoughts=\(selection.thoughtLevels)"
            }
        default: break
        }
        UserDefaults.standard.set(
            "\(action) workId=\(run.workId ?? run.id) \(note) ack=\(String(describing: ack).prefix(500))",
            forKey: "diag.wf.control")
        UserDefaults.standard.synchronize()
    }

    /// 待处理交互投影刷新（连接态；演示态空。「稍后处理」本地遮罩在此过滤——
    /// 仅 UI 层，store 原始投影不动）
    func refreshPendingInteractions() async {
        guard isReadOnly else { return }
        let all = await store.pendingInteractionList(in: conversationID)
        var merged = all.filter { !snoozedInteractionIds.contains($0.id) }
        // 盖章停驻（motion-spec）：ACK 权威成功后卡面落印并停驻 700ms——投影已撤
        // 但停驻未满的卡由本地副本顶住（snooze 遮罩同款口径，store 投影不动）；
        // 期满由 beginStampIfAuthoritative 的摘除 Task 收卡，桌面回流与本地停驻互不等待
        for hold in stampHolds.values
        where !merged.contains(where: { $0.id == hold.interaction.id }) {
            merged.append(hold.interaction)
        }
        pendingInteractions = merged
        runtimeInitialization = await store.runtimeInitialization(in: conversationID)
        // G24：MCP 准入快照随交互刷新同步（读取面在 store，快照/state.updated 双路到达）
        workspaceMcpAdmission = await store.workspaceMcpAdmission(in: conversationID)
    }

    /// 盖章停驻窗口（E2E 验证钩子 -ZCodeE2EStampHold：拉长到 5s 供 XCUITest
    /// 断言印在场；默认 700ms = motion-spec 停驻口径。XCUITest 快照延迟在重载
    /// 环境下 ≥1s，700ms 停驻窗会被整体错过——断言用例须携带该参数）
    static var stampHoldNanos: UInt64 {
        ProcessInfo.processInfo.arguments.contains("-ZCodeE2EStampHold")
            ? 5_000_000_000 : 700_000_000
    }

    /// ACK 权威成功 → 置盖章停驻并排期满摘除；失败/未知态不落印（U-5：印是
    /// 权威成功专属——accepted/duplicate/noop 落印，rejected/stale/failed/缺席不落）
    private func beginStampIfAuthoritative(
        _ interaction: RemotePendingInteraction, ack: JSONValue?, approved: Bool
    ) {
        guard let ack, CommandAck(ack).isAuthoritativeSuccess else { return }
        // 去重：同一交互首次权威成功定案——重试 tap 的 duplicate ack 不重置停驻
        // （否则 tapUntil 类重试循环会让卡片永不离场）
        guard stampHolds[interaction.id] == nil else { return }
        stampHolds[interaction.id] = StampHold(interaction: interaction, approved: approved)
        let id = interaction.id
        Task {
            try? await Task.sleep(nanoseconds: Self.stampHoldNanos)
            stampHolds[id] = nil
            await refreshPendingInteractions()
        }
    }

    /// 审批卡决议（A-3：权限族 answer={optionId}——四族 allowOnce/allowAlways/
    /// rejectOnce/rejectAlways 由 UI 按服务端 options 组合拼好传入）。
    /// G21：feedback = 拒绝时可选反馈原文（非空才携带 answer.freeText——键名权威
    /// command.ts:317【实证·上游仓】；web PermissionDialog.tsx:680-703 同映射）。
    /// 返回失败文案（nil = 成功/已受理；未送达与拒绝均如实透出，U-5 同口径）。
    /// 权威成功 → 盖章停驻（朱印「照办」/墨印「不准」，motion-spec R-5）
    @discardableResult
    func decide(
        _ interaction: RemotePendingInteraction, optionId: String, approved: Bool,
        feedback: String? = nil
    ) async -> String? {
        var answer: [String: JSONValue] = ["optionId": .string(optionId)]
        if let feedback = feedback?.trimmingCharacters(in: .whitespacesAndNewlines),
           !feedback.isEmpty {
            answer["freeText"] = .string(feedback)
        }
        let ack = await store.resolveInteractionRaw(
            conversationID,
            interactionId: interaction.id,
            answer: .object(answer))
        recordControlDiag("resolve optionId=\(optionId)", workId: interaction.id, ack: ack)
        beginStampIfAuthoritative(interaction, ack: ack, approved: approved)
        await refreshPendingInteractions()
        return Self.controlFeedback(ack, verb: String(localized: "审批"))
    }

    /// 计划审批载荷构造（对齐上游 CLI interaction-broker.ts:457-476, 551-598 与
    /// Web ElicitationDialog.tsx:272-303）：
    /// - 批准：{ action: "accept", content: { answers: { [q]: "approve" }, answer_0: "approve", answer: "approve" } }
    ///   （缺 content 时 CLI 会判 deny！）
    /// - 带意见驳回：{ action: "accept", content: { answers: { [q]: feedback }, answer_0: feedback, answer: feedback } }
    ///   （走 decline 会被 CLI 丢弃 freeText！）
    /// - 无意见驳回：{ action: "decline" }
    static func buildPlanApprovalAnswer(
        action: String,
        feedback: String? = nil,
        question: String? = nil
    ) -> JSONValue {
        let promptKey: String = {
            let trimmed = question?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return trimmed.isEmpty ? "Review this implementation plan." : trimmed
        }()
        if action == "accept" {
            let approve = JSONValue.string("approve")
            return .object([
                "action": .string("accept"),
                "content": .object([
                    "answers": .object([promptKey: approve]),
                    "answer_0": approve,
                    "answer": approve,
                ]),
            ])
        }
        if let trimmed = feedback?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty {
            let val = JSONValue.string(trimmed)
            return .object([
                "action": .string("accept"),
                "content": .object([
                    "answers": .object([promptKey: val]),
                    "answer_0": val,
                    "answer": val,
                ]),
            ])
        }
        return .object(["action": .string("decline")])
    }

    /// 计划决议（ExitPlanMode）：走 buildPlanApprovalAnswer 构造权威载荷，返回失败文案。
    @discardableResult
    func decidePlan(
        _ interaction: RemotePendingInteraction, action: String, feedback: String? = nil
    ) async -> String? {
        let answer = Self.buildPlanApprovalAnswer(
            action: action,
            feedback: feedback,
            question: interaction.questions.first?.question)
        let ack = await store.resolveInteractionRaw(
            conversationID,
            interactionId: interaction.id,
            answer: answer)
        recordControlDiag("planResolve action=\(action)", workId: interaction.id, ack: ack)
        beginStampIfAuthoritative(interaction, ack: ack, approved: action == "accept")
        await refreshPendingInteractions()
        return Self.controlFeedback(ack, verb: String(localized: "计划决议"))
    }

    /// userInput / AskUserQuestion / MCP elicitation 应答（上游 resolveInteraction：
    /// 单题走 optionId/freeText；多题/表单走 action:"accept" + content）。
    /// action:"cancel"（跳过）不是批准决议——不落印。
    @discardableResult
    func resolveUserInput(_ interaction: RemotePendingInteraction, answer: JSONValue) async -> String? {
        let ack = await store.resolveInteractionRaw(
            conversationID,
            interactionId: interaction.id,
            answer: answer)
        recordControlDiag("userInput resolve", workId: interaction.id, ack: ack)
        if answer["action"]?.stringValue != "cancel" {
            beginStampIfAuthoritative(interaction, ack: ack, approved: true)
        }
        await refreshPendingInteractions()
        return Self.controlFeedback(ack, verb: String(localized: "回答"))
    }

    // MARK: workspace hook 信任审核（web 对齐：respond/request/revoke；返回失败文案，
    // nil = 成功/已受理——与 decide/decidePlan 同口径）

    /// 信任所选审核项（respondWorkspaceHookReview decision:{action:'trust_selected',
    /// reviewItemIds}，web 实证唯一 action）。权威成功 → 盖章停驻（朱印「照办」）；
    /// 成功后卡片由桌面 pendingInteractions 回流撤下（refresh 兜底）。
    @discardableResult
    func trustWorkspaceHooks(
        _ interaction: RemotePendingInteraction, reviewItemIds: [String]
    ) async -> String? {
        let ack = await store.respondWorkspaceHookReview(conversationID, reviewItemIds: reviewItemIds)
        recordControlDiag("hookTrust ids=\(reviewItemIds.count)", workId: interaction.id, ack: ack)
        beginStampIfAuthoritative(interaction, ack: ack, approved: true)
        await refreshPendingInteractions()
        return Self.controlFeedback(ack, verb: String(localized: "信任"))
    }

    /// 重新请求审核（requestWorkspaceHookReview；payload 缓存不在场/无 digest 时
    /// 远端实现返回 nil → 如实提示，不虚构「已请求」）
    @discardableResult
    func requestWorkspaceHookReview() async -> String? {
        let ack = await store.requestWorkspaceHookReview(conversationID)
        recordControlDiag("hookReviewRequest", workId: nil, ack: ack)
        return Self.controlFeedback(ack, verb: String(localized: "请求审核"))
    }

    /// 撤销已信任 hook 项（revokeWorkspaceHookTrust；写桌面信任账本——UI 侧确认
    /// 弹层后才可调用本方法）
    @discardableResult
    func revokeWorkspaceHookTrust(reviewItemIds: [String]) async -> String? {
        let ack = await store.revokeWorkspaceHookTrust(conversationID, reviewItemIds: reviewItemIds)
        recordControlDiag("hookRevoke ids=\(reviewItemIds.count)", workId: nil, ack: ack)
        await refreshPendingInteractions()
        return Self.controlFeedback(ack, verb: String(localized: "撤销信任"))
    }

    /// 桌面端模型选择变化流（model-selection.onDidChange 驱动 chips 刷新 + 思考档词表重查）
    func observeModelSelection() async {
        for await info in store.observeModelSelection() {
            if let info {
                // 护栏窗口内 workspace getView 整构替换会把乐观选择回闪成旧值
                //（getView 与会话级 state 双源，旧快照在途时同坑）：清单/词表取新
                // info，选择三元组保留本地值，3s 后桌面权威源接管
                if let last = lastLocalModelSwitch,
                   Date().timeIntervalSince(last.at) < 3,
                   !(info.activeModel == last.model && info.activeThoughtLevel == last.thought),
                   let current = modelSelection {
                    var merged = info
                    merged.activeModel = current.activeModel
                    merged.activeThoughtLevel = current.activeThoughtLevel
                    merged.activeProviderId = current.activeProviderId
                    modelSelection = merged
                } else {
                    modelSelection = info
                }
                await refreshThoughtLevels()
                await refreshSessionModelOverlay()
            }
        }
    }

    /// getView 首击失败的手动重试（连接态只读兜底 pills 点按触发；用户多次报障
    /// 「模型/思考等级不能选是 bug」——getView 失败不得终态化为只读）。成功即回填
    /// chips（store 成功路径亦 yield 进 observeModelSelection 流，两路幂等）。
    /// 判据是 hasSelectableModels 而非 != nil：overlay 在 getView 失败时会种出
    /// 「非 nil 但空」的实例（chips 可显示、面板零行）——按非 nil 短路会死锁到重连
    /// （2026-10-08 报障「对话框模型选不了」根因）
    func retryModelSelection() async -> Bool {
        guard isReadOnly else { return modelSelection?.hasSelectableModels == true }
        if modelSelection?.hasSelectableModels == true { return true }
        guard let info = await store.modelSelectionView(), !info.models.isEmpty else { return false }
        modelSelection = info
        await refreshThoughtLevels()
        return true
    }

    /// 会话级模型选择覆盖（用户报障「桌面改了手机不同步」：桌面 composer 改的是
    /// state.modelSelection——会话级，不走 workspace 级 onDidChange；以 state 为
    /// 权威源覆盖 chips 显示，词表/套餐分组仍取 getView）
    func refreshSessionModelOverlay() async {
        guard isReadOnly,
              let session = await store.sessionModelSelection(in: conversationID) else { return }
        if modelSelection == nil {
            modelSelection = await store.modelSelectionView() ?? ModelSelectionInfo()
        }
        // 会话级权威 provider 灌入 activeProviderId（2026-10-09 真机报障「模型/思考
        // 强度不可选但继承正常」根因：getView 失败/空回执时 overlay 种出的实例
        // activeProviderId 恒空 → provider 解析空串 → switchModelConfig 必被桌面拒
        // （provider 必填【实证·上游仓 command.ts:211】）——思考档切换/重选当前模型
        // 全灭。state.modelSelection.providerId 是桌面当前绑定的权威事实，置入后
        // 同模型切换无需 getView；getView 之后成功则以回执值覆盖，无双源冲突）
        if let provider = session.provider {
            modelSelection?.activeProviderId = provider
        }
        // 未知态待定期：首个投影即定案（桌面真态说话），清失败行后走统一覆盖
        if pendingUnknownModelSelection {
            pendingUnknownModelSelection = false
            modelSwitchFailureText = nil
        }
        // 乐观切换护栏（3s）：ack 已权威成功但增量未达（忙 turn 时可滞后到分钟级
        // ——2026-10-09 真机 14:08 实证），旧值投影不回闪；窗口过后桌面权威源接管
        if let last = lastLocalModelSwitch,
           Date().timeIntervalSince(last.at) < 3,
           !(session.model == last.model && session.thought == last.thought) {
            return
        }
        guard modelSelection?.activeModel != session.model
            || modelSelection?.activeThoughtLevel != session.thought else { return }
        modelSelection?.activeModel = session.model
        modelSelection?.activeThoughtLevel = session.thought
        await refreshThoughtLevels()
    }

    /// 向上分页：滚动触顶（顶部「加载更早消息」）拉更早历史，拼接去重在 Store 内完成。
    /// 失败与「没有更早」区分（2026-10-07）：失败保留入口供再试 + 透出失败文案
    func loadOlder() async {
        guard isReadOnly, !isLoadingOlder else { return }
        isLoadingOlder = true
        defer { isLoadingOlder = false }
        canLoadOlder = await store.loadOlder(conversationID: conversationID)
        olderLoadFailureText = canLoadOlder
            ? nil : await store.conversationLoadFailure(in: conversationID)
        if olderLoadFailureText != nil {
            canLoadOlder = true // 失败 ≠ 没有更早：保留入口（此前静默收起，P2）
        }
        // 顶部插入无法用尾部 append 事件语义表达：直读 Store 全量对齐（事件通道仅作兜底）
        messages = await store.messages(in: conversationID)
        syncFeedbackFromMessages()
    }

    /// 发送可用：允许纯文本、纯附件（有 committed 附件即可发，对齐 web submission.ts:36）或文本+附件；
    /// 存在上传中/失败附件时由 uploads.blocksSend 禁发；runtimeInitialization 非 ready 时禁发。
    var canSend: Bool {
        let hasText = !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        return runtimeReady && (hasText || !uploads.isEmpty) && !uploads.blocksSend
    }

    var runtimeReady: Bool {
        runtimeInitialization?.isBlocking != true
    }

    /// U-6：最近一次 send 未送达时回填的文本（nil = 最近一次发送成功，或未真正
    /// 发出——空稿/附件未就绪等本地 guard 路径不算「未送达」，附件失败走
    /// uploads.firstFailureText 通道）。composer 据此渲染持久错误行 + 重试钮。
    var lastSendUndeliveredText: String?

    /// 最近一次 sendText 桌面拒因（nil = 无在案——UI 错误行走泛化「未送达」文案；
    /// rejected 回执此前被当「任务已发送」假成功，拒因上屏是 2026-10-07 修复面）
    func lastSendRejectionText() async -> String? {
        await store.sendRejectionText(in: conversationID)
    }

    /// 发送（P1-2 投递联动）：按当前投递模式携带 requestedDelivery——now 档恒携
    /// "startNow"（A-2 修正，见 requestedDeliveryKey），queue/guide 随 sendText
    /// 走对应 admission。返回是否送达（false=未送达，连接中断或桌面拒收）。
    /// U-6：失败时草稿回填（仅当用户尚未重新输入——失败时刻 draft 为空才写回，
    /// 避免覆盖新输入）并记 lastSendUndeliveredText 供 composer 错误行。
    // MARK: 斜杠命令菜单（composer 输入 "/" 触发；web 同构——桌面 config 下发 + 内建集）

    /// 内建命令（web sX 解析器实证集合 + ZCode 桌面自带技能命令；桌面
    /// slashCommands 之外的兜底——web 端 /goal 为硬编码内建项 uHe，/plan /compact
    /// 为 sX 客户端拦截语义；/workflow 为桌面本体技能命令（用户 2026-10-06 截图
    /// 实证其桌面 composer 有该项），移动端原文直发由桌面 agent 解释）
    private static let builtinSlashCommands: [WorkspaceConfigInfo.SlashCommand] = [
        .init(name: "goal", description: String(localized: "设定/替换会话目标：/goal 目标文本")),
        .init(name: "plan", description: String(localized: "切换计划模式并发送任务：/plan 任务描述")),
        .init(name: "workflow", description: String(localized: "运行工作流：/workflow 任务描述")),
        .init(name: "compact", description: String(localized: "压缩会话上下文")),
    ]

    /// 合并命令面：内建在前 + 桌面 config 下发（workspace-config 帧 slashCommands，
    /// 同名去重；数据缺席时仍呈现内建三项——/goal 等是客户端拦截命令不依赖桌面清单）
    var slashMenuCommands: [WorkspaceConfigInfo.SlashCommand] {
        Self.mergedSlashCommands(config: workspaceConfig)
    }

    /// 静态合并（NewConversationSheet slash 建议同源复用——sheet 无 viewModel）
    static func mergedSlashCommands(config: WorkspaceConfigInfo?) -> [WorkspaceConfigInfo.SlashCommand] {
        var merged = builtinSlashCommands
        for command in config?.slashCommands ?? []
        where !merged.contains(where: { $0.name == command.name }) {
            merged.append(command)
        }
        return merged
    }

    /// 斜杠命令下发反馈行（/goal /plan /compact 结果一行提示；成功失败都提示——
    /// 命令语义非即时可见，与 setSubagentModel「已下发」口径一致；3s 自动清除）
    var slashCommandHint: String?
    private var slashHintClearTask: Task<Void, Never>?

    func showSlashHint(_ text: String) {
        slashHintClearTask?.cancel()
        slashCommandHint = text
        slashHintClearTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { self?.slashCommandHint = nil }
        }
    }

    /// 斜杠意图（web sX 解析器同构的客户端拦截子集；未命中返回 nil = 原文直发，
    /// 由桌面 agent 解释——/workflow 等桌面命令即走此路）
    enum SlashIntent: Equatable {
        case goal(objective: String)
        case resumeGoal
        case emptyGoal
        case unsupportedGoal(action: String)
        case plan(task: String)
        case compact
    }

    nonisolated static func parseSlashIntent(_ raw: String) -> SlashIntent? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("/") else { return nil }
        let parts = trimmed.dropFirst()
            .split(separator: " ", maxSplits: 1).map(String.init)
        let name = (parts.first ?? "").lowercased()
        let arg = parts.count > 1
            ? parts[1].trimmingCharacters(in: .whitespacesAndNewlines) : ""
        switch name {
        case "goal", "target":
            // submission.ts:41-50 同构（ZCode v4.2.0）：空目标 → .emptyGoal；resume → .resumeGoal；
            // pause/clear/show → .unsupportedGoal；replace 无正文 → .emptyGoal。
            guard !arg.isEmpty else { return .emptyGoal }
            let goalWords = arg.split(separator: " ", maxSplits: 1).map(String.init)
            let firstWord = goalWords.first?.lowercased() ?? ""
            if firstWord == "resume" { return .resumeGoal }
            if ["pause", "clear", "show"].contains(firstWord) {
                return .unsupportedGoal(action: firstWord)
            }
            // /goal replace <文本> → 替换 = 直接下发新目标（web 同构：首词整词匹配，
            // "replaces" 等前缀撞词不得误剥；裸 replace 无正文归 .emptyGoal）
            if firstWord == "replace" {
                guard goalWords.count > 1 else { return .emptyGoal }
                let replaced = goalWords[1].trimmingCharacters(in: .whitespacesAndNewlines)
                guard !replaced.isEmpty else { return .emptyGoal }
                return .goal(objective: replaced)
            }
            return .goal(objective: arg)
        case "plan":
            return .plan(task: arg) // 空任务 = 仅切模式（web planShortcut !task → sent）
        case "compact", "compress":
            return .compact
        default:
            return nil
        }
    }

    // MARK: composer 触发候选面（2026-11-26 web promptInputTriggers 对位：
    // `/` 命令 + `$` 技能 + `#` 会话 + `@` 插件+文件；数据源 = 手机 allowlist 频道）

    /// 触发候选解析（web promptInputTriggers.ts ACTIVE_TRIGGER_RE 移动子集）。
    ///
    /// **2026-11-28 根修「slash command 只有会话一开始才生效」**：原实现只看
    /// `draft.first`，于是 `/` 在句中出现（如「先看 /plan 再…」）永不触发；web 是
    /// **文本任意位置**都可触发（触发符前须是行首或空白，后接 token 字符直到空格）。
    ///
    /// 现语义（对齐 web）：
    /// - 取**最后一个**未以空白收尾的 token（= 用户正在输入的那段）；
    /// - 该 token 首字符 ∈ {/,$,#,@}，且其后全为 token 字符（字母数字 `.` `_` `-`）；
    /// - 触发符前必须是**行首或空白**（`a/b` 这种路径斜杠不触发——web 同约束）。
    ///
    /// 裸触发符返回空 query（web 空查询呈现全量候选同构）。nonisolated 纯函数供
    /// ChatView 与单测共用。
    /// 该行是否是其回合内**最后一条** assistantText（web `item.latest` 同义）。
    ///
    /// 只看「后面还有没有同轮 assistantText」：中间段返回 false（不渲染赞/踩/Fork），
    /// 轮尾段返回 true。同一条助手消息被工具卡打断后仍算同轮的下一个文本段，
    /// 与 web render unit 切分一致。
    static func isLatestAssistantText(in messages: [ChatMessage], at index: Int) -> Bool {
        guard messages.indices.contains(index) else { return false }
        guard messages[index].rowKind == "assistantText" else { return false }
        var cursor = index + 1
        while cursor < messages.count {
            let next = messages[cursor]
            if next.role == .user { return true }                // 新一轮开始
            if next.rowKind == "assistantText" { return false }  // 后面还有正文段
            cursor += 1
        }
        return true
    }

    /// 判定字符是否为中文/CJK 标点边界（上游 promptInputTriggers.ts:44-45 允许汉字/全角标点后直接 `@`）
    nonisolated static func isCjkTriggerBoundary(_ ch: Character) -> Bool {
        for scalar in ch.unicodeScalars {
            let v = scalar.value
            if (0x4E00...0x9FFF).contains(v)
                || (0x3400...0x4DBF).contains(v)
                || (0x20000...0x2A6DF).contains(v)
                || (0x3000...0x303F).contains(v)
                || (0xFF00...0xFFEF).contains(v) {
                return true
            }
        }
        return false
    }

    /// 定位草稿尾部触发 token 的起始索引（与 parseComposerTrigger 同口径，支持汉字后直接 `@` 与 `¥`/`￥`）
    nonisolated static func trailingTriggerStartIndex(in draft: String) -> String.Index? {
        guard !draft.isEmpty else { return nil }
        guard let last = draft.last, !last.isWhitespace else { return nil }
        // 反向扫描：遇到空白或触发符集合 {/, @, $, #, ¥, ￥} 即停，核对触发符前边界
        var idx = draft.endIndex
        while idx > draft.startIndex {
            let prev = draft.index(before: idx)
            let ch = draft[prev]
            if ch.isWhitespace { return nil }
            if ch == "/" || ch == "$" || ch == "#" || ch == "@" || ch == "¥" || ch == "￥" {
                if prev == draft.startIndex {
                    return prev
                }
                let before = draft[draft.index(before: prev)]
                if before.isWhitespace || (ch == "@" && isCjkTriggerBoundary(before)) {
                    return prev
                }
                return nil
            }
            idx = prev
        }
        return nil
    }

    nonisolated static func parseComposerTrigger(_ draft: String) -> (symbol: Character, query: String)? {
        guard let start = trailingTriggerStartIndex(in: draft) else { return nil }
        let token = draft[start...]
        guard let rawSymbol = token.first else { return nil }
        let symbol: Character = (rawSymbol == "¥" || rawSymbol == "￥") ? "$" : rawSymbol
        let query = token.dropFirst()
        if !query.isEmpty {
            let disallowed: Set<Character> = ["/", "@", "$", "#", "¥", "￥"]
            guard query.allSatisfy({ !$0.isWhitespace && !disallowed.contains($0) }) else { return nil }
        }
        return (symbol, query.lowercased())
    }

    /// U8：标准文件提及 Markdown 构造（逐字对齐上游 mentionMarkdown.ts:32-68）：
    /// `[label](./relative/path)`（目录末尾补 `/`；相对路径补 `./` 防 rehype-harden 误判自定义协议）。
    nonisolated static func buildFileMentionMarkdown(
        path: String,
        label: String? = nil,
        isDirectory: Bool = false,
        workspaceRoot: String? = nil
    ) -> String {
        var rel = path.trimmingCharacters(in: .whitespacesAndNewlines)
        if let root = workspaceRoot?.trimmingCharacters(in: .whitespacesAndNewlines), !root.isEmpty {
            let trimmedRoot = root.hasSuffix("/") ? String(root.dropLast()) : root
            if rel.hasPrefix(trimmedRoot + "/") {
                rel = String(rel.dropFirst(trimmedRoot.count + 1))
            }
        }
        if isDirectory {
            while rel.hasSuffix("/") || rel.hasSuffix("\\") { rel.removeLast() }
            rel += "/"
        }
        let hasPrefix = rel.hasPrefix("/") || rel.hasPrefix("./") || rel.hasPrefix("../") || rel.hasPrefix("#")
        let hasScheme: Bool = {
            guard let colon = rel.firstIndex(of: ":"), colon > rel.startIndex else { return false }
            let prefix = rel[..<colon]
            guard let first = prefix.first, first.isASCII && first.isLetter else { return false }
            return prefix.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "+" || $0 == "." || $0 == "-") }
        }()
        let normalizedDest = (hasPrefix || hasScheme) ? rel : "./\(rel)"
        let resolvedLabel: String = {
            if let label, !label.isEmpty { return label }
            let stripped = rel.hasSuffix("/") ? String(rel.dropLast()) : rel
            return stripped.split(whereSeparator: { $0 == "/" || $0 == "\\" }).last.map(String.init) ?? rel
        }()
        let escapedLabel = resolvedLabel
            .replacingOccurrences(of: "\\", with: "\\\\")
            .replacingOccurrences(of: "[", with: "\\[")
            .replacingOccurrences(of: "]", with: "\\]")
        let escapedDest = normalizedDest
            .replacingOccurrences(of: "\\", with: "\\\\")
            .replacingOccurrences(of: ">", with: "\\>")
        return "[\(escapedLabel)](\(escapedDest))"
    }

    /// 向草稿末尾追加提及 token，确保与已有非空白正文之间存在前导空格且尾部留空终止菜单。
    nonisolated static func appendMentionToken(_ token: String, to current: String) -> String {
        if current.isEmpty { return token + " " }
        if current.last?.isWhitespace == true { return current + token + " " }
        return current + " " + token + " "
    }

    /// `$` 技能候选（懒加载一次；面板唤起时拉，skills 频道 list）
    var triggerSkills: [SkillInfo] = []
    var triggerSkillsLoaded = false
    /// `@` 插件候选（懒加载一次；zcode-agent getPluginReferenceCatalog）
    var triggerPlugins: [PluginCatalogEntry] = []
    var triggerPluginsLoaded = false
    /// `#` 会话命中（query 防抖服务端检索；空 query 空 = 提示输入）
    var triggerSessions: [Conversation] = []
    var triggerSessionsLoading = false
    /// P-10：`/` 已保存工作流候选（懒加载一次；一键执行 createSession → startSavedWorkflow）
    var triggerSavedWorkflows: [SavedWorkflowSummary] = []
    var triggerSavedWorkflowsLoaded = false

    func loadTriggerSavedWorkflowsIfNeeded() async {
        guard !triggerSavedWorkflowsLoaded else { return }
        triggerSavedWorkflowsLoaded = true
        triggerSavedWorkflows = await store.listSavedWorkflows()
    }

    /// P-10：一键启动已保存工作流（走 store.startSavedWorkflow 两步式 createSession → startSavedWorkflow）
    func launchSavedWorkflow(_ workflow: SavedWorkflowSummary) async -> (sessionId: String?, failure: String?) {
        let ack = await store.startSavedWorkflow(nil, name: workflow.name, scope: workflow.scope, args: nil)
        recordControlDiag("startSavedWorkflow=\(workflow.name)", workId: workflow.name, ack: ack)
        if let failure = Self.controlFeedback(ack, verb: "startSavedWorkflow") {
            return (nil, failure)
        }
        let sid = ack?["sessionId"]?.stringValue
            ?? ack?["result"]?.objectValue?["sessionId"]?.stringValue
            ?? ack?["result"]?.objectValue?["session"]?.objectValue?["sessionId"]?.stringValue
        return (sid, nil)
    }

    func loadTriggerSkillsIfNeeded() async {
        guard !triggerSkillsLoaded else { return }
        triggerSkillsLoaded = true
        triggerSkills = await store.skills()
    }

    func loadTriggerPluginsIfNeeded() async {
        guard !triggerPluginsLoaded else { return }
        triggerPluginsLoaded = true
        triggerPlugins = await store.pluginCatalog()
    }

    func loadTriggerSessions(query: String) async {
        let trimmed = query.trimmingCharacters(in: .whitespaces)
        guard !trimmed.isEmpty else {
            triggerSessions = []
            return
        }
        triggerSessionsLoading = true
        triggerSessions = await store.searchSessions(trimmed)
        triggerSessionsLoading = false
    }

    /// 斜杠意图分发（send() 拦截入口）。成功：清稿 + 反馈行 + true；失败：回填草稿 +
    /// 反馈行（真实失败原因，不走 U-6「消息未送达」文案——命令非消息）+ true
    /// （U-6 通道留给消息未送达语义，避免误导）。
    private func dispatchSlashIntent(_ intent: SlashIntent, original text: String) async -> Bool {
        switch intent {
        case .emptyGoal:
            showSlashHint(String(localized: "请在 /goal 后输入目标内容。"))
            return false
        case .unsupportedGoal:
            showSlashHint(String(localized: "此处不支持该 Goal 命令，请使用 /goal <目标> 或 /goal resume。"))
            return false
        case .goal(let objective):
            if collaborationMode == "plan" {
                showSlashHint(String(localized: "Goal 无法在 Plan 模式下使用，请切换模式。"))
                return false
            }
            draft = ""
            let failure = await sendGoal(objective)
            if let failure {
                showSlashHint(failure)
                if draft.isEmpty { draft = text }
                return true
            }
            showSlashHint(String(localized: "目标已下发 · 桌面端将按新目标继续"))
            return true
        case .resumeGoal:
            if collaborationMode == "plan" {
                showSlashHint(String(localized: "Goal 无法在 Plan 模式下使用，请切换模式。"))
                return false
            }
            draft = ""
            let ack = await store.setGoalPaused(false, conversationID: conversationID)
            recordControlDiag("resume-goal", workId: nil, ack: ack)
            if let failure = Self.controlFeedback(ack, verb: "resume") {
                showSlashHint(failure)
                if draft.isEmpty { draft = text }
                return true
            }
            showSlashHint(String(localized: "已继续目标"))
            return true
        case .plan(let task):
            draft = ""
            // web planShortcut：先切 plan 模式再发任务。切换失败/未知态不再
            // fire-and-forget——任务以旧模式进桌面 = 用户看到的「/plan 没触发」
            // （2026-10-09 报障）：阻断发送、草稿回填；拒因已在常驻错误行
            // （collaborationModeFailureText），用户重试或改用 chip
            let modeFailure = await switchCollaborationMode("plan")
            if let modeFailure {
                showSlashHint(String(localized: "计划模式未切换 · 任务未发送"))
                if draft.isEmpty { draft = text }
                return true
            }
            guard !task.isEmpty else {
                showSlashHint(String(localized: "已切换计划模式"))
                return true
            }
            // 待发附件随任务（修复 2026-10-07「/plan + 附件发送后附件静默丢失」：
            // 此分支此前 attachments 恒 []，composer 附件滞留不发）。
            // §11.1#6：peek 不移除，成功才 clear——失败附件保留重发（此前
            // takeCommitted 在结果前消费，断线/拒收即永久丢已上传附件）
            guard await uploads.ensureAllCommitted() else {
                showSlashHint(uploads.firstFailureText ?? String(localized: "附件未就绪，未发送"))
                draft = text
                return true
            }
            let planAttachments = uploads.committedAttachments()
            let delivered = await store.sendWithAttachments(
                task, attachments: planAttachments,
                requestedDelivery: requestedDeliveryKey,
                modelSelection: pendingNewSessionSelection,
                in: conversationID)
            if delivered {
                uploads.clearCommitted(planAttachments)
                lastSendUndeliveredText = nil
                pendingNewSessionSelection = nil
                return true
            }
            // 任务未送达：走 U-6 标准通道（这是真消息丢失，回填保稿 + 持久错误行）
            draft = task
            lastSendUndeliveredText = task
            return false
        case .compact:
            draft = ""
            let result = await compactContextResult()
            showSlashHint(result.message)
            if !result.succeeded, draft.isEmpty {
                draft = text
            }
            return true
        }
    }

    /// sendText 投影 watchdog 相关：held 确认态（§11.2）——发送被暂停队列拦下时
    /// 暂存文本与 committed 附件，确认弹层可见；clear/keep 确认后携
    /// heldQueueDisposition 重发（取消则文本回草稿、附件留在待发条）
    var heldConfirmVisible = false
    var pendingHeldText: String?
    var pendingHeldAttachments: [OutgoingAttachment] = []

    @discardableResult
    func send() async -> Bool {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasAttachments = !uploads.isEmpty
        guard !text.isEmpty || hasAttachments else { return false }
        invalidateInputHint()
        heldConfirmVisible = false
        // 斜杠命令拦截（仅连接态且无待发附件——对齐 web submission.ts:36 有附件不拦截斜杠）
        if isReadOnly, !hasAttachments, let intent = Self.parseSlashIntent(text) {
            return await dispatchSlashIntent(intent, original: text)
        }
        // P1-1 发送联动：未完成附件先顺序补传（按钮禁用为主闸，此处为 onSubmit
        // 等旁路兜底）；仍有失败项则本次不发送（直发文本会丢附件），保留失败态
        guard await uploads.ensureAllCommitted() else { return false }
        // §11.1#6（2026-10-08 回归审核轮）：peek 不移除——失败保留附件重发（上游
        // 「成功才清空」语义；此前 takeCommitted 在投递结果前消费，中继断线/拒收
        // 时已上传附件静默消失，桌面侧 artifact 落盘但 ref 不可复用）
        let attachments = uploads.committedAttachments()
        guard !text.isEmpty || !attachments.isEmpty else { return false }
        draft = ""
        let delivered = await store.sendWithAttachments(
            text, attachments: attachments, requestedDelivery: requestedDeliveryKey,
            modelSelection: pendingNewSessionSelection,
            in: conversationID)
        if delivered {
            uploads.clearCommitted(attachments)
            lastSendUndeliveredText = nil
            // 会话前选择已随首条消息下发（一次性；失败保留供重试）
            pendingNewSessionSelection = nil
            if !text.isEmpty { recordPromptHistory(text) }
        } else {
            // 消息未送达：文本回填保稿；附件保留在待发条（committed 引用可复用，
            // 重试只发文本+引用不重传）
            if draft.isEmpty {
                draft = text
            }
            lastSendUndeliveredText = text
            // pendingCommandReplay 等效承载（web PendingCommandRecoveryBanner 同目标）：
            // 自动重发旧命令有「回执丢失但命令已上行」的双发歧义（§11.1 超时歧义口径）
            // ——iOS 既有「草稿回填 + 手动重试」更保守（新命令新 commandId，无双发风险），
            // 登记为设计差异；重连成功提示用户可重试（观察流驱动）
            if text == draft {
                lastSendUndeliveredText = text
            }
            // held 态（§11.2）：拒因为 heldQueueDispositionRequired / 确认过期
            // → 弹「清空/保留队列并发送」确认层（store 侧已置位标记）
            if await store.heldQueueConfirmationPending(in: conversationID) {
                pendingHeldText = text
                pendingHeldAttachments = attachments
                heldConfirmVisible = true
            }
        }
        return delivered
    }

    /// held 确认动作（§11.2）：clear=清空队列并发送 / keep=保留队列并发送；
    /// expectedHeldQueueItemIds 取确认时刻的快照队列（再 stale 则重新弹层）
    func confirmHeldSend(clearQueue: Bool) async {
        guard let text = pendingHeldText else { return }
        heldConfirmVisible = false
        let expectedIds = await store.queueHeldItemIds(in: conversationID)
        let delivered = await store.sendHeldConfirmed(
            text, attachments: pendingHeldAttachments,
            disposition: clearQueue ? "clearQueueAndSend" : "keepQueueAndSend",
            expectedHeldQueueItemIds: expectedIds,
            requestedDelivery: requestedDeliveryKey,
            modelSelection: pendingNewSessionSelection,
            in: conversationID)
        if delivered {
            uploads.clearCommitted(pendingHeldAttachments)
            pendingNewSessionSelection = nil
            pendingHeldText = nil
            pendingHeldAttachments = []
            lastSendUndeliveredText = nil
            draft = ""
        } else if await store.heldQueueConfirmationPending(in: conversationID) {
            heldConfirmVisible = true
        }
    }

    /// G-021：子代理只读转录加载（actor.sessionId → store 只读拉一页；页大小对齐
    /// 主会话初始 loadHistory 的 200 行）
    func storeActorTranscript(sessionId: String) async -> [ChatMessage] {
        await store.actorTranscript(sessionId: sessionId, limit: 200)
    }

    // MARK: 输入预测（3.17.2 ghost hint）

    /// 草稿变化触发（ComposerBar onChange）：防抖 ~700ms 后请求续写预测。每次变化
    /// 先清旧 hint（不再匹配当前草稿）；演示态/无能力门由 store 侧返 nil 兜底。
    func scheduleInputPrediction() {
        predictionDebounce?.cancel()
        inputHint = nil
        guard isReadOnly else { return }
        let snapshot = draft
        predictionDebounce = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 700_000_000)
            guard !Task.isCancelled else { return }
            await self?.requestInputPrediction(for: snapshot)
        }
    }

    private func requestInputPrediction(for snapshot: String) async {
        predictionRequestId += 1
        let requestId = "r-\(predictionRequestId)"
        let result = await store.inputPrediction(in: conversationID, draft: snapshot, requestId: requestId)
        // 过期丢弃（spec 手机端建议③⑤）：requestId 非最新 / 草稿已变 / 决策非 show
        guard requestId == "r-\(predictionRequestId)",
              draft == snapshot,
              let text = result?.topText else { return }
        inputHint = text
    }

    /// 点按采纳：续写拼到草稿尾部（spec：draft + text，不 trim——英文续写可空格起头）；清 hint。
    func acceptInputHint() {
        guard let text = inputHint else { return }
        draft += text
        inputHint = nil
    }

    /// 发送/新 revision/切会话：作废在途预测并清 hint（requestId 自增使迟到回包失配）。
    func invalidateInputHint() {
        predictionDebounce?.cancel()
        predictionRequestId += 1
        inputHint = nil
    }

    /// 仅清显示（不取消在途/防抖）：新行到达时 revision 前进，旧 hint 不该继续显示，
    /// 但用户草稿未变——在途预测仍可落地（spec 丢弃语义由 requestId/草稿校验承担）。
    func clearInputHintDisplay() {
        inputHint = nil
    }

    /// G-015：失败工具卡「重试」→ retryTurn 下发（行合成 id "row-<n>" 携 rowId；
    /// entityId 由工具卡渲染门槛保证在场，此处从 messages 反查补齐）。
    /// 回执如实反馈（2026-10-07：store 侧曾 `_ =` 丢弃回执，被拒纯静默——P2）
    func retryTurn(rowId: Int) async {
        guard rowId > 0 else { return }
        guard let message = messages.first(where: { $0.id == "row-\(rowId)" }),
              let entityId = message.toolCall?.entityId else { return }
        let ack = await store.retryTurn(conversationID, rowId: rowId, entityId: entityId)
        recordControlDiag("retry", workId: nil, ack: ack)
        if let failure = Self.controlFeedback(ack, verb: String(localized: "重试")) {
            inlineFailureText = failure
            lastRetryableCommand = { [weak self] in
                await self?.retryTurn(rowId: rowId)
            }
        }
    }

    func answerQuestion(_ reply: String) async {
        await store.answerQuestion(reply, in: conversationID, questionID: "pending")
    }
}

// MARK: - P1-2 composer 模式偏好持久化（协作模式 + 投递模式）
//
// ExecutionTargetStore 同构（ContextPicker.swift：per-conversation 键 + 全局默认，
// 写时双写）；值域白名单校验防手改 plist 的脏值逃过枚举。协作模式持久值为
// 「最近已知桌面真值」（投影 config.mode 回流同写，2026-10-09 起非纯本机偏好）；
// 投递模式兼作 send()
// requestedDelivery 的实参源——成功切换才写入，保证「UI 态 = 发送值」。
enum ComposerModeStore {
    /// 协作模式词表（switchCollaborationMode mode 值域【实证 web bundle】：
    /// `switchCollaborationMode:Ta({mode:La([\`build\`,\`edit\`,\`plan\`,\`yolo\`])})`；
    /// Qme 全集 build=Ask before changes / edit=Edit automatically / plan=Plan mode /
    /// yolo=Full access。原 plan/build 两档是早期口述子集——用户 2026-10-06
    /// 报「命令只有 plan 和 build」即此缺口）
    static let collaborationModes = ["build", "edit", "plan", "yolo", "guarded"]
    /// 投递模式词表（移动端三档。A-2：queue/guide 下发 setFollowupMode【实证 bundle
    /// 枚举】并随 sendText 走对应 admission；now 为纯本机档——不下发命令，
    /// send 恒携 requestedDelivery:"startNow"（sendText delivery 枚举【实证】））
    static let deliveryModes = ["now", "queue", "guide"]

    /// 默认 Build（web 同款：currentValue 兜底 \`build\`——bundle 模式选择器初值）
    static let collaborationDefault = "build"
    static let deliveryDefault = "now"

    private static func key(_ prefix: String, conversationID: String) -> String {
        "chat.\(prefix).\(conversationID)"
    }
    private static let collaborationDefaultKey = "chat.collabMode.default.v1"
    private static let deliveryDefaultKey = "chat.deliveryMode.default.v1"

    /// 该会话的协作模式；未单独选择过回退全局默认；再无则 Plan
    static func collaborationMode(for conversationID: String) -> String {
        valid(UserDefaults.standard.string(forKey: key("collabMode", conversationID: conversationID)),
              collaborationModes)
            ?? valid(UserDefaults.standard.string(forKey: collaborationDefaultKey), collaborationModes)
            ?? collaborationDefault
    }

    static func setCollaborationMode(_ mode: String, conversationID: String) {
        UserDefaults.standard.set(mode, forKey: key("collabMode", conversationID: conversationID))
        UserDefaults.standard.set(mode, forKey: collaborationDefaultKey)
    }

    /// 该会话的投递模式；未单独选择过回退全局默认；再无则立即发送
    static func deliveryMode(for conversationID: String) -> String {
        valid(UserDefaults.standard.string(forKey: key("deliveryMode", conversationID: conversationID)),
              deliveryModes)
            ?? valid(UserDefaults.standard.string(forKey: deliveryDefaultKey), deliveryModes)
            ?? deliveryDefault
    }

    static func setDeliveryMode(_ mode: String, conversationID: String) {
        UserDefaults.standard.set(mode, forKey: key("deliveryMode", conversationID: conversationID))
        UserDefaults.standard.set(mode, forKey: deliveryDefaultKey)
    }

    private static func valid(_ value: String?, _ allowed: [String]) -> String? {
        guard let value, allowed.contains(value) else { return nil }
        return value
    }
}
