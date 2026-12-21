import SwiftUI

/// 会话投影错误横幅（web `ChatErrorBanner` 移动端子集）。
///
/// 用户报障「执行错误在 app 端无显示」：web 在消息区常驻一条
/// 「ⓘ Cannot connect to API: write EPIPE | 展开详情 | 复制 | 反馈问题 | ✕」，
/// App 此前**完全没有**这一面（`control.lastError` 零消费点）。
///
/// 移动端裁剪（如实登记差异）：
/// - 保留：图标 + 文案 + 「展开详情」（detail 在场时）+ 「复制」+ 「关闭」
/// - 去掉：「反馈问题」——web 走 `useFeedbackStore`（桌面上报后台），移动端无该服务，
///   按 §5-13 不造假入口
/// - 去掉：模型配置类专用 CTA（升级/配置）与 quota 接管——属设置面链路，
///   移动端设置页有独立入口，横幅只做事实呈现
/// 【实证·上游仓 ChatErrorBanner.tsx:277-400 渲染结构 + 306-357 详情 dialog】
/// 普通用户视角错误文案脱技术化（Batch 3）：隐藏 RPCError / EPIPE / 本地路径，开发者模式保留原文
enum ChatErrorFormatter {
    static func displaySummary(_ raw: String, developerMode: Bool) -> String {
        guard !developerMode else { return raw }
        return HumanErrorTranslator.translate(raw).summary
    }
}

struct ChatErrorBannerView: View {
    let error: SessionErrorInfo
    var onRecover: ((HumanErrorRecoveryKind) -> Void)? = nil
    let onDismiss: () -> Void

    @Environment(AppSettingsModel.self) private var settings
    @State private var showDetail = false
    @State private var copied = false

    var body: some View {
        let translated = HumanErrorTranslator.translate(error.message, reasonCode: error.code)
        let devMode = settings.effectiveDeveloperMode
        let displayMessage = devMode ? error.message : translated.summary
        let detailText: String? = {
            var parts: [String] = []
            if !error.code.isEmpty { parts.append("code: \(error.code)") }
            if let trace = error.traceId, !trace.isEmpty { parts.append("TraceID: \(trace)") }
            if translated.hasDistinctDetail { parts.append(translated.technicalDetail) }
            if let detail = error.detail, !detail.isEmpty { parts.append(detail) }
            return parts.isEmpty ? nil : parts.joined(separator: "\n\n")
        }()
        VStack(alignment: .leading, spacing: T.sp2) {
            HStack(alignment: .top, spacing: T.sp2) {
                Image(systemName: "info.circle")
                    .font(.system(size: 14))
                    .foregroundColor(T.orange)
                    .padding(.top, 1)
                Text(displayMessage)
                    .font(T.font(13, .medium))
                    .foregroundColor(T.text)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: T.sp1)
                Button(action: onDismiss) {
                    Image(systemName: "xmark")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundColor(T.text3)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("05-error-banner-dismiss")
            }
            HStack(spacing: T.sp2) {
                if let recovery = translated.recovery,
                   let ctaTitle = translated.recoveryTitle,
                   let onRecover {
                    Button {
                        onRecover(recovery)
                    } label: {
                        Text(ctaTitle)
                            .font(T.font(12, .semibold))
                            .foregroundColor(T.onSeal)
                            .padding(.horizontal, T.sp3)
                            .frame(minHeight: 36)
                            .background(T.seal)
                            .clipShape(Capsule())
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("05-error-banner-recover")
                }
                if detailText != nil {
                    bannerButton(String(localized: "详情"), id: "05-error-banner-details") {
                        showDetail = true
                    }
                }
                bannerButton(
                    copied ? String(localized: "已复制") : String(localized: "复制"),
                    id: "05-error-banner-copy") {
                    var parts = [displayMessage]
                    if let detailText { parts.append(detailText) }
                    UIPasteboard.general.string = parts.joined(separator: "\n\n")
                    copied = true
                    Task {
                        try? await Task.sleep(nanoseconds: 2_000_000_000)
                        copied = false
                    }
                }
                Spacer(minLength: 0)
            }
        }
        .padding(.horizontal, T.sp3)
        .padding(.vertical, T.sp2)
        .background(T.bgElevated)
        .overlay(
            RoundedRectangle(cornerRadius: T.rM)
                .stroke(T.border, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-error-banner")
        .sheet(isPresented: $showDetail) {
            ScrollView {
                Text(detailText ?? error.detail ?? "")
                    .font(T.mono(12))
                    .foregroundColor(T.text2)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(T.sp4)
            }
            .background(T.bg)
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .accessibilityIdentifier("05-error-detail-sheet")
        }
    }

    private func bannerButton(_ title: String, id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(T.font(12, .medium))
                .foregroundColor(T.text2)
                .padding(.horizontal, T.sp3)
                .frame(minHeight: 34)
                .background(T.bgCode)
                .clipShape(RoundedRectangle(cornerRadius: T.rS))
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(id)
    }
}

/// 轮尾工时行（web `ConversationTurnGroup.tsx:574-583` 四态文案 + `chat-loading.tsx`
/// 运行态计时）。
///
/// 视觉沿用朱批次要文字档：`T.text3` + 12pt（web `text-ui-base text-foreground-subtle`
/// 同层级），运行中前挂小转圈（web `ChatLoadingOrbs` 点阵球是 web 专属资产，移动端
/// 降级为系统 spinner——不臆造动画）。
struct TurnWorkFooterView: View {
    let work: TurnWorkStatus

    /// 运行中每秒推进（只在 running 且缺权威时长时订阅——完成态不跑计时器，web 同纪律）
    @State private var now = Date()

    private var text: String {
        switch work.state {
        case .running:
            let elapsed: Int
            if let duration = work.durationMs {
                elapsed = duration
            } else if let startedAt = work.startedAt {
                // startedAt 是毫秒时间戳（协议 Timestamp 口径同 createdAt）
                elapsed = max(0, Int(now.timeIntervalSince1970 * 1000 - startedAt))
            } else {
                elapsed = 0
            }
            return String(localized: "工作中 \(ComposerBar.formatRunningWorkDuration(elapsed))")
        case .interrupted:
            return String(localized: "已停止")
        case .completed:
            guard let duration = work.durationMs else {
                return String(localized: "已处理")
            }
            return String(localized: "已工作 \(ComposerBar.formatWorkedDuration(duration))")
        }
    }

    var body: some View {
        HStack(spacing: T.sp1) {
            if work.state == .running {
                SpinnerView(size: 11)
            }
            Text(text)
                .font(T.font(12, .regular))
                // 运行中用等宽数字（web `font-mono tabular-nums`）——每秒跳动时
                // 文字宽度不抖，视线不被迫重新对位
                .monospacedDigit()
                .foregroundColor(T.text3)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.leading, 30)  // 与 AgentAvatar 后的正文左沿对齐
        .accessibilityIdentifier("05-turn-work-footer")
        .task(id: work.state) {
            // 仅运行态且无权威时长时起计时器；interval 与 web 的 1000ms tick 同频
            guard work.state == .running, work.durationMs == nil else { return }
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if Task.isCancelled { break }
                now = Date()
            }
        }
    }
}

/// 「下拉到顶自动加载更早」手势（onScrollGeometryChange 为 iOS 18+ API）：
/// 低版本系统降级为无自动触发（05-act-load-older 手动入口仍在），不阻断编译。

/// back-to-bottom 显隐（距底 > 400pt：iOS 18+ 走 onScrollGeometryChange 精确测距，
/// iOS 17 由列表尾部 bottom-anchor 哨兵 onAppear/onDisappear 联动）
struct BackToBottomVisibilityModifier: ViewModifier {
    @Binding var isVisible: Bool
    var followingTail: Binding<Bool>? = nil

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content.onScrollGeometryChange(for: Bool.self) { geo in
                let distanceFromBottom = geo.contentSize.height
                    - geo.contentOffset.y - geo.containerSize.height
                return distanceFromBottom > 400
            } action: { _, isFar in
                followingTail?.wrappedValue = !isFar
                guard isFar != isVisible else { return }
                withAnimation(.easeOut(duration: 0.15)) { isVisible = isFar }
            }
        } else {
            content
        }
    }
}

