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
    /// U-12：推送前读取当前分支名、远端名与待推送提交数
    @State private var repoSummary: GitRepositorySummary? = nil
    /// P-11：单文件全屏 Diff 步进与追问
    @State private var singleFileReviewTarget: DiffFile? = nil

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
                if !viewModel.files.isEmpty || !viewModel.filterQuery.isEmpty {
                    HStack(spacing: T.sp2) {
                        HStack(spacing: 6) {
                            Image(systemName: "magnifyingglass")
                                .font(.system(size: 12))
                                .foregroundColor(T.text3)
                            TextField("筛选文件名…", text: $viewModel.filterQuery)
                                .font(T.font(13))
                                .foregroundColor(T.text)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .accessibilityIdentifier("05-changes-filter")
                            if !viewModel.filterQuery.isEmpty {
                                Button {
                                    viewModel.filterQuery = ""
                                } label: {
                                    Image(systemName: "xmark.circle.fill")
                                        .font(.system(size: 13))
                                        .foregroundColor(T.text3)
                                        .frame(width: 32, height: 32)
                                        .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(.horizontal, 10)
                        .frame(minHeight: 36)
                        .background(T.bgInput)
                        .clipShape(RoundedRectangle(cornerRadius: T.rS))

                        CodeWrapTogglePill(identifier: "05-changes-wrap-toggle")
                    }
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
            // 撑满再铺纸底（2026-12-19 UI 走查实证）：空态/载入态/错误态是非贪婪视图，
            // VStack 只有内容高并在 sheet 内垂直居中——纸底只盖中间一条，上下露出 sheet
            // 系统白底，底部 Git 动作栏也跟着悬在半空而非贴 sheet 底。有文件时 List
            // 贪婪撑满所以看不出。
            .frame(maxWidth: .infinity, maxHeight: .infinity)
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
                                Task {
                                    repoSummary = await store.repositorySummary()
                                    showPushConfirm = true
                                }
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
            .sheet(item: $singleFileReviewTarget) { target in
                SingleFileDiffSheet(
                    initialFileID: target.id,
                    viewModel: viewModel,
                    onAskAboutFile: onInsertMention == nil ? nil : { file in
                        let rawPath = file.stagePath ?? file.path
                        let label = (rawPath as NSString).lastPathComponent
                        let mention = ChatViewModel.buildFileMentionMarkdown(
                            path: rawPath,
                            label: label.isEmpty ? rawPath : label,
                            isDirectory: false,
                            workspaceRoot: nil)
                        singleFileReviewTarget = nil
                        dismiss()
                        onInsertMention?(mention)
                    })
            }
            .confirmationDialog(
                pushConfirmTitle,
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
                            let target = outcome.target ?? repoSummary?.remoteName ?? String(localized: "远端")
                            pushNotice = String(localized: "已推送到 \(target)")
                        }
                    }
                }
                Button(String(localized: "取消"), role: .cancel) {}
            } message: {
                Text(pushConfirmMessage)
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

    private var pushConfirmTitle: String {
        let branch = repoSummary?.branchName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !branch.isEmpty {
            return String(localized: "推送分支「\(branch)」到远端？")
        }
        return String(localized: "推送当前分支到远端？")
    }

    private var pushConfirmMessage: String {
        let remote = (repoSummary?.remoteName?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap {
            $0.isEmpty ? nil : $0
        } ?? "origin"
        if let ahead = repoSummary?.ahead {
            return String(localized: "远端：\(remote) · 待推送提交：\(ahead) 个")
        }
        return String(localized: "远端：\(remote)")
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
                ForEach(viewModel.filteredFiles) { file in
                    DiffFileCardView(
                        file: file,
                        viewModel: viewModel,
                        onInsertMention: onInsertMention,
                        onOpenSingleFile: { selected in
                            singleFileReviewTarget = selected
                        })
                }
                if viewModel.hasMoreChanges {
                    Button {
                        Task { await viewModel.loadMore(store: store) }
                    } label: {
                        HStack(spacing: T.sp2) {
                            if viewModel.isLoadingMore {
                                SpinnerView(size: 13)
                            } else {
                                Image(systemName: "plus.circle")
                                    .font(.system(size: 13, weight: .semibold))
                            }
                            Text(viewModel.isLoadingMore
                                 ? String(localized: "加载中…")
                                 : String(localized: "加载更多（+20）"))
                                .font(T.font(13, .semibold))
                        }
                        .foregroundColor(T.accentText)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(T.bgInput)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.border, lineWidth: 1))
                    }
                    .buttonStyle(.plain)
                    .disabled(viewModel.isLoadingMore)
                    .accessibilityIdentifier("05-changes-load-more")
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
        async let summaryTask = store.repositorySummary()
        await viewModel.load(store: store, conversationStore: conversationStore)
        await refreshStagedCount()
        repoSummary = await summaryTask
        viewModel.isLoading = false
    }
}

// MARK: - P-11 单文件全屏 Diff 步进与追问弹窗（‹ 上一文件 | 下一文件 › + 针对此文件提意见）

private struct SingleFileDiffSheet: View {
    @Environment(\.dismiss) private var dismiss
    let initialFileID: String
    @Bindable var viewModel: DiffViewModel
    var onAskAboutFile: ((DiffFile) -> Void)?

    @State private var currentIndex: Int = 0

    private var list: [DiffFile] {
        let filtered = viewModel.filteredFiles
        return filtered.isEmpty ? viewModel.files : filtered
    }

    private var currentFile: DiffFile? {
        guard !list.isEmpty else { return nil }
        let idx = min(max(0, currentIndex), list.count - 1)
        return list[idx]
    }

    var body: some View {
        NavigationStack {
            Group {
                if let file = currentFile {
                    ScrollView {
                        VStack(alignment: .leading, spacing: T.sp2) {
                            HStack(spacing: T.sp2) {
                                Text(PathFormatter.middleTruncate(file.path, maxChars: 44))
                                    .font(T.mono(12, .semibold))
                                    .foregroundColor(T.text)
                                    .lineLimit(1)
                                Spacer(minLength: 0)
                                Text("+\(file.added)")
                                    .font(T.mono(11, .semibold))
                                    .foregroundColor(T.add)
                                Text("-\(file.removed)")
                                    .font(T.mono(11, .semibold))
                                    .foregroundColor(T.del)
                            }
                            .padding(.horizontal, T.sp4)
                            .padding(.top, T.sp2)

                            DiffLineListView(lines: file.lines, screenPrefix: "08-single")
                                .clipShape(RoundedRectangle(cornerRadius: T.rM))
                                .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.border, lineWidth: 1))
                                .padding(.horizontal, T.sp4)
                        }
                        .padding(.bottom, T.sp4)
                    }
                } else {
                    EmptyStateView(
                        icon: "doc.text",
                        title: String(localized: "暂无文件变更"),
                        detail: "")
                }
            }
            // 同「更改」sheet：撑满再铺纸底，空态不露出系统白底
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(T.bg)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button(String(localized: "关闭")) { dismiss() }
                        .frame(minWidth: 44, minHeight: 44)
                }
                ToolbarItem(placement: .principal) {
                    Text(list.isEmpty ? "" : "\(min(currentIndex + 1, list.count)) / \(list.count)")
                        .font(T.mono(12, .semibold))
                        .foregroundColor(T.text2)
                }
                ToolbarItem(placement: .topBarTrailing) {
                    CodeWrapTogglePill(identifier: "08-single-wrap-toggle")
                }
            }
            .safeAreaInset(edge: .bottom) {
                if let file = currentFile {
                    HStack(spacing: T.sp2) {
                        Button {
                            currentIndex = max(0, currentIndex - 1)
                        } label: {
                            HStack(spacing: 4) {
                                Image(systemName: "chevron.left")
                                    .font(.system(size: 12, weight: .semibold))
                                Text("上一文件")
                                    .font(T.font(13, .semibold))
                            }
                            .foregroundColor(currentIndex > 0 ? T.text : T.text3)
                            .padding(.horizontal, 12)
                            .frame(minHeight: 44)
                            .background(T.bgInput)
                            .clipShape(RoundedRectangle(cornerRadius: T.rS))
                        }
                        .buttonStyle(.plain)
                        .disabled(currentIndex <= 0)
                        .accessibilityIdentifier("08-single-prev")

                        Button {
                            currentIndex = min(list.count - 1, currentIndex + 1)
                        } label: {
                            HStack(spacing: 4) {
                                Text("下一文件")
                                    .font(T.font(13, .semibold))
                                Image(systemName: "chevron.right")
                                    .font(.system(size: 12, weight: .semibold))
                            }
                            .foregroundColor(currentIndex < list.count - 1 ? T.text : T.text3)
                            .padding(.horizontal, 12)
                            .frame(minHeight: 44)
                            .background(T.bgInput)
                            .clipShape(RoundedRectangle(cornerRadius: T.rS))
                        }
                        .buttonStyle(.plain)
                        .disabled(currentIndex >= list.count - 1)
                        .accessibilityIdentifier("08-single-next")

                        if let onAskAboutFile {
                            Button {
                                onAskAboutFile(file)
                            } label: {
                                HStack(spacing: 5) {
                                    Image(systemName: "bubble.left.and.text.bubble.right")
                                        .font(.system(size: 12, weight: .semibold))
                                    Text("针对此文件提意见")
                                        .font(T.font(13, .semibold))
                                        .lineLimit(1)
                                }
                                .foregroundColor(T.onSeal)
                                .frame(maxWidth: .infinity, minHeight: 44)
                                .background(T.seal)
                                .clipShape(RoundedRectangle(cornerRadius: T.rS))
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("08-single-ask-file")
                        }
                    }
                    .padding(.horizontal, T.sp4)
                    .padding(.vertical, T.sp2)
                    .background(
                        Rectangle()
                            .fill(.ultraThinMaterial)
                            .overlay(Rectangle().fill(T.tabbarBg))
                            .overlay(alignment: .top) { Divider().overlay(T.border) }
                            .ignoresSafeArea(edges: .bottom)
                    )
                }
            }
            .onAppear {
                if let idx = list.firstIndex(where: { $0.id == initialFileID }) {
                    currentIndex = idx
                }
            }
        }
    }
}
