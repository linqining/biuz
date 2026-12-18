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
    /// G49 滚动位置记忆：顶层可见消息 id（scrollPosition 双向绑定）+ 待恢复游标
    @State private var scrollPositionId: String?
    @State private var restorePendingScrollId: String?
    // G9：行高缓存（messageId 键 LRU 4000，会话切换 clear）+ 活尾跟随判定
    //（「冻结史/尾轮」分区移动端等效——用户滚离底部（back-to-bottom 在场）时
    // 新行到达不抢滚底，回底部恢复跟随；web user-scroll-intent 同语义）
    let rowHeightCache = TimelineRowHeightCache()
    @State private var followingTail = true
    @State private var showBackToBottom = false
    /// 搜索跳转定位游标（P2-3 上/下一命中导航）
    @State private var searchCursor: Int = 0
    @State private var searchScrollTargetId: String? = nil
    @State private var forkNotice: String?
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
    /// 归档/标记未读二段确认（单枚举驱动单一 confirmationDialog，归档是会话级组织态写面）
    @State private var menuConfirm: ChatMenuConfirm?
    enum ChatMenuConfirm: Equatable { case archive, markUnread }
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
            if focused, expandedPanel != nil {
                withAnimation(.easeInOut(duration: 0.15)) { expandedPanel = nil }
            }
        }
        .toolbarBackground(T.bg, for: .navigationBar)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    withAnimation(.easeOut(duration: 0.15)) {
                        let turningOn = viewModel?.isSearchActive != true
                        viewModel?.isSearchActive.toggle()
                        if !turningOn {
                            viewModel?.searchQuery = ""
                        } else if viewModel?.canLoadOlder == true {
                            // 检索前自动向上扩页一次（P2-3：扩大已加载检索范围）
                            Task { await viewModel?.loadOlder() }
                        }
                    }
                } label: {
                    Image(systemName: viewModel?.isSearchActive == true ? "xmark.circle" : "magnifyingglass")
                        .font(.system(size: 15))
                        .foregroundColor(T.text2)
                        .frame(width: 44, height: 44)
                }
                .accessibilityIdentifier("05-act-search")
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
            // G49：记忆位预读（首帧装载完成前置位——messages.count onChange 用它改道）
            if let saved = ChatScrollMemory.shared.load(key: ChatScrollMemory.key(
                workspace: session.connection.workspace, conversationID: conversationID)) {
                restorePendingScrollId = saved
            }
            // G9：会话切换清行高缓存（上游 clear() 同口径——turnId/messageId 跨会话
            // 不假设全局唯一）
            rowHeightCache.clear()
            followingTail = true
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
                                    forkNotice = sid // 复用提示行（child id 从列表打开）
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
        // ⋯「更改」（原全局文件 tab 的会话化承载；sessionId 显式传入——
        // 旧「本次会话」分段取最近活跃会话的作用域缺陷就此消除）
        .sheet(isPresented: $showChangesSheet) {
            SessionChangesSheet(
                sessionId: conversationID,
                sessionTitle: viewModel?.conversation?.title ?? String(localized: "任务会话"))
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
                let current = viewModel?.draft ?? ""
                viewModel?.draft = ChatViewModel.appendMentionToken(mention, to: current)
                composerFocused = true
            }
        }
        // G38 命令中心统一搜索（store.searchSessions listTaskList search + searchFiles）
        .sheet(isPresented: $showCommandCenter) {
            CommandCenterSheet(
                session: session,
                store: store,
                fileStore: fileStore,
                onOpenConversation: { target in
                    // 命中会话：按当前激活 Tab 栈压入（待批 Tab 压 approvalsPath，其余压 chatPath）
                    router.pushChat(conversationID: target)
                })
        }
        // ⋯「文件」（工作区文件树 + 预览 + 提交图谱；浏览作用域 = 工作区，
        // 与 web 抽屉 file-manager 同口径，标题即工作区路径）
        .sheet(isPresented: $showFilesSheet) {
            NavigationStack {
                FileTreeView()
                    .navigationDestination(for: FileRoute.self) { route in
                        switch route {
                        case .tree:
                            FileTreeView()
                        case .preview(let node):
                            FilePreviewView(node: node)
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
        // ⋯「归档」/「标记未读」（单枚举驱动单一 confirmationDialog）
        .confirmationDialog(
            menuConfirm == .archive
                ? String(localized: "归档「\(viewModel?.conversation?.title ?? "")」？")
                : String(localized: "标记为未读？"),
            isPresented: Binding(
                get: { menuConfirm != nil },
                set: { if !$0 { menuConfirm = nil } }),
            titleVisibility: .visible) {
            switch menuConfirm {
            case .archive:
                Button(String(localized: "归档"), role: .destructive) {
                    menuConfirm = nil
                    let target = conversationID
                    let vm = viewModel
                    Task {
                        await store.setArchived(true, conversationID: target)
                        let failure = await store.lastArchiveFailureText()
                        if failure.isEmpty {
                            dismiss()
                        } else {
                            vm?.inlineFailureText = failure
                        }
                    }
                }
                Button(String(localized: "取消"), role: .cancel) { menuConfirm = nil }
            case .markUnread:
                Button(String(localized: "标记未读")) {
                    menuConfirm = nil
                    let target = conversationID
                    let vm = viewModel
                    Task {
                        await store.markUnread(conversationID: target)
                        let failure = await store.lastTaskWriteFailureText()
                        if failure.isEmpty {
                            dismiss()
                        } else {
                            vm?.inlineFailureText = failure
                        }
                    }
                }
                Button(String(localized: "取消"), role: .cancel) { menuConfirm = nil }
            case nil:
                EmptyView()
            }
        } message: {
            switch menuConfirm {
            case .archive:
                Text("归档后可在会话列表「已归档」区找回")
            case .markUnread:
                Text("该会话会在列表中显示未读标")
            case nil:
                EmptyView()
            }
        }
    }


    private func content(_ viewModel: ChatViewModel) -> some View {
        VStack(spacing: 0) {
            header(viewModel)
            // 会话面板区（goal/plan/工作流/btw/子代理 chips + 单开面板；默认收起为一行
            // chips 不占消息流空间；面板体内部滚动、有界高度，数据缺席不渲染）
            if viewModel.hasAnyPanel {
                SessionPanelsView(
                    viewModel: viewModel,
                    onExpansionChange: { expanded in
                        if expanded { composerFocused = false }
                    },
                    expanded: $expandedPanel,
                    onOpenChanges: { showChangesSheet = true })
                // 面板体空白区点按即收键盘（用户报障 2026-10-07：workflow 打开时键盘
                // 收不起——面板体自带 ScrollView，滚动收起对它无效，补点按通道）
                .onTapGesture { composerFocused = false }
                .padding(.horizontal, T.sp4)
                .padding(.bottom, T.sp2)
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
                // 详情态连接横幅（push 态 RootView 底部 overlay 恰好压在 composer
                // 输入框上——UI/UX 验收 P1 2026-10-07「断线横幅遮挡输入框」；此处
                // 插入式预留空间，横幅在场时输入框整体上移永不被盖。模型单源
                // ConnectionBanner.model(for:)，列表/tab 态仍由 RootView 底部承载）
                if let banner = ConnectionBanner.model(for: session) {
                    ConnectionBanner(model: banner)
                }
                // 3.16.2 运行时初始化态（failed/initializing 时 composer 禁发，原因上屏）
                if let runtime = viewModel.runtimeInitialization, runtime.isBlocking {
                    RuntimeInitializationBanner(runtime: runtime)
                        .padding(.horizontal, T.sp4)
                        .padding(.top, T.sp2)
                }
                // G24 工作区 MCP 待审核指示条（web WorkspaceMcpPendingIndicator 同位——
                // state.workspaceMcpAdmission 非 null 且 pendingCount>0 即显示；
                // 「忽略」纯本地 renderer 内存态，不改桌面）
                if let admission = viewModel.workspaceMcpAdmission,
                   admission.pendingCount > 0,
                   !viewModel.mcpAdmissionDismissedIds.contains(viewModel.conversationID) {
                    WorkspaceMcpPendingBanner(
                        count: admission.pendingCount,
                        onReview: {
                            // 直达设置 Tab 下的 MCP 清单页（不再停在设置首页）
                            router.pushSettings(.mcp)
                        },
                        onDismiss: {
                            viewModel.mcpAdmissionDismissedIds.insert(viewModel.conversationID)
                        })
                        .padding(.horizontal, T.sp4)
                        .padding(.top, T.sp2)
                }
                // 待审批交互卡（常驻 composer 上方，总区限高 ~35% 屏高并支持内部滚动——
                // 多卡叠加与软键盘同在场时保证不挤垮输入区与消息流）
                if !viewModel.pendingInteractions.isEmpty {
                    ScrollView(showsIndicators: false) {
                        VStack(spacing: T.sp2) {
                            ForEach(viewModel.pendingInteractions) { interaction in
                                Group {
                                    if interaction.isPlanApproval {
                                        PlanApprovalCard(viewModel: viewModel, interaction: interaction)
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
                                        UserInputInteractionCard(viewModel: viewModel, interaction: interaction)
                                    } else if interaction.isPluginInstall {
                                        PluginInstallInteractionCard(
                                            viewModel: viewModel, interaction: interaction)
                                    } else if interaction.isPermission
                                                || interaction.kind.lowercased().contains("escalation") {
                                        ApprovalInteractionCard(viewModel: viewModel, interaction: interaction)
                                    } else {
                                        EmptyView()
                                    }
                                }
                                .modifier(ApprovalStampOverlay(viewModel: viewModel, interactionId: interaction.id))
                            }
                        }
                        .padding(.horizontal, T.sp4)
                        .padding(.top, T.sp2)
                    }
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxHeight: max(220, UIScreen.main.bounds.height * 0.35))
                }
                // P2-7B「稍后处理」反馈行（3s 自动清除）：卡片可能随即被回流撤下，
                // 提示需在卡片之外存活（switchHint 同款一行橙字口径）
                if let snoozeFeedback = viewModel.snoozeFeedback {
                    Text(snoozeFeedback)
                        .font(T.font(11))
                        .foregroundColor(T.orange)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, T.sp4)
                        .accessibilityIdentifier("05-approval-snooze-hint")
                }
                // 桌面同构：排队消息紧贴 composer 上方（pending 队列；无排队不渲染）
                if viewModel.isReadOnly, let queue = viewModel.queueInfo {
                    QueueBarView(
                        queue: queue,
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
                // 会话投影错误横幅（`control.lastError`）。
                //
                // **位置对齐 web**：`ConversationComposer.tsx:2938-2950` 把它放在
                // `chat-composer-region` 内、**输入框上方**（独立于输入 surface，
                // 先于 contextHeader）——不在消息流顶部（那样会被
                // `defaultScrollAnchor(.bottom)` 滚出视野，用户看不到）。
                // 注释原文：「仅展示附件错误会漏掉会话级 lastError，任务失败后也应
                // 在输入框上方显示原因。」
                if let sessionError = viewModel.visibleSessionError {
                    ChatErrorBannerView(error: sessionError) {
                        viewModel.dismissSessionError()
                    }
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
                    onMention: { showMentionPicker = true })
            }
            // 审核卡/队列条/composer 空白区点按即收键盘（用户报障 2026-10-07：审核
            // 弹窗在场时键盘收不起——卡片区不在消息 ScrollView 内，需独立点按通道；
            // 卡内 Button/胶囊子控件占优先级，仅空白命中）
            .onTapGesture { composerFocused = false }
            // 036 白板浮层（零 RPC 纯客户端；导出 PNG 直插 composer 附件——
            // web add-to-chat 同效；workspace 键同 web buildWhiteboardWorkspaceKey 口径）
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
            // G6 待办清单展开（web PlanStatusSection 同构：全量条目 + 完成删除线；
            // 上游 focusCurrent 自动定位首个 inProgress——sheet 短清单直接全显，不仿滚动定位）
            .sheet(isPresented: $todoSheetOpen) {
                if let plan = viewModel.planPanel {
                    TodoListSheet(plan: plan)
                }
            }
        }
    }

    /// 头部（标题 + 运行中胶囊 + todo 摘要 + 3px 进度条）
    private func header(_ viewModel: ChatViewModel) -> some View {
        VStack(spacing: T.sp2) {
            // web 第二行：📁 项目名 + ⋯（会话标题在 web 只出现在侧栏，聊天页不重复大标题）
            HStack(spacing: T.sp2) {
                Image(systemName: "folder")
                    .font(.system(size: 13))
                    .foregroundColor(T.text3)
                Text(viewModel.conversation?.projectName
                    ?? viewModel.conversation?.displayTitle
                    ?? String(localized: "任务会话"))
                    .font(T.font(14, .medium))
                    .foregroundColor(T.text)
                    .lineLimit(1)
                if viewModel.conversation?.isRunning == true {
                    StatusPill(text: String(localized: "运行中"), kind: .run, compact: true)
                }
                // G28 头像叠组（web activityAvatars 叠图同构，Android SessionPanels
                // 同款）：最多 3 枚 agent 面孔、后一枚压前一枚、各带结果徽标点
                if !viewModel.avatarSubagents.isEmpty {
                    HStack(spacing: 0) {
                        ForEach(Array(viewModel.avatarSubagents.prefix(3).enumerated()),
                                id: \.element.childSessionId) { index, avatar in
                            SubagentAvatarFace(avatar: avatar)
                                .offset(x: -4 * CGFloat(index))
                                .zIndex(Double(index))
                        }
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("05-subagent-avatars")
                }
                Spacer(minLength: 0)
                if let summary = viewModel.conversation?.todoSummary {
                    // G6：待办摘要可点（有结构化条目时才升为按钮——纯文本摘要无展开面）
                    if let plan = viewModel.planPanel, !plan.items.isEmpty {
                        Button {
                            todoSheetOpen = true
                        } label: {
                            HStack(spacing: 4) {
                                Text(summary)
                                    .font(T.mono(11))
                                    .foregroundColor(T.text3)
                                Image(systemName: "chevron.up.chevron.down")
                                    .font(.system(size: 8, weight: .semibold))
                                    .foregroundColor(T.text3)
                            }
                        }
                        .accessibilityIdentifier("05-todo-capsule")
                    } else {
                        Text(summary)
                            .font(T.mono(11))
                            .foregroundColor(T.text3)
                    }
                }
                // 036 白板入口（web 侧栏面板 tab 的移动对位；零 RPC 纯客户端）
                Button {
                    whiteboardOpen = true
                } label: {
                    Image(systemName: "scribble.variable")
                        .font(.system(size: 14))
                        .foregroundColor(T.text3)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                // 头部容器 05-header 的 identifier 在 iOS 26 会级联覆盖直接子元素
                // 的 identifier（树探针实证：本按钮原 identifier 被覆写为 05-header）——
                // 显式 a11y label 不受级联影响，E2E 按 label 查（test31）
                .accessibilityLabel(String(localized: "白板"))
                .accessibilityIdentifier("05-act-whiteboard")
                // ⋯ 菜单（2026-11-25 三 tab 重构：原静态 Image 是死控件——真身挂这里。
                // 「更改/文件」原全局文件 tab 的会话化入口；「执行输出」原任务 tab 详情页）
                Menu {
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
                    // G38 统一搜索（会话+文件跨区检索；web ⌘K CommandCenter 移动对位）
                    Button {
                        showCommandCenter = true
                    } label: {
                        Label(String(localized: "统一搜索"), systemImage: "magnifyingglass")
                    }
                    .accessibilityIdentifier("05-menu-command-center")
                    Button {
                        showTaskOutputSheet = true
                    } label: {
                        Label(String(localized: "执行输出"), systemImage: "doc.text.magnifyingglass")
                    }
                    .accessibilityIdentifier("05-menu-task-output")
                    Divider()
                    Button {
                        let initialTitle = viewModel.conversation?.title ?? ""
                        renameText = initialTitle
                        renamePresentation = RenamePresentation(initial: initialTitle)
                    } label: {
                        Label(String(localized: "重命名"), systemImage: "pencil")
                    }
                    .accessibilityIdentifier("05-menu-rename")
                    Button {
                        menuConfirm = .markUnread
                    } label: {
                        Label(String(localized: "标记未读"), systemImage: "envelope.badge")
                    }
                    .accessibilityIdentifier("05-menu-mark-unread")
                    Button(role: .destructive) {
                        menuConfirm = .archive
                    } label: {
                        Label(String(localized: "归档"), systemImage: "archivebox")
                    }
                    .accessibilityIdentifier("05-menu-archive")
                } label: {
                    Image(systemName: "ellipsis")
                        .font(.system(size: 14))
                        .foregroundColor(T.text3)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("05-act-more")
            }
            // P-022 工作流运行摘要行（web「工作流运行中 工作流脚本 / N 个阶段 · M 个子代理工作中…」）
            // 明细仍在 SessionPanelsView 的 Workflow 面板；此行点按即展开
            if let run = viewModel.workflowRuns.first(where: { $0.rawStatus == "running" }) {
                let agents = run.actors.filter { $0.rawStatus == "running" || $0.rawStatus == "active" }.count
                let meta = [
                    (run.phaseCount ?? 0) > 0 ? "\(run.phaseCount ?? 0) 个阶段" : nil,
                    agents > 0 ? "\(agents) 个子代理工作中…" : nil,
                ].compactMap { $0 }.joined(separator: " · ")
                Button {
                    withAnimation(.easeOut(duration: 0.15)) { expandedPanel = .workflow }
                } label: {
                    HStack(spacing: T.sp2) {
                        Text("⑂").font(.system(size: 13)).foregroundColor(T.seal)
                        VStack(alignment: .leading, spacing: 1) {
                            Text("工作流运行中 · \(run.name)")
                                .font(T.font(13, .medium))
                                .foregroundColor(T.text)
                                .lineLimit(1)
                            if !meta.isEmpty {
                                Text(meta).font(.system(size: 11)).foregroundColor(T.text3)
                            }
                        }
                        Spacer(minLength: 0)
                        Image(systemName: "arrow.up.left.and.arrow.down.right")
                            .font(.system(size: 12))
                            .foregroundColor(T.text3)
                    }
                    .padding(.horizontal, T.sp3)
                    .padding(.vertical, T.sp2)
                    .background(T.bgCard)
                    .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.border, lineWidth: 1))
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("05-workflow-running")
            }
            if let progress = viewModel.conversation?.taskProgress {
                ThinProgressBar(progress: progress)
            }
        }
        .padding(.horizontal, T.sp4)
        .padding(.vertical, T.sp2)
        .background(T.bg)
        .accessibilityIdentifier("05-header")
    }

    /// 会话内消息搜索（P2-3）：已加载范围本地检索 + 命中计数
    private func messageSearchBar(_ viewModel: ChatViewModel) -> some View {
        @Bindable var bindableViewModel = viewModel
        let hits = viewModel.filteredMessages
        let clampedIdx = hits.isEmpty ? 0 : min(searchCursor, hits.count - 1)
        return HStack(spacing: T.sp2) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 12))
                .foregroundColor(T.text3)
            TextField("搜索已加载消息…", text: $bindableViewModel.searchQuery)
                .font(T.font(14))
                .foregroundColor(T.text)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .accessibilityIdentifier("05-search-messages")
            Text(hits.isEmpty
                ? String(localized: "0 处命中")
                : "\(clampedIdx + 1)/\(hits.count)")
                .font(T.font(11))
                .foregroundColor(hits.isEmpty ? T.text3 : T.accentText)
            if !hits.isEmpty {
                Button {
                    let prev = (clampedIdx - 1 + hits.count) % hits.count
                    searchCursor = prev
                    searchScrollTargetId = hits[prev].id
                } label: {
                    Image(systemName: "chevron.up")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(T.text2)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("05-search-prev")
                Button {
                    let next = (clampedIdx + 1) % hits.count
                    searchCursor = next
                    searchScrollTargetId = hits[next].id
                } label: {
                    Image(systemName: "chevron.down")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(T.text2)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("05-search-next")
            }
        }
        .padding(.horizontal, T.sp3)
        .frame(minHeight: 40)
        .background(T.bgInput)
        .clipShape(Capsule())
        .padding(.horizontal, T.sp4)
        .padding(.bottom, T.sp2)
        .onChange(of: viewModel.searchQuery) { _, _ in
            searchCursor = 0
            searchScrollTargetId = viewModel.filteredMessages.first?.id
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
                    // 内联失败横幅（读面三态补全：last-good 与失败共存；控制面拒因
                    /// 如 retryTurn——也走此通道，重进/重试成功后自动清除）
                    if let inlineFailure = viewModel.inlineFailureText {
                        Label {
                            Text(inlineFailure)
                                .font(T.font(11, .regular))
                                .multilineTextAlignment(.leading)
                        } icon: {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .font(.system(size: 10))
                        }
                        .foregroundColor(T.orange)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityIdentifier("05-inline-failure-banner")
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
                            .frame(maxWidth: .infinity, minHeight: 36)
                            .contentShape(Rectangle())
                        }
                        .accessibilityIdentifier("05-act-load-older")
                        // 滚顶自动加载：按钮进入可见区（用户翻到顶）即拉下一页——
                        // 「下拉/点击」双触发；无更多数据时按钮隐藏不形成循环
                        .onAppear {
                            guard viewModel.canLoadOlder, !viewModel.isLoadingOlder else { return }
                            loadOlderAnchored(viewModel, proxy: proxy)
                        }
                    }
                    // 分页失败文案（失败 ≠ 没有更早：入口保留供再试，文案透出拒因）
                    if let olderFailure = viewModel.olderLoadFailureText {
                        Text(olderFailure)
                            .font(T.font(11, .regular))
                            .foregroundColor(T.orange)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .accessibilityIdentifier("05-older-failure-text")
                    }
                    // fork 结果提示（成功=新会话 id 从列表打开；失败=拒因原文；4s 自动清。
                    // 具名解绑：简写影子 if let forkNotice + .task 内同名属性赋值触发
                    // Swift 前端断言崩溃——§5-17④ 同型，2026-11-23 编译实证）
                    if let notice = forkNotice {
                        HStack(spacing: T.sp2) {
                            Text(String(localized: "已创建派生会话 · \(notice)"))
                                .font(T.font(11, .regular))
                                .foregroundColor(T.text2)
                                .lineLimit(1)
                                .truncationMode(.middle)
                            Spacer(minLength: 0)
                            Button(String(localized: "打开")) {
                                let targetId = notice
                                forkNotice = nil
                                router.pushChat(conversationID: targetId)
                            }
                            .font(T.font(11, .semibold))
                            .foregroundColor(T.accentText)
                            .accessibilityIdentifier("05-fork-open")
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityElement(children: .contain)
                        .accessibilityIdentifier("05-fork-notice")
                        .task {
                            try? await Task.sleep(nanoseconds: 6_000_000_000)
                            forkNotice = nil
                        }
                    }
                    if let failureNotice = forkNoticeFailure {
                        Text(String(localized: "fork 失败 · \(failureNotice)"))
                            .font(T.font(11, .regular))
                            .foregroundColor(T.orange)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .accessibilityIdentifier("05-fork-failure")
                            .task {
                                try? await Task.sleep(nanoseconds: 4_000_000_000)
                                forkNoticeFailure = nil
                            }
                    }
                    let visible = viewModel.searchQuery.isEmpty
                        ? viewModel.messages : viewModel.filteredMessages
                    let turns = TurnGrouping.group(visible)
                    ForEach(Array(turns.enumerated()), id: \.element.key) { turnIndex, turn in
                        turnSection(
                            turn,
                            isLastTurn: turnIndex == turns.count - 1,
                            visible: visible,
                            viewModel: viewModel)
                    }
                }
                // 底部锚点恒在列尾（任何状态都在——scrollToBottom 目标不缺位；
                // loading/空/错误态下无消费方，无害）
                Color.clear.frame(height: T.sp2).id("bottom-anchor")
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
            // E2E 定位用：滚动测试对消息区元素本身 swipe（其 frame 被 safeAreaInset
            // 缩短到常驻审批卡上方的带内，元素中心起滑不会被卡吞手势）
            .accessibilityIdentifier("05-message-scroll")
            // 点按消息区空白即收键盘（用户报障 2026-10-07「有审核卡/workflow 面板时
            // 键盘收不起来」：滚动收起之外补点按通道——子控件 Button/TextField 占
            // 手势优先级，仅空白区命中本手势，审核卡/面板/chips 区由 safeAreaInset
            // 容器上的同款手势覆盖，见 content）
            .onTapGesture { composerFocused = false }
            .modifier(ChatScrollToTopLoadModifier {
                // 滚动到顶（内容顶距视口 ≤ 24pt）：「下拉到顶自动加载更早」触发区
                guard viewModel.canLoadOlder, !viewModel.isLoadingOlder else { return }
                loadOlderAnchored(viewModel, proxy: proxy)
            })
            // back-to-bottom（web ConversationTimeline back-to-bottom 同构）：距底
            // > 400pt 时显示悬浮回底钮（长会话向上翻阅后一键回底；iOS18 API 低版本降级）
            .modifier(BackToBottomVisibilityModifier(isVisible: $showBackToBottom))
            .overlay(alignment: .bottomTrailing) {
                if showBackToBottom {
                    Button {
                        followingTail = true
                        withAnimation(.easeOut(duration: 0.2)) { scrollToBottom(proxy) }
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
                // 加载态守卫：容器同源化后 onChange 在 loading 态也挂载——首帧
                // 0→N 变更（isLoading 仍 true、行未渲染）不得消费滚动恢复位/滚底
                guard !viewModel.isLoading else { return }
                // loadOlder 顶部插入：保持阅读位置——loadOlderAnchored 已锚定原顶部
                // 消息并复位，这里不得滚底。旧守卫比较「新首条==旧首条」，插入后首条
                // 必变，恒不成立 → 翻页必先跳底再锚回（用户 2026-10-06 反馈），改为
                // 「本变更来自在途 loadOlder」判定
                if prependGuardFirstID != nil { return }
                // G9：活尾跟随判定（冻结史/尾轮分区移动端等效）——用户滚离底部
                // （back-to-bottom 在场 = 在史区阅读）时新行到达不抢滚底；回底部
                // （followingTail 恢复 true）后恢复跟随。web user-scroll-intent 同语义。
                if !followingTail || showBackToBottom {
                    return
                }
                // G49：记忆恢复首帧——滚到记忆行而非底部（行已被翻页挤出不恢复，回底部）
                if let pending = restorePendingScrollId {
                    restorePendingScrollId = nil
                    if viewModel.messages.contains(where: { $0.id == pending }) {
                        scrollPositionId = pending
                        return
                    }
                }
                scrollToBottom(proxy)
            }
            .onChange(of: scrollPositionId) { _, newValue in
                // G49：滚动即记忆（进程内 LRU，成本可忽略；离开页面再补一次终值）
                guard let messageId = newValue else { return }
                ChatScrollMemory.shared.save(
                    key: ChatScrollMemory.key(
                        workspace: session.connection.workspace, conversationID: conversationID),
                    messageId: messageId)
            }
            .onDisappear {
                if let messageId = scrollPositionId {
                    ChatScrollMemory.shared.save(
                        key: ChatScrollMemory.key(
                            workspace: session.connection.workspace, conversationID: conversationID),
                        messageId: messageId)
                }
            }
            .onChange(of: viewModel.messages.last?.text) { _, _ in
                guard !viewModel.isLoading, followingTail, !showBackToBottom else { return }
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
                let isSearching = !viewModel.searchQuery
                    .trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                // 搜索命中可能落在已折叠回合的思考/工具行内，搜索激活时强制展开以免跳转落空
                let collapsed = !isSearching && turn.hasFoldableWork && !expandedTurns.contains(turn.key)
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
                                forkNotice = sid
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
                    forkNotice = sid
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