struct ChatScrollToTopLoadModifier: ViewModifier {
    let onAtTop: () -> Void

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content.onScrollGeometryChange(for: Bool.self) { geo in
                let offset = geo.contentOffset.y + geo.contentInsets.top
                return offset <= 24
            } action: { _, atTop in
                guard atTop else { return }
                onAtTop()
            }
        } else {
            content
        }
    }
}

/// 贴底收口（2026-12-20 走查 D33，iOS 18+）：程序滚底的目标偏移可能取自 LazyVStack
/// 头部插入后的**估高帧**，行高实测后内容收敛、偏移却停在真实底部之下（UIKit 不钳制
/// 程序设置的越界偏移）；哨兵又恰好卡在视口顶沿之内（onDisappear 不触发），列表不会
/// 自愈。这里把滚动几何快照持续回传，由 ChatView 在收口窗内校验纠偏；用户接管滚动
/// （按住/拖动/减速）即作废收口窗。距离口径与 `BackToBottomVisibilityModifier` 同式
/// （`contentOffset + containerSize − contentSize`，**不减 contentInsets.bottom**——
/// ScrollGeometry 的 contentOffset 已是不含底部 inset 的口径，减了会把「贴底」误读成差
/// 一个 inset：SE 实测贴底时 −423.5 恒不归零，收口空转）。iOS 17 无 ScrollGeometry，
/// 保持无几何（ChatView 退化为盲滚一次）。
struct TailSettleModifier: ViewModifier {
    let onGeometryChange: (TailGeometry) -> Void
    let onUserScroll: () -> Void

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content
                .onScrollGeometryChange(for: TailGeometry.self) { geo in
                    TailGeometry(
                        distance: geo.contentOffset.y + geo.containerSize.height
                            - geo.contentSize.height,
                        contentHeight: geo.contentSize.height,
                        containerHeight: geo.containerSize.height,
                        insetBottom: geo.contentInsets.bottom)
                } action: { _, geometry in
                    onGeometryChange(geometry)
                }
                .onScrollPhaseChange { _, phase in
                    switch phase {
                    case .tracking, .interacting, .decelerating:
                        onUserScroll()
                    default:
                        break
                    }
                }
        } else {
            content
        }
    }
}

