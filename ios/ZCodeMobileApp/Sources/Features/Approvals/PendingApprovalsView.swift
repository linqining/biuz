import SwiftUI

// MARK: - 待批 tab（2026-11-25 重设计裁决 R2，design/design-spec.md §3.1）
//
// 跨会话审批收件箱，数据两层：
//  1. 摘要层（廉价常驻）：sessions-index 行的 pendingApprovalCount 投影
//     （RemoteConversationStore.sortedConversations 逐行投影，pendingInteractionSummary
//     【实证·上游仓 sessions-index.ts:23-27】——只有 kind/count，无敏感载荷）。
//  2. 卡片层（按需）：摘要行点开才订阅该会话（messages(in:) → subscribeConversationV4
//     → pendingInteractions 内联卡）。**挂载零订阅**——首版曾「前 8 个待批会话随 tab
//     挂载全部预订阅」，冷启即挂 8 路会话帧流，且订阅先于任何「全新订阅=权威快照」
//     语义（E2E test15 的快照抑制因此失效、CAS 本地门被旧 revision 放行——2026-11-25
//     test15 门禁红 + 基线对照实验实证）。决议卡与会话页同一套组件（协议
//     InteractionDeciding 复用）、同一决议链路（store 唯一出口）与落印停驻。
// 已知边界（真机取证项，登记于 design-spec §3.1）：sessions-index 是否跨工作区
// 携带待批摘要未证——跨区会话待批可能缺席；缺席行不给卡（不做假可供性）。

/// U-05 纯函数协调器：默认展开首条 + 静默预热第 2 条（并发订阅上限 ≤2）+ 落印 700ms 后自动流转下一折
enum PendingApprovalsCoordinator {
    static let maxConcurrentSubscriptions = 2

    /// 计算当前应展开的会话 ID 与后台静默预订阅的第 2 条会话 ID（总活跃订阅数 ≤ 2）
    static func resolveSubscriptionPlan(
        pendingIDs: [String],
        currentExpandedID: String?,
        manuallyCollapsedID: String? = nil,
        inlineLimit: Int = 8
    ) -> (expandedID: String?, prewarmID: String?) {
        let eligible = Array(pendingIDs.prefix(inlineLimit))
        guard !eligible.isEmpty else { return (nil, nil) }

        if let current = currentExpandedID, let idx = eligible.firstIndex(of: current) {
            let nextIdx = idx + 1
            let prewarm: String?
            if nextIdx < eligible.count {
                prewarm = eligible[nextIdx]
            } else if eligible.count > 1, idx != 0 {
                prewarm = eligible[0]
            } else {
                prewarm = nil
            }
            return (current, prewarm)
        }

        if let collapsed = manuallyCollapsedID, eligible.first == collapsed {
            return (nil, eligible.first)
        }

        let first = eligible[0]
        let second = eligible.count > 1 ? eligible[1] : nil
        return (first, second)
    }

    /// 当前会话全部待批项盖章停驻完成后，计算自动流转的下一折会话 ID
    static func nextExpandedIDAfterStamp(
        completedID: String,
        orderedIDsBefore: [String],
        remainingIDs: [String],
        inlineLimit: Int = 8
    ) -> String? {
        let eligibleRemaining = Array(remainingIDs.prefix(inlineLimit)).filter { $0 != completedID }
        guard !eligibleRemaining.isEmpty else { return nil }
        let remainingSet = Set(eligibleRemaining)

        if let prevIdx = orderedIDsBefore.firstIndex(of: completedID),
           prevIdx + 1 < orderedIDsBefore.count {
            for candidate in orderedIDsBefore[(prevIdx + 1)...] where remainingSet.contains(candidate) {
                return candidate
            }
        }
        return eligibleRemaining.first
    }
}

