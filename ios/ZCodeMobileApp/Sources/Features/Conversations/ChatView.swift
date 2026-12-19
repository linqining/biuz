import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

/// Agent 对话（Push L2）
/// 连接态与演示态共用发送/应答链路（v3 纠偏：客户端发命令、桌面代执行）；
/// 连接态增量面：桌面端模型只读 chips、待审批交互卡、向上分页。
struct ChatView: View {
    @Environment(AppRouter.self) private var router
    @Environment(\.dismiss) private var dismiss
    @Environment(\.conversationStore) private var store
    @Environment(\.fileStore) private var fileStore
    // 详情态连接横幅数据源（safeAreaInset 插入式承载——push 态 RootView 底部
    // overlay 横幅会盖住 composer 输入框，UI/UX 验收 P1 2026-10-07）
    @Environment(AppSession.self) private var session
    @Environment(AppSettingsModel.self) private var appSettings
    let conversationID: String

    @State private var viewModel: ChatViewModel?
    @State private var observeTask: Task<Void, Never>?
    /// loadOlder 顶部插入识别：插入后的首次 count 变化不滚底（保持阅读位置）
    @State private var prependGuardFirstID: String?
    /// composer 输入焦点（提升到本视图：面板展开等兄弟视图要精确失焦收键盘——
    /// iOS 26 上 UIApplication.sendAction(resignFirstResponder) 对 SwiftUI TextField
    /// 不可靠，FocusState 绑定下传 ComposerBar 是唯一稳定通道）
    @FocusState private var composerFocused: Bool
    /// 会话面板展开态（SessionPanelsView 绑定）：键盘弹出即收起面板——面板+键盘
    /// +composer 总高超屏，VStack 溢出致面板与 composer 层重叠、点按全被吞
    /// （真机反馈 2026-10-07「workflow 打开时键盘收不起、面板也点不收」）
    @State private var expandedPanel: SessionPanelKind?
    /// 回合工作折叠态集合（默认收起完成回合，仅含在集合中的 turnKey 展开）
    @State private var expandedTurns: Set<String> = []
    /// 工作流完成卡产物详情 sheet（点交付物/产物索引行；nil = 收起）
    @State private var workflowArtifactSheet: WorkflowArtifactRequest?
    /// 036 白板浮层（web 侧栏面板同位；零 RPC 纯客户端，语义见 WhiteboardModel）
    @State private var whiteboardOpen = false
    /// G6 待办清单展开 sheet（web StatusCapsule id="todo" 可点展开的移动对位）
    @State private var todoSheetOpen = false
    /// G49 滚动位置记忆：顶层可见消息 id（scrollPosition 双向绑定）+ U-10 进页 3.5s「回到上次位置 ↑」胶囊
    @State private var scrollPositionId: String?
    @State private var initialSavedScrollCandidateId: String?
    @State private var returnToSavedScrollId: String?
    @State private var returnToSavedTask: Task<Void, Never>?
    @State private var didEvaluateInitialSavedScroll = false
    // G9 + U-10：行高缓存 + 活尾跟随判定（iOS 17 末行哨兵与 iOS 18 onScrollGeometryChange 双保障）
    let rowHeightCache = TimelineRowHeightCache()
    @State private var followingTail = true
    @State private var showBackToBottom = false
    @State private var isTailSentinelVisible = true
    /// U-01：内嵌审批/提问卡输入框焦点追踪（聚焦时自动隐藏底部 ComposerBar 与 QueueBar）
    @State private var focusedApprovalIds: Set<String> = []
    private var isApprovalInputFocused: Bool { !focusedApprovalIds.isEmpty }
    /// 搜索跳转定位游标（U-08 原位高亮与上下跳步导航）
    @State private var searchCursor: Int = 0
    @State private var searchScrollTargetId: String? = nil
    @State private var forkNotice: String?
    @State private var forkNoticeTitle: String?
    @State private var forkNoticeFailure: String?
    /// 划词「引用到输入框」待追加尾块（追加到 composer draft）
    @State private var composerDraftQuote: String?
    /// 划词「在新会话询问」待询问消息（呈现期捕获，§5-15）
    @State private var askInNewSessionMessage: ChatMessage?
    @State private var askQuestionDraft = ""
    // ⋯ 菜单面（2026-11-25 三 tab 重构：更改/文件/执行输出原全局 tab 的会话化入口）
    @State private var showTaskOutputSheet = false
    @State private var showChangesSheet = false
    /// G38 命令中心统一搜索 sheet（⋯菜单入口）
    @State private var showCommandCenter = false
    /// G15 @ 文件提及面板（composer 工具行入口；ReferenceFilePickerSheet 复用）
    @State private var showMentionPicker = false
    @State private var showFilesSheet = false
    /// 重命名 alert 呈现载荷（§5-15 呈现期捕获：确认回调不回读宿主 @State）
    @State private var renamePresentation: RenamePresentation?
    @State private var renameText = ""
    /// U-12：标未读/归档零确认即时生效 + 4s「已归档 · 撤销」浮动提示条
    @State private var inlineActionToast: String?
    @State private var archivedUndoTargetId: String?
    @State private var toastDismissTask: Task<Void, Never>?
    /// 二级模型选择器（2026-11-25 批4：替换扁平模型长列表；思考胶囊仍走 ComposerOptionSheet）
    @State private var showModelPicker = false