/// 收口用的滚动几何快照
struct TailGeometry: Equatable {
    /// 可见底边相对内容底边的距离（0 = 正好贴底；> 0 = 被滚过底部）——仅内容可滚动时有意义
    var distance: CGFloat
    var contentHeight: CGFloat
    var containerHeight: CGFloat
    var insetBottom: CGFloat

    /// 内容装不下可见区才是可滚动列表。装得下时系统把内容底对齐摆放，距离口径不归零
    /// （MAIN sess-e2e-think 实测恒 −116），且对它发 `scrollTo(bottom)` 会把内容整片顶出
    /// 视口——收口必须按「已贴底、零滚动」处理（FeatureCompletion test06 实证）。
    var isScrollable: Bool { contentHeight > containerHeight - insetBottom + 1 }
}

// MARK: - G-021 子代理只读转录下钻（actor.sessionId → rowsRange 一页；无新协议）

struct ActorTranscriptSheet: View {
    let actor: WorkflowActorSummary
    let messages: [ChatMessage]
    let isLoading: Bool
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Group {
                if isLoading {
                    CenterLoadingView(text: "正在读取子代理转录…")
                } else if messages.isEmpty {
                    EmptyStateView(
                        icon: "text.bubble",
                        title: String(localized: "暂无转录"),
                        detail: String(localized: "该子代理会话暂无可读的行记录"))
                } else {
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: T.sp3) {
                            ForEach(messages) { message in
                                // 与主会话同构渲染（用户气泡/思考折叠块/可展开工具卡）。
                                // 只读转录：快捷回复/反馈/重试/编辑重发均不接线——question/
                                // todos 恒空、rowKind 恒 nil、toolCall 无重试游标，天然无死入口；
                                // sessionID 传 actor.sessionId（转录内用户行附件走 attachmentReadV4）
                                MessageView(
                                    message: message,
                                    sessionID: actor.sessionId ?? "",
                                    onQuickReply: { _ in })
                            }
                        }
                        .padding(T.sp4)
                    }
                }
            }
            .background(T.bg)
            .navigationTitle(actor.name ?? String(localized: "子代理转录"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { dismiss() } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundColor(T.text)
                            .frame(width: 44, height: 44)
                    }
                    .accessibilityIdentifier("05-transcript-act-close")
                }
            }
        }
    }
}

// MARK: - ⋯ 菜单承载（2026-11-25 三 tab 重构）

/// 重命名 alert 呈现载荷（§5-15：确认回调只消费快照）
struct RenamePresentation: Identifiable {
    let id = UUID()
    let initial: String
}

/// 「执行输出」sheet 宿主：TaskRecord 由当前会话构建（原任务 tab push 面以 TaskRecord
/// 传参，三 tab 后任务看板撤除）。轨迹/元数据/停止以 sessionId 寻址，行为不变。
struct TaskOutputSheetHost: View {
    @Environment(\.dismiss) private var dismiss
    let conversation: Conversation?

    var body: some View {
        NavigationStack {
            TaskOutputView(task: TaskRecord(
                id: conversation?.id ?? "",
                title: conversation?.title ?? String(localized: "任务会话"),
                summary: conversation?.summary ?? "",
                directory: conversation?.directory ?? "",
                status: (conversation?.isRunning ?? false) ? .running : .done,
                todoDone: 0,
                todoTotal: 0,
                progress: conversation?.taskProgress ?? 0,
                tools: [],
                updatedAt: conversation?.updatedAt ?? Date(),
                lastLog: nil,
                pendingCommand: nil,
                pendingImpact: nil))
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button(String(localized: "完成")) { dismiss() }
                        .accessibilityIdentifier("07-act-done")
                }
            }
        }
    }
}


// MARK: - 运行时初始化横幅（3.16.2 runtimeInitialization）

struct RuntimeInitializationBanner: View {
    let runtime: RuntimeInitializationInfo