/// 单个待批会话的轻量模型：与 ChatViewModel 的决议族逐字同构（store 调用是唯一
/// 出口；U-5 失败口径/落印停驻一致）。不含消息流/面板/composer 面——待批页只
/// 消费 pendingInteractions 投影。
@MainActor
@Observable
final class ApprovalSessionModel: InteractionDeciding {
    let conversationID: String
    var title: String
    private let store: ConversationStore
    /// U-05：该会话最后一项待批盖章 700ms 停驻结束后的连批流转回调
    var onAllInteractionsStamped: ((String) -> Void)?

    var isLoading = true
    /// 慢加载标记：订阅超时/失败的兜底（2026-11-25 用户报「点击载入详情一直转」——
    /// messages(in:) 订阅在桌面忙/超时时会长时间不返回，此前只有一个无出口的转圈）。
    /// 超时后 UI 给「在会话中查看」明确出口，不再让用户干等。
    var loadSlow = false
    var pendingInteractions: [RemotePendingInteraction] = []
    var stampHolds: [String: StampHold] = [:]
    var snoozeFeedback: String?
    var snoozeUnsupported = false
    /// 本地遮罩（「稍后处理」/降级「关闭」；仅过滤投影，store 原始投影不动）
    var snoozedInteractionIds: Set<String> = []

    private var observeTask: Task<Void, Never>?
    private var snoozeFeedbackTask: Task<Void, Never>?

    init(store: ConversationStore, conversation: Conversation) {
        self.store = store
        self.conversationID = conversation.id
        self.title = conversation.displayTitle
    }