    var body: some View {
        chatMenuOverlays(
        Group {
            if let viewModel {
                content(viewModel)
            } else {
                CenterLoadingView(text: "正在载入会话…")
                    .accessibilityIdentifier("05-loading-center")
            }
        }
        .background(T.bg)
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(false)
        // APP-DIFF[D001] platform: web 侧边抽屉（side pane，宽 min(88vw,28rem)）在 iOS 投影为
        // .sheet 原生弹层组（产物/白板/附件/composer/相机），手势与焦点管理由系统承担
        // 工作流完成卡产物详情（点交付物/产物索引行；viewModel 透传 store 私有读面）
        .sheet(item: $workflowArtifactSheet) { request in
            WorkflowArtifactSheetView(request: request, onClose: {
                workflowArtifactSheet = nil
            }, load: { req in
                await viewModel?.workflowArtifactContent(req) ?? nil
            })
            .presentationDetents([.large])
        }
        // 键盘弹出即收起面板（单屏保一个焦点：面板+键盘+composer 总高超屏，溢出
        // 后面板与 safeAreaInset 层重叠、点按全被上层吞——真机反馈 2026-10-07；
        // 面板展开→收键盘的反向联动已存在，此处补正向）
        .onChange(of: composerFocused) { _, focused in
            if focused {
                if expandedPanel != nil {
                    withAnimation(.easeInOut(duration: 0.15)) { expandedPanel = nil }
                }
                if !focusedApprovalIds.isEmpty {
                    focusedApprovalIds.removeAll()
                }
            }
        }
        .toolbarBackground(T.bg, for: .navigationBar)
        .toolbar {
            // P-07 + U-01：废除 60pt 双顶栏，主行显会话标题、次行显 📁 项目名
            ToolbarItem(placement: .principal) {
                VStack(spacing: 1) {
                    HStack(spacing: 5) {
                        if viewModel?.conversation?.isRunning == true {
                            HeartbeatOnlineDot(isOnline: true)
                        }
                        Text(viewModel?.conversation?.displayTitle ?? String(localized: "任务会话"))
                            .font(T.font(14, .semibold))
                            .foregroundColor(T.text)
                            .lineLimit(1)
                    }
                    if let projectName = viewModel?.conversation?.projectName?
                        .trimmingCharacters(in: .whitespacesAndNewlines),
                       !projectName.isEmpty {
                        HStack(spacing: 3) {
                            Image(systemName: "folder")
                                .font(.system(size: 9))
                            Text(projectName)
                                .font(T.font(11))
                                .lineLimit(1)
                        }
                        .foregroundColor(T.text3)
                    }
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("05-header")
            }
            // P-07：右上角黄金位常驻 [更改] + ⋯
            ToolbarItem(placement: .topBarTrailing) {
                HStack(spacing: 2) {
                    topBarChangesButton
                    topBarMoreMenu
                }
                .accessibilityElement(children: .contain)
            }
        }
        // store 换源重绑（mock→remote 装配完成）：冷启自动重连架构下，连接完成前进
        // 会话页会绑到 mock store——空列表+演示 chips 且永不自愈（同 ConversationListView
        // 的 .task(id:) 修复口径）。旧观察流经 Task.cancel 终结（AsyncStream 取消语义）。
        .task(id: ObjectIdentifier(store)) {
            observeTask?.cancel()
            let vm = ChatViewModel(store: store, conversationID: conversationID)
            viewModel = vm
            observeTask = Task {
                await withTaskGroup(of: Void.self) { group in
                    group.addTask { await vm.observe() }
                    // 桌面端模型选择变化流（连接态 onDidChange 驱动 chips 只读刷新；演示态流立即结束）
                    group.addTask { await vm.observeModelSelection() }
                }
            }
            // 「显示思考过程」设置镜像（web 同名开关）：装配即写入 + 变更重载
            if let remote = store as? RemoteConversationStore {
                remote.showThinkingProcess = appSettings.value.showThinkingProcess
            }
            // U-10：默认落底部最新消息；若记忆位停在历史位置，首帧加载完成后浮出 3.5s「回到上次位置 ↑」胶囊
            initialSavedScrollCandidateId = ChatScrollMemory.shared.load(key: ChatScrollMemory.key(
                workspace: session.connection.workspace, conversationID: conversationID))
            returnToSavedScrollId = nil
            didEvaluateInitialSavedScroll = false
            // G9：会话切换清行高缓存（上游 clear() 同口径——turnId/messageId 跨会话
            // 不假设全局唯一）
            rowHeightCache.clear()
            followingTail = true
            isTailSentinelVisible = true
            showBackToBottom = false
            await vm.load()
        }
        .onChange(of: appSettings.value.showThinkingProcess) { _, show in
            guard let remote = store as? RemoteConversationStore else { return }
            remote.showThinkingProcess = show
            Task { await viewModel?.load() }
        }
        .onChange(of: composerDraftQuote) { _, newValue in
            // 划词「引用到输入框」：userselect 尾块追加 composer 草稿 + 聚焦
            // （具名解绑：guard let 影子名 quote 与 .task 内属性赋值并用触发
            // Swift 前端断言崩溃——§5-17④ 同型，2026-11-23 编译实证）
            guard let quoteText = newValue, !quoteText.isEmpty else { return }
            let current = viewModel?.draft ?? ""
            let joined = current.isEmpty ? quoteText : current + "\n\n" + quoteText
            viewModel?.draft = joined
            composerDraftQuote = nil
            composerFocused = true
        }
        .sheet(item: $askInNewSessionMessage, onDismiss: { askQuestionDraft = "" }) { message in
            // 划词「在新会话询问」：呈现期捕获 message（§5-15）；提交走
            // createSelectionSideSession（firstInput = 引用尾块 + 用户问题）
            ScrollView {
                VStack(alignment: .leading, spacing: T.sp3) {
                    Text(String(localized: "在新会话询问"))
                        .font(T.font(15, .bold))
                        .foregroundColor(T.text)
                    Text(message.text)
                        .font(T.font(12))
                        .foregroundColor(T.text3)
                        .lineLimit(4)
                        .padding(.horizontal, T.sp2)
                        .padding(.vertical, 8)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(T.bgCode)
                        .clipShape(RoundedRectangle(cornerRadius: T.rS))
                    TextField(String(localized: "要询问的问题"), text: $askQuestionDraft, axis: .vertical)
                        .font(T.font(13))
                        .foregroundColor(T.text)
                        .lineLimit(2...5)
                        .padding(.horizontal, T.sp2)
                        .padding(.vertical, 8)
                        .background(T.bgInput)
                        .clipShape(RoundedRectangle(cornerRadius: T.rS))
                    HStack(spacing: T.sp3) {
                        Button(String(localized: "取消")) {
                            askQuestionDraft = ""
                            askInNewSessionMessage = nil
                        }
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                        Button(String(localized: "询问")) {
                            let question = askQuestionDraft
                            askQuestionDraft = ""
                            askInNewSessionMessage = nil
                            Task {
                                let sid = await viewModel?.askInNewSession(message, question: question)
                                if let sid {
                                    await presentForkNotice(sessionID: sid)
                                } else {
                                    forkNoticeFailure = String(localized: "派生会话创建失败（桌面端版本或连接状态）")
                                }
                            }
                        }
                        .disabled(askQuestionDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(askQuestionDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? T.bgInput : T.accent)
                        .foregroundStyle(askQuestionDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? T.text3 : T.onAccent)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    }
                }
                .padding(T.sp4)
            }
            .background(T.bgElevated)
            .presentationBackground(T.bgElevated)
            .presentationDetents([.medium, .large])
            .accessibilityIdentifier("l6-ask-new-sheet")
        }
        )
    }

    /// ⋯ 菜单承载 sheets/alerts（批3：执行输出/更改/文件 + 重命名/归档/标记未读）。
    /// 独立函数拆解 body 表达式复杂度（2026-11-25 编译实证：追加 sheet 簇后
    /// body 单表达式超时 unable to type-check in reasonable time）。
    @ViewBuilder
    private func chatMenuOverlays(_ base: some View) -> some View {
        base
        // ⋯「执行输出」（原任务 tab 详情页的会话化承载；TaskRecord 由当前会话构建，
        // 轨迹/元数据/停止全部以 sessionId 寻址，行为与原 push 页一致）
        .sheet(isPresented: $showTaskOutputSheet) {
            TaskOutputSheetHost(conversation: viewModel?.conversation)
        }
        // ⋯ / 顶栏「更改」（P-08：支持一键提交、提交图谱、以及引用到对话直入草稿）
        .sheet(isPresented: $showChangesSheet) {
            SessionChangesSheet(
                sessionId: conversationID,
                sessionTitle: viewModel?.conversation?.displayTitle ?? String(localized: "任务会话"),
                onInsertMention: { mention in
                    showChangesSheet = false
                    insertMentionIntoComposer(mention)
                })
        }
        // G15 @ 文件提及面板（ReferenceFilePickerSheet 复用——G-024 组件；点选插 @path）
        .sheet(isPresented: $showMentionPicker) {
            ReferenceFilePickerSheet(store: fileStore) { node in
                showMentionPicker = false
                let mention = ChatViewModel.buildFileMentionMarkdown(
                    path: node.path,
                    label: node.name,
                    isDirectory: node.isDirectory,
                    workspaceRoot: session.connection.workspace?.path)
                insertMentionIntoComposer(mention)
            }
        }
        // G38 命令中心统一搜索（保留 sheet 宿主防回归；入口已上浮至会话首页 P-06）
        .sheet(isPresented: $showCommandCenter) {
            CommandCenterSheet(
                session: session,
                store: store,
                fileStore: fileStore,
                onOpenConversation: { target in
                    router.pushChat(conversationID: target)
                },
                onInsertMention: { mention in
                    showCommandCenter = false
                    insertMentionIntoComposer(mention)
                })
        }
        // ⋯「文件」（P-08：传递 onInsertMention 回调，点「引用到对话 (@)」直入草稿并收起 sheet）
        .sheet(isPresented: $showFilesSheet) {
            NavigationStack {
                FileTreeView(onInsertMention: { mention in
                    showFilesSheet = false
                    insertMentionIntoComposer(mention)
                })
                .navigationDestination(for: FileRoute.self) { route in
                    switch route {
                    case .tree:
                        FileTreeView(onInsertMention: { mention in
                            showFilesSheet = false
                            insertMentionIntoComposer(mention)
                        })
                    case .preview(let node):
                        FilePreviewView(node: node, onInsertMention: { mention in
                            showFilesSheet = false
                            insertMentionIntoComposer(mention)
                        })
                    case .commitGraph:
                        CommitGraphPage()
                    }
                }
            }
        }
        // ⋯「重命名」（呈现期捕获：确认闭包捕获快照，不回读 renamePresentation）
        .alert("重命名会话", isPresented: Binding(
            get: { renamePresentation != nil },
            set: { if !$0 { renamePresentation = nil } })) {
            TextField("新名称", text: $renameText)
            Button("取消", role: .cancel) { renamePresentation = nil }
            Button("保存") {
                let newTitle = renameText
                let target = conversationID
                renamePresentation = nil
                Task { await store.renameConversation(newTitle, conversationID: target) }
            }
        } message: {
            Text("新名称会同步到桌面端任务列表")
        }
    }

    private func triggerMarkUnreadImmediately() {
        let target = conversationID
        let vm = viewModel
        Task {
            await store.markUnread(conversationID: target)
            let failure = await store.lastTaskWriteFailureText()
            if failure.isEmpty {
                presentTransientToast(String(localized: "已标记为未读"), undoArchiveId: nil)
            } else {
                vm?.inlineFailureText = failure
            }
        }
    }

    private func triggerArchiveImmediately() {
        let target = conversationID
        let vm = viewModel
        Task {
            await store.setArchived(true, conversationID: target)
            let failure = await store.lastArchiveFailureText()
            if failure.isEmpty {
                presentTransientToast(String(localized: "已归档"), undoArchiveId: target)
            } else {
                vm?.inlineFailureText = failure
            }
        }
    }

    private func presentTransientToast(_ text: String, undoArchiveId: String?) {
        toastDismissTask?.cancel()
        withAnimation(.easeOut(duration: 0.18)) {
            inlineActionToast = text
            archivedUndoTargetId = undoArchiveId
        }
        toastDismissTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            withAnimation(.easeIn(duration: 0.18)) {
                inlineActionToast = nil
                archivedUndoTargetId = nil
            }
        }
    }


    private func insertMentionIntoComposer(_ mention: String) {
        let current = viewModel?.draft ?? ""
        viewModel?.draft = ChatViewModel.appendMentionToken(mention, to: current)
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 120_000_000)
            composerFocused = true
        }
    }

    private func presentForkNotice(sessionID: String) async {
        let resolvedTitle = await viewModel?.resolveForkDisplayTitle(for: sessionID)
        forkNoticeTitle = resolvedTitle
        forkNotice = sessionID
    }

    private var topBarChangesButton: some View {
        Button {
            showChangesSheet = true
        } label: {
            HStack(spacing: 3) {
                Image(systemName: "arrow.left.arrow.right")
                    .font(.system(size: 11, weight: .semibold))
                if let changes = viewModel?.latestFileChanges, changes.files > 0, !changes.reverted {
                    if changes.additions > 0 || changes.deletions > 0 {
                        Text("+\(changes.additions)/-\(changes.deletions)")
                            .font(T.mono(10, .semibold))
                    } else {
                        Text("\(changes.files)")
                            .font(T.mono(10, .semibold))
                    }
                } else {
                    Text(String(localized: "更改"))
                        .font(T.font(12, .semibold))
                }
            }
            .foregroundColor(T.text2)
            .padding(.horizontal, 9)
            .frame(minHeight: 28)
            .background(T.bgInput)
            .clipShape(Capsule())
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(String(localized: "更改"))
        .accessibilityIdentifier("05-act-changes")
    }

    private var topBarMoreMenu: some View {
        Menu {
            Button {
                toggleInConversationSearch()
            } label: {
                Label(
                    viewModel?.isSearchActive == true
                        ? String(localized: "关闭会话内查找")
                        : String(localized: "会话内查找"),
                    systemImage: "magnifyingglass")
            }
            .accessibilityIdentifier("05-act-search")
            Button {
                showChangesSheet = true
            } label: {
                Label(String(localized: "更改"), systemImage: "arrow.left.arrow.right")
            }
            .accessibilityIdentifier("05-menu-changes")
            Button {
                showFilesSheet = true
            } label: {
                Label(String(localized: "文件"), systemImage: "folder")
            }
            .accessibilityIdentifier("05-menu-files")
            Button {
                showTaskOutputSheet = true
            } label: {
                Label(String(localized: "执行输出"), systemImage: "doc.text.magnifyingglass")
            }
            .accessibilityIdentifier("05-menu-task-output")
            Button {
                whiteboardOpen = true
            } label: {
                Label(String(localized: "白板"), systemImage: "scribble.variable")
            }
            .accessibilityLabel(String(localized: "白板"))
            .accessibilityIdentifier("05-act-whiteboard")
            Divider()
            Button {
                let initialTitle = viewModel?.conversation?.title ?? ""
                renameText = initialTitle
                renamePresentation = RenamePresentation(initial: initialTitle)
            } label: {
                Label(String(localized: "重命名"), systemImage: "pencil")
            }
            .accessibilityIdentifier("05-menu-rename")
            Button {
                triggerMarkUnreadImmediately()
            } label: {
                Label(String(localized: "标记未读"), systemImage: "envelope.badge")
            }
            .accessibilityIdentifier("05-menu-mark-unread")
            Button {
                triggerArchiveImmediately()
            } label: {
                Label(String(localized: "归档"), systemImage: "archivebox")
            }
            .accessibilityIdentifier("05-menu-archive")
        } label: {
            Image(systemName: "ellipsis")
                .font(.system(size: 14, weight: .semibold))
                .foregroundColor(T.text2)
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .accessibilityIdentifier("05-act-more")
    }

    private func toggleInConversationSearch() {
        guard let vm = viewModel else { return }
        let turningOn = !vm.isSearchActive
        if !turningOn {
            // U-08：关闭搜索时保留当前命中视口锚点，绝不跳丢当前位置
            let matched = vm.matchedMessageIDs
            if !matched.isEmpty {
                let clamped = min(searchCursor, matched.count - 1)
                scrollPositionId = matched[clamped]
            }
            withAnimation(.easeOut(duration: 0.15)) {
                vm.isSearchActive = false
                vm.searchQuery = ""
            }
        } else {
            withAnimation(.easeOut(duration: 0.15)) {
                vm.isSearchActive = true
            }
            if vm.canLoadOlder {
                Task { await vm.loadOlder() }
            }
        }
    }

    private func updateApprovalInputFocus(id: String, focused: Bool) {
        if focused {
            composerFocused = false
            focusedApprovalIds.insert(id)
        } else {
            focusedApprovalIds.remove(id)
        }
    }

    private func content(_ viewModel: ChatViewModel) -> some View {
        VStack(spacing: 0) {
            if let progress = viewModel.conversation?.taskProgress {
                ThinProgressBar(progress: progress, height: 2)
            }
            // U-01：单行紧凑胶囊面板条；当主输入框聚焦打字时自动收起，立省顶部空间
            if (viewModel.hasAnyPanel || viewModel.conversation?.todoSummary != nil),
               !composerFocused {
                SessionPanelsView(
                    viewModel: viewModel,
                    onExpansionChange: { expanded in
                        if expanded { composerFocused = false }
                    },
                    expanded: $expandedPanel,
                    onOpenChanges: { showChangesSheet = true },
                    onOpenTodos: { todoSheetOpen = true })
                .onTapGesture { composerFocused = false }
                .padding(.horizontal, T.sp4)
                .padding(.vertical, 2)
            }
            if viewModel.isSearchActive {
                messageSearchBar(viewModel)
            }
            messageList(viewModel)
        }
        // APP-DIFF[D003] platform: web 用 dvh 视口高度（含地址栏收放）；原生无地址栏，
        // 改用 safeAreaInset 承接底部 composer/横幅栈，避让 Home 指示条与安全区
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 0) {
                if let banner = ConnectionBanner.model(for: session) {
                    ConnectionBanner(model: banner)
                }
                if let runtime = viewModel.runtimeInitialization, runtime.isBlocking {
                    RuntimeInitializationBanner(runtime: runtime)
                        .padding(.horizontal, T.sp4)
                        .padding(.top, T.sp2)
                }
                if let admission = viewModel.workspaceMcpAdmission,
                   admission.pendingCount > 0,
                   !viewModel.mcpAdmissionDismissedIds.contains(viewModel.conversationID),
                   !composerFocused,
                   !isApprovalInputFocused {
                    WorkspaceMcpPendingBanner(
                        count: admission.pendingCount,
                        onReview: {
                            router.pushSettings(.mcp)
                        },
                        onDismiss: {
                            viewModel.mcpAdmissionDismissedIds.insert(viewModel.conversationID)
                        })
                        .padding(.horizontal, T.sp4)
                        .padding(.top, T.sp2)
                }
                // U-01 焦点互斥折叠：
                // - 主输入框打字聚焦时：待批卡自动收为单行 36pt「有待批事项 · 点击展开批阅」提醒条；
                // - 审批/提问卡内输入框聚焦时：隐藏下方 QueueBar 与 ComposerBar，保住决议卡与动作钮完整可见。
                if !viewModel.pendingInteractions.isEmpty {
                    if composerFocused {
                        Button {
                            composerFocused = false
                        } label: {
                            HStack(spacing: T.sp2) {
                                Circle()
                                    .fill(T.seal)
                                    .frame(width: 7, height: 7)
                                Text(String(localized: "有待批事项 · 点击展开批阅"))
                                    .font(T.font(12, .semibold))
                                    .foregroundColor(T.seal)
                                Spacer(minLength: 0)
                                Text("\(viewModel.pendingInteractions.count)")
                                    .font(T.mono(11, .semibold))
                                    .foregroundColor(T.onSeal)
                                    .padding(.horizontal, 7)
                                    .padding(.vertical, 1)
                                    .background(T.seal)
                                    .clipShape(Capsule())
                                Image(systemName: "chevron.up")
                                    .font(.system(size: 11, weight: .semibold))
                                    .foregroundColor(T.seal)
                            }
                            .padding(.horizontal, T.sp3)
                            .frame(minHeight: 36)
                            .background(T.sealDim)
                            .clipShape(RoundedRectangle(cornerRadius: T.rM))
                            .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.seal.opacity(0.35), lineWidth: 1))
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .padding(.horizontal, T.sp4)
                        .padding(.top, T.sp1)
                        .accessibilityIdentifier("05-approval-collapsed-bar")
                    } else {
                        ScrollView(showsIndicators: false) {
                            VStack(spacing: T.sp2) {
                                ForEach(viewModel.pendingInteractions) { interaction in
                                    Group {
                                        if interaction.isPlanApproval {
                                            PlanApprovalCard(
                                                viewModel: viewModel,
                                                interaction: interaction,
                                                onInputFocusChange: { focused in
                                                    updateApprovalInputFocus(id: interaction.id, focused: focused)
                                                })
                                        } else if interaction.isWorkspaceHookReview {
                                            WorkspaceHookReviewCard(
                                                interaction: interaction,
                                                onTrust: { ids in
                                                    await viewModel.trustWorkspaceHooks(interaction, reviewItemIds: ids)
                                                },
                                                onRequest: {
                                                    await viewModel.requestWorkspaceHookReview()
                                                },
                                                onRevoke: { ids in
                                                    await viewModel.revokeWorkspaceHookTrust(reviewItemIds: ids)
                                                })
                                        } else if interaction.isUserInput {
                                            UserInputInteractionCard(
                                                viewModel: viewModel,
                                                interaction: interaction,
                                                onInputFocusChange: { focused in
                                                    updateApprovalInputFocus(id: interaction.id, focused: focused)
                                                })
                                        } else if interaction.isPluginInstall {
                                            PluginInstallInteractionCard(
                                                viewModel: viewModel, interaction: interaction)
                                        } else if interaction.isPermission
                                                    || interaction.kind.lowercased().contains("escalation") {
                                            ApprovalInteractionCard(
                                                viewModel: viewModel,
                                                interaction: interaction,
                                                onInputFocusChange: { focused in
                                                    updateApprovalInputFocus(id: interaction.id, focused: focused)
                                                })
                                        } else {
                                            EmptyView()
                                        }
                                    }
                                    .modifier(ApprovalStampOverlay(viewModel: viewModel, interactionId: interaction.id))
                                    .transition(.opacity.combined(with: .scale(scale: 0.96)))
                                }
                            }
                            .animation(.easeIn(duration: 0.18), value: viewModel.pendingInteractions.map(\.id))
                            .padding(.horizontal, T.sp4)
                            .padding(.top, T.sp2)
                        }
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxHeight: max(220, UIScreen.main.bounds.height * (isApprovalInputFocused ? 0.46 : 0.35)))
                    }
                }
                if let snoozeFeedback = viewModel.snoozeFeedback {
                    Text(snoozeFeedback)
                        .font(T.font(11))
                        .foregroundColor(T.orange)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, T.sp4)
                        .accessibilityIdentifier("05-approval-snooze-hint")
                }
                if let toastText = inlineActionToast {
                    HStack(spacing: T.sp2) {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 13))
                            .foregroundColor(T.accentText)
                        Text(toastText)
                            .font(T.font(13, .medium))
                            .foregroundColor(T.text)
                        Spacer(minLength: 0)
                        if let undoId = archivedUndoTargetId {
                            Button {
                                toastDismissTask?.cancel()
                                inlineActionToast = nil
                                archivedUndoTargetId = nil
                                Task {
                                    await store.setArchived(false, conversationID: undoId)
                                }
                            } label: {
                                Text("撤销")
                                    .font(T.font(13, .semibold))
                                    .foregroundColor(T.seal)
                                    .padding(.horizontal, 10)
                                    .frame(minHeight: 36)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("05-archive-undo-btn")
                        }
                    }
                    .padding(.horizontal, T.sp3)
                    .frame(minHeight: 44)
                    .background(T.bgElevated)
                    .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                    .padding(.horizontal, T.sp4)
                    .padding(.bottom, T.sp2)
                    .transition(.opacity.combined(with: .move(edge: .bottom)))
                    .accessibilityIdentifier("05-archive-undo-toast")
                }
                // U-01：当焦点在审批/提问卡输入框时，自动隐藏 QueueBar 与 ComposerBar
                if !isApprovalInputFocused {
                    if viewModel.isReadOnly, let queue = viewModel.queueInfo {
                        QueueBarView(
                            queue: queue,
                            forceCollapsed: composerFocused,
                            onExpandFromForceCollapse: { composerFocused = false },
                            onSendNow: { queueItemId in await viewModel.sendQueuedNow(queueItemId) },
                            onDelete: { queueItemId in await viewModel.deleteQueueItem(queueItemId) },
                            onEdit: { queueItemId, newText in
                                await viewModel.finishQueueItemEdit(queueItemId, newText: newText)
                            },
                            onMoveUp: { queueItemId in await viewModel.moveQueueItemUp(queueItemId) },
                            onReorder: { queueItemId, beforeId in
                                await viewModel.reorderQueueItem(queueItemId, beforeQueueItemId: beforeId)
                            },
                            onToggleAutoDrain: { enabled in await viewModel.setAutoDrain(enabled) },
                            onBeginEdit: { queueItemId in await viewModel.beginQueueItemEdit(queueItemId) },
                            onCancelEdit: { queueItemId in await viewModel.cancelQueueItemEdit(queueItemId) },
                            onReleaseLock: { queueItemId in await viewModel.releaseExternalEditLock(queueItemId) },
                            lockOwner: { item in viewModel.editLockOwner(for: item) })
                    }
                    if let sessionError = viewModel.visibleSessionError, !composerFocused {
                        ChatErrorBannerView(
                            error: sessionError,
                            onRecover: { kind in
                                if kind == .reconnect {
                                    Task { await session.reconnect() }
                                } else {
                                    Task { await viewModel.recoverFromError(kind: kind) }
                                }
                            },
                            onDismiss: {
                                viewModel.dismissSessionError()
                            })
                        .padding(.horizontal, T.sp4)
                        .padding(.bottom, T.sp2)
                    }
                    if let retry = viewModel.apiRetry {
                        ApiRetryBannerView(
                            retry: retry,
                            showDevDetail: appSettings.effectiveDeveloperMode)
                        .padding(.horizontal, T.sp4)
                        .padding(.bottom, T.sp2)
                    }
                    ComposerBar(
                        viewModel: viewModel,
                        inputFocused: $composerFocused,
                        onMention: { showMentionPicker = true },
                        onOpenWhiteboard: { whiteboardOpen = true })
                }
            }
            .onTapGesture {
                composerFocused = false
                if !focusedApprovalIds.isEmpty {
                    UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
                    focusedApprovalIds.removeAll()
                }
            }
            .onChange(of: viewModel.pendingInteractions.map(\.id)) { _, currentIDs in
                let valid = Set(currentIDs)
                focusedApprovalIds = focusedApprovalIds.intersection(valid)
            }
            .sheet(isPresented: $whiteboardOpen) {
                let workspace = session.connection.workspace
                let whiteboardKey: String = {
                    if let identity = workspace?.workspaceIdentity, !identity.isEmpty { return identity }
                    if let path = workspace?.path, !path.isEmpty { return path }
                    return conversationID
                }()
                WhiteboardPanelView(
                    workspaceKey: whiteboardKey,
                    onAddToChat: { data in
                        let added = viewModel.uploads.add(name: "白板.png", mediaType: "image/png", data: data)
                        if added {
                            Task { _ = await viewModel.uploads.ensureAllCommitted() }
                        }
                        return added
                    },
                    onClose: { whiteboardOpen = false })
            }
            .sheet(isPresented: $todoSheetOpen) {
                if let plan = viewModel.planPanel {
                    TodoListSheet(plan: plan)
                }
            }
        }
    }

    /// U-08：会话内消息搜索（保留完整时间线上下文不过滤，提供原位高亮与 44×44pt 上下跳步定位）
    private func messageSearchBar(_ viewModel: ChatViewModel) -> some View {
        @Bindable var bindableViewModel = viewModel
        let matchedIDs = viewModel.matchedMessageIDs
        let hasQuery = !viewModel.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let clampedIdx = matchedIDs.isEmpty ? 0 : min(searchCursor, matchedIDs.count - 1)
        return HStack(spacing: T.sp1) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 13))
                .foregroundColor(T.text3)
            TextField("搜索已加载消息…", text: $bindableViewModel.searchQuery)
                .font(T.font(14))
                .foregroundColor(T.text)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .accessibilityIdentifier("05-search-messages")
            if hasQuery {
                Text(matchedIDs.isEmpty
                    ? String(localized: "0 处命中")
                    : "\(clampedIdx + 1)/\(matchedIDs.count)")
                    .font(T.mono(11, .semibold))
                    .monospacedDigit()
                    .foregroundColor(matchedIDs.isEmpty ? T.text3 : T.seal)
            }
            if !matchedIDs.isEmpty {
                Button {
                    let prev = (clampedIdx - 1 + matchedIDs.count) % matchedIDs.count
                    searchCursor = prev
                    followingTail = false
                    searchScrollTargetId = matchedIDs[prev]
                } label: {
                    Image(systemName: "chevron.up")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(T.text2)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("05-search-prev")
                Button {
                    let next = (clampedIdx + 1) % matchedIDs.count
                    searchCursor = next
                    followingTail = false
                    searchScrollTargetId = matchedIDs[next]
                } label: {
                    Image(systemName: "chevron.down")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(T.text2)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("05-search-next")
            }
            Button {
                toggleInConversationSearch()
            } label: {
                Image(systemName: "xmark.circle.fill")
                    .font(.system(size: 14))
                    .foregroundColor(T.text3)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("05-search-close")
        }
        .padding(.leading, T.sp3)
        .padding(.trailing, 2)
        .frame(minHeight: 44)
        .background(T.bgInput)
        .clipShape(Capsule())
        .padding(.horizontal, T.sp4)
        .padding(.vertical, 4)
        .onChange(of: viewModel.searchQuery) { _, _ in
            searchCursor = 0
            if let firstHit = viewModel.matchedMessageIDs.first {
                followingTail = false
                searchScrollTargetId = firstHit
            }
        }
    }

    private func messageList(_ viewModel: ChatViewModel) -> some View {
        ScrollViewReader { proxy in
            // 三态可区分（真机报障「消息区空白且无提示」修复，2026-10-06）：
            // 载入中=加载态；订阅/拉取失败=错误态+重试；订阅拉取成功但零行=空会话态。
            // 【键盘避让同源化（真机反馈 2026-11-26「loading 态键盘挡输入框」）】
            // 加载/失败/空态与消息列表共用同一 ScrollView 容器——此前 loading 分支是
            // 非滚动容器，safeAreaInset 底栈在 loading 态不被键盘抬升（真机实证输入行
            // 被物理盖住），而消息列表态的滚动容器避让正常（2026-10-09 审批卡限高轮
            // 真机同链路实证）；统一容器后任何状态共享同一条键盘避让路径，composer
            // 恒在 IME 上方。
            ScrollView {
                LazyVStack(alignment: .leading, spacing: T.sp4) {
                if viewModel.isLoading {
                    CenterLoadingView(text: "正在载入会话…", identifier: "05-messages-loading")
                        .frame(maxWidth: .infinity)
                        .containerRelativeFrame(.vertical)
                } else if viewModel.messages.isEmpty, let failure = viewModel.loadFailure {
                    // 错误态要求「消息为空」双条件：observe 流晚于 load() 送达消息时
                    // 以列表为准，不误报失败
                    loadFailureView(viewModel, failure: failure)
                        .containerRelativeFrame(.vertical)
                } else if viewModel.messages.isEmpty {
                    EmptyStateView(
                        icon: "text.bubble",
                        title: String(localized: "还没有消息"),
                        detail: String(localized: "发送第一条消息，开始与桌面端的对话"))
                        .frame(maxWidth: .infinity)
                        .containerRelativeFrame(.vertical)
                } else {
                    // 待审批交互卡已移出滚动列表（用户报障：新消息把卡片顶出屏幕，
                    // 需上滚找批准按钮）——改固定在 composer 上方常驻，见 approvalBar(_:)
                    // U-11：内联失败横幅（人话报错 + 详情折叠 + 一键自愈 CTA）
                    if let inlineFailure = viewModel.inlineFailureText {
                        HumanErrorBanner(
                            rawError: inlineFailure,
                            identifier: "05-inline-failure-banner",
                            isRecovering: viewModel.isRecoveringInlineFailure,
                            onRecover: { kind in
                                if kind == .reconnect {
                                    Task { await session.reconnect() }
                                } else {
                                    Task { await viewModel.recoverFromError(kind: kind) }
                                }
                            },
                            onDismiss: { viewModel.inlineFailureText = nil })
                    }
                    // 向上分页入口：点击加载 + 滚顶自动加载（下拉到顶即拉更早历史）
                    if viewModel.canLoadOlder {
                        Button {
                            loadOlderAnchored(viewModel, proxy: proxy)
                        } label: {
                            HStack(spacing: T.sp1) {
                                if viewModel.isLoadingOlder {
                                    SpinnerView(size: 12)
                                } else {
                                    Image(systemName: "chevron.up")
                                        .font(.system(size: 10, weight: .semibold))
                                }
                                Text("加载更早消息")
                                    .font(T.font(12, .medium))
                            }
                            .foregroundColor(T.accentText)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .accessibilityIdentifier("05-act-load-older")
                        .onAppear {
                            guard viewModel.canLoadOlder, !viewModel.isLoadingOlder else { return }
                            loadOlderAnchored(viewModel, proxy: proxy)
                        }
                    }
                    // 分页失败文案（U-11 人话报错 + 重试）
                    if let olderFailure = viewModel.olderLoadFailureText {
                        HumanErrorBanner(
                            rawError: olderFailure,
                            identifier: "05-older-failure-text",
                            isRecovering: viewModel.isLoadingOlder,
                            onRecover: { _ in
                                loadOlderAnchored(viewModel, proxy: proxy)
                            })
                    }
                    // U-11：Fork 成功横幅（隐藏裸 UUID，显示人类友好标题 + 44pt「立即打开 →」CTA）
                    if let notice = forkNotice {
                        HStack(spacing: T.sp2) {
                            Image(systemName: "arrow.triangle.branch")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundColor(T.seal)
                            VStack(alignment: .leading, spacing: 1) {
                                let titleText = (forkNoticeTitle?.isEmpty == false)
                                    ? String(localized: "已创建派生会话「\(forkNoticeTitle ?? "")」")
                                    : String(localized: "已创建新的派生会话")
                                Text(titleText)
                                    .font(T.font(12, .semibold))
                                    .foregroundColor(T.text)
                                    .lineLimit(1)
                                if appSettings.effectiveDeveloperMode {
                                    Text(notice)
                                        .font(T.mono(10))
                                        .foregroundColor(T.text3)
                                        .lineLimit(1)
                                }
                            }
                            Spacer(minLength: 4)
                            Button {
                                let targetId = notice
                                forkNotice = nil
                                forkNoticeTitle = nil
                                router.pushChat(conversationID: targetId)
                            } label: {
                                Text(String(localized: "立即打开 →"))
                                    .font(T.font(12, .semibold))
                                    .foregroundColor(T.onSeal)
                                    .padding(.horizontal, T.sp3)
                                    .frame(minHeight: 34)
                                    .background(T.seal)
                                    .clipShape(Capsule())
                                    .frame(minWidth: 44, minHeight: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("05-fork-open")
                        }
                        .padding(.horizontal, T.sp3)
                        .padding(.vertical, 4)
                        .background(T.bgElevated)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityElement(children: .contain)
                        .accessibilityIdentifier("05-fork-notice")
                        .task {
                            try? await Task.sleep(nanoseconds: 6_000_000_000)
                            forkNotice = nil
                            forkNoticeTitle = nil
                        }
                    }
                    if let failureNotice = forkNoticeFailure {
                        HumanErrorBanner(
                            rawError: failureNotice,
                            identifier: "05-fork-failure",
                            onDismiss: { forkNoticeFailure = nil })
                            .task {
                                try? await Task.sleep(nanoseconds: 5_000_000_000)
                                forkNoticeFailure = nil
                            }
                    }
                    // U-08：会话内搜索保留完整时间线上下文（绝不过滤隐藏非命中消息）
                    let visible = viewModel.messages
                    let turns = TurnGrouping.group(visible)
                    ForEach(Array(turns.enumerated()), id: \.element.key) { turnIndex, turn in
                        turnSection(
                            turn,
                            isLastTurn: turnIndex == turns.count - 1,
                            visible: visible,
                            viewModel: viewModel)
                    }
                }
                // U-10：列表尾部 1pt 哨兵（iOS 17 与 iOS 18+ 共用的精确在底判定——
                // 用户上翻读历史哨兵离屏即停流式强拽并亮出回到底部钮）
                Color.clear
                    .frame(height: 1)
                    .id("bottom-anchor")
                    .onAppear {
                        isTailSentinelVisible = true
                        if !viewModel.isLoading {
                            followingTail = true
                            if #unavailable(iOS 18.0) {
                                withAnimation(.easeOut(duration: 0.15)) { showBackToBottom = false }
                            }
                        }
                    }
                    .onDisappear {
                        isTailSentinelVisible = false
                        if !viewModel.isLoading, !viewModel.messages.isEmpty {
                            followingTail = false
                            if #unavailable(iOS 18.0) {
                                withAnimation(.easeOut(duration: 0.15)) { showBackToBottom = true }
                            }
                        }
                    }
                }
                .padding(.horizontal, T.sp4)
                .padding(.top, T.sp2)
            }
            .scrollIndicators(.visible)
            .defaultScrollAnchor(.bottom)
            // G49：滚动位置双向绑定（iOS17+；读取 = 顶层可见消息 id，写入 = 滚到该行）
            .scrollPosition(id: $scrollPositionId)
            // 滚动消息即收键盘（系统标准行为；面板展开失焦走 FocusState 通道）
            .scrollDismissesKeyboard(.immediately)
            .accessibilityIdentifier("05-message-scroll")
            .onTapGesture { composerFocused = false }
            .modifier(ChatScrollToTopLoadModifier {
                guard viewModel.canLoadOlder, !viewModel.isLoadingOlder else { return }
                loadOlderAnchored(viewModel, proxy: proxy)
            })
            .modifier(BackToBottomVisibilityModifier(
                isVisible: $showBackToBottom,
                followingTail: $followingTail))
            .overlay(alignment: .top) {
                // U-10：进会话默认落底；若上次阅读停在历史位置，浮出 3.5s「回到上次位置 ↑」轻量胶囊（≥44pt 热区）
                if let savedTarget = returnToSavedScrollId {
                    Button {
                        returnToSavedTask?.cancel()
                        returnToSavedScrollId = nil
                        followingTail = false
                        withAnimation(.easeInOut(duration: 0.22)) {
                            proxy.scrollTo(savedTarget, anchor: .top)
                        }
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: "arrow.up")
                                .font(.system(size: 11, weight: .bold))
                            Text(String(localized: "回到上次位置"))
                                .font(T.font(12, .semibold))
                        }
                        .foregroundColor(T.text)
                        .padding(.horizontal, T.sp3)
                        .frame(minHeight: 34)
                        .background(T.bgElevated)
                        .clipShape(Capsule())
                        .overlay(Capsule().stroke(T.borderStrong, lineWidth: 1))
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(PressableButtonStyle())
                    .padding(.top, T.sp1)
                    .transition(.opacity.combined(with: .move(edge: .top)))
                    .accessibilityIdentifier("05-act-return-saved-pos")
                }
            }
            .overlay(alignment: .bottomTrailing) {
                if showBackToBottom {
                    Button {
                        followingTail = true
                        isTailSentinelVisible = true
                        withAnimation(.easeOut(duration: 0.2)) {
                            showBackToBottom = false
                            scrollToBottom(proxy)
                        }
                    } label: {
                        ZStack {
                            Image(systemName: "arrow.down.circle.fill")
                                .font(.system(size: 26))
                                .foregroundColor(T.accentText)
                                .frame(width: 44, height: 44)
                                .background(T.bgCard.opacity(0.9))
                                .clipShape(Circle())
                                .overlay(Circle().stroke(T.borderStrong, lineWidth: 1))
                            if viewModel.conversation?.isRunning == true {
                                RunningBackToBottomRing()
                            }
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("05-act-back-to-bottom")
                    .padding(.trailing, T.sp3)
                    .padding(.bottom, T.sp2)
                    .transition(.opacity)
                }
            }
            .onChange(of: viewModel.messages.count) { _, _ in
                guard !viewModel.isLoading else { return }
                // U-10：首帧消息到位后默认落底；若存在非底部历史记忆位置则浮出 3.5s「回到上次位置 ↑」胶囊
                if !didEvaluateInitialSavedScroll, !viewModel.messages.isEmpty {
                    didEvaluateInitialSavedScroll = true
                    let candidate = initialSavedScrollCandidateId
                    initialSavedScrollCandidateId = nil
                    let ids = viewModel.messages.map(\.id)
                    if ChatScrollMemory.shouldOfferReturnToSavedPosition(
                        savedMessageId: candidate,
                        messageIDs: ids) {
                        withAnimation(.easeOut(duration: 0.18)) {
                            returnToSavedScrollId = candidate
                        }
                        returnToSavedTask?.cancel()
                        returnToSavedTask = Task {
                            try? await Task.sleep(nanoseconds: 3_500_000_000)
                            guard !Task.isCancelled else { return }
                            await MainActor.run {
                                withAnimation(.easeOut(duration: 0.2)) {
                                    returnToSavedScrollId = nil
                                }
                            }
                        }
                    }
                }
                if prependGuardFirstID != nil { return }
                if !followingTail || showBackToBottom || !isTailSentinelVisible {
                    return
                }
                scrollToBottom(proxy)
            }
            .onChange(of: scrollPositionId) { _, newValue in
                guard !viewModel.isLoading, let messageId = newValue else { return }
                let key = ChatScrollMemory.key(
                    workspace: session.connection.workspace, conversationID: conversationID)
                if showBackToBottom || !isTailSentinelVisible {
                    ChatScrollMemory.shared.save(key: key, messageId: messageId)
                }
            }
            .onDisappear {
                returnToSavedTask?.cancel()
                let key = ChatScrollMemory.key(
                    workspace: session.connection.workspace, conversationID: conversationID)
                if (showBackToBottom || !isTailSentinelVisible), let messageId = scrollPositionId {
                    ChatScrollMemory.shared.save(key: key, messageId: messageId)
                } else if isTailSentinelVisible && !showBackToBottom {
                    ChatScrollMemory.shared.remove(key: key)
                }
            }
            .onChange(of: viewModel.messages.last?.text) { _, _ in
                guard !viewModel.isLoading, followingTail, !showBackToBottom, isTailSentinelVisible else { return }
                scrollToBottom(proxy)
            }
            .onChange(of: searchScrollTargetId) { _, targetId in
                guard let targetId else { return }
                withAnimation(.easeInOut(duration: 0.2)) {
                    proxy.scrollTo(targetId, anchor: .center)
                }
            }
        }
    }

    /// 单行消息渲染（从 ForEach 内联体抽出）。
    ///
    /// 为什么要抽：MessageView 已带 15 个参数（含 6 个条件闭包），内联在
    /// `ForEach` + `.background(GeometryReader{…})` 链里会让 Swift 类型检查器
    /// 超预算直接报 `unable to type-check this expression in reasonable time`
    /// （2026-11-28 实测：加入 isLatestAssistantInTurn 后编译失败）。
    /// 拆成独立方法后每个子表达式的类型推断边界清晰。
    @ViewBuilder
    private func turnSection(
        _ turn: TurnUnit,
        isLastTurn: Bool,
        visible: [ChatMessage],
        viewModel: ChatViewModel
    ) -> some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            if turn.isLoose {
                ForEach(Array(turn.allItems.enumerated()), id: \.element.id) { offset, msg in
                    if let visibleIdx = visible.firstIndex(where: { $0.id == msg.id }) {
                        messageRow(
                            msg,
                            index: visibleIdx,
                            visible: visible,
                            viewModel: viewModel,
                            deferActions: false,
                            showTurnFooter: isLastTurn && offset == turn.allItems.count - 1)
                    }
                }
            } else {
                ForEach(turn.userMessages) { userMsg in
                    if let visibleIdx = visible.firstIndex(where: { $0.id == userMsg.id }) {
                        messageRow(
                            userMsg,
                            index: visibleIdx,
                            visible: visible,
                            viewModel: viewModel,
                            deferActions: false,
                            showTurnFooter: false)
                    }
                }
                let matchedSet = Set(viewModel.matchedMessageIDs)
                let turnContainsMatch = !matchedSet.isEmpty
                    && turn.workItems.contains { matchedSet.contains($0.id) }
                // U-08：仅展开含搜索命中的折叠轮次，既保上下文不被全盘炸开，又防跳转落空
                let collapsed = !turnContainsMatch && turn.hasFoldableWork && !expandedTurns.contains(turn.key)
                if turn.hasFoldableWork {
                    TurnWorkSummaryRow(turn: turn, collapsed: collapsed) {
                        withAnimation(.easeInOut(duration: 0.16)) {
                            if expandedTurns.contains(turn.key) {
                                expandedTurns.remove(turn.key)
                            } else {
                                expandedTurns.insert(turn.key)
                            }
                        }
                    }
                }
                let tailId = turn.tailAssistantText?.id
                let displayedWork = collapsed
                    ? turn.workItems.filter {
                        $0.id == tailId || $0.question != nil || $0.workflowCompletion != nil
                    }
                    : turn.workItems
                ForEach(displayedWork) { workMsg in
                    if let visibleIdx = visible.firstIndex(where: { $0.id == workMsg.id }) {
                        messageRow(
                            workMsg,
                            index: visibleIdx,
                            visible: visible,
                            viewModel: viewModel,
                            deferActions: true,
                            showTurnFooter: false)
                    }
                }
                if let changes = turn.tailTurnChanges {
                    MessageChangeSummaryBar(
                        turnChanges: changes,
                        onLoad: viewModel.isReadOnly ? {
                            try await viewModel.loadTurnFileChanges(for: changes)
                        } : nil)
                }
                if viewModel.isReadOnly,
                   let tail = turn.tailAssistantText,
                   MessageView.parsedRowId(tail.id) != nil,
                   tail.entityId != nil,
                   !tail.text.isEmpty {
                    MessageFeedbackRow(
                        state: viewModel.assistantFeedback[tail.id],
                        onAction: { value in
                            await viewModel.setAssistantFeedback(tail, value: value)
                        },
                        onFork: {
                            let result = await viewModel.forkFromMessage(tail)
                            if let sid = result.sessionId {
                                await presentForkNotice(sessionID: sid)
                            } else if let failure = result.failure {
                                forkNoticeFailure = failure
                            }
                        },
                        copyText: tail.text,
                        timestamp: tail.timestamp)
                }
                if isLastTurn, let work = turn.authoritativeWork,
                   work.state == .running || !turn.hasFoldableWork {
                    TurnWorkFooterView(work: work)
                        .id("work-footer-\(turn.index)")
                }
            }
        }
    }

    @ViewBuilder
    private func messageRow(
        _ message: ChatMessage,
        index: Int,
        visible: [ChatMessage],
        viewModel: ChatViewModel,
        deferActions: Bool = false,
        showTurnFooter: Bool = true
    ) -> some View {
        // ForEach 闭包必须只返回**单个**视图：此前 messageRow + turnWorkFooter 两兄弟
        // 返回 TupleView，SwiftUI 在 LazyVStack 里对 tuple 首项的行复用了错误的尺寸
        // 缓存，实测整列表渲染为零高度（真机/模拟器截图空白，diag 探针
        // messages=8 visible=8 证明数据在场）。改为单 VStack 包住。
        //
        // 轮尾裁决（2026-11-28 用户「多出几个点赞的行」）。
        //
        // web 语义【实证·上游仓 ConversationTurnGroup.tsx:781
        // `hideAssistantActions={!item.latest}`】：**一轮对用户是一个回复**，
        // 赞/踩/Fork 只挂在轮内**最后一条** assistantText 段上（中间段由
        // TurnGroup 裁决隐藏）。移动端此前逐条都渲染 → 用户看到「多出很多点赞行」。
        let isLatest = ChatViewModel.isLatestAssistantText(in: visible, at: index)
        let showTodos = appSettings.value.showTodosInStream
            || ProcessInfo.processInfo.arguments.contains("-ZCodeShowStreamTodos")
        // 工作流完成卡四格 join（活投影按 runId 对位；冷恢复 run 被 8 条上限
        // 淘汰 = 三格「—」桌面同口径）
        let completionRun = message.workflowCompletion.flatMap { card in
            viewModel.workflowRuns.first {
                ($0.workId ?? $0.id) == card.runId || $0.id == card.runId
            }
        }
        // ⤢ 门控：仅卡对应 run 是面板当前 run 时接线——面板只显 workflowRuns.first
        let openRun: (() -> Void)? = message.workflowCompletion.flatMap { card in
            viewModel.workflowRun.flatMap { current in
                (current.workId ?? current.id) == card.runId ? { expandedPanel = .workflow } : nil
            }
        }
        let openArtifact: ((WorkflowCompletionArtifact) -> Void)? =
            message.workflowCompletion.map { card in
                { artifact in
                    workflowArtifactSheet = WorkflowArtifactRequest(
                        sessionID: conversationID, card: card, artifact: artifact)
                }
            }
        let readOnly = viewModel.isReadOnly

        let matchedIDs = viewModel.matchedMessageIDs
        let isSearchMatched = !matchedIDs.isEmpty && matchedIDs.contains(message.id)
        let activeMatchedId: String? = {
            guard !matchedIDs.isEmpty else { return nil }
            let idx = min(searchCursor, matchedIDs.count - 1)
            return matchedIDs[idx]
        }()
        let isCurrentSearchMatch = isSearchMatched && activeMatchedId == message.id

        // ForEach 闭包必须只返回**单个**视图：此前 messageRow + footer 两兄弟返回
        // TupleView，实测整列表渲染成零高度（截图空白而 diag 探针 messages=8
        // visible=8 证明数据在场）。统一包进单 VStack。
        VStack(alignment: .leading, spacing: T.sp2) {
        MessageView(
            message: message, sessionID: conversationID,
            feedbackState: viewModel.assistantFeedback[message.id],
            ordinal: index + 1,
            showTodosInStream: showTodos,
            onQuickReply: { reply in
                Task { await viewModel.answerQuestion(reply) }
            },
            onRetryToolCall: { _, rowId in
                Task { await viewModel.retryTurn(rowId: rowId) }
            },
            // P1-3：回调仅连接态接线——演示态传 nil，反馈行/长按编辑项
            // 不渲染（命令不可达不渲染死入口；游标门槛在 MessageView 内）
            onFeedback: readOnly ? { value in
                await viewModel.setAssistantFeedback(message, value: value)
            } : nil,
            onEditResend: readOnly ? { newText in
                await viewModel.editAndResend(message, newText: newText)
            } : nil,
            // fork 会话派生（web 完成态 assistant 行同口径；显式行游标 CAS）
            onFork: readOnly ? { [weak viewModel] in
                guard let viewModel else { return }
                let result = await viewModel.forkFromMessage(message)
                if let sid = result.sessionId {
                    await presentForkNotice(sessionID: sid)
                } else if let failure = result.failure {
                    forkNoticeFailure = failure
                }
            } : nil,
            isLatestAssistantInTurn: isLatest,
            // 划词菜单（移动适配：行级长按/上下文菜单承载 web 划词动作）
            onQuoteToComposer: readOnly ? { [weak viewModel] in
                guard let viewModel else { return }
                composerDraftQuote = viewModel.quoteToComposer(message)
                composerFocused = true
            } : nil,
            onAskInNewSession: readOnly ? {
                askInNewSessionMessage = message
            } : nil,
            workflowCompletionRun: completionRun,
            onOpenWorkflowRun: openRun,
            onOpenWorkflowArtifact: openArtifact,
            deferActions: deferActions,
            onLoadTurnFileChanges: readOnly ? {
                if let changes = message.turnChanges {
                    return try await viewModel.loadTurnFileChanges(for: changes)
                }
                return []
            } : nil,
            searchHighlight: viewModel.searchQuery,
            onOpenParentSession: { parentId in
                router.openChat(conversationID: parentId)
            })
        .padding(isSearchMatched ? 6 : 0)
        .background(
            Group {
                if isSearchMatched {
                    RoundedRectangle(cornerRadius: T.rM)
                        .fill(T.sealDim)
                }
            }
        )
        .overlay(
            Group {
                if isSearchMatched {
                    RoundedRectangle(cornerRadius: T.rM)
                        .stroke(isCurrentSearchMatch ? T.seal : T.seal.opacity(0.35),
                                lineWidth: isCurrentSearchMatch ? 1.5 : 1)
                }
            }
        )
        .id(message.id)
        // G9：行测高写入（GeometryReader 单行回调，仅写缓存不触发 state——
        // 布局期副作用零重组；上游 set() 同仅记录）
        .background(
            GeometryReader { geo in
                // body 内直写缓存（流式行高度增长持续刷新——上游 ResizeObserver
                // 同语义；仅写缓存零 state 零重组）
                Color.clear.onAppear {
                    rowHeightCache.set(key: message.id, heightPx: geo.size.height)
                }
                .onChange(of: geo.size.height) { _, newHeight in
                    rowHeightCache.set(key: message.id, heightPx: newHeight)
                }
            }
        )
        .transition(.opacity.animation(.easeIn(duration: 0.12)))
        // 工时行——**只挂最后一个回合**（用户 2026-11-29 裁决「只要在末尾增加进行中
        // 就行，中间不用加」：逐轮都画会把当前状态淹没在历史里，真机截图实证一屏
        // 出现「· 工作中…」+「· 工作中 7 分 47 秒」两条）。
        //
        // web 位置：`ConversationTurnGroup` 轮尾（运行中 `TurnChatLoadingSlot`；
        // 完成态 `AssistantHistoryStatus`）。移动端回合按顺序渲染，故「末轮最后一条
        // 消息之后」即同位置。
        if showTurnFooter,
           isLastTurn(message: message, index: index, visible: visible),
           message.turnIndex >= 0, let work = message.turnWork {
            TurnWorkFooterView(work: work)
                .id("work-footer-\(message.turnIndex)")
        }
        }
    }

    /// 该消息是否为本会话**最后一个回合**的末条（工时行渲染门槛）。
    ///
    /// 与「本回合末条」的区别：末条 = 同 turnIndex 的最后一条；末轮末条还要求
    /// 后面没有任何其它回合（即 index 是全场最后一个）。
    private func isLastTurn(message: ChatMessage, index: Int, visible: [ChatMessage]) -> Bool {
        index + 1 >= visible.count
    }

    /// 消息区加载失败错误态（订阅/历史拉取失败透出 + 重试）：与空会话/加载中可区分
    /// ——失败文本来自 store 最近一次记录（「订阅会话失败 · …」「拉取历史失败 · …」）
    private func loadFailureView(_ viewModel: ChatViewModel, failure: String) -> some View {
        VStack(spacing: T.sp3) {
            Image(systemName: "wifi.exclamationmark")
                .font(.system(size: 30))
                .foregroundColor(T.text3)
            Text("会话加载失败")
                .font(T.font(15, .semibold))
                .foregroundColor(T.text)
            Text(ChatErrorFormatter.displaySummary(failure, developerMode: appSettings.effectiveDeveloperMode))
                .font(T.font(12))
                .foregroundColor(T.text3)
                .multilineTextAlignment(.center)
                .padding(.horizontal, T.sp6)
            Button {
                Task { await viewModel.retryLoad() }
            } label: {
                Label(String(localized: "重试"), systemImage: "arrow.clockwise")
                    .font(T.font(14, .semibold))
                    .foregroundColor(T.onAccent)
                    .padding(.horizontal, T.sp4)
                    .frame(minHeight: 44)
                    .background(T.accent)
                    .clipShape(Capsule())
            }
            .accessibilityIdentifier("05-act-chat-retry")
        }
        // 高度由调用方 containerRelativeFrame(.vertical) 承担（键盘避让同源化——
        // ScrollView 内 maxHeight:.infinity 无消费方，改 minWidth 语义横向填充）
        .frame(maxWidth: .infinity)
    }

    private func scrollToBottom(_ proxy: ScrollViewProxy) {
        withAnimation(.easeOut(duration: 0.2)) {
            proxy.scrollTo("bottom-anchor", anchor: .bottom)
        }
    }

    /// 加载更早 + 锚定原顶部消息（保持阅读位置）；点击按钮与下拉到顶共用。
    /// 完成后直接 scrollTo 复位（无动画）——onChange 滚底已被守卫拦下，不再有
    /// 「先跳底再锚回」的跳变
    private func loadOlderAnchored(_ viewModel: ChatViewModel, proxy: ScrollViewProxy) {
        let anchor = viewModel.messages.first?.id
        prependGuardFirstID = anchor ?? "prepend-empty"
        Task {
            await viewModel.loadOlder()
            prependGuardFirstID = nil
            if let anchor {
                proxy.scrollTo(anchor, anchor: .top)
            }
        }
    }
}