    var body: some View {
        HStack(spacing: T.sp2) {
            if runtime.status == "initializing" {
                SpinnerView(size: 12)
            } else {
                Image(systemName: "exclamationmark.triangle.fill")
                    .font(.system(size: 12))
                    .foregroundColor(T.orange)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(runtime.status == "initializing"
                     ? String(localized: "运行时初始化中…")
                     : String(localized: "运行时初始化失败"))
                    .font(T.font(12, .semibold))
                    .foregroundColor(T.text)
                if let detail = runtime.message?.trimmingCharacters(in: .whitespacesAndNewlines),
                   !detail.isEmpty {
                    Text(detail)
                        .font(T.font(11))
                        .foregroundColor(T.text2)
                        .lineLimit(2)
                } else if let reason = runtime.reasonCode, !reason.isEmpty {
                    Text(reason)
                        .font(T.font(11))
                        .foregroundColor(T.text2)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, T.sp3)
        .padding(.vertical, T.sp2)
        .background(T.bgElevated)
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("05-runtime-init-banner")
    }
}

// MARK: - G24 工作区 MCP 待审核指示条（web WorkspaceMcpPendingIndicator 移动端同构）
//
// 触发 = state.workspaceMcpAdmission 非 null 且 pendingCount>0 且本地未忽略
// （WorkspaceHookPendingBanner.tsx:235-240 同条件）；「去审核」纯导航不发 RPC
// （web setPendingSettingsPluginIntent + openSettingsTab 同款，:302-308）；
// 「忽略」纯本地 renderer 内存态（:289-293 reminderStates 同口径）。

struct WorkspaceMcpPendingBanner: View {
    let count: Int
    let onReview: () -> Void
    let onDismiss: () -> Void

    var body: some View {
        HStack(spacing: T.sp2) {
            Image(systemName: "cable")
                .font(.system(size: 12))
                .foregroundColor(T.orange)
            VStack(alignment: .leading, spacing: 2) {
                Text(String(localized: "待信任的工作区 MCP"))
                    .font(T.font(12, .semibold))
                    .foregroundColor(T.text)
                Text(count == 1
                     ? String(localized: "1 个服务器等待信任审核")
                     : String(localized: "\(count) 个服务器等待信任审核"))
                    .font(T.font(11))
                    .foregroundColor(T.text2)
            }
            Spacer(minLength: 0)
            Button(action: onReview) {
                Text("去审核")
                    .font(T.font(12, .semibold))
                    .foregroundColor(T.seal)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .accessibilityIdentifier("05-mcp-banner-review")
            Button(action: onDismiss) {
                Image(systemName: "xmark")
                    .font(.system(size: 10))
                    .foregroundColor(T.text3)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .accessibilityIdentifier("05-mcp-banner-dismiss")
        }
        .padding(.horizontal, T.sp3)
        .padding(.vertical, T.sp2)
        .background(T.bgElevated)
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.orange.opacity(0.4), lineWidth: 1))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-mcp-pending-banner")
    }
}

// MARK: - G6 待办清单展开 sheet（web ConversationStatusPanel StatusCapsule id="todo"
// 可点展开的移动对位，2026-11-25）
//
// 上游展开态 = PlanStatusSection 全量渲染 plan.items（:552-566——completed 删除线+
// 最淡色、inProgress 箭头、pending 空心点）；v4.0.0 无「>6 条焦点窗」，全量直出。
// 头部徽标三态（:1408-1412）由会话行/头部既有 todoSummary 承载，本 sheet 只负责展开清单。

struct TodoListSheet: View {
    let plan: PlanPanelSummary

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: T.sp1) {
                    if let title = plan.title, !title.isEmpty {
                        Text(title)
                            .font(T.font(13, .semibold))
                            .foregroundColor(T.text)
                    }
                    ForEach(plan.items) { item in
                        HStack(alignment: .top, spacing: T.sp2) {
                            Text(item.glyph)
                                .font(T.font(12, .semibold))
                                .foregroundColor(
                                    item.isDone ? T.accentText : (item.isRunning ? T.seal : T.text3))
                                .frame(width: 16)
                            Text(item.title)
                                .font(T.font(13))
                                .foregroundColor(item.isDone ? T.text3 : T.text)
                                .strikethrough(item.isDone, color: T.text3)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("05-todo-item")
                    }
                    if plan.items.isEmpty {
                        Text(String(localized: "暂无待办条目"))
                            .font(T.font(12))
                            .foregroundColor(T.text3)
                    }
                }
                .padding(T.sp3)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .navigationTitle(String(localized: "待办清单"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(String(localized: "关闭")) { dismiss() }
                }
            }
        }
        .accessibilityIdentifier("05-todo-sheet")
    }
}

// MARK: - G28 子代理头像面孔（Android SessionPanels.kt 同构，2026-11-25）
//
// 中性底 + 墨字（朱批纪律：头像不用状态色铺底——「面孔 + 结果徽标点」两件事分开）；
// 徽标点左下角（web AgentResultBadge 同位）：完成绿 / 失败红 / 停止灰。

struct SubagentAvatarFace: View {
    let avatar: SubagentAvatarItem

    private var badgeColor: Color {
        if avatar.parked { return T.orange }
        switch avatar.badge {
        case .done: return T.green
        case .failed: return T.red
        case .running: return T.text3
        }
    }

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            Circle()
                .fill(T.bgInput)
                .overlay(Circle().stroke(T.bgCard, lineWidth: 1))
            Text(String((avatar.name?.first.map(String.init) ?? "A")).uppercased())
                .font(T.font(10, .semibold))
                .foregroundColor(T.text2)
            if avatar.parked {
                Image(systemName: "pause.circle.fill")
                    .font(.system(size: 7))
                    .foregroundColor(T.orange)
                    .background(Circle().fill(T.bgCard))
                    .offset(x: -1, y: 1)
            } else {
                Circle()
                    .fill(badgeColor)
                    .frame(width: 5, height: 5)
                    .overlay(Circle().stroke(T.bgCard, lineWidth: 0.5))
                    .offset(x: -1, y: 1)
            }
        }
        .frame(width: 16, height: 16)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(avatar.name ?? "agent")
    }
}

