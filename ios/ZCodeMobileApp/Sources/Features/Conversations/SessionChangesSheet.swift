import SwiftUI

// MARK: - 会话「更改」sheet（2026-11-25 三 tab 重构，design/design-spec.md §1）
//
// 原全局「文件」tab 的会话化承载：DiffReviewView 的「本次会话」分段此前取
// 「最近活跃会话」兜底（DiffReviewView.swift「文件 Tab 无会话上下文」注释）——
// 三 tab 后从会话页打开，sessionId 显式传入，作用域终于正确；默认落在「本次会话」，
// 未暂存/已暂存两档保留（web GitPane 同源分段）。
// 数据 = conversationFileChangesV4 / git.getChanges；写面 = git 通道
// stagePaths/unstagePaths 桌面代执行（web GitPane 同参同面）；「全部批准」仅在
// 会话/未暂存源出现（会话源 = 逐文件 stagePaths，未暂存源 = store.approveAll 工作区
// 未决集——与原全局动作栏同语义）。U-5：写面失败原文上屏，卡片不撤。
struct SessionChangesSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.fileStore) private var store
    @Environment(\.conversationStore) private var conversationStore
    @Environment(AppSettingsModel.self) private var settings
    let sessionId: String
    let sessionTitle: String
    var initialSource: DiffViewModel.DiffSource?
    var onInsertMention: ((String) -> Void)?

    @State private var viewModel = DiffViewModel()
    /// 全部批准进行中（spinner + disabled：桌面 stagePaths 往返期间无指示即「点了没反应」）
    @State private var isApprovingAll = false
    @State private var showPushConfirm = false
    @State private var isPushing = false
    @State private var pushNotice: String? = nil
    /// P-08：Git 闭环（Stage → Commit → Push + CommitGraph）
    @State private var stagedCount: Int = 0
    @State private var showCommitSheet = false
    @State private var showCommitGraph = false
    @State private var pendingCommitReconcile = false

    init(
        sessionId: String,
        sessionTitle: String,
        initialSource: DiffViewModel.DiffSource? = nil,
        onInsertMention: ((String) -> Void)? = nil
    ) {
        self.sessionId = sessionId
        self.sessionTitle = sessionTitle
        self.initialSource = initialSource
        self.onInsertMention = onInsertMention
    }

    private var humanizedLoadErrorDetail: String {
        guard let raw = viewModel.loadError else { return "" }
        let translated = HumanErrorTranslator.translate(raw)
        if settings.effectiveDeveloperMode,
           translated.technicalDetail != translated.userSummary,
           !translated.technicalDetail.isEmpty {
            return "\(translated.userSummary)\n\(translated.technicalDetail)"
        }
        return translated.userSummary
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                // F4：源切换分段器外置到加载/空态之上，避免空态锁死用户无法切到 staged/session/branch
                if viewModel.isRemote {
                    ZSegmentedPicker(
                        items: DiffViewModel.DiffSource.allCases,
                        label: \.label,
                        selection: Binding(
                            get: { viewModel.source },
                            set: { newValue in
                                Task {
                                    await viewModel.select(newValue, store: store)
                                    await refreshStagedCount()
                                }
                            }),
                        identifierPrefix: "05-changes-seg")
                    .padding(.horizontal, T.sp4)
                    .padding(.vertical, T.sp2)
                }
                if let pushNotice {
                    HStack(spacing: T.sp2) {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 13))
                        Text(pushNotice)
                            .font(T.font(12, .semibold))
                            .lineLimit(2)
                        Spacer(minLength: 0)
                    }
                    .foregroundColor(T.accentText)
                    .padding(.horizontal, T.sp4)
                    .padding(.bottom, T.sp2)
                    .accessibilityIdentifier("05-changes-notice")
                }
                if let error = viewModel.actionError {
                    // U-11：写面失败经 HumanErrorTranslator 人话化上屏，同时保留可展开技术详情与重试 CTA
                    HumanErrorBanner(
                        rawError: error,
                        identifier: "05-changes-action-error",
                        onRecover: { _ in
                            Task {
                                viewModel.actionError = nil
                                await reload()
                            }
                        },
                        onDismiss: { viewModel.actionError = nil })
                    .padding(.horizontal, T.sp4)
                    .padding(.bottom, T.sp2)
                }
                if viewModel.isLoading {
                    CenterLoadingView(text: "正在读取变更…")
                        .accessibilityIdentifier("05-changes-loading")
                } else if viewModel.files.isEmpty, viewModel.loadError != nil {
                    EmptyStateView(
                        icon: "exclamationmark.triangle",
                        title: String(localized: "文件变更读取失败"),
                        detail: humanizedLoadErrorDetail,
                        cta: String(localized: "重试"),
                        ctaAction: { Task { await reload() } },
                        ctaIdentifier: "05-changes-retry")
                        .accessibilityIdentifier("05-changes-load-error")
                } else if viewModel.files.isEmpty {
                    EmptyStateView(
                        icon: "checkmark.seal",
                        title: emptyTitle,
                        detail: emptyDetail)
                        .accessibilityIdentifier("05-changes-empty")
                } else {
                    fileList
                }
            }
            .background(T.bg)
            .navigationTitle(String(localized: "更改"))
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(isPresented: $showCommitGraph) {
                CommitGraphPage()
            }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button(String(localized: "完成")) { dismiss() }
                        .frame(minWidth: 44, minHeight: 44)
                        .accessibilityIdentifier("05-changes-close")
                }
                ToolbarItem(placement: .principal) {
                    VStack(spacing: 0) {
                        Text(sessionTitle)
                            .font(T.font(13, .semibold))
                            .foregroundColor(T.text)
                            .lineLimit(1)
                        if showsApproveAll, viewModel.pendingCount > 0 {
                            Text(String(localized: "\(viewModel.pendingCount) 个文件待暂存"))
                                .font(T.font(11))
                                .foregroundColor(T.text3)
                        } else if viewModel.isRemote, stagedCount > 0 {
                            Text(String(localized: "\(stagedCount) 个文件已暂存可提交"))
                                .font(T.font(11))
                                .foregroundColor(T.accentText)
                        }
                    }
                }
                if viewModel.isRemote {
                    ToolbarItem(placement: .topBarTrailing) {
                        HStack(spacing: 2) {
                            Button {
                                showCommitGraph = true
                            } label: {
                                Image(systemName: "point.topleft.down.curvedto.point.bottomright.up")
                                    .font(.system(size: 15))
                                    .foregroundColor(T.text2)
                                    .frame(width: 44, height: 44)
                                    .contentShape(Rectangle())
                            }
                            .accessibilityLabel(String(localized: "提交图谱"))
                            .accessibilityIdentifier("05-changes-commit-graph")

                            Button {
                                showPushConfirm = true
                            } label: {
                                Image(systemName: "arrow.up.circle")
                                    .font(.system(size: 16))
                                    .foregroundColor(isPushing ? T.text3 : T.accentText)
                                    .frame(width: 44, height: 44)
                                    .contentShape(Rectangle())
                            }
                            .disabled(isPushing)
                            .accessibilityLabel(String(localized: "推送"))
                            .accessibilityIdentifier("05-changes-push")
                        }
                    }
                }
            }
            .sheet(isPresented: $showCommitSheet, onDismiss: {
                if pendingCommitReconcile {
                    pendingCommitReconcile = false
                    Task {
                        await reload()
                    }
                } else {
                    Task { await refreshStagedCount() }
                }
            }) {
                CommitSheet(onCommitted: { hash in
                    let shortHash = hash ?? ""
                    pushNotice = shortHash.isEmpty
                        ? String(localized: "已提交")
                        : String(localized: "已提交 · \(shortHash)")
                    stagedCount = 0
                    pendingCommitReconcile = true
                })
                .accessibilityIdentifier("05-changes-commit-sheet")
            }
            .confirmationDialog(
                String(localized: "推送当前分支到远端？"),
                isPresented: $showPushConfirm,
                titleVisibility: .visible) {
                Button(String(localized: "推送")) {
                    Task {
                        isPushing = true
                        pushNotice = nil
                        viewModel.actionError = nil
                        let outcome = await store.gitPush()
                        isPushing = false
                        if let err = outcome.errorMessage {
                            viewModel.actionError = err
                        } else {
                            let target = outcome.target ?? String(localized: "远端")
                            pushNotice = String(localized: "已推送到 \(target)")
                        }
                    }
                }
                Button(String(localized: "取消"), role: .cancel) {}
            }
            .safeAreaInset(edge: .bottom) {
                if showsBottomGitBar {
                    bottomGitBar
                }
            }
            .onChange(of: viewModel.pendingCount) { _, _ in
                Task { await refreshStagedCount() }
            }
            .task {
                // sessionId 显式预设（会话页打开带 sessionId，首页快捷入口传空串落在工作区未暂存）
                viewModel.sessionId = sessionId.isEmpty ? nil : sessionId
                if let initialSource {
                    viewModel.source = initialSource
                } else if store.isRemote && !sessionId.isEmpty {
                    viewModel.source = .session
                } else {
                    viewModel.source = .workspaceUnstaged
                }
                await reload()
            }
        }
    }

    private var emptyTitle: String {
        viewModel.source == .session ? String(localized: "本会话暂无文件变更") : String(localized: "工作区是干净的")
    }

    private var emptyDetail: String {
        viewModel.source == .session
            ? String(localized: "该会话尚未产生文件写入")
            : String(localized: "没有待处理的变更，或已全部处理完毕")
    }

    /// 「全部批准」可见性：会话源 + 未暂存源（已暂存集已入 index，无「批准」语义）
    private var showsApproveAll: Bool {
        viewModel.source != .workspaceStaged && viewModel.source != .branch
    }

    private var showsBottomGitBar: Bool {
        (!viewModel.files.isEmpty && showsApproveAll) || viewModel.isRemote
    }

    private var fileList: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: T.sp3) {
                if viewModel.source == .branch, let label = viewModel.branchComparisonLabel, !label.isEmpty {
                    Text(label)
                        .font(T.mono(11))
                        .foregroundColor(T.text3)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                if viewModel.hasMoreChanges {
                    HStack(spacing: T.sp2) {
                        Image(systemName: "ellipsis.circle")
                            .font(.system(size: 12))
                            .foregroundColor(T.text3)
                        Text(String(localized: "仅显示前 20 个文件，更多变更请在桌面端查看"))
                            .font(T.font(12))
                            .foregroundColor(T.text3)
                        Spacer(minLength: 0)
                    }
                    .padding(.horizontal, T.sp3)
                    .frame(minHeight: 36)
                    .background(T.bgInput)
                    .clipShape(RoundedRectangle(cornerRadius: T.rS))
                }
                ForEach(viewModel.files) { file in
                    DiffFileCardView(
                        file: file,
                        viewModel: viewModel,
                        onInsertMention: onInsertMention)
                }
                Color.clear.frame(height: 24)
            }
            .padding(.horizontal, T.sp4)
        }
        .scrollIndicators(.hidden)
    }

    /// P-08：底部 Git 闭环动作栏（全部暂存 + 一站式提交 Stage → Commit）
    private var bottomGitBar: some View {
        let showStageAllButton = !viewModel.files.isEmpty && showsApproveAll
        let commitIsPrimary = !showStageAllButton && stagedCount > 0
        return HStack(spacing: T.sp2) {
            if showStageAllButton {
                Button {
                    approveAll()
                } label: {
                    HStack(spacing: T.sp1) {
                        if isApprovingAll { SpinnerView(size: 14) }
                        Text(isApprovingAll
                             ? String(localized: "暂存中…")
                             : String(localized: "全部暂存（\(viewModel.pendingCount)）"))
                            .font(T.font(14, .semibold))
                            .foregroundColor(isApprovingAll || viewModel.pendingCount == 0 ? T.text2 : T.onAccent)
                    }
                    .frame(maxWidth: .infinity, minHeight: 48)
                    .background(isApprovingAll || viewModel.pendingCount == 0 ? T.bgInput : T.accent)
                    .clipShape(RoundedRectangle(cornerRadius: T.rM))
                }
                .disabled(isApprovingAll || viewModel.pendingCount == 0)
                .accessibilityIdentifier("05-changes-approve-all")
            }

            if viewModel.isRemote {
                Button {
                    pushNotice = nil
                    viewModel.actionError = nil
                    showCommitSheet = true
                } label: {
                    HStack(spacing: T.sp1) {
                        Image(systemName: "arrow.up.doc")
                            .font(.system(size: 13, weight: .semibold))
                        Text(stagedCount > 0
                             ? String(localized: "提交（\(stagedCount)）")
                             : String(localized: "提交"))
                            .font(T.font(14, .semibold))
                    }
                    .foregroundColor(
                        commitIsPrimary
                            ? T.onAccent
                            : (stagedCount > 0 ? T.accentText : T.text3))
                    .padding(.horizontal, showStageAllButton ? T.sp3 : T.sp4)
                    .frame(maxWidth: showStageAllButton ? nil : .infinity, minHeight: 48)
                    .background(
                        commitIsPrimary
                            ? T.accent
                            : (stagedCount > 0 ? T.accentDim : T.bgInput))
                    .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    .overlay {
                        if !commitIsPrimary {
                            RoundedRectangle(cornerRadius: T.rM)
                                .stroke(stagedCount > 0 ? T.accent.opacity(0.45) : T.border, lineWidth: 1)
                        }
                    }
                }
                .disabled(stagedCount == 0)
                .accessibilityIdentifier("05-changes-commit")
            }
        }
        .padding(.horizontal, T.sp4)
        .padding(.top, T.sp2)
        .padding(.bottom, 6)
        .background(
            Rectangle()
                .fill(.ultraThinMaterial)
                .overlay(Rectangle().fill(T.tabbarBg))
                .overlay(alignment: .top) { Divider().overlay(T.border) }
                .ignoresSafeArea(edges: .bottom)
        )
    }

    private func approveAll() {
        guard !isApprovingAll else { return }
        let pendingPaths = viewModel.files
            .filter { !$0.isApproved }
            .map { $0.stagePath ?? $0.path }
        guard !pendingPaths.isEmpty else { return }
        let source = viewModel.source
        isApprovingAll = true
        viewModel.actionError = nil
        Task {
            var firstError: String?
            if source == .session {
                // 会话作用域逐文件批准（不用全局 approveAll——它作用于整个工作区未暂存集）
                for path in pendingPaths where firstError == nil {
                    if let error = await store.setFileDecision(path: path, approved: true) {
                        firstError = error
                    }
                }
            } else {
                firstError = await store.approveAll()
            }
            isApprovingAll = false
            if let firstError {
                viewModel.actionError = firstError
                UINotificationFeedbackGenerator().notificationOccurred(.error)
            } else {
                UINotificationFeedbackGenerator().notificationOccurred(.success)
                await reload()
            }
        }
    }

    private func refreshStagedCount() async {
        guard store.isRemote else {
            stagedCount = 0
            return
        }
        let staged = await store.diffFiles(sourceId: "staged")
        stagedCount = staged.count
    }

    private func reload() async {
        viewModel.isLoading = true
        await viewModel.load(store: store, conversationStore: conversationStore)
        await refreshStagedCount()
        viewModel.isLoading = false
    }
}