    /// 展开该会话（唯一订阅入口）：messages(in:) 幂等触发 subscribeConversationV4
    /// 并保持 pendingInteractions 投影刷新；事件循环与 ChatViewModel.observe 同源
    /// （observeConversations 全局流，按 id 过滤）。
    func start() async {
        guard observeTask == nil else { return }
        // 慢加载看门狗：6s 未取到投影就置 loadSlow（订阅本身不取消——到货仍会刷新）
        let slowTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 6_000_000_000)
            guard !Task.isCancelled else { return }
            guard let self, self.isLoading else { return }
            self.loadSlow = true
        }
        _ = await store.messages(in: conversationID)
        slowTask.cancel()
        await refreshPendingInteractions()
        isLoading = false
        loadSlow = false
        observeTask = Task { [weak self] in
            await self?.observeLoop()
        }
    }

    /// 收起该会话：取消观察 + 关闭订阅（keep-warm 30s 窗口内重开展开 = 缓存命中）。
    func stop() {
        observeTask?.cancel()
        observeTask = nil
        snoozeFeedbackTask?.cancel()
        let id = conversationID
        let closingStore = store
        Task { await closingStore.closeConversation(id) }
    }

    private func observeLoop() async {
        for await event in store.observeConversations() {
            switch event {
            case .conversationsReplaced(let list):
                if let match = list.first(where: { $0.id == conversationID }) {
                    title = match.title
                }
            case .conversationUpdated(let updated) where updated.id == conversationID:
                title = updated.title
            default:
                break
            }
            // 任意事件后轻量刷新待审批投影（state.updated 无独立事件语义，同 ChatViewModel 口径）
            await refreshPendingInteractions()
        }
    }

    /// 待处理交互投影刷新（停驻顶住 + snooze 遮罩过滤，ChatViewModel 同构）
    func refreshPendingInteractions() async {
        let all = await store.pendingInteractionList(in: conversationID)
        var merged = all.filter { !snoozedInteractionIds.contains($0.id) }
        for hold in stampHolds.values
        where !merged.contains(where: { $0.id == hold.interaction.id }) {
            merged.append(hold.interaction)
        }
        pendingInteractions = merged
    }

    /// ACK 权威成功 → 置盖章停驻并排期满摘除（失败/未知态不落印，U-5）。
    /// 停驻窗复用 ChatViewModel.stampHoldNanos（-ZCodeE2EStampHold 同钩子）。
    private func beginStampIfAuthoritative(
        _ interaction: RemotePendingInteraction, ack: JSONValue?, approved: Bool
    ) {
        guard let ack, CommandAck(ack).isAuthoritativeSuccess else { return }
        guard stampHolds[interaction.id] == nil else { return }
        stampHolds[interaction.id] = StampHold(interaction: interaction, approved: approved)
        let id = interaction.id
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: ChatViewModel.stampHoldNanos)
            guard let self else { return }
            self.stampHolds[id] = nil
            await self.refreshPendingInteractions()
            if self.stampHolds.isEmpty && self.pendingInteractions.isEmpty {
                self.onAllInteractionsStamped?(self.conversationID)
            }
        }
    }

    /// 命令回执 → 人类可读反馈（nil = 成功；ChatViewModel.controlFeedback 同构，
    /// CommandAck 统一解析六态词表 + reasonCode/message 原文）
    private static func controlFeedback(_ ack: JSONValue?, verb: String) -> String? {
        guard ack != nil else {
            return String(localized: "命令未送达（连接中断或不在连接态）")
        }
        return CommandAck(ack).failureText
    }

    // MARK: 决议族（InteractionDeciding；口径与 ChatViewModel 逐字同构）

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
        beginStampIfAuthoritative(interaction, ack: ack, approved: approved)
        await refreshPendingInteractions()
        return Self.controlFeedback(ack, verb: String(localized: "审批"))
    }

    @discardableResult
    func decidePlan(_ interaction: RemotePendingInteraction, action: String, feedback: String? = nil) async -> String? {
        let answer = ChatViewModel.buildPlanApprovalAnswer(
            action: action,
            feedback: feedback,
            question: interaction.questions.first?.question)
        let ack = await store.resolveInteractionRaw(
            conversationID,
            interactionId: interaction.id,
            answer: answer)
        beginStampIfAuthoritative(interaction, ack: ack, approved: action == "accept")
        await refreshPendingInteractions()
        return Self.controlFeedback(ack, verb: String(localized: "计划决议"))
    }

    @discardableResult
    func resolveUserInput(_ interaction: RemotePendingInteraction, answer: JSONValue) async -> String? {
        let ack = await store.resolveInteractionRaw(
            conversationID,
            interactionId: interaction.id,
            answer: answer)
        let isCancel = answer["action"]?.stringValue == "cancel"
        if !isCancel {
            beginStampIfAuthoritative(interaction, ack: ack, approved: true)
        }
        await refreshPendingInteractions()
        if isCancel, let ack, CommandAck(ack).isAuthoritativeSuccess,
           stampHolds.isEmpty && pendingInteractions.isEmpty {
            onAllInteractionsStamped?(conversationID)
        }
        return Self.controlFeedback(ack, verb: String(localized: "回答"))
    }

    @discardableResult
    func snoozeInteraction(_ interaction: RemotePendingInteraction) async -> String? {
        guard interaction.isUserInput else { return nil }
        let ack = await store.snoozeInteractionAutoResolution(
            conversationID, interactionId: interaction.id)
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

    func dismissInteractionLocally(_ interaction: RemotePendingInteraction) async {
        snoozedInteractionIds.insert(interaction.id)
        await refreshPendingInteractions()
    }

    // MARK: hook 审核卡闭包面（WorkspaceHookReviewCard 三闭包的落点）

    @discardableResult
    func trustWorkspaceHooks(
        _ interaction: RemotePendingInteraction, reviewItemIds: [String]
    ) async -> String? {
        let ack = await store.respondWorkspaceHookReview(conversationID, reviewItemIds: reviewItemIds)
        beginStampIfAuthoritative(interaction, ack: ack, approved: true)
        await refreshPendingInteractions()
        return Self.controlFeedback(ack, verb: String(localized: "信任"))
    }

    @discardableResult
    func requestWorkspaceHookReview() async -> String? {
        let ack = await store.requestWorkspaceHookReview(conversationID)
        return Self.controlFeedback(ack, verb: String(localized: "请求审核"))
    }

    @discardableResult
    func revokeWorkspaceHookTrust(reviewItemIds: [String]) async -> String? {
        let ack = await store.revokeWorkspaceHookTrust(conversationID, reviewItemIds: reviewItemIds)
        await refreshPendingInteractions()
        return Self.controlFeedback(ack, verb: String(localized: "撤销信任"))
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
}

// MARK: - 视图

/// 待批收件箱：摘要行列表，行点开 = 手风琴展开该会话的决议卡（按需订阅）。
/// 订阅生命周期 = 展开态；收起或离页 stop()（keep-warm 30s 窗口内再展开 = 缓存命中）。
struct PendingApprovalsView: View {
    @Environment(AppRouter.self) private var router
    @Environment(\.conversationStore) private var store
    @Environment(AppSession.self) private var session

    /// 摘要层（sessions-index 投影；updatedAt 降序）
    @State private var pendingConversations: [Conversation] = []
    /// 卡片层模型（按展开差量启停；id 键控）
    @State private var models: [String: ApprovalSessionModel] = [:]
    @State private var modelsTask: [String: Task<Void, Never>] = [:]
    /// 展开态（手风琴；单开 + U-05 进入即默认展开首条、静默预热第 2 条、盖章后自动流转下一折）
    @State private var expandedID: String?
    @State private var manuallyCollapsedID: String?
    @State private var completedPendingSyncIDs: Set<String> = []
    @State private var scrollTargetID: String?
    @State private var isLoading = true

    /// 展开上限（超出者仅摘要行 +「在会话中处理」；订阅成本有界）
    static let inlineLimit = 8

    /// RootView 三 Tab 常驻 ZStack：仅当用户真实进入「待批」Tab 时才激活默认展开与预订阅，
    /// 保持会话 Tab 冷启挂载零会话订阅不变量（E2E test15 依赖）。
    private var isApprovalsTabActive: Bool {
        router.selectedTab == .approvals
    }

    var body: some View {
        let storeID = ObjectIdentifier(store)
        let cacheMatches = ListProjectionCache.shared.matches(storeID: storeID)
        let showingLoading = isLoading && !cacheMatches
        let cachedPending = cacheMatches
            ? ListProjectionCache.shared.conversations
                .filter { $0.pendingApprovalCount > 0 && !$0.isArchived }
                .sorted { $0.updatedAt > $1.updatedAt }
            : []
        // 仅在首屏加载尚未落地前用缓存占位；加载完成后信任权威 pendingConversations（即使为空也不复活旧项）
        let displayRows = isLoading ? cachedPending : pendingConversations
        Group {
            if showingLoading {
                CenterLoadingView(text: "正在同步待批操作…")
                    .accessibilityIdentifier("09-loading-center")
            } else if displayRows.isEmpty {
                EmptyStateView(
                    icon: "checkmark.seal",
                    title: String(localized: "没有待你批准的操作"),
                    detail: String(localized: "桌面端在执行中需要你确认的命令或问题，会出现在这里"))
                    .accessibilityIdentifier("09-approvals-empty")
            } else {
                list(displayRows)
            }
        }
        // 铺满 + 忽略安全区（2026-11-25 用户报「审批页是白底，设计不符」）：此前
        // `.background(T.bg)` 挂在 Group 上，Group 只占内容高度——空态/加载态居中时
        // 上下露出窗口默认白底，屏上就是「中间一条纸、上下白」。
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(T.bg.ignoresSafeArea())
        .navigationTitle("")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                HStack(spacing: T.sp2) {
                    Text("待批").font(T.font(17, .bold)).foregroundColor(T.text)
                    if !pendingConversations.isEmpty {
                        Text("\(pendingConversations.count)")
                            .font(T.mono(12, .semibold))
                            .foregroundColor(T.onSeal)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 1)
                            .background(T.seal)
                            .clipShape(Capsule())
                    }
                }
            }
        }
        // store 换源重绑（mock→remote）：与 ConversationListView 同口径；同 store 返回时
        // 复用 ListProjectionCache 与增量事件流，不重复全量拉 conversations()
        .task(id: ObjectIdentifier(store)) {
            let storeID = ObjectIdentifier(store)
            if ListProjectionCache.shared.matches(storeID: storeID) {
                apply(ListProjectionCache.shared.conversations)
            } else {
                await reload()
            }
            for await event in store.observeConversations() {
                if case .conversationsReplaced(let list) = event {
                    ListProjectionCache.shared.record(list, for: storeID)
                    apply(list)
                } else if case .conversationUpdated(let updated) = event,
                          ListProjectionCache.shared.matches(storeID: storeID) {
                    var current = ListProjectionCache.shared.conversations
                    if let idx = current.firstIndex(where: { $0.id == updated.id }) {
                        current[idx] = updated
                        ListProjectionCache.shared.record(current, for: storeID)
                    }
                    apply(current)
                }
            }
        }
        .onChange(of: router.selectedTab) { _, newTab in
            if newTab == .approvals {
                manuallyCollapsedID = nil
                reconcileExpansionAndPrewarm(animated: false)
            } else if router.approvalsPath.isEmpty {
                teardownModels()
            }
        }
        .onDisappear {
            if router.selectedTab != .approvals {
                teardownModels()
            }
        }
    }

    private func list(_ rows: [Conversation]) -> some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: T.sp3) {
                    ForEach(Array(rows.enumerated()), id: \.element.id) { index, conversation in
                        VStack(alignment: .leading, spacing: T.sp2) {
                            if index < Self.inlineLimit {
                                sessionSection(conversation)
                            } else {
                                summaryRow(conversation)
                            }
                        }
                        .padding(.horizontal, T.sp3)
                        .padding(.vertical, T.sp2)
                        .background(T.bgCard)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                        .overlay(
                            RoundedRectangle(cornerRadius: T.rM)
                                .stroke(T.border, lineWidth: 1)
                        )
                        .id(conversation.id)
                        // 容器可定位：会话卡 frame 是「决议卡动作钮不得被卡底边裁切」的断言面
                        // （LayoutAudit test09）；子元素保留各自 identifier
                        .accessibilityElement(children: .contain)
                        .accessibilityIdentifier("09-approvals-card-\(conversation.id)")
                    }
                }
                .padding(.horizontal, T.sp4)
                .padding(.vertical, T.sp3)
            }
            .scrollIndicators(.hidden)
            // 本页同为 NavigationStack 根 ScrollView：补底栏避让（多卡展开时末张卡
            // 的「拒绝 / 批准执行」不得停在底栏之下），见 TabRootBottomAvoidance
            .tabRootBottomAvoidance()
            .refreshable { await reload() }
            .onChange(of: scrollTargetID) { _, targetID in
                guard let targetID else { return }
                withAnimation(.easeInOut(duration: 0.24)) {
                    proxy.scrollTo(targetID, anchor: .top)
                }
                scrollTargetID = nil
            }
        }
    }

    /// 会话段：头行（手风琴开关）+ 展开时的决议卡（与会话页同一套组件与落印）。
    /// 展开即 start()（唯一订阅入口），收起即 stop()——挂载零订阅。
    @ViewBuilder
    private func sessionSection(_ conversation: Conversation) -> some View {
        let isExpanded = expandedID == conversation.id
        HStack(spacing: T.sp2) {
            Button {
                toggleExpansion(conversation)
            } label: {
                HStack(spacing: T.sp2) {
                    Image(systemName: isExpanded ? "checkmark.seal.fill" : "checkmark.seal")
                        .font(.system(size: 14))
                        .foregroundColor(T.seal)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(conversation.displayTitle)
                            .font(T.font(14, .semibold))
                            .foregroundColor(T.text)
                            .lineLimit(1)
                        Text(expandSubtitle(conversation))
                            .font(T.font(11))
                            .foregroundColor(T.text3)
                    }
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.right")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundColor(T.text3)
                        .rotationEffect(.degrees(isExpanded ? 90 : 0))
                }
                .frame(minHeight: 48)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("09-approvals-row-\(conversation.id)")
            // 出口常显（U-07 热区 ≥44pt）：无论加载中还是已载入决议卡，均可直达原会话。
            // 放头行尾侧而不单占一行——此前独占一行且按 44pt 热区撑高，展开态头行与
            // 决议卡之间各空出约 44pt（2026-12-19 UI 走查实证）。与开关钮为兄弟节点，
            // 不嵌套在对方 label 内（嵌套按钮点按归属不稳定）。
            if isExpanded {
                Button {
                    router.openChatFromApprovals(conversationID: conversation.id)
                } label: {
                    Text(String(localized: "在会话中查看"))
                        .font(T.font(12, .semibold))
                        .foregroundColor(T.seal)
                        .lineLimit(1)
                        .fixedSize()
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("09-approvals-open-chat-\(conversation.id)")
            }
        }
        if isExpanded, let model = models[conversation.id] {
            expandedCards(conversation, model: model)
        }
    }

    private func expandSubtitle(_ conversation: Conversation) -> String {
        if expandedID == conversation.id {
            return String(localized: "收起明细")
        }
        let kinds = conversation.pendingApprovalCount > 0
            ? String(localized: "\(conversation.pendingApprovalCount) 项待确认 · 点开处理")
            : String(localized: "点开处理")
        return kinds
    }

    /// 展开态：载入行 / 决议卡 / snooze 反馈行（「在会话中查看」出口在头行尾侧）
    @ViewBuilder
    private func expandedCards(_ conversation: Conversation, model: ApprovalSessionModel) -> some View {
        if model.isLoading {
            HStack(spacing: T.sp2) {
                SpinnerView(size: 13)
                Text(model.loadSlow
                    ? String(localized: "详情加载较慢（桌面忙）…")
                    : String(localized: "正在载入待批详情…"))
                    .font(T.font(12))
                    .foregroundColor(T.text3)
                Spacer(minLength: 0)
            }
            .accessibilityIdentifier("09-approvals-loading-\(conversation.id)")
        }
        ForEach(model.pendingInteractions) { interaction in
            Group {
                if interaction.isPlanApproval {
                    PlanApprovalCard(viewModel: model, interaction: interaction, embedded: true)
                } else if interaction.isWorkspaceHookReview {
                    WorkspaceHookReviewCard(
                        interaction: interaction,
                        onTrust: { ids in
                            await model.trustWorkspaceHooks(interaction, reviewItemIds: ids)
                        },
                        onRequest: {
                            await model.requestWorkspaceHookReview()
                        },
                        onRevoke: { ids in
                            await model.revokeWorkspaceHookTrust(reviewItemIds: ids)
                        },
                        embedded: true)
                } else if interaction.isUserInput {
                    UserInputInteractionCard(viewModel: model, interaction: interaction, embedded: true)
                } else if interaction.isPluginInstall {
                    PluginInstallInteractionCard(viewModel: model, interaction: interaction, embedded: true)
                } else if interaction.isPermission
                            || interaction.kind.lowercased().contains("escalation") {
                    ApprovalInteractionCard(viewModel: model, interaction: interaction, embedded: true)
                } else {
                    // 未知 kind：与会话页同口径（不渲染，不猜测应答命令）
                    EmptyView()
                }
            }
            // 不套定高内部滚动（2026-12-19 用户报「待批的框固定高度遮住了」根修）：此前每张卡
            // 包一层 240pt（提问卡 360pt）限高 ScrollView——`fixedSize(vertical:)` 让
            // ScrollView 取内容理想高度（自身无可滚余量），`frame(maxHeight:)` 只约束布局
            // 尺寸：Phase 2 快捷朱批短语条 + 反馈输入行让审批卡 ~316pt，超出部分上下溢出，
            // 被外层会话卡圆角裁掉——顶部压住「在会话中查看」行、底部「拒绝 / 批准执行」
            // 只剩一条边，批不了（修复前包截图实证）。收件箱本身就是滚动列表，卡片按自然
            // 高度展开，溢出交给外层滚动（键盘在场时由外层滚动做避让）。
            // 会话页底部栈不在此列（它是 safeAreaInset 内容，限高足以容纳最高形态卡）。
            .modifier(ApprovalStampOverlay(viewModel: model, interactionId: interaction.id))
            .transition(.opacity.combined(with: .scale(scale: 0.96)))
        }
        .animation(.easeIn(duration: 0.18), value: model.pendingInteractions.map(\.id))
        if let snoozeFeedback = model.snoozeFeedback {
            Text(snoozeFeedback)
                .font(T.font(11))
                .foregroundColor(T.orange)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityIdentifier("09-approval-snooze-hint-\(conversation.id)")
        }
    }

    /// 摘要行（>8 名次或不可展开时；无卡不做假按钮——直接跳会话处理）
    private func summaryRow(_ conversation: Conversation) -> some View {
        Button {
            router.openChatFromApprovals(conversationID: conversation.id)
        } label: {
            HStack(spacing: T.sp2) {
                Image(systemName: "checkmark.seal")
                    .font(.system(size: 14))
                    .foregroundColor(T.seal)
                VStack(alignment: .leading, spacing: 1) {
                    Text(conversation.displayTitle)
                        .font(T.font(14, .semibold))
                        .foregroundColor(T.text)
                        .lineLimit(1)
                    Text(String(localized: "等待确认 · 在会话中处理"))
                        .font(T.font(11))
                        .foregroundColor(T.text3)
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.right")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundColor(T.text3)
            }
            .frame(minHeight: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("09-approvals-open-\(conversation.id)")
    }

    // MARK: 数据

    private func apply(_ list: [Conversation]) {
        let rawPending = list
            .filter { $0.pendingApprovalCount > 0 && !$0.isArchived }
            .sorted { $0.updatedAt > $1.updatedAt }
        // 若远端 sessions-index 已撤下刚批完的会话，清理本地过渡标记
        let rawIDs = Set(rawPending.map(\.id))
        completedPendingSyncIDs = completedPendingSyncIDs.intersection(rawIDs)
        pendingConversations = rawPending.filter { !completedPendingSyncIDs.contains($0.id) }
        isLoading = false
        reconcileExpansionAndPrewarm(animated: true)
    }

    private func reload() async {
        completedPendingSyncIDs.removeAll()
        apply(await store.conversations())
    }

    /// 手风琴开关：展开新的（单开）并静默预热相邻下一条；收起当前行则记录手动收起态
    private func toggleExpansion(_ conversation: Conversation) {
        let id = conversation.id
        if expandedID == id {
            manuallyCollapsedID = id
            withAnimation(.easeInOut(duration: 0.18)) {
                expandedID = nil
            }
            syncActiveSubscriptions(expandedID: nil, prewarmID: id)
            UISelectionFeedbackGenerator().selectionChanged()
            return
        }
        manuallyCollapsedID = nil
        withAnimation(.easeInOut(duration: 0.18)) {
            expandedID = id
        }
        let plan = PendingApprovalsCoordinator.resolveSubscriptionPlan(
            pendingIDs: pendingConversations.map(\.id),
            currentExpandedID: id,
            manuallyCollapsedID: nil,
            inlineLimit: Self.inlineLimit)
        syncActiveSubscriptions(expandedID: plan.expandedID, prewarmID: plan.prewarmID)
        UISelectionFeedbackGenerator().selectionChanged()
    }

    /// U-05：某会话最后一张待批卡 700ms 落印停驻结束 → 自动流转展开下一折并平滑滚入视口
    private func handleSessionAllStamped(_ completedID: String) {
        let orderedBefore = pendingConversations.map(\.id)
        completedPendingSyncIDs.insert(completedID)
        let remaining = pendingConversations.filter { $0.id != completedID }
        let nextID = PendingApprovalsCoordinator.nextExpandedIDAfterStamp(
            completedID: completedID,
            orderedIDsBefore: orderedBefore,
            remainingIDs: remaining.map(\.id),
            inlineLimit: Self.inlineLimit)
        manuallyCollapsedID = nil
        withAnimation(.easeInOut(duration: 0.22)) {
            pendingConversations = remaining
            expandedID = nextID
        }
        let plan = PendingApprovalsCoordinator.resolveSubscriptionPlan(
            pendingIDs: remaining.map(\.id),
            currentExpandedID: nextID,
            manuallyCollapsedID: nil,
            inlineLimit: Self.inlineLimit)
        syncActiveSubscriptions(expandedID: plan.expandedID, prewarmID: plan.prewarmID)
        if let nextID {
            scrollTargetID = nextID
        }
    }

    /// U-05：在「待批」Tab 激活期间自动展开首条 + 后台预订阅第 2 条（最多并发 2 路订阅）
    private func reconcileExpansionAndPrewarm(animated: Bool) {
        guard isApprovalsTabActive else {
            // 非待批 Tab 挂载零订阅（防抢跑会话快照）
            if !models.isEmpty { teardownModels() }
            return
        }
        let plan = PendingApprovalsCoordinator.resolveSubscriptionPlan(
            pendingIDs: pendingConversations.map(\.id),
            currentExpandedID: expandedID,
            manuallyCollapsedID: manuallyCollapsedID,
            inlineLimit: Self.inlineLimit)
        if expandedID != plan.expandedID {
            if animated {
                withAnimation(.easeInOut(duration: 0.2)) {
                    expandedID = plan.expandedID
                }
            } else {
                expandedID = plan.expandedID
            }
        }
        syncActiveSubscriptions(expandedID: plan.expandedID, prewarmID: plan.prewarmID)
    }

    private func ensureModelStarted(for id: String) {
        guard models[id] == nil,
              let conversation = pendingConversations.first(where: { $0.id == id }) else { return }
        let model = ApprovalSessionModel(store: store, conversation: conversation)
        model.onAllInteractionsStamped = { [id] _ in
            handleSessionAllStamped(id)
        }
        models[id] = model
        modelsTask[id] = Task { await model.start() }
    }

    /// 精确维持至多 2 路活跃订阅（当前展开项 + 最多 1 条预热项），超界或滑出项立即 stop()
    private func syncActiveSubscriptions(expandedID: String?, prewarmID: String?) {
        var keep = Set<String>()
        if let expandedID { keep.insert(expandedID) }
        if let prewarmID, keep.count < PendingApprovalsCoordinator.maxConcurrentSubscriptions {
            keep.insert(prewarmID)
        }
        for id in Array(models.keys) where !keep.contains(id) {
            stopModel(id)
        }
        if let expandedID {
            ensureModelStarted(for: expandedID)
        }
        if let prewarmID, keep.contains(prewarmID), prewarmID != expandedID {
            ensureModelStarted(for: prewarmID)
        }
    }

    private func stopModel(_ id: String) {
        modelsTask[id]?.cancel()
        modelsTask[id] = nil
        models[id]?.stop()
        models.removeValue(forKey: id)
    }

    private func teardownModels() {
        for (id, task) in modelsTask {
            task.cancel()
            modelsTask[id] = nil
            models[id]?.stop()
        }
        models.removeAll()
        expandedID = nil
        manuallyCollapsedID = nil
    }
}