// MARK: - G49 滚动位置记忆（web chatSessionScrollMemory.ts 同构，2026-11-25）
//
// 进程内 LRU 200（web MAX_ENTRIES 同值；web 键 = workspace::pane::session——
// iOS 无多 pane，键 = workspace::session:{id}）；存顶层可见消息 id（web 存绝对
// scrollTop 的移动端近似：行 id 锚定翻页挤出时自动回退底部）；读即 touch。

@MainActor
final class ChatScrollMemory {
    static let shared = ChatScrollMemory()
    /// LRU 容量（web chatSessionScrollMemory.ts:9 MAX_ENTRIES 同值）
    static let capacity = 200

    private struct Entry { var messageId: String }
    private var entries: [String: Entry] = [:]
    /// 最旧在前（驱动 LRU 驱逐）
    private var order: [String] = []

    /// 键格式：{workspaceIdentity||workspacePath||"none"}::session:{conversationID}
    static func key(workspace: ServerWorkspaceInfo?, conversationID: String) -> String {
        let identity = workspace?.workspaceIdentity ?? ""
        let base: String
        if !identity.isEmpty {
            base = identity
        } else {
            let path = workspace?.path ?? ""
            base = path.isEmpty ? "none" : path
        }
        return "\(base)::session:\(conversationID)"
    }

    func save(key: String, messageId: String) {
        guard !messageId.isEmpty else { return }
        if entries[key] != nil {
            order.removeAll { $0 == key }
        }
        entries[key] = Entry(messageId: messageId)
        order.append(key)
        while order.count > Self.capacity {
            let oldest = order.removeFirst()
            entries.removeValue(forKey: oldest)
        }
    }

    /// 读即 touch（web :116-125 同口径）
    func load(key: String) -> String? {
        guard let entry = entries[key] else { return nil }
        order.removeAll { $0 == key }
        order.append(key)
        return entry.messageId
    }

    func remove(key: String) {
        entries.removeValue(forKey: key)
        order.removeAll { $0 == key }
    }

    /// U-10 纯函数：进会话默认落底部最新消息；仅当记忆位仍在已加载历史中且非底部末两条消息时，
    /// 才浮出 3.5s「回到上次位置 ↑」胶囊供用户按需跳回。
    nonisolated static func shouldOfferReturnToSavedPosition(
        savedMessageId: String?,
        messageIDs: [String]
    ) -> Bool {
        guard let saved = savedMessageId, !saved.isEmpty, messageIDs.count > 2 else {
            return false
        }
        guard let idx = messageIDs.firstIndex(of: saved) else {
            return false
        }
        return idx < messageIDs.count - 2
    }
}

// MARK: - G13 队列拖排序 DropDelegate（触屏长按拖对位桌面 hover-drag，2026-11-25）

/// 落点行委托：dropEntered/dropExited 驱动落点描边，performDrop 发 reorder CAS。
struct QueueDropDelegate: DropDelegate {
    let item: RemoteQueueItem
    @Binding var draggingItemId: String?
    @Binding var dropTargetId: String?
    /// (draggedId, targetId)：把拖起项插到落点行之前
    let onDrop: (String, String) -> Void

    func dropEntered(info: DropInfo) {
        if draggingItemId != nil, draggingItemId != item.id {
            dropTargetId = item.id
        }
    }

    func dropExited(info: DropInfo) {
        if dropTargetId == item.id {
            dropTargetId = nil
        }
    }

    func validateDrop(info: DropInfo) -> Bool {
        draggingItemId != nil
    }

    func performDrop(info: DropInfo) -> Bool {
        guard let draggedId = draggingItemId, draggedId != item.id else {
            draggingItemId = nil
            dropTargetId = nil
            return false
        }
        draggingItemId = nil
        dropTargetId = nil
        onDrop(draggedId, item.id)
        return true
    }
}

// MARK: - G38 命令中心统一搜索（web CommandCenterDialog.tsx:754-1084 移动端同构，
// 2026-11-25）
//
// 上游四 scope（all / commands">" / conversations":" / files"@" 前缀 + 手动 tabs，
// :167-182）；检索面：会话 = zcode-task listTaskList `search`（store.searchSessions
// 【实证·wire 已固化协议文档 §9.3】），文件 = 本地/服务端 searchFiles，命令 = 本地
// slashCommands 过滤；历史 = localStorage `zcode-command-center-search-history:<wsKey>`
// limit 20（commandCenterSearchHistory.ts:9-10 同词面落 UserDefaults）。移动端三 scope
// （全部/会话/文件——命令 scope 由 composer 斜杠菜单承载，独立页不加）。

/// G38 搜索历史存取（workspaceKey = identity||path||"none"；JSON
/// [{scope,query,updatedAt}] 数组，最新在前，limit 20——web 同词面同上限）。
enum CommandCenterHistory {
    static let prefix = "zcode-command-center-search-history:"
    static let limit = 20

    struct Entry: Codable, Equatable {
        let scope: String
        let query: String
        let updatedAt: Double
    }

    static func key(workspace: ServerWorkspaceInfo?) -> String {
        let identity = workspace?.workspaceIdentity ?? ""
        let base: String
        if !identity.isEmpty {
            base = identity
        } else {
            let path = workspace?.path ?? ""
            base = path.isEmpty ? "none" : path
        }
        return prefix + base
    }

    static func read(workspace: ServerWorkspaceInfo?) -> [Entry] {
        guard let data = UserDefaults.standard.data(forKey: key(workspace: workspace)) else {
            return []
        }
        return (try? JSONDecoder().decode([Entry].self, from: data)) ?? []
    }

    static func record(_ entry: Entry, workspace: ServerWorkspaceInfo?) {
        var entries = read(workspace: workspace).filter { $0.scope != entry.scope || $0.query != entry.query }
        entries.insert(entry, at: 0)
        if entries.count > limit {
            entries = Array(entries.prefix(limit))
        }
        if let data = try? JSONEncoder().encode(entries) {
            UserDefaults.standard.set(data, forKey: key(workspace: workspace))
        }
    }

    static func clear(workspace: ServerWorkspaceInfo?) {
        UserDefaults.standard.removeObject(forKey: key(workspace: workspace))
    }
}

struct CommandCenterSheet: View {
    let session: AppSession
    let store: ConversationStore
    /// 文件检索（FileStore.searchFiles——searchFiles 在 FileStore 协议不在 ConversationStore）
    let fileStore: FileStore
    /// 会话命中 → 宿主推入会话（关闭本 sheet 后由宿主导航）
    var onOpenConversation: (String) -> Void
    /// P-08：可选「引用到对话 (@)」回调（从会话内唤起时直插草稿并自动关闭 sheet）
    var onInsertMention: ((String) -> Void)? = nil

    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    /// "all" | "conversations" | "files"（上游 scope 词表子集；commands 由 composer 承载）
    @State private var scope = "all"
    @State private var sessions: [Conversation] = []
    @State private var files: [FileNode] = []
    @State private var searching = false
    @State private var searchTask: Task<Void, Never>?
    @State private var history: [CommandCenterHistory.Entry] = []
    @State private var defaultSessions: [Conversation] = []
    @State private var defaultFiles: [FileNode] = []
    @FocusState private var focused: Bool

    private var workspace: ServerWorkspaceInfo? { session.connection.workspace }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: T.sp2) {
                SearchField(text: $query, placeholder: String(localized: "统一搜索"), identifier: "05-cmd-search")
                    .padding(.horizontal, T.sp4)
                    .focused($focused)
                scopeChips
                historyChips
                results
            }
            .navigationTitle(String(localized: "统一搜索"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(String(localized: "关闭")) { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .accessibilityIdentifier("05-command-center")
        .onAppear {
            history = CommandCenterHistory.read(workspace: workspace)
            focused = true
        }
        .task {
            async let recents = store.conversations()
            // F6：不调 searchFiles("", limit: 10)（空串守卫恒返空）；直接展平 fileTree() 拿默认文件
            async let treeNodes = fileStore.fileTree()
            let (sList, tree) = await (recents, treeNodes)
            defaultSessions = Array(sList.prefix(6))
            var flat: [FileNode] = []
            func collect(_ nodes: [FileNode], depth: Int) {
                guard flat.count < 8, depth < 4 else { return }
                for node in nodes {
                    if flat.count >= 8 { return }
                    if !node.isDirectory { flat.append(node) }
                    if let children = node.children { collect(children, depth: depth + 1) }
                }
            }
            collect(tree, depth: 0)
            defaultFiles = flat
        }
        .onChange(of: query) { _, newValue in
            searchTask?.cancel()
            let parsed = Self.parseSearchQuery(newValue, fallbackScope: scope)
            guard !parsed.term.isEmpty else {
                sessions = []
                files = []
                searching = false
                return
            }
            searching = true
            searchTask = Task {
                try? await Task.sleep(nanoseconds: 400_000_000) // web 防抖同款窗
                guard !Task.isCancelled else { return }
                async let sessionHits = (parsed.scope == "all" || parsed.scope == "conversations")
                    ? store.searchSessions(parsed.term) : []
                async let fileHits = (parsed.scope == "all" || parsed.scope == "files")
                    ? fileStore.searchFiles(parsed.term, limit: 20) : []
                let (s, f) = await (sessionHits, fileHits)
                guard !Task.isCancelled else { return }
                sessions = s
                files = f
                searching = false
            }
        }
    }

    /// F6：解析 `@`（仅文件）/ `#`（仅会话）搜索前缀（无前缀回退当前 scope tab）
    static func parseSearchQuery(_ raw: String, fallbackScope: String) -> (scope: String, term: String) {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.hasPrefix("@") {
            return ("files", String(trimmed.dropFirst()).trimmingCharacters(in: .whitespacesAndNewlines))
        }
        if trimmed.hasPrefix("#") {
            return ("conversations", String(trimmed.dropFirst()).trimmingCharacters(in: .whitespacesAndNewlines))
        }
        return (fallbackScope, trimmed)
    }

    private var scopeChips: some View {
        HStack(spacing: T.sp2) {
            scopeChip("all", String(localized: "全部"))
            scopeChip("conversations", String(localized: "会话"))
            scopeChip("files", String(localized: "文件"))
            Spacer()
        }
        .padding(.horizontal, T.sp4)
    }

    private func scopeChip(_ id: String, _ label: String) -> some View {
        Button {
            scope = id
            Task { await refetchNow() }
        } label: {
            Text(label)
                .font(T.font(12, .semibold))
                .foregroundColor(scope == id ? T.onAccent : T.text2)
                .padding(.horizontal, T.sp2)
                .padding(.vertical, 5)
                .background(scope == id ? T.accent : T.bgInput)
                .clipShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("05-cmd-scope-\(id)")
    }

    private var historyChips: some View {
        Group {
            if query.isEmpty, !history.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: T.sp1) {
                        ForEach(history, id: \.updatedAt) { entry in
                            Button {
                                query = entry.query
                                if entry.scope != "all" { scope = entry.scope }
                            } label: {
                                HStack(spacing: 2) {
                                    if entry.scope != "all" {
                                        Text(entry.scope == "files"
                                             ? "@" : "#")
                                            .font(T.mono(10))
                                            .foregroundColor(T.seal)
                                    }
                                    Text(entry.query)
                                        .font(T.font(11))
                                }
                                .foregroundColor(T.text2)
                                .padding(.horizontal, T.sp2)
                                .padding(.vertical, 3)
                                .background(T.bgInput)
                                .clipShape(Capsule())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("05-cmd-history")
                        }
                        Button {
                            CommandCenterHistory.clear(workspace: workspace)
                            history = []
                        } label: {
                            Text(String(localized: "清空"))
                                .font(T.font(11))
                                .foregroundColor(T.text3)
                                .padding(.horizontal, T.sp2)
                                .padding(.vertical, 3)
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("05-cmd-history-clear")
                    }
                    .padding(.horizontal, T.sp4)
                }
            }
        }
    }

    @ViewBuilder
    private var results: some View {
        let parsed = Self.parseSearchQuery(query, fallbackScope: scope)
        ScrollView {
            VStack(alignment: .leading, spacing: T.sp1) {
                if parsed.term.isEmpty {
                    if (parsed.scope == "all" || parsed.scope == "conversations"), !defaultSessions.isEmpty {
                        sectionHeader(String(localized: "最近会话"))
                        ForEach(defaultSessions) { item in
                            Button {
                                dismiss()
                                onOpenConversation(item.id)
                            } label: {
                                resultRow(icon: "bubble.left", title: item.title, meta: item.projectName ?? "")
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    if (parsed.scope == "all" || parsed.scope == "files"), !defaultFiles.isEmpty {
                        sectionHeader(String(localized: "工作区文件"))
                        ForEach(defaultFiles) { file in
                            NavigationLink {
                                FilePreviewView(node: file, onInsertMention: onInsertMention.map { callback in
                                    { mention in
                                        callback(mention)
                                        dismiss()
                                    }
                                })
                            } label: {
                                resultRow(icon: "doc.text", title: file.name, meta: file.path)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                } else if searching {
                    HStack {
                        Spacer()
                        SpinnerView(size: 14)
                        Spacer()
                    }
                    .padding(.top, T.sp4)
                } else {
                    if parsed.scope == "all" || parsed.scope == "conversations" {
                        sectionHeader(String(localized: "会话"))
                        if sessions.isEmpty {
                            resultEmpty(String(localized: "无匹配会话"))
                        } else {
                            ForEach(sessions) { item in
                                Button {
                                    CommandCenterHistory.record(
                                        .init(scope: parsed.scope, query: parsed.term,
                                              updatedAt: Date().timeIntervalSince1970),
                                        workspace: workspace)
                                    dismiss()
                                    onOpenConversation(item.id)
                                } label: {
                                    resultRow(icon: "bubble.left", title: item.title,
                                              meta: item.projectName ?? "")
                                }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("05-cmd-hit-session-\(item.id)")
                            }
                        }
                    }
                    if parsed.scope == "all" || parsed.scope == "files" {
                        sectionHeader(String(localized: "文件"))
                        if files.isEmpty {
                            resultEmpty(String(localized: "无匹配文件"))
                        } else {
                            ForEach(files) { file in
                                NavigationLink {
                                    FilePreviewView(node: file, onInsertMention: onInsertMention.map { callback in
                                        { mention in
                                            callback(mention)
                                            dismiss()
                                        }
                                    })
                                } label: {
                                    resultRow(icon: "doc.text", title: file.name, meta: file.path)
                                }
                                .buttonStyle(.plain)
                                .simultaneousGesture(TapGesture().onEnded {
                                    CommandCenterHistory.record(
                                        .init(scope: parsed.scope, query: parsed.term,
                                              updatedAt: Date().timeIntervalSince1970),
                                        workspace: workspace)
                                })
                                .accessibilityIdentifier("05-cmd-hit-file-\(file.id)")
                            }
                        }
                    }
                }
            }
            .padding(.horizontal, T.sp4)
            .padding(.top, T.sp1)
        }
    }

    /// scope 切换即重查（有 query 时）
    private func refetchNow() async {
        let parsed = Self.parseSearchQuery(query, fallbackScope: scope)
        guard !parsed.term.isEmpty else { return }
        async let s = (parsed.scope == "all" || parsed.scope == "conversations")
            ? store.searchSessions(parsed.term) : []
        async let f = (parsed.scope == "all" || parsed.scope == "files")
            ? fileStore.searchFiles(parsed.term, limit: 20) : []
        let (sHits, fHits) = await (s, f)
        sessions = sHits
        files = fHits
    }

    private func sectionHeader(_ text: String) -> some View {
        Text(text)
            .font(T.font(11, .semibold))
            .foregroundColor(T.text3)
            .padding(.top, T.sp2)
    }

    private func resultEmpty(_ text: String) -> some View {
        Text(text)
            .font(T.font(12))
            .foregroundColor(T.text3)
            .padding(.leading, T.sp2)
    }

    private func resultRow(icon: String, title: String, meta: String) -> some View {
        HStack(spacing: T.sp2) {
            Image(systemName: icon)
                .font(.system(size: 12))
                .foregroundColor(T.text3)
            Text(title)
                .font(T.font(13))
                .foregroundColor(T.text)
                .lineLimit(1)
            Spacer(minLength: 0)
            Text(meta)
                .font(T.font(11))
                .foregroundColor(T.text3)
                .lineLimit(1)
        }
        .padding(.horizontal, T.sp2)
        .padding(.vertical, 6)
        .background(T.bgCard)
        .clipShape(RoundedRectangle(cornerRadius: T.rS))
    }
}

// MARK: - Batch 4：回合工作折叠摘要行、API 重试横幅、回到底部运行外环

struct TurnWorkSummaryRow: View {
    let turn: TurnUnit
    let collapsed: Bool
    let onToggle: () -> Void

    var body: some View {
        Button(action: onToggle) {
            HStack(spacing: 6) {
                Image(systemName: collapsed ? "chevron.right" : "chevron.down")
                    .font(.system(size: 10, weight: .semibold))
                    .foregroundColor(T.text3)
                Text(turn.summaryLabel())
                    .font(T.font(12))
                    .foregroundColor(T.text3)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                Spacer(minLength: 0)
            }
            .padding(.vertical, 4)
            .padding(.leading, 30)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableButtonStyle())
        .accessibilityIdentifier("05-turn-summary")
    }
}

struct ApiRetryBannerView: View {
    let retry: ApiRetryState
    let showDevDetail: Bool

    @State private var now = Date()

    private var countdownSeconds: Int? {
        guard let nextMs = retry.nextRetryAt else { return nil }
        let remaining = Int(ceil((nextMs / 1000.0) - now.timeIntervalSince1970))
        return max(0, remaining)
    }

    var body: some View {
        HStack(spacing: T.sp2) {
            SpinnerView(color: T.orange, size: 12)
            Text("模型请求重连中")
                .font(T.font(12, .semibold))
                .foregroundColor(T.text)
            Text(retry.maxAttempts > 0 ? "\(retry.attempt)/\(retry.maxAttempts)" : "\(retry.attempt)")
                .font(T.mono(11, .semibold))
                .monospacedDigit()
                .foregroundColor(T.orange)
            if let secs = countdownSeconds {
                Text(secs > 0 ? String(localized: "约 \(secs) 秒后") : String(localized: "即将重试"))
                    .font(T.font(11))
                    .monospacedDigit()
                    .foregroundColor(T.text2)
            }
            if showDevDetail, let code = retry.reasonCode, !code.isEmpty {
                Text(code)
                    .font(T.mono(10))
                    .foregroundColor(T.text3)
                    .lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, T.sp3)
        .padding(.vertical, 8)
        .background(T.orange.opacity(0.10))
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.orange.opacity(0.32), lineWidth: 1))
        .accessibilityIdentifier("05-api-retry-banner")
        .task(id: retry) {
            now = Date()
            guard retry.nextRetryAt != nil else { return }
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if Task.isCancelled { break }
                now = Date()
            }
        }
    }
}

struct RunningBackToBottomRing: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var rotating = false

    var body: some View {
        Circle()
            .trim(from: 0, to: 0.28)
            .stroke(
                T.accent,
                style: StrokeStyle(lineWidth: 2, lineCap: .round))
            .frame(width: 48, height: 48)
            .rotationEffect(.degrees(rotating ? 360 : 0))
            .onAppear {
                guard !reduceMotion else { return }
                withAnimation(.linear(duration: 1.0).repeatForever(autoreverses: false)) {
                    rotating = true
                }
            }
            .allowsHitTesting(false)
    }
}
