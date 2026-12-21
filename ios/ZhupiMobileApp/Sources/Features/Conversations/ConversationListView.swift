import SwiftUI

/// 会话列表（Tab「会话」根）
/// v3 纠偏增量：行长按菜单（重命名 / 标记未读 / 复制会话 ID）与「已归档」分区
/// （连接态 listArchivedTasks + unarchiveTask；演示态 rename/markUnread 走本地 mock）。
/// 项 5 增量（Qoder 对照屏 1）：顶部来源过滤 chips（全部 / 我的 Mac；
/// 「云端沙盒」档 H7 隐藏——cloud 会话源接入后恢复，见 sourceChips 注释），
/// 数据复用设备列表口径；会话按项目/工作区分组（📁 项目名可折叠组）优先于日期分组，
/// 未绑定项目的会话保持日期分组兜底。既有 04-row-* / 04-empty 测试标识不变。
struct ConversationListView: View {
    @Environment(AppRouter.self) private var router
    @Environment(\.conversationStore) private var store
    @Environment(\.fileStore) private var fileStore
    @Environment(AppSession.self) private var session
    @Environment(AppSettingsModel.self) private var settings
    @State private var conversations: [Conversation] = []
    @State private var archivedConversations: [Conversation] = []
    @State private var query = ""
    /// P-06：顶栏设备切换、工作区文件、工作区更改、全局统一搜索（Command Center）上浮首页
    @State private var showDevicesSheet = false
    @State private var showFilesSheet = false
    @State private var showChangesSheet = false
    @State private var showCommandCenter = false
    /// 首屏加载态（**只有真正没数据可看时才是 true**）。
    ///
    /// 用户 2026-11-29「左右切换 tab 不应该重新加载会话（返回也是，不要出现重新加载会话），
    /// 就算我切换 tab 也应该在后台更新」：
    /// 此前初值恒 true + `.onAppear` 每次返场都 reload → 切回会话 tab 或从会话详情
    /// 返回时页面被重建，`isLoading` 复位成 true，必闪一次「正在同步会话」。
    /// 现口径：进程内 [ListProjectionCache] 有上次投影就直出，spinner 只留给真空首屏。
    @State private var isLoading = !ListProjectionCache.shared.hasLoadedOnce
    @State private var showNewSheet = false
    @State private var showArchived = false
    /// G43 批量删除已归档：确认弹层呈现态 + 结果行（写面禁静默 §5-12）
    @State private var showDeleteAllConfirm = false
    @State private var deleteAllResult: String?
    @State private var deletingAll = false
    // G34 置顶 20 上限（web ProjectTaskRows.tsx:112 slice(0,20) + showMore/showLess 同语义）
    @State private var showAllPinned = false
    /// 归档区拉取中（26 scope 并发也需要秒级往返——拉取中显示进度而非「暂无」，
    /// 用户报障 2026-10-07「归档的会话又丢了」感知成因：假空态）
    @State private var isLoadingArchived = false
    @State private var renameTarget: Conversation?
    @State private var renameText = ""
    /// 来源过滤 chips（持久化；默认「全部」= 既有行为，e2e 不受影响）
    @State private var sourceFilter: SourceFilter = Self.loadSourceFilter()
    /// 项目分组折叠态（组名键控，跨重建从 ListProjectionCache 恢复）
    @State private var collapsedGroups: Set<String> = ListProjectionCache.shared.collapsedGroups

    /// 列表视图（web home「筛选视图」四档，`ProjectSidebarListHeader.tsx:87-102` 逐字同名）。
    /// `.grouped` 由 task-groups.read 驱动（P-013 iOS 同构已落；viewMode 切换即拉数据）。
    enum ListViewMode: String, CaseIterable, Identifiable {
        case projects, grouped, timeline, unread
        var id: String { rawValue }
        var label: String {
            switch self {
            case .projects: return String(localized: "按项目")
            case .grouped: return String(localized: "按分组")
            case .timeline: return String(localized: "最近更新")
            case .unread: return String(localized: "按未读")
            }
        }
        var icon: String {
            switch self {
            case .projects: return "folder"
            case .grouped: return "number"
            case .timeline: return "clock"
            case .unread: return "bell"
            }
        }
        var identifier: String { "04-view-\(rawValue)" }
    }

    static let viewModeKey = "list.viewMode.v1"

    static func loadViewMode() -> ListViewMode {
        ListViewMode(rawValue: UserDefaults.standard.string(forKey: viewModeKey) ?? "") ?? .projects
    }

    @State private var viewMode: ListViewMode = Self.loadViewMode()
    // P-013 按分组视图 task-groups 数据（viewMode 切 .grouped 时加载）
    @State private var taskGroups: RelayTaskGroupStructure?
    @State private var taskGroupsLoading = false
    @State private var taskGroupsError: String?
    @State private var collapsedTaskGroupIds: Set<String> = ListProjectionCache.shared.collapsedTaskGroupIds
    @State private var showCreateGroupAlert = false
    @State private var createGroupTitle = ""
    @State private var renameGroupTarget: (id: String, title: String)?
    @State private var renameGroupText = ""
    @State private var ungroupTarget: (id: String, title: String)?

    /// 来源过滤口径（项 5）：all=全部（默认）；mac=已配对桌面端（局域网/云中继，source=="mac"）；
    /// cloud=云端沙盒（source=="cloud"，朱批 尚无云端会话数据源，选中显示对应空态提示）
    enum SourceFilter: String, CaseIterable, Identifiable {
        case all, mac, cloud
        /// HIDDEN(对齐修复) H7/L-4：「云端沙盒」档隐藏（无 cloud 会话数据源，恒空档；
        /// Mock seed c3/c4=cloud 移除后恒不可选）· 恢复条件：cloud 会话源接入
        static var visibleCases: [SourceFilter] { allCases.filter { $0 != .cloud } }
        var id: String { rawValue }
        var label: String {
            switch self {
            case .all: return String(localized: "全部")
            case .mac: return String(localized: "我的 Mac")
            case .cloud: return String(localized: "云端沙盒")
            }
        }
        var icon: String? {
            switch self {
            case .all: return nil
            case .mac: return "laptopcomputer"
            case .cloud: return "cloud.fill"
            }
        }
        var identifier: String { "04-chip-source-\(rawValue)" }
    }

    static let sourceFilterKey = "list.sourceFilter.v1"

    static func loadSourceFilter() -> SourceFilter {
        // HIDDEN(对齐修复) H7/L-4：cloud 档已隐藏，残留持久化值（演示态点过）回退「全部」
        // · 恢复条件：cloud 会话源接入
        guard let filter = SourceFilter(rawValue: UserDefaults.standard.string(forKey: sourceFilterKey) ?? ""),
              filter != .cloud else { return .all }
        return filter
    }

    /// 当前展示用数据源：仅在首帧尚未落地前直出同 store 缓存，杜绝闪现加载；落地后信任权威列表（空态不复活旧缓存）
    private var activeConversations: [Conversation] {
        if !isLoading || !conversations.isEmpty { return conversations }
        return cacheMatchesCurrentStore ? ListProjectionCache.shared.conversations : []
    }

    private var pinnedTotal: Int { filtered.filter(\.isPinned).count }
    private var pinned: [Conversation] {
        let all = filtered.filter(\.isPinned)
        return showAllPinned ? all : Array(all.prefix(20))
    }
    /// 置顶溢出数（>20 时「显示更多」行的数字）
    private var pinnedOverflow: Int { pinnedTotal - pinned.count }
    private var timeline: [Conversation] { filtered.filter { !$0.isPinned } }

    /// 「最近更新」视图：非置顶按今天/昨天/更早分桶（与桌面/Android 同口径）
    private var timelineItems: [Conversation] {
        timeline.sorted { $0.updatedAt > $1.updatedAt }
    }

    private var timelineSections: [(title: String, items: [Conversation])] {
        let cal = Calendar.current
        let todayStart = cal.startOfDay(for: Date())
        let yesterdayStart = cal.date(byAdding: .day, value: -1, to: todayStart) ?? todayStart
        var today: [Conversation] = []
        var yesterday: [Conversation] = []
        var earlier: [Conversation] = []
        for item in timelineItems {
            if item.updatedAt >= todayStart {
                today.append(item)
            } else if item.updatedAt >= yesterdayStart {
                yesterday.append(item)
            } else {
                earlier.append(item)
            }
        }
        var out: [(title: String, items: [Conversation])] = []
        if !today.isEmpty { out.append((String(localized: "今天"), today)) }
        if !yesterday.isEmpty { out.append((String(localized: "昨天"), yesterday)) }
        if !earlier.isEmpty { out.append((String(localized: "更早"), earlier)) }
        return out
    }

    /// 「按未读」视图（F5：未读视图隐藏独立置顶区，因此必须包含已置顶的未读会话，置顶优先）
    private var unreadItems: [Conversation] {
        filtered
            .filter { $0.unreadCount > 0 }
            .sorted { lhs, rhs in
                if lhs.isPinned != rhs.isPinned { return lhs.isPinned }
                return lhs.updatedAt > rhs.updatedAt
            }
    }
    private var archived: [Conversation] {
        let base = showArchived ? archivedConversations : []
        guard !query.isEmpty else { return base }
        return base.filter {
            $0.title.localizedCaseInsensitiveContains(query)
        }
    }

    /// G-018 服务端全文命中（搜索防抖后拉取；命中含未加载进内存的历史会话）
    @State private var remoteHits: [Conversation] = []
    @State private var searchDebounce: Task<Void, Never>?

    /// 来源多样性判据（A3）：仅当列表里真实存在 ≥2 种**非空**来源才渲染 chips。
    /// 注意 source 是 Optional（nil=未知/演示态）——直接 Set 会把 nil 与 "mac"
    /// 算作两类导致单源场景误显（Matrix test01 首跑实证），必须先 compactMap。
    private var hasMultipleSources: Bool {
        let kinds = Set(activeConversations.compactMap { conversation -> String? in
            guard let kind = conversation.source, !kind.isEmpty else { return nil }
            return kind
        })
        return kinds.count > 1
    }

    private var filtered: [Conversation] {
        let bySource = activeConversations.filter { conversation in
            switch sourceFilter {
            case .all: return true
            case .mac: return conversation.source == "mac"
            case .cloud: return conversation.source == "cloud"
            }
        }
        guard !query.isEmpty else { return bySource }
        let local = bySource.filter {
            $0.title.localizedCaseInsensitiveContains(query)
                || $0.summary.localizedCaseInsensitiveContains(query)
        }
        // 服务端命中合并（按 id 去重；断连/失败 remoteHits 为空 → 纯本地过滤，不崩）
        let seen = Set(local.map(\.id))
        let merged = local + remoteHits.filter { !seen.contains($0.id) }
        return merged
    }

    /// 项目分组（项 5：优先于日期分组）——组内按最近活跃降序，组间按组内最新会话降序
    private var projectGroups: [(name: String, items: [Conversation])] {
        let groups = Dictionary(grouping: timeline.filter { $0.projectName != nil }) {
            $0.projectName ?? ""
        }
        return groups
            .map { (name: $0.key, items: $0.value.sorted { $0.updatedAt > $1.updatedAt }) }
            .sorted {
                ($0.items.map(\.updatedAt).max() ?? .distantPast)
                    > ($1.items.map(\.updatedAt).max() ?? .distantPast)
            }
    }

    /// 归属未知的会话（要求 4：sessions-index 行未携带工作区字段时数据无法判定归属，
    /// 归「其它」组而非丢弃/挤进某个项目组；演示态未绑定项目的会话同样归此组）
    private var ungrouped: [Conversation] { timeline.filter { $0.projectName == nil } }
    /// 未归集项目的会话组名（桌面侧栏「任务」组同语义）
    /// G-018：正在派生的会话（fork 成功后打开新会话）
    @State private var forking = false
    /// G-017：移入分组目标会话（弹组名输入）
    @State private var groupTarget: Conversation?
    @State private var newGroupName = ""
    /// 失败任务清理目标（桌面失败任务同款删除；确认后 zcode-task.deleteTask）
    @State private var cleanupTarget: Conversation?

    // MARK: 工作区切换器（P3-10）

    /// 待确认切换的目标工作区（confirmationDialog 确认后经 AppSession.switchWorkspace）
    @State private var switchTarget: ServerWorkspaceInfo?
    /// 切换中（Menu 禁用 + 胶囊「切换中…」，重复确认被拦）
    @State private var isSwitching = false
    /// 切换结果提示（成功/失败 toast，3s 自动清除；ChatView switchHint 同款通道）
    @State private var switchHint: String?
    @State private var switchHintClear: Task<Void, Never>?

    /// G-017 移入分组结果提示（成功/失败 3s 轻提示，showSwitchHint 同款通道）；
    /// 失败态为写面如实回传（B-3 配套：写面禁止静默），红色与 T.text3 区分
    @State private var groupHint: String?
    @State private var groupHintIsError = false
    @State private var groupHintClear: Task<Void, Never>?
    /// U-12：归档零确认即时生效 + 4s「已归档 · 撤销」浮动提示条
    @State private var archivedUndoTarget: Conversation?
    @State private var archivedUndoClear: Task<Void, Never>?

    /// 来源过滤后为空（仅非「全部」档可能；给可行动提示而非静默空白）
    private var isSourceFilteredEmpty: Bool {
        sourceFilter != .all && filtered.isEmpty && !activeConversations.isEmpty
    }

    /// 连接态（远端 store）才提供已归档分区入口（演示态归档行即刻消失，行为不变）
    private var supportsArchiveSection: Bool { store.isReadOnly }

    /// 初始加载态：仅当当前 store 尚未在进程内加载过时才呈现全屏同步态。
    private var cacheMatchesCurrentStore: Bool {
        ListProjectionCache.shared.matches(storeID: ObjectIdentifier(store))
    }

    var body: some View {
        let showingLoading = isLoading && !cacheMatchesCurrentStore
        Group {
            if showingLoading {
                ZStack {
                    T.bg
                    CenterLoadingView(text: "正在同步会话…", minHeight: nil)
                        .accessibilityIdentifier("04-loading-center")
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if activeConversations.isEmpty {
                // 同步失败/超时优先于「空列表」呈现（2026-11-28：此前失败态与真空态
                // 共用同一屏，用户无法区分「没会话」与「没同步上」）
                if let failure = syncFailure {
                    let translated = HumanErrorTranslator.translate(failure)
                    let detail = (settings.effectiveDeveloperMode
                        && translated.technicalDetail != translated.userSummary
                        && !translated.technicalDetail.isEmpty)
                        ? "\(translated.userSummary)\n\(translated.technicalDetail)"
                        : translated.userSummary
                    EmptyStateView(
                        icon: "exclamationmark.arrow.triangle.2.circlepath",
                        title: String(localized: "同步会话失败"),
                        detail: detail,
                        cta: String(localized: "重试"), ctaAction: { Task { await reload(showSpinner: true) } },
                        ctaIdentifier: "04-act-resync")
                    .accessibilityIdentifier("04-sync-failure")
                } else if !session.isConnected {
                    EmptyStateView(
                        icon: "wifi.slash",
                        title: String(localized: "尚未连接桌面端"),
                        detail: String(localized: "连接桌面端后将自动同步你的会话列表"),
                        cta: String(localized: "连接桌面端"),
                        ctaAction: {
                            session.requestConnectFlow(editTokenOnly: false, initialScan: false)
                        },
                        ctaIdentifier: "04-act-connect-empty")
                    .accessibilityIdentifier("04-empty")
                } else {
                    EmptyStateView(
                        icon: "bubble.left.and.text.bubble.right",
                        title: String(localized: "还没有会话"),
                        detail: String(localized: "新建一个会话开始与桌面端协作"),
                        cta: String(localized: "新建会话"), ctaAction: { showNewSheet = true },
                        ctaIdentifier: "04-act-new-empty")
                    .accessibilityIdentifier("04-empty")
                }
            } else {
                list
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(T.bg.ignoresSafeArea())
        .navigationTitle("")
        .navigationBarTitleDisplayMode(.inline)
        // 2026-11-25 UIUX 审查（用户「会话排序为什么要和新建会话放一起，不是应该和
        // 搜索功能更贴近么」）：工具栏只留**创建**（✎ 唯一主动作，单独成 pill）；
        // 「排序/筛选视图」下移到搜索行右侧——组织动作与查找同区，不与创建混组。
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    showNewSheet = true
                } label: {
                    Image(systemName: "square.and.pencil")
                        .font(.system(size: 17))
                        .foregroundColor(T.text)
                        .frame(width: 44, height: 44)
                }
                .accessibilityIdentifier("04-act-new")
            }
        }
        .onChange(of: viewMode) { _, newValue in
            UserDefaults.standard.set(newValue.rawValue, forKey: Self.viewModeKey)
        }
        // P-013：切 GROUPED 视图或分组变更后重拉 task-groups.read（同 store 缓存命中免闪烁）
        .task(id: "\(viewMode.rawValue)-\(taskGroups == nil)") {
            guard viewMode == .grouped, taskGroups == nil else { return }
            let storeID = ObjectIdentifier(store)
            if ListProjectionCache.shared.matches(storeID: storeID),
               let cachedGroups = ListProjectionCache.shared.taskGroups {
                taskGroups = cachedGroups
                return
            }
            taskGroupsLoading = true
            taskGroupsError = nil
            do {
                let wsPath = session.connection.workspace?.path
                let wsIdentity = session.connection.workspace?.workspaceIdentity
                let loaded = try await session.connection.readTaskGroups(
                    workspacePath: wsPath, workspaceIdentity: wsIdentity)
                taskGroups = loaded
                ListProjectionCache.shared.recordTaskGroups(loaded, for: storeID)
            } catch {
                taskGroupsError = (error as? RPCError)?.message ?? error.localizedDescription
            }
            taskGroupsLoading = false
        }
        .sheet(isPresented: $showNewSheet) {
            NewConversationSheet(onCreated: { conversation in
                showNewSheet = false
                router.openChat(conversationID: conversation.id)
            })
        }
        // P-06：顶栏「电脑名 ▾」打开设备/服务器切换半屏 sheet，不再跳设置深层子页
        .sheet(isPresented: $showDevicesSheet) {
            NavigationStack {
                DevicesPage(onConnected: { showDevicesSheet = false })
                    .toolbar {
                        ToolbarItem(placement: .topBarTrailing) {
                            Button(String(localized: "完成")) {
                                showDevicesSheet = false
                            }
                            .frame(minWidth: 44, minHeight: 44)
                            .accessibilityIdentifier("04-devices-close")
                        }
                    }
            }
            .presentationDetents([.medium, .large])
        }
        // P-06：工作区文件树上浮首页快捷入口
        .sheet(isPresented: $showFilesSheet) {
            NavigationStack {
                FileTreeView()
                    .toolbar {
                        ToolbarItem(placement: .topBarLeading) {
                            Button(String(localized: "完成")) {
                                showFilesSheet = false
                            }
                            .frame(minWidth: 44, minHeight: 44)
                            .accessibilityIdentifier("04-files-close")
                        }
                    }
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
        // P-06：工作区更改（Git Diff / Stage / Commit / Push / CommitGraph）上浮首页快捷入口
        .sheet(isPresented: $showChangesSheet) {
            SessionChangesSheet(
                sessionId: "",
                sessionTitle: workspacePillLabel(session.connection.workspace),
                initialSource: .workspaceUnstaged)
        }
        // P-06：全局统一搜索（跨会话 + 工作区文件 Command Center）上浮首页
        .sheet(isPresented: $showCommandCenter) {
            CommandCenterSheet(
                session: session,
                store: store,
                fileStore: fileStore,
                onOpenConversation: { target in
                    router.openChat(conversationID: target)
                })
        }
        .alert("重命名会话", isPresented: Binding(
            get: { renameTarget != nil },
            set: { if !$0 { renameTarget = nil } })) {
            TextField("新名称", text: $renameText)
            Button("取消", role: .cancel) { renameTarget = nil }
            Button("保存") {
                if let target = renameTarget {
                    let newTitle = renameText
                    Task { await store.renameConversation(newTitle, conversationID: target.id) }
                }
                renameTarget = nil
            }
} message: {
            Text("新名称会同步到桌面端任务列表")
        }
        // G-017：移入分组（v1.39 全链走 moveConversationToGroup → task-groups
        // read/save/move 真实 API——旧 zcode-task 六命令上游零命中、恒静默无效）。
        // 失败必须提示（写面禁止静默）。
        .alert("移入分组", isPresented: Binding(
            get: { groupTarget != nil },
            set: { if !$0 { groupTarget = nil } })) {
            TextField("分组名称", text: $newGroupName)
            Button("取消", role: .cancel) { groupTarget = nil }
            Button("移入") {
                guard let target = groupTarget else { return }
                let name = newGroupName.trimmingCharacters(in: .whitespacesAndNewlines)
                if !name.isEmpty {
                    Task { await moveConversationToGroup(target, groupName: name) }
                }
                groupTarget = nil
            }
        } message: {
            Text("输入桌面端分组名称；分组结构以桌面端同步为准")
        }
        // 失败任务清理（桌面同款确认语义：删除任务不可恢复）
        .alert(
            String(localized: "清理失败任务"),
            isPresented: Binding(
                get: { cleanupTarget != nil },
                set: { if !$0 { cleanupTarget = nil } })) {
            Button("取消", role: .cancel) { cleanupTarget = nil }
            Button("清理", role: .destructive) {
                guard let target = cleanupTarget else { return }
                Task {
                    if await store.deleteTask(target.id) {
                        conversations.removeAll { $0.id == target.id }
                    }
                }
                cleanupTarget = nil
            }
        } message: {
            Text(String(localized: "将删除失败任务「\(cleanupTarget?.title ?? "")」及其本地记录，桌面端同步删除"))
        }
        // 工作区切换确认（P3-10 §10.5：影响三面板数据面，确认层保留；主键「切换」为
        // 普通按钮——切换不丢数据且桌面任务不受影响，非 destructive）
        .confirmationDialog(
            String(localized: "切换到 \(switchTarget?.label ?? switchTarget?.path ?? "")？"),
            isPresented: Binding(
                get: { switchTarget != nil },
                set: { if !$0 { switchTarget = nil } }),
            titleVisibility: .visible) {
            Button(String(localized: "切换")) { confirmSwitch() }
                .accessibilityIdentifier("04-switcher-confirm")
            Button(String(localized: "取消"), role: .cancel) { switchTarget = nil }
        } message: {
            Text("将断开当前工作区的会话与文件面板并重连；桌面端连接保持，进行中的桌面任务不受影响。")
        }
        .alert(String(localized: "新建分组"), isPresented: $showCreateGroupAlert) {
            TextField(String(localized: "分组名称"), text: $createGroupTitle)
            Button(String(localized: "取消"), role: .cancel) { showCreateGroupAlert = false }
            Button(String(localized: "创建")) {
                let name = createGroupTitle.trimmingCharacters(in: .whitespacesAndNewlines)
                createGroupTitle = ""
                showCreateGroupAlert = false
                guard !name.isEmpty else { return }
                Task {
                    let failure = await store.createTaskGroup(title: name)
                    showGroupHint(failure ?? String(localized: "已创建分组「\(name)」"), isError: failure != nil)
                    if failure == nil {
                        ListProjectionCache.shared.recordTaskGroups(nil, for: ObjectIdentifier(store))
                        taskGroups = nil
                    }
                }
            }
        } message: {
            Text("输入新分组名称，创建后可长按会话移入该分组")
        }
        .alert(String(localized: "重命名分组"), isPresented: Binding(
            get: { renameGroupTarget != nil },
            set: { if !$0 { renameGroupTarget = nil } })) {
            TextField(String(localized: "分组名称"), text: $renameGroupText)
            Button(String(localized: "取消"), role: .cancel) { renameGroupTarget = nil }
            Button(String(localized: "保存")) {
                guard let target = renameGroupTarget else { return }
                let nextTitle = renameGroupText.trimmingCharacters(in: .whitespacesAndNewlines)
                renameGroupTarget = nil
                guard !nextTitle.isEmpty else { return }
                Task {
                    let failure = await store.renameTaskGroup(groupId: target.id, title: nextTitle)
                    showGroupHint(failure ?? String(localized: "已重命名分组"), isError: failure != nil)
                    if failure == nil {
                        ListProjectionCache.shared.recordTaskGroups(nil, for: ObjectIdentifier(store))
                        taskGroups = nil
                    }
                }
            }
        }
        .confirmationDialog(
            String(localized: "解散分组「\(ungroupTarget?.title ?? "")」？"),
            isPresented: Binding(
                get: { ungroupTarget != nil },
                set: { if !$0 { ungroupTarget = nil } }),
            titleVisibility: .visible) {
            Button(String(localized: "解散分组"), role: .destructive) {
                guard let target = ungroupTarget else { return }
                ungroupTarget = nil
                Task {
                    let failure = await store.deleteTaskGroup(groupId: target.id)
                    showGroupHint(failure ?? String(localized: "已解散分组"), isError: failure != nil)
                    if failure == nil {
                        ListProjectionCache.shared.recordTaskGroups(nil, for: ObjectIdentifier(store))
                        taskGroups = nil
                    }
                }
            }
            Button(String(localized: "取消"), role: .cancel) { ungroupTarget = nil }
        } message: {
            Text("组内会话将移出分组并保留在会话列表中")
        }
        .refreshable { await reload(showSpinner: true, storeID: ObjectIdentifier(store)) }
        // 返场/切 tab（参考 web windowControllerTaskListRegistry：同连接/同 store 返回列表页
        // 直接复用进程内投影与 sessions-index 增量流，绝不清空列表、绝不闪「正在同步会话…」，
        // 也不每次重复全量拉取）。
        .onAppear {
            let storeID = ObjectIdentifier(store)
            if ListProjectionCache.shared.matches(storeID: storeID) {
                if conversations.isEmpty {
                    conversations = ListProjectionCache.shared.conversations
                }
                if taskGroups == nil {
                    taskGroups = ListProjectionCache.shared.taskGroups
                }
                collapsedGroups = ListProjectionCache.shared.collapsedGroups
                collapsedTaskGroupIds = ListProjectionCache.shared.collapsedTaskGroupIds
                isLoading = false
            }
        }
        // id 绑定 store 实例：仅当 store 实例真正变化（冷启装配/重连/切换工作区）时
        // 清空旧投影并重新首拉；SwiftUI NavigationStack push/pop 返回同一 store 实例时
        // 仅恢复缓存与事件观察流，避免每次返回首页重拉会话列表。
        .task(id: ObjectIdentifier(store)) {
            let currentStoreID = ObjectIdentifier(store)
            if ListProjectionCache.shared.matches(storeID: currentStoreID) {
                conversations = ListProjectionCache.shared.conversations
                if taskGroups == nil {
                    taskGroups = ListProjectionCache.shared.taskGroups
                }
                collapsedGroups = ListProjectionCache.shared.collapsedGroups
                collapsedTaskGroupIds = ListProjectionCache.shared.collapsedTaskGroupIds
                isLoading = false
                if ListProjectionCache.shared.isStale() || conversations.isEmpty {
                    Task { await refreshInBackground(storeID: currentStoreID) }
                }
            } else {
                archivedConversations = []
                ListProjectionCache.shared.clear()
                conversations = []
                taskGroups = nil
                isLoading = true
                if showArchived {
                    archivedConversations = await store.archivedConversations()
                }
                await reload(storeID: currentStoreID)
            }
            for await event in store.observeConversations() {
                if case .conversationsReplaced(let list) = event {
                    conversations = list
                    ListProjectionCache.shared.record(list, for: currentStoreID)
                }
                if case .conversationUpdated(let updated) = event {
                    if let index = conversations.firstIndex(where: { $0.id == updated.id }) {
                        conversations[index] = updated
                    }
                    ListProjectionCache.shared.record(conversations, for: currentStoreID)
                }
            }
        }
    }

    // 新建入口唯一化（2026-11-24 用户裁决 R1）：列表页右上角 ✎（04-act-new）是唯一
    // 常驻入口；原「新建任务」行与任务 tab FAB 撤除（空态 CTA 保留——仅列表为空时出现，
    // 同一 sheet）。会话内 Fork / 在新会话询问是消息动作，不算入口。

    /// 身份行（P-06 统一顶栏）：`[电脑名 ▾]` 打开设备切换 sheet + `[工作区 ▾]` 切换器
    /// + 轻量级 `[文件]` 与 `[更改]` 工作区全局快捷入口。
    private var identityRow: some View {
        HStack(spacing: T.sp1) {
            deviceButton
            if case .connected = session.mode, !workspaceEntries.isEmpty {
                switcherPill
            }
            Spacer(minLength: 4)
            Button {
                showFilesSheet = true
            } label: {
                HStack(spacing: 3) {
                    Image(systemName: "folder")
                        .font(.system(size: 11, weight: .medium))
                    Text(String(localized: "文件"))
                        .font(T.font(12, .medium))
                        .lineLimit(1)
                }
                .foregroundColor(T.text2)
                .padding(.horizontal, T.sp2)
                .frame(height: 30)
                .background(T.bgInput)
                .clipShape(Capsule())
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("04-act-files")

            Button {
                showChangesSheet = true
            } label: {
                HStack(spacing: 3) {
                    Image(systemName: "arrow.left.arrow.right")
                        .font(.system(size: 11, weight: .medium))
                    Text(String(localized: "更改"))
                        .font(T.font(12, .medium))
                        .lineLimit(1)
                }
                .foregroundColor(T.text2)
                .padding(.horizontal, T.sp2)
                .frame(height: 30)
                .background(T.bgInput)
                .clipShape(Capsule())
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("04-act-changes")
        }
        .padding(.horizontal, T.sp4)
        .padding(.top, 2)
        .padding(.bottom, 0)
        .accessibilityElement(children: .contain)
    }

    private var deviceButton: some View {
        let server = ServerRegistry.selectedServer ?? ServerRegistry.servers.first
        return Button {
            showDevicesSheet = true
        } label: {
            HStack(spacing: 5) {
                HeartbeatOnlineDot(isOnline: session.isConnected)
                Image(systemName: "laptopcomputer")
                    .font(.system(size: 13))
                    .foregroundColor(T.text2)
                Text(server?.displayName ?? String(localized: "未连接设备"))
                    .font(T.font(13, .semibold))
                    .foregroundColor(T.text)
                    .lineLimit(1)
                Image(systemName: "chevron.down")
                    .font(.system(size: 9, weight: .semibold))
                    .foregroundColor(T.text3)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("04-device-row")
    }

    private var list: some View {
        // 搜索 + 来源 chips 固定头部（List 行外提）：List 行在过滤后行数骤减时会回收重排，
        // chips 的可访问性帧随之失准（症状：tap 云端沙盒选中后，再 tap「我的 Mac」两次均
        // 落空——门禁 Matrix test01 line202 确定性复现，连拍 frame 证实 filter 停留 cloud）。
        // 提为固定 VStack 头后元素帧稳定，identifier（04-search / 04-chip-source-*）全保留。
        VStack(spacing: 0) {
            identityRow
            if let hint = switchHint {
                Text(hint)
                    .font(T.font(11))
                    .foregroundColor(T.text3)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, T.sp4)
                    .accessibilityIdentifier("04-switcher-hint")
            }
            // APP-DIFF[D008] platform: web 列表头只有搜索图标按钮（点开命令中心 ⌘K）；
            // 移动端无键盘快捷键，保留常驻搜索输入框（10 处 E2E 断言依赖 04-search/04-search-input）。
            // 2026-11-25：视图菜单（04-view-menu）移入本行右端——查找 + 组织同区。
            HStack(spacing: T.sp2) {
                SearchField(text: $query, placeholder: String(localized: "搜索会话"), identifier: "04-search")
                    .onChange(of: query) { _, newValue in
                        scheduleSearch(newValue)
                    }
                Button {
                    showCommandCenter = true
                } label: {
                    Image(systemName: "sparkle.magnifyingglass")
                        .font(.system(size: 15))
                        .foregroundColor(T.text2)
                        .frame(width: 44, height: 44)
                        .background(T.bgInput)
                        .clipShape(Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(String(localized: "统一搜索"))
                .accessibilityIdentifier("04-act-command-center")
                viewMenu
            }
            .padding(.horizontal, T.sp4)
            .padding(.top, T.sp1)
            .accessibilityElement(children: .contain)
            // 2026-11-25 UIUX 审查 A3：数据只有一种来源时不渲染（cloud 档隐藏后
            // 「全部 / 我的 Mac」内容恒等 = 纯噪）；≥2 种来源才呈现过滤语义。
            // 过滤/持久化逻辑保留（list.sourceFilter.v1），cloud 源接入即恢复可见。
            if hasMultipleSources {
                sourceChips
                    .padding(.horizontal, T.sp4)
                    .padding(.top, T.sp1)
            }
            if let archivedTarget = archivedUndoTarget {
                HStack(spacing: T.sp2) {
                    Image(systemName: "archivebox.fill")
                        .font(.system(size: 12))
                        .foregroundColor(T.text2)
                    Text(String(localized: "已归档「\(archivedTarget.displayTitle)」"))
                        .font(T.font(12, .medium))
                        .foregroundColor(T.text)
                        .lineLimit(1)
                    Spacer(minLength: 0)
                    Button {
                        let target = archivedTarget
                        archivedUndoClear?.cancel()
                        archivedUndoTarget = nil
                        archiveAction(target, archived: false)
                    } label: {
                        Text("撤销")
                            .font(T.font(12, .semibold))
                            .foregroundColor(T.seal)
                            .padding(.horizontal, 10)
                            .frame(minHeight: 36)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("04-archive-undo-btn")
                }
                .padding(.horizontal, T.sp3)
                .frame(minHeight: 40)
                .background(T.bgElevated)
                .clipShape(RoundedRectangle(cornerRadius: T.rM))
                .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                .padding(.horizontal, T.sp4)
                .padding(.top, T.sp1)
                .accessibilityIdentifier("04-archive-undo-toast")
            }
            if let groupHint {
                // G-017 移入分组结果行（成功灰/失败红，3s 自动清除）
                Text(groupHint)
                    .font(T.font(12))
                    .foregroundColor(groupHintIsError ? T.red : T.text3)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, T.sp4)
                    .padding(.top, T.sp1)
                    .accessibilityIdentifier("04-group-hint")
            }
            List {
                // 来源过滤为空的显式提示（不静默空白；默认「全部」不触发）
            // HIDDEN(对齐修复) H7/L-4：cloud 空态分支随档位隐藏 · 恢复条件：cloud 会话源接入
            if isSourceFilteredEmpty {
                Section {
                    HStack(spacing: T.sp2) {
                        Image(systemName: "laptopcomputer")
                            .font(.system(size: 13))
                            .foregroundColor(T.text3)
                        Text("暂无「我的 Mac」会话 · 连接桌面端后同步")
                            .font(T.font(13))
                            .foregroundColor(T.text3)
                        Spacer()
                    }
                    .frame(minHeight: 44)
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                    .accessibilityIdentifier("04-filter-empty")
                }
            }
            if viewMode != .unread, !pinned.isEmpty {
                Section {
                    ForEach(pinned) { item in row(item) }
                    // G34 / F5 显示更多/收起（只要总置顶数 > 20 即保留入口，避免展开后 pinnedOverflow==0 锁死收起按钮）
                    if pinnedTotal > 20 {
                        Button {
                            showAllPinned.toggle()
                        } label: {
                            HStack(spacing: T.sp1) {
                                Text(showAllPinned
                                     ? String(localized: "收起置顶")
                                     : String(localized: "显示更多置顶（\(pinnedOverflow)）"))
                                    .font(T.font(12))
                                    .foregroundColor(T.text3)
                                Spacer()
                            }
                            .frame(minHeight: 44)
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("04-act-pinned-more")
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                    }
                } header: {
                    sectionHeader(String(localized: "已置顶"))
                }
            }
            switch viewMode {
            case .timeline:
                if timelineSections.isEmpty {
                    Section {
                        Text("暂无会话")
                            .font(T.font(13))
                            .foregroundColor(T.text3)
                            .accessibilityIdentifier("04-view-timeline-empty")
                    } header: {
                        sectionHeader(String(localized: "最近更新"))
                    }
                } else {
                    ForEach(timelineSections, id: \.title) { bucket in
                        Section {
                            ForEach(bucket.items) { item in row(item) }
                        } header: {
                            sectionHeader(bucket.title)
                        }
                    }
                }
            case .unread:
                Section {
                    if unreadItems.isEmpty {
                        Text("暂无未读会话")
                            .font(T.font(13))
                            .foregroundColor(T.text3)
                            .accessibilityIdentifier("04-view-unread-empty")
                    } else {
                        ForEach(unreadItems) { item in row(item) }
                    }
                } header: {
                    sectionHeader(String(localized: "未读"))
                }
            case .grouped:
                // P-013：task-groups.read 数据源驱动
                if taskGroupsLoading {
                    Section {
                        HStack {
                            Spacer()
                            ProgressView().scaleEffect(0.8)
                            Text(String(localized: "正在读取分组…"))
                                .font(T.font(12))
                                .foregroundColor(T.text3)
                            Spacer()
                        }
                        .accessibilityIdentifier("04-view-grouped-loading")
                    }
                } else if let error = taskGroupsError {
                    Section {
                        HumanErrorBanner(
                            rawError: error,
                            identifier: "04-view-grouped-error",
                            onRecover: { _ in
                                taskGroupsError = nil
                                taskGroups = nil
                            })
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                    }
                } else if let tg = taskGroups {
                    let conversations = filtered
                    let convTuples = conversations.map { c in
                        (id: c.id, title: c.title, updatedAt: c.updatedAt.timeIntervalSince1970)
                    }
                    let sections = taskGroupSections(
                        conversations: convTuples,
                        groups: tg.groups, members: tg.members,
                        fallbackTitle: String(localized: "未分组"),
                        order: tg.order)
                    Section {
                        Button {
                            createGroupTitle = ""
                            showCreateGroupAlert = true
                        } label: {
                            HStack(spacing: T.sp2) {
                                Image(systemName: "plus.circle")
                                    .font(.system(size: 13))
                                    .foregroundColor(T.text2)
                                Text(String(localized: "新建分组"))
                                    .font(T.font(13, .medium))
                                    .foregroundColor(T.text)
                                Spacer()
                            }
                            .frame(minHeight: 44)
                        }
                        .buttonStyle(.plain)
                        .listRowBackground(Color.clear)
                        .listRowInsets(EdgeInsets(top: 2, leading: T.sp4, bottom: 2, trailing: T.sp4))
                        .listRowSeparator(.hidden)
                        .accessibilityIdentifier("04-group-create")
                    }
                    if sections.isEmpty {
                        Section {
                            Text(String(localized: "暂无分组"))
                                .font(T.font(13))
                                .foregroundColor(T.text3)
                                .accessibilityIdentifier("04-view-grouped-empty")
                        }
                    } else {
                        ForEach(sections, id: \.groupId) { section in
                            // G36 / F5：按 groupId 精确反查组元数据（杜绝重名分组错改他人）
                            let groupEntry = section.groupId.flatMap { gid in
                                tg.groups.first(where: { $0.id == gid })
                            }
                            let groupColor = groupEntry?.color
                            let groupId = groupEntry?.id
                            let isGroupCollapsed = groupId.map { collapsedTaskGroupIds.contains($0) } ?? false
                            Section {
                                if !isGroupCollapsed {
                                    if section.items.isEmpty {
                                        Text(String(localized: "暂无会话"))
                                            .font(T.font(12))
                                            .foregroundColor(T.text3)
                                            .listRowBackground(Color.clear)
                                            .listRowSeparator(.hidden)
                                    } else {
                                        ForEach(section.items, id: \.id) { item in
                                            if let conv = filtered.first(where: { $0.id == item.id }) {
                                                row(conv)
                                            }
                                        }
                                    }
                                }
                            } header: {
                                groupedSectionHeader(
                                    title: section.title,
                                    color: groupColor,
                                    groupId: groupId,
                                    isCollapsed: isGroupCollapsed,
                                    previousGroupKey: tg.order.groupPredecessorKey(
                                        of: groupId ?? ""))
                            }
                        }
                    }
                } else {
                    Section {
                        Text(String(localized: "暂无分组"))
                            .font(T.font(13))
                            .foregroundColor(T.text3)
                            .accessibilityIdentifier("04-view-grouped-empty")
                    }
                }
            case .projects:
                // 项目/工作区分组（项 5：📁 项目名 + 可折叠 chevron，Qoder 对照屏 1 口径）。
                // 要求 4：分组键 = 每个会话自带的工作区/项目字段，与桌面侧栏项目全集对齐
                ForEach(projectGroups, id: \.name) { group in
                    Section {
                        projectGroupHeader(group)
                        if !collapsedGroups.contains(group.name) {
                            ForEach(group.items) { item in row(item) }
                        }
                    }
                }
                // 桌面语义：未归集到项目的会话单独在「任务」组（桌面侧栏同名组；用户实测
                // 「其它」命名与桌面分区不一致）
                if !ungrouped.isEmpty {
                    Section {
                        projectGroupHeader((name: String(localized: "任务"), items: ungrouped))
                        if !collapsedGroups.contains(String(localized: "任务")) {
                            ForEach(ungrouped) { item in row(item) }
                        }
                    }
                }
            }
            // 已归档分区（P1-6，连接态）：入口行展开 → listArchivedTasks 只读拉取 + 取消归档
            if supportsArchiveSection {
                Section {
                    if showArchived {
                        if isLoadingArchived {
                            HStack(spacing: T.sp2) {
                                SpinnerView(size: 12)
                                Text("正在读取已归档会话…")
                                    .font(T.font(13))
                                    .foregroundColor(T.text3)
                                Spacer()
                            }
                            .frame(minHeight: 44)
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                            .accessibilityIdentifier("04-archived-loading")
                        } else if archived.isEmpty {
                            Text("暂无已归档会话")
                                .font(T.font(13))
                                .foregroundColor(T.text3)
                                .listRowBackground(Color.clear)
                                .listRowSeparator(.hidden)
                        } else {
                            ForEach(archived) { item in archivedRow(item) }
                            // G43 全部删除（web DeleteAllArchivedTasksButton 同位；
                            // deleteArchivedTasks 按 workspace 分组一次 RPC——归档
                            // guard 桌面逐项事务，一项失败不回滚其它）
                            Button {
                                showDeleteAllConfirm = true
                            } label: {
                                HStack(spacing: T.sp2) {
                                    Image(systemName: "trash")
                                        .font(.system(size: 11))
                                    Text(deletingAll
                                         ? String(localized: "删除中…")
                                         : String(localized: "全部删除（\(archived.count)）"))
                                        .font(T.font(13, .semibold))
                                    Spacer()
                                    if let result = deleteAllResult {
                                        Text(result)
                                            .font(T.font(11))
                                            .foregroundColor(T.red)
                                            .lineLimit(2)
                                    }
                                }
                                .foregroundColor(T.red)
                                .frame(minHeight: 44)
                            }
                            .buttonStyle(.plain)
                            .disabled(deletingAll)
                            .accessibilityIdentifier("04-act-archived-delete-all")
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                        }
                    }
                    Button {
                        Task {
                            showArchived.toggle()
                            if showArchived {
                                isLoadingArchived = true
                                archivedConversations = await store.archivedConversations()
                                isLoadingArchived = false
                            }
                        }
                    } label: {
                        HStack(spacing: T.sp2) {
                            Image(systemName: showArchived ? "chevron.down" : "chevron.right")
                                .font(.system(size: 11, weight: .semibold))
                                .foregroundColor(T.text3)
                                .frame(width: 16)
                            Text(showArchived ? String(localized: "收起已归档") : String(localized: "已归档会话"))
                                .font(T.font(13, .medium))
                                .foregroundColor(T.text2)
                            Spacer()
                        }
                        .frame(minHeight: 44)
                    }
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                    .accessibilityIdentifier("04-act-archived")
                } header: {
                    sectionHeader(String(localized: "归档"))
                }
            }
            Color.clear.frame(height: T.sp4)
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
                .listRowInsets(EdgeInsets())
        }
        // G43 / F5 全部删除确认：删全量 archivedConversations（不因搜索框过滤误删子集）
        .confirmationDialog(
            String(localized: "删除全部已归档会话？此操作不可恢复。"),
            isPresented: $showDeleteAllConfirm,
            titleVisibility: .visible
        ) {
            Button(String(localized: "删除全部（\(archivedConversations.count) 项）"), role: .destructive) {
                guard !deletingAll else { return }
                deletingAll = true
                deleteAllResult = nil
                let snapshot = archivedConversations
                Task {
                    let result = await store.deleteArchivedTasks(snapshot)
                    deletingAll = false
                    deleteAllResult = result.failed > 0
                        ? String(localized: "删除完成：成功 \(result.deleted)，失败 \(result.failed)，跳过 \(result.skipped)")
                        : (result.deleted > 0
                            ? String(localized: "已删除 \(result.deleted) 项")
                            : String(localized: "无可删除项"))
                    if result.deleted > 0 {
                        archivedConversations = await store.archivedConversations()
                    }
                }
            }
            Button(String(localized: "取消"), role: .cancel) {}
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .scrollIndicators(.hidden)
        .scrollDismissesKeyboard(.interactively)
        }
    }

    /// 来源过滤 chips（全部 / 我的 Mac；选中深色实底胶囊，Qoder 屏 1 口径）。
    /// HIDDEN(对齐修复) H7/L-4：「云端沙盒」档整档不渲染（朱批 无 cloud 会话数据源，
    /// 恒空档/置灰死档，审查报告 §六 L-4）· 恢复条件：cloud 会话源接入（还原
    /// visibleCases 过滤与 cloud 空态分支即可）。
            // APP-DIFF[D009] business: web home 恒单源无来源概念；iOS 同时支持 mac 与 cloud
            // 会话来源，保留「全部 / 我的 Mac」筛选 chips（cloud 档 H7 隐藏），Matrix test01 依赖
            private var sourceChips: some View {
        HStack(spacing: T.sp2) {
            ForEach(SourceFilter.visibleCases) { filter in
                let unavailable = filter == .cloud && !conversations.contains { $0.source == "cloud" }
                Button {
                    guard !unavailable else { return }
                    withAnimation(.easeOut(duration: 0.18)) {
                        sourceFilter = filter
                        UserDefaults.standard.set(filter.rawValue, forKey: Self.sourceFilterKey)
                    }
                } label: {
                    HStack(spacing: 4) {
                        if let icon = filter.icon {
                            Image(systemName: icon).font(.system(size: 10))
                        }
                        Text(filter.label).font(T.font(12, .medium))
                    }
                    .foregroundColor(
                        unavailable ? T.text3.opacity(0.5)
                        : (sourceFilter == filter ? T.onAccent : T.text2))
                    .padding(.horizontal, T.sp3)
                    .frame(minHeight: 44)
                    .background(sourceFilter == filter && !unavailable ? T.accent : T.bgInput)
                    .clipShape(Capsule())
                }
                .disabled(unavailable)
                .accessibilityIdentifier(filter.identifier)
                // 选中态暴露为 selected trait（视觉深色实底的可访问性等价物；
                // 屏幕阅读器可播报，XCUITest 以 isSelected 断言持久化选中态）
                .accessibilityAddTraits(sourceFilter == filter && !unavailable ? [.isSelected] : [])
                .accessibilityHint(unavailable ? String(localized: "云端沙盒执行端尚未接入会话") : "")
            }
            Spacer(minLength: 0)
        }
    }

    // MARK: 工作区切换器（P3-10：会话列表区域入口；切换中/失败态见状态矩阵）

    /// 连接态工作区清单（⑤修复 2026-10-06 真机报障「切换器只剩 mtt_mobile」）：
    /// 不再只读 workspace-list-response 采集的桌面「当前打开」工作区——该请求非枚举源
    /// （AGENTS §6 v1.5 实证，实测清单恒 1 项），AppSession.switcherWorkspaces 已并集
    /// bootstrap.tasks 派生的跨工作区全量清单（web「所有项目目录」同源），按 path
    /// 去重、active（当前）随 serverInfo 首位；可切换性门控（C-15 canBridge/中继能力）
    /// 维持原口径不变。
    private var workspaceEntries: [ServerWorkspaceInfo] {
        session.switcherWorkspaces
    }

    /// 「排序/筛选视图」菜单（web `ProjectSidebarListHeader.tsx:87-102` 四档逐字同名）：
    /// 2026-11-25 从工具栏移入搜索行（用户裁决：组织动作贴近搜索，不与创建混组）
    private var viewMenu: some View {
        Menu {
            Picker("筛选视图", selection: $viewMode) {
                ForEach(ListViewMode.allCases) { mode in
                    Label(mode.label, systemImage: mode.icon)
                        .tag(mode)
                }
            }
        } label: {
            Image(systemName: "line.3.horizontal.decrease")
                .font(.system(size: 15))
                .foregroundColor(T.text2)
                .frame(width: 44, height: 44)
                .background(T.bgInput)
                .clipShape(Circle())
        }
        .accessibilityIdentifier("04-view-menu")
        .accessibilityLabel(String(localized: "排序与筛选"))
    }

    /// 切换器胶囊：多工作区+中继 = 可点 Menu（上下 chevron）；单工作区/局域网 = 只读
    /// 胶囊（无 chevron，诚实不可切）；切换中 = 「切换中…」+ Spinner（重复确认被拦）
    @ViewBuilder
    private var switcherPill: some View {
        let current = session.connection.workspace
        let switchable = workspaceEntries.count > 1
            && session.connection.supportsWorkspaceSwitching
            && !isSwitching
        let labelText = workspacePillLabel(current)
        if isSwitching {
            switcherPillLabel(
                String(localized: "切换中…"), chevron: false, spinner: true)
                .accessibilityIdentifier("04-switcher-workspace-switching")
        } else if switchable {
            Menu {
                switcherMenuItems(currentPath: current?.path)
                Section {
                    Text("切换将重建会话/文件/任务面板")
                        .font(T.font(11))
                }
            } label: {
                switcherPillLabel(labelText, chevron: true, spinner: false)
            }
            .accessibilityIdentifier("04-switcher-workspace")
        } else {
            switcherPillLabel(labelText, chevron: false, spinner: false)
                .accessibilityIdentifier("04-switcher-workspace-readonly")
        }
    }

    private func workspacePillLabel(_ current: ServerWorkspaceInfo?) -> String {
        let serverNames = Set([
            session.savedServer?.displayName,
            session.connection.serverInfo?.name,
        ].compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty })

        if let rawLabel = current?.label?.trimmingCharacters(in: .whitespacesAndNewlines),
           !rawLabel.isEmpty,
           !serverNames.contains(rawLabel) {
            return rawLabel
        }
        if let rawPath = current?.path.trimmingCharacters(in: .whitespacesAndNewlines),
           !rawPath.isEmpty {
            let base = (rawPath as NSString).lastPathComponent
            if !base.isEmpty, base != "/", !serverNames.contains(base) {
                return base
            }
        }
        return String(localized: "工作区")
    }

    /// 胶囊样式（executionTargetMenu ChatView 同款：bgInput 底 + Capsule）
    private func switcherPillLabel(_ text: String, chevron: Bool, spinner: Bool) -> some View {
        HStack(spacing: 4) {
            Image(systemName: "arrow.triangle.branch")
                .font(.system(size: 11))
            Text(text)
                .font(T.font(12, .medium))
                .lineLimit(1)
            if spinner {
                ProgressView()
                    .scaleEffect(0.65)
                    .frame(width: 10, height: 10)
            } else if chevron {
                Image(systemName: "chevron.up.chevron.down")
                    .font(.system(size: 8, weight: .semibold))
            }
        }
        .foregroundColor(T.text2)
        .padding(.horizontal, T.sp2)
        .frame(height: 30)
        .background(T.bgInput)
        .clipShape(Capsule())
        .frame(minHeight: 44)
        .contentShape(Rectangle())
    }

    /// 菜单项：当前工作区 ✓ 禁选（modelMenu 选中态先例）；其余项点击弹确认
    private func switcherMenuItems(currentPath: String?) -> some View {
        ForEach(workspaceEntries, id: \.path) { entry in
            if entry.path == currentPath {
                Button {} label: {
                    Label(entry.label ?? entry.path, systemImage: "checkmark")
                }
                .disabled(true)
            } else {
                Button {
                    switchTarget = entry
                } label: {
                    Text(entry.label ?? entry.path)
                }
            }
        }
    }

    /// 确认后执行切换（AppSession.switchWorkspace：原态保持由其失败口径保证）
    private func confirmSwitch() {
        guard let target = switchTarget else { return }
        switchTarget = nil
        isSwitching = true
        UISelectionFeedbackGenerator().selectionChanged()
        Task {
            if let error = await session.switchWorkspace(to: target) {
                showSwitchHint(error)
            } else {
                showSwitchHint(String(localized: "已切换到 \(target.label ?? target.path)"))
            }
            isSwitching = false
        }
    }

    private func showSwitchHint(_ message: String) {
        switchHintClear?.cancel()
        switchHint = message
        switchHintClear = Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { switchHint = nil }
        }
    }

    // MARK: G-017 移入分组（B-3：全链走 store.moveConversationToGroup——拿真实
    // groupId、全量视图形状提交；失败必须提示，禁止静默）

    private func moveConversationToGroup(_ target: Conversation, groupName: String) async {
        let failure = await store.moveConversationToGroup(target.id, groupName: groupName)
        if failure == nil {
            ListProjectionCache.shared.recordTaskGroups(nil, for: ObjectIdentifier(store))
            taskGroups = nil
        }
        showGroupHint(
            failure ?? String(localized: "已移入「\(groupName)」"),
            isError: failure != nil)
    }

    private func showGroupHint(_ message: String, isError: Bool) {
        groupHintClear?.cancel()
        groupHint = message
        groupHintIsError = isError
        if isError {
            UINotificationFeedbackGenerator().notificationOccurred(.error)
        }
        groupHintClear = Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run {
                groupHint = nil
                groupHintIsError = false
            }
        }
    }

    /// 项目组头（📁 项目名 + 会话计数 + 折叠 chevron；整行可点）
    private func projectGroupHeader(_ group: (name: String, items: [Conversation])) -> some View {
        let collapsed = collapsedGroups.contains(group.name)
        return Button {
            withAnimation(.easeOut(duration: 0.2)) {
                if collapsed {
                    collapsedGroups.remove(group.name)
                } else {
                    collapsedGroups.insert(group.name)
                }
                ListProjectionCache.shared.collapsedGroups = collapsedGroups
            }
        } label: {
            let hasRunning = group.items.contains(where: \.isRunning)
            let hasUnread = group.items.contains(where: { $0.unreadCount > 0 })
            HStack(spacing: T.sp2) {
                Image(systemName: "folder.fill")
                    .font(.system(size: 12))
                    .foregroundColor(T.text3)
                Text(group.name)
                    .font(T.font(13, .semibold))
                    .foregroundColor(T.text)
                    .lineLimit(1)
                if hasRunning {
                    Circle().fill(T.seal).frame(width: 6, height: 6)
                } else if hasUnread {
                    Circle().fill(T.blue).frame(width: 6, height: 6)
                }
                Text("\(group.items.count)")
                    .font(T.mono(11))
                    .foregroundColor(T.text3)
                Spacer()
                Image(systemName: collapsed ? "chevron.right" : "chevron.down")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundColor(T.text3)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets(top: 4, leading: T.sp4, bottom: 0, trailing: T.sp4))
        .listRowSeparator(.hidden)
        .accessibilityIdentifier("04-group-\(group.name)")
    }

    /// G36 分组视图组头：色点 + 组名 + 7 档色变更 Menu（save {id,color}——
    /// 词表 gray/red/orange/yellow/green/blue/purple【实证·上游仓 contract.ts:4】；
    /// 写后置空 taskGroups 触发重拉）。置顶排序（组节点 move 到顶）上游 wire 的
    /// group-node 形状未取证——写面禁裸发纪律下不实现，待取证轮。
    private func groupedSectionHeader(
        title: String,
        color: String?,
        groupId: String?,
        isCollapsed: Bool = false,
        previousGroupKey: String? = nil
    ) -> some View {
        HStack(spacing: T.sp1) {
            Button {
                guard let groupId else { return }
                withAnimation(.easeOut(duration: 0.2)) {
                    if collapsedTaskGroupIds.contains(groupId) {
                        collapsedTaskGroupIds.remove(groupId)
                    } else {
                        collapsedTaskGroupIds.insert(groupId)
                    }
                    ListProjectionCache.shared.collapsedTaskGroupIds = collapsedTaskGroupIds
                }
            } label: {
                HStack(spacing: T.sp1) {
                    if let color, !color.isEmpty {
                        Circle()
                            .fill(Self.groupColorValue(color))
                            .frame(width: 8, height: 8)
                            .accessibilityIdentifier("04-group-color-dot")
                    }
                    Text(title)
                        .font(T.font(14, .medium))
                        .foregroundColor(T.text3)
                    if groupId != nil {
                        Image(systemName: isCollapsed ? "chevron.right" : "chevron.down")
                            .font(.system(size: 10, weight: .semibold))
                            .foregroundColor(T.text3)
                    }
                }
            }
            .buttonStyle(.plain)
            Spacer()
            if groupId != nil {
                Menu {
                    Button {
                        guard let groupId, !groupId.isEmpty else { return }
                        renameGroupText = title
                        renameGroupTarget = (groupId, title)
                    } label: {
                        Label(String(localized: "重命名分组"), systemImage: "pencil")
                    }
                    .accessibilityIdentifier("04-group-rename")
                    Button(role: .destructive) {
                        guard let groupId, !groupId.isEmpty else { return }
                        ungroupTarget = (groupId, title)
                    } label: {
                        Label(String(localized: "解散分组"), systemImage: "trash")
                    }
                    .accessibilityIdentifier("04-group-ungroup")
                    Divider()
                    ForEach(Self.groupPalette, id: \.self) { option in
                    Button {
                        guard let groupId, !groupId.isEmpty else { return }
                        Task {
                            let failure = await store.updateTaskGroupColor(
                                groupId: groupId, color: option)
                            if let failure {
                                groupHint = failure
                                groupHintIsError = true
                            } else {
                                groupHint = String(localized: "已更新组颜色")
                                groupHintIsError = false
                                ListProjectionCache.shared.recordTaskGroups(nil, for: ObjectIdentifier(store))
                                taskGroups = nil // 触发重拉（.task(id:) 守卫按 viewMode）
                            }
                        }
                    } label: {
                        HStack(spacing: 4) {
                            Circle().fill(Self.groupColorValue(option)).frame(width: 10, height: 10)
                            Text(option)
                        }
                    }
                    .accessibilityIdentifier("04-group-color-\(option)")
                }
                Divider()
                // G36 组置顶排序（move 组节点——无 anchor = 顶层 index 0，web
                // groupedMoveCommand 置顶同形）
                Button {
                    guard let groupId, !groupId.isEmpty else { return }
                    Task {
                        let failure = await store.pinTaskGroupToTop(groupId: groupId)
                        if let failure {
                            groupHint = failure
                            groupHintIsError = true
                        } else {
                            groupHint = String(localized: "已置顶")
                            groupHintIsError = false
                            ListProjectionCache.shared.recordTaskGroups(nil, for: ObjectIdentifier(store))
                            taskGroups = nil
                        }
                    }
                } label: {
                    Label(String(localized: "置顶到顶部"), systemImage: "arrow.up.to.line")
                }
                .accessibilityIdentifier("04-group-pin-top")
                // G36 组排序「上移一位」（anchor = order 数组中本组前一个组节点；
                // 首组无语义不渲染——store.moveTaskGroupUp）
                if let groupId, !groupId.isEmpty,
                   let previousKey = previousGroupKey {
                    Button {
                        Task {
                            let failure = await store.moveTaskGroupUp(
                                groupId: groupId, beforeGroupKey: previousKey)
                            if let failure {
                                groupHint = failure
                                groupHintIsError = true
                            } else {
                                groupHint = String(localized: "已上移")
                                groupHintIsError = false
                                ListProjectionCache.shared.recordTaskGroups(nil, for: ObjectIdentifier(store))
                                taskGroups = nil
                            }
                        }
                    } label: {
                        Label(String(localized: "上移一位"), systemImage: "arrow.up")
                    }
                    .accessibilityIdentifier("04-group-move-up")
                }
            } label: {
                Image(systemName: "ellipsis.circle")
                    .font(.system(size: 13))
                    .foregroundColor(T.text3)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .accessibilityIdentifier("04-group-color-menu")
            }
        }
        .frame(minHeight: 44)
    }

    /// G36 色词表（web TASK_GROUP_COLORS 逐字；渲染映射移动端简化为系统色近似）
    static let groupPalette = ["gray", "red", "orange", "yellow", "green", "blue", "purple"]

    static func groupColorValue(_ raw: String) -> Color {
        switch raw {
        case "red": return T.red
        case "orange": return T.orange
        case "yellow": return .yellow
        case "green": return T.green
        case "blue": return T.blue
        case "purple": return .purple
        default: return T.text3
        }
    }

    private func sectionHeader(_ title: String) -> some View {
        // List sticky 章节头：不透明底（同列表背景色）——透明头滚动时与行内容
        // 叠加互透（用户反馈「只有文字在那和其他 ui 叠加相互影响都看不到」）。
        // full-bleed：清 listRowInsets 由内容自带边距（否则两侧默认 inset 各留
        // 一条透底缝）+ listRowBackground 盖满整行（List 给 header 行分配的
        // 高度余量若露底，滚动内容会从横缝里穿出——「中间这么大的一条缝」）
        Text(title)
            .font(T.font(14, .medium))
            .foregroundColor(T.text3)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, T.sp4)
            .padding(.vertical, 6)
            .background(T.bg)
            .listRowInsets(EdgeInsets())
            .listRowBackground(T.bg)
    }

    private func row(_ conversation: Conversation) -> some View {
        Button {
            router.openChat(conversationID: conversation.id)
        } label: {
            // U-06：取消行内微型「提问」徽标独立点击拦截，整行任意点按直达会话；暂停倒计时统一在详情页提问卡头部读秒条完成
            ConversationRowView(conversation: conversation)
        }
        .buttonStyle(PressableButtonStyle())
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets(top: 4, leading: T.sp4, bottom: 4, trailing: T.sp4))
        .listRowSeparator(.hidden)
        .accessibilityIdentifier("04-row-\(conversation.id)")
        // APP-DIFF[D006] platform: web 靠 hover 显现行内文件/归档按钮；触屏无 hover，
        // 改为长按 contextMenu 菜单（行内双按钮会挤压标题宽度）
        .contextMenu {
            Button {
                renameText = conversation.title
                renameTarget = conversation
            } label: {
                Label("重命名", systemImage: "pencil")
            }
            .accessibilityIdentifier("04-ctx-rename-\(conversation.id)")
            Button {
                Task { await store.markUnread(conversationID: conversation.id) }
            } label: {
                Label("标记为未读", systemImage: "envelope.badge")
            }
            .accessibilityIdentifier("04-ctx-unread-\(conversation.id)")
            Button {
                UIPasteboard.general.string = conversation.id
            } label: {
                Label("复制会话 ID", systemImage: "doc.on.doc")
            }
            // G-018：派生会话（forkAssistant session 类放行分支；成功后打开新会话）
            Button {
                Task {
                    forking = true
                    if let newID = await store.forkConversation(conversation.id, explicitTarget: nil) {
                        showNewSheet = false
                        router.openChat(conversationID: newID)
                    }
                    forking = false
                }
            } label: {
                Label("派生会话", systemImage: "arrow.triangle.branch")
            }
            .accessibilityIdentifier("04-ctx-fork-\(conversation.id)")
            // G-017：移入分组（moveConversationToGroup → task-groups read/save/move）
            Button {
                groupTarget = conversation
                newGroupName = ""
            } label: {
                Label("移入分组…", systemImage: "folder.badge.plus")
            }
            .accessibilityIdentifier("04-ctx-group-\(conversation.id)")
            // 失败任务「清理」（桌面失败任务同款：zcode-task.deleteTask 删除任务）
            if conversation.isFailed {
                Button(role: .destructive) {
                    cleanupTarget = conversation
                } label: {
                    Label("清理", systemImage: "trash")
                }
                .accessibilityIdentifier("04-ctx-cleanup-\(conversation.id)")
            }
            Button(role: .destructive) {
                archiveAction(conversation, archived: true)
            } label: {
                Label("归档", systemImage: "archivebox")
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            // 失败任务滑块「清理」（桌面失败任务同款）
            if conversation.isFailed {
                Button {
                    cleanupTarget = conversation
                } label: {
                    Label("清理", systemImage: "trash")
                }
                .tint(T.red)
                .accessibilityIdentifier("04-rowact-cleanup-\(conversation.id)")
            }
            Button {
                archiveAction(conversation, archived: true)
            } label: {
                Label("归档", systemImage: "archivebox")
            }
            .tint(T.borderStrong)
            .accessibilityIdentifier("04-rowact-archive-\(conversation.id)")
            Button {
                Task { await store.setPinned(!conversation.isPinned, conversationID: conversation.id) }
            } label: {
                Label(conversation.isPinned ? String(localized: "取消置顶") : String(localized: "置顶"),
                      systemImage: conversation.isPinned ? "pin.slash" : "pin")
            }
            .tint(T.orange)
            .accessibilityIdentifier("04-rowact-pin-\(conversation.id)")
        }
    }

    /// 归档/取消归档动作（写失败如实提示——store.lastArchiveFailureText 原文上屏，
    /// groupHint 通道复用；失败不動本地行——store 回滚 + conversationsReplaced 自动回位）
    private func archiveAction(_ conversation: Conversation, archived: Bool) {
        Task {
            await store.setArchived(archived, conversationID: conversation.id)
            let failure = await store.lastArchiveFailureText()
            if !failure.isEmpty {
                // 写失败：归档区本地行放回（store 已回滚 override，主列表行由
                // conversationsReplaced 回位），失败原文提示
                showGroupHint(
                    String(localized: "归档指令失败 · \(failure)"), isError: true)
                if !archived, showArchived,
                   !archivedConversations.contains(where: { $0.id == conversation.id }) {
                    archivedConversations.append(conversation)
                }
                return
            }
            if archived {
                conversations.removeAll { $0.id == conversation.id }
                archivedUndoClear?.cancel()
                withAnimation(.easeOut(duration: 0.18)) {
                    archivedUndoTarget = conversation
                }
                archivedUndoClear = Task { @MainActor in
                    try? await Task.sleep(nanoseconds: 4_000_000_000)
                    guard !Task.isCancelled else { return }
                    withAnimation(.easeIn(duration: 0.18)) {
                        if archivedUndoTarget?.id == conversation.id {
                            archivedUndoTarget = nil
                        }
                    }
                }
            }
        }
    }

    /// U-12 已归档行：单击只读打开会话查阅历史；右侧独立「恢复」按钮 + 左滑取消归档（防误恢复）
    private func archivedRow(_ conversation: Conversation) -> some View {
        HStack(spacing: T.sp2) {
            Button {
                router.openChat(conversationID: conversation.id)
            } label: {
                HStack(spacing: T.sp2) {
                    Image(systemName: "archivebox")
                        .font(.system(size: 14))
                        .foregroundColor(T.text3)
                        .frame(width: 24)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(conversation.displayTitle)
                            .font(T.font(14, .semibold))
                            .foregroundColor(T.text2)
                            .lineLimit(1)
                        Text("点击查看历史记录")
                            .font(T.font(11))
                            .foregroundColor(T.text3)
                    }
                    Spacer(minLength: 4)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            Button {
                archiveAction(conversation, archived: false)
                archivedConversations.removeAll { $0.id == conversation.id }
            } label: {
                Text("恢复")
                    .font(T.font(12, .semibold))
                    .foregroundColor(T.accentText)
                    .padding(.horizontal, 10)
                    .frame(minWidth: 44, minHeight: 36)
                    .background(T.bgInput)
                    .clipShape(RoundedRectangle(cornerRadius: T.rS))
                    .overlay(RoundedRectangle(cornerRadius: T.rS).stroke(T.border, lineWidth: 1))
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("04-archact-restore-\(conversation.id)")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .frame(minHeight: 48)
        .background(T.bgCard.opacity(0.6))
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.border, lineWidth: 1))
        .accessibilityElement(children: .contain)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets(top: 4, leading: T.sp4, bottom: 4, trailing: T.sp4))
        .listRowSeparator(.hidden)
        .accessibilityIdentifier("04-archivedrow-\(conversation.id)")
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button {
                archiveAction(conversation, archived: false)
                archivedConversations.removeAll { $0.id == conversation.id }
            } label: {
                Label("取消归档", systemImage: "tray.and.arrow.up")
            }
            .tint(T.accent)
            .accessibilityIdentifier("04-archact-unarchive-\(conversation.id)")
        }
    }

    /// G-018：搜索防抖 350ms → 连接态拉服务端全文命中；空查询清空
    private func scheduleSearch(_ value: String) {
        searchDebounce?.cancel()
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            remoteHits = []
            return
        }
        searchDebounce = Task {
            try? await Task.sleep(nanoseconds: 350_000_000)
            guard !Task.isCancelled else { return }
            let hits = await store.searchSessions(trimmed)
            if !Task.isCancelled {
                remoteHits = hits
            }
        }
    }

    /// 列表同步失败文本（有界 deadline 超时或 store 读面失败；nil = 正常）
    @State private var syncFailure: String?

    private func reload(showSpinner: Bool = false, storeID: ObjectIdentifier? = nil) async {
        // 有界 deadline（2026-11-28 根修「后台回来卡正在同步会话」）：`conversations()`
        // 是一条**逐 workspace 串行、每环默认 30s 超时**的链（跨区订阅 26×30s ≈ 13
        // 分钟），而 `isLoading` 唯一摘除点就在它返回之后 → spinner 可长期驻留。
        // 这里给整条链 10s 上限：超时立刻摘 spinner 并出「同步失败 · 重试」行，
        // 底层慢链路继续跑（它的结果由 store 投影驱动，下次 reload 自然吃到）。
        let deadline: UInt64 = 10_000_000_000
        let work = Task { await store.conversations() }
        let timeout = Task {
            try? await Task.sleep(nanoseconds: deadline)
            return false
        }
        let finished = await withTaskGroup(of: Bool.self) { group in
            group.addTask { _ = await work.value; return true }
            group.addTask { await timeout.value }
            let first = await group.next() ?? false
            group.cancelAll()
            return first
        }
        if finished {
            conversations = await work.value
            syncFailure = store.conversationsLoadFailure()
        } else {
            work.cancel()
            // 已有列表帧就保留（不把好数据换成错误页）；没有才显示失败行
            if conversations.isEmpty {
                syncFailure = String(localized: "同步超时 · 下拉重试")
            } else {
                syncFailure = nil
            }
        }
        // 落进程内投影（tab 切换/返回重建时直出，不再走 spinner）
        ListProjectionCache.shared.record(conversations, for: storeID ?? ObjectIdentifier(store))
        isLoading = false
    }

    /// 返场/切 tab 的**静默**刷新（用户 2026-11-29「就算我切换 tab 也应该在后台更新」）。
    ///
    /// 与 [reload] 的唯一区别：**不碰 `isLoading`**——已有数据时恒为 false，
    /// 于是返场只是后台把投影对齐，UI 上不出现「正在同步会话」。
    private func refreshInBackground(storeID: ObjectIdentifier? = nil) async {
        // 给 store 投影一个对齐机会（内部全部有 TTL 节流，命中即纯内存读）
        let list = await store.conversations()
        let failure = store.conversationsLoadFailure()
        if !list.isEmpty || failure == nil {
            conversations = list
            ListProjectionCache.shared.record(list, for: storeID ?? ObjectIdentifier(store))
        }
        if let failure, conversations.isEmpty {
            syncFailure = failure
        } else if !conversations.isEmpty || failure == nil {
            syncFailure = nil
        }
    }

    static func groupName(of date: Date) -> String {
        if Calendar.current.isDateInToday(date) { return String(localized: "今天") }
        if Calendar.current.isDateInYesterday(date) { return String(localized: "昨天") }
        return String(localized: "更早")
    }
}

/// 会话列表投影的**进程内缓存**（跨页面重建存活）。
///
/// 为什么需要：用户 2026-11-29「左右切换 tab 不应该重新加载会话（返回也是，不要出现
/// 重新加载会话），就算我切换 tab 也应该在后台更新」——
/// SwiftUI 的 tab 切换 / 详情返回会**重建** `ConversationListView`，`@State` 全部复位
/// （`conversations = []`、`isLoading = true`），于是即使 store 里投影完好，UI 也必然
/// 先闪一屏「正在同步会话」。`@State` 无法跨重建存活，只能用进程内单例兜住。
///
/// 纪律：**只做展示层加速，不是数据源**——`reload()` 仍以 store 投影为准并覆盖本缓存；
/// 缓存为空（首次冷启/登出后清空）时一切行为与旧版一致。
@MainActor
final class ListProjectionCache {
    static let shared = ListProjectionCache()
    private(set) var storeID: ObjectIdentifier?
    private(set) var conversations: [Conversation] = []
    /// 是否成功读过一次（决定返场是「静默刷新」还是「首屏加载」）
    private(set) var hasLoadedOnce = false
    private(set) var lastSyncedAt: Date?
    private(set) var taskGroups: RelayTaskGroupStructure?
    var collapsedGroups: Set<String> = []
    var collapsedTaskGroupIds: Set<String> = []

    private init() {}

    var isEmpty: Bool { conversations.isEmpty && !hasLoadedOnce }

    func matches(storeID: ObjectIdentifier) -> Bool {
        hasLoadedOnce && self.storeID == storeID
    }

    func isStale(maxAge: TimeInterval = 45) -> Bool {
        guard let lastSyncedAt else { return true }
        return Date().timeIntervalSince(lastSyncedAt) >= maxAge
    }

    func record(_ list: [Conversation], for storeID: ObjectIdentifier) {
        if self.storeID != storeID {
            taskGroups = nil
        }
        self.storeID = storeID
        conversations = list
        hasLoadedOnce = true
        lastSyncedAt = Date()
    }

    func recordTaskGroups(_ groups: RelayTaskGroupStructure?, for storeID: ObjectIdentifier) {
        guard self.storeID == nil || self.storeID == storeID else { return }
        self.storeID = storeID
        taskGroups = groups
    }

    /// 断连/换工作区时清空（旧工作区的列表不得跨区残留）
    func clear() {
        storeID = nil
        conversations = []
        hasLoadedOnce = false
        lastSyncedAt = nil
        taskGroups = nil
        collapsedGroups = []
        collapsedTaskGroupIds = []
    }
}

/// 会话行 —— 严格对齐 web home 行（线上实测：图钉 + 标题 14px 单行 + 时间 12px α.6 + 工作流迷你轨道）。
/// 已按用户裁决（2026-11-08）移除首字头像、状态 pill、预览摘要、agents working；
/// 行级状态改由「标题/时间」承载无障碍锚点（04-row-pending-* / 04-row-running-*），
/// 视觉上不再出现胶囊——web 侧运行态由轨道点表达（D007）。
// APP-DIFF[D007] business: 任务行信息密度按用户裁决「严格对齐 web」——仅图钉 + 14px 单行
// 标题 + 12px 时间 + 工作流迷你轨道；首字头像/状态胶囊/预览摘要/agents working 已移除，
// 运行/待确认态改由无障碍锚点承载（test25 行级状态断言）
struct ConversationRowView: View {
    let conversation: Conversation
    /// G33 徽标点按回调（nil = 不可暂停——徽标退化为纯指示）
    var onSnoozeCountdown: (() -> Void)? = nil

    var body: some View {
        HStack(alignment: .top, spacing: T.sp2) {
            if conversation.isPinned {
                Image(systemName: "pin")
                    .font(.system(size: 10))
                    .foregroundColor(T.text3)
                    .frame(width: 16, height: 16)
                    .padding(.top, 2)
            }
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: T.sp2) {
                    // 行前置指示槽（web deriveTaskLeadingIndicator：error 红点 > unread 蓝点 > running 转圈，三态互斥）
                    if conversation.isFailed {
                        Circle()
                            .fill(T.red)
                            .frame(width: 8, height: 8)
                            .frame(width: 16, height: 16)
                    } else if conversation.unreadCount > 0 {
                        Circle()
                            .fill(T.blue)
                            .frame(width: 8, height: 8)
                            .frame(width: 16, height: 16)
                    } else if conversation.isRunning {
                        ProgressView()
                            .scaleEffect(0.7)
                            .frame(width: 16, height: 16)
                    } else {
                        // 无状态也占 16pt 对齐槽（web 恒占位：上游仓 v4.2.0
                        // packages/ui/src/TaskListItem.tsx:652-671「无状态只保留对齐槽」；
                        // Android SessionRowLeadingIndicator 同构）。此前 iOS 只在有状态时
                        // 才画槽——无状态行标题贴左，起状态（转圈/未读）后右跳 18pt，
                        // 同一分区内标题左缘参差（2026-12-20 走查 I-D）。
                        Color.clear
                            .frame(width: 16, height: 16)
                    }
                    titleText
                    // G33 行内待批徽标（web TaskInteractionBadge 移动端同构；D007 行
                    // 密度裁决不覆盖它——web 行本身就有该徽标，属对齐而非新增）
                    if let kind = conversation.pendingInteractionKind,
                       conversation.pendingApprovalCount > 0 {
                        PendingInteractionBadge(
                            kind: kind,
                            toolName: conversation.pendingInteractionToolName,
                            deadline: conversation.pendingInteractionDeadline,
                            visibleAt: conversation.pendingInteractionVisibleAt,
                            // F5：仅 userInput 提问倒计时支持 snooze，permission 不可暂停
                            canSnooze: kind == "userInput" && onSnoozeCountdown != nil,
                            action: kind == "userInput" ? onSnoozeCountdown : nil)
                    }
                    // G40 行元数据身份（web TaskListItem.tsx:759-779 同位——时间前、
                    // 与元信息同列；cron Clock / off-peak Moon 两态互斥）
                    if conversation.isCronTask || conversation.isOffPeakTask {
                        Image(systemName: conversation.isCronTask ? "clock" : "moon")
                            .font(.system(size: 10))
                            .foregroundColor(T.text3)
                    }
                    // G40 残面：worktree `<仓> · <桶>` 标签 + 远端设备名（仅显
                    // serverDisplayName，UUID 片段禁上屏——web taskSourceAttribution 同规）
                    if let worktree = conversation.worktreeLabel {
                        Text(worktree)
                            .font(T.mono(10))
                            .foregroundColor(T.text3)
                            .lineLimit(1)
                    }
                    if let device = conversation.serverDisplayName?.trimmingCharacters(in: .whitespacesAndNewlines),
                       !device.isEmpty {
                        Text(device)
                            .font(T.font(10))
                            .foregroundColor(T.text3)
                            .lineLimit(1)
                    }
                    Spacer(minLength: 0)
                    timeText
                }
                // G-007：workflowActivity 迷你轨道（随 sessions-index 帧实时更新；
                // 无 run 时 nil → 不渲染任何占位）。只画运行中 run（live-only 口径）
                if let activity = conversation.workflowActivity, !activity.liveRuns.isEmpty {
                    SessionWorkflowTrackView(activity: activity)
                        .padding(.top, 1)
                }
            }
        }
        .padding(.vertical, 6)
        .padding(.leading, 10)
        .padding(.trailing, 4)
        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
        .contentShape(Rectangle())
    }

    /// 标题：web 为 14px 单行省略。挂「等待确认」无障碍锚点（胶囊已移除，锚点保留
    /// 以维持 MatrixAcceptance test25 的行级状态断言）。
    @ViewBuilder
    private var titleText: some View {
        let label = Text(conversation.displayTitle)
            .font(T.font(14, .medium))
            .foregroundColor(T.text)
            .lineLimit(1)
        if conversation.pendingApprovalCount > 0 {
            label.accessibilityIdentifier("04-row-pending-\(conversation.id)")
        } else {
            label
        }
    }

    /// 时间：web 为 12px、foreground α0.6。挂「运行中」无障碍锚点（同上理由）。
    @ViewBuilder
    private var timeText: some View {
        let label = Text(timeTextValue)
            .font(T.font(12))
            .foregroundColor(T.text2)
        if conversation.isRunning {
            label.accessibilityIdentifier("04-row-running-\(conversation.id)")
        } else {
            label
        }
    }

    private var timeTextValue: String {
        if conversation.updatedAt.timeIntervalSinceNow < -15 * 365 * 86_400 { return "" }
        let formatter = RelativeDateTimeFormatter()
        formatter.unitsStyle = .abbreviated
        formatter.locale = Locale.current   // 跟随 App 生效语言——写死 zh_CN 英文态出「2小时前」
        let delta = conversation.updatedAt.timeIntervalSinceNow
        if abs(delta) < 60 { return String(localized: "刚刚") }
        if Calendar.current.isDateInToday(conversation.updatedAt) {
            return conversation.updatedAt.formatted(date: .omitted, time: .shortened)
        }
        return formatter.localizedString(fromTimeInterval: delta)
    }
}

// MARK: - G-007 会话行工作流迷你轨道（桌面侧栏 workflowRunLine 同构）
// 形态：Workflow 图标 + 站点灯 ●●●○○（STATUS_DOT 四态词汇）+ 当前阶段名 +
// 「N agents working」+ 并行双线段 + 「+N」溢出。截断口径：每会话最多画 2 条 run 行
// （桌面 WORKFLOW_RUN_LINE_MAX_LINES）；站点 ≤6 全画，更多以运行站为中心保留 ±2
// 共 5 站 +「+n」尾（桌面 foldWorkflowRunRail 固定窗口）。双线段简化口径：
// 站 i 的 alongside 含 i-1 即视为与前一站并行（桌面按折带连通分量算轨道号，移动端
// 迷你轨道只画一层并行关系）。run 级过滤：只画运行中（live-only，桌面 ts:128-133
// 为 live||未确认，移动端无确认 UI——用户裁决 2026-10-08「只展示运行中的」）。

/// 迷你轨道站点（折叠窗口计算后的渲染模型）
struct WorkflowRailStation: Equatable {
    var name: String
    var status: WorkflowStepStatus
    /// 控制流是否到过这一站（running/done/failed 都算；桌面 isWorkflowRunStationReached）
    var reached: Bool
    /// 本站与前一站并行（双线段）
    var twin: Bool
}

/// 站点折叠（≤6 全画；更多以运行站为中心保留 ±2 共 5 站，其余合成「+n」尾）
func foldWorkflowRail(_ phases: [SessionWorkflowPhase]) -> ([WorkflowRailStation], Int) {
    guard !phases.isEmpty else { return ([], 0) }
    let all: [WorkflowRailStation] = phases.enumerated().map { index, phase in
        WorkflowRailStation(
            name: phase.name,
            status: phase.status,
            reached: phase.status != .pending,
            twin: index > 0 && phase.alongside.contains(index - 1))
    }
    let maxStations = 6
    guard all.count > maxStations else { return (all, 0) }
    var anchor = all.firstIndex { $0.status == .running } ?? -1
    if anchor < 0 {
        for index in stride(from: all.count - 1, through: 0, by: -1) where all[index].reached {
            anchor = index
            break
        }
    }
    if anchor < 0 { anchor = 0 }
    let lower = max(0, anchor - 2)
    let upper = min(all.count - 1, anchor + 2)
    let window = Array(all[lower...upper])
    return (window, all.count - window.count)
}

/// 单条 run 迷你轨道行
struct WorkflowRunRailRow: View {
    let run: SessionWorkflowRunSummary

    var body: some View {
        let (stations, hidden) = foldWorkflowRail(run.phases)
        return HStack(spacing: 5) {
            Image(systemName: "flowchart.fill")
                .font(.system(size: 10))
                .foregroundColor(T.seal)
            // 站点灯（●●●○○：running 蓝 / done 绿 / failed 红 / pending 灰空心；并行双线段）
            HStack(spacing: 0) {
                ForEach(Array(stations.enumerated()), id: \.offset) { index, station in
                    if index > 0 {
                        RailConnector(twin: station.twin)
                    }
                    stationDot(station)
                }
                if hidden > 0 {
                    Text("+\(hidden)")
                        .font(T.mono(10, .semibold))
                        .foregroundColor(T.text3)
                        .padding(.leading, 3)
                }
            }
            // 当前阶段名（run 名缺席时桌面画隐含站「Workflow」，此处以 run 状态胶囊词替代，
            // 阶段名优先）
            Text(run.currentPhase ?? run.name ?? String(localized: "工作流"))
                .font(T.font(11))
                .foregroundColor(T.text3)
                .lineLimit(1)
            if run.agentsWorking > 0 {
                Text(run.agentsWorking == 1
                    ? String(localized: "1 agent working")
                    : String(localized: "\(run.agentsWorking) agents working"))
                    .font(T.mono(10, .medium))
                    .foregroundColor(T.blue)
                    .lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .frame(minHeight: 16)
    }

    /// 站点灯圆点（STATUS_DOT 四态）
    @ViewBuilder
    private func stationDot(_ station: WorkflowRailStation) -> some View {
        switch station.status {
        case .running:
            Circle().fill(T.blue).frame(width: 7, height: 7)
        case .done:
            Circle().fill(T.accent).frame(width: 7, height: 7)
        case .failed:
            Circle().fill(T.red).frame(width: 7, height: 7)
        case .pending:
            Circle().strokeBorder(T.borderStrong, lineWidth: 1.2).frame(width: 7, height: 7)
        }
    }

    /// 站间连线（并行站画双细线段）
    struct RailConnector: View {
        let twin: Bool
        var body: some View {
            if twin {
                VStack(spacing: 1.5) {
                    Rectangle().fill(T.borderStrong).frame(height: 1)
                    Rectangle().fill(T.borderStrong).frame(height: 1)
                }
                .frame(width: 7)
            } else {
                Rectangle().fill(T.border).frame(width: 7, height: 1.2)
            }
        }
    }

    nonisolated static func fold(_ phases: [SessionWorkflowPhase]) -> ([WorkflowRailStation], Int) {
        foldWorkflowRail(phases)
    }
}

/// G-007 会话行迷你轨道容器（最多 2 条 run 行 + 溢出计数；随 sessions-index 帧实时更新）
struct SessionWorkflowTrackView: View {
    let activity: WorkflowActivitySummary

    /// 可见 run = 运行中（live-only 口径，WorkflowActivitySummary.liveRuns——桌面
    /// workflowRunLine.ts:128-133 为 live||未确认，移动端无确认 UI 取 live-only）
    private var visibleRuns: [SessionWorkflowRunSummary] { Array(activity.liveRuns.prefix(2)) }
    private var overflowCount: Int { max(0, activity.liveRuns.count - visibleRuns.count) }

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            ForEach(visibleRuns) { run in
                WorkflowRunRailRow(run: run)
            }
            if overflowCount > 0 {
                Text(String(format: String(localized: "+%lld 条工作流"), overflowCount))
                    .font(T.mono(10))
                    .foregroundColor(T.text3)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("04-workflow-track")
    }
}

// MARK: - G33 行内待批徽标（web TaskInteractionBadge.tsx 移动端同构，2026-11-25）
//
// kind 判定【实证·上游仓 TaskInteractionBadge.tsx:21-31】：userInput 且带
// autoResolution（或 toolName=AskUserQuestion）→ 倒计时徽标可暂停；permission →
// 静态「待批」徽标不可暂停。进度 = (deadlineAt-now)/(deadlineAt-visibleAt)（:44-58），
// snoozed/静默期（now<visibleAt）不画环。点按 = snoozeInteractionAutoResolution。

struct PendingInteractionBadge: View {
    let kind: String
    let toolName: String?
    /// 倒计时三源（nil = 无倒计时：permission/snoozed 态不传）
    let deadline: Date?
    let visibleAt: Date?
    let canSnooze: Bool
    let action: (() -> Void)?

    /// 进度 0…1（web TaskInteractionBadge.tsx:44-58 同式；静默期/snoozed = nil 不画环）
    private func progress(at now: Date) -> Double? {
        guard let deadline, let visibleAt else { return nil }
        guard now >= visibleAt else { return nil }
        let span = deadline.timeIntervalSince(visibleAt)
        guard span > 0 else { return nil }
        return min(1, max(0, deadline.timeIntervalSince(now) / span))
    }

    private var label: String {
        switch kind {
        case "permission": return String(localized: "待批")
        case "userInput": return String(localized: "提问")
        default: return kind
        }
    }

    var body: some View {
        // U-06：行内微型徽标不再作为嵌套 Button 拦截行点击（仅纯视觉与进度环指示，allowsHitTesting=false）
        HStack(spacing: 3) {
            if deadline != nil, visibleAt != nil {
                // 每秒重算（行本体不随秒重渲——进度环自持时钟）
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    if let progress = progress(at: context.date) {
                        CountdownRing(progress: progress, size: 11)
                    }
                }
                .frame(width: 11, height: 11)
            }
            Text(label)
                .font(T.font(10, .semibold))
        }
        .foregroundColor(kind == "permission" ? T.orange : T.seal)
        .padding(.horizontal, 6)
        .padding(.vertical, 2)
        .background((kind == "permission" ? T.orange : T.seal).opacity(0.12))
        .clipShape(Capsule())
        .allowsHitTesting(false)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(label)
        .accessibilityIdentifier("04-badge-pending-\(kind)")
    }
}

/// 倒计时进度环（11pt 小环；纯几何由 progress 驱动，TimelineView 外层负责每秒重算）
struct CountdownRing: View {
    let progress: Double
    let size: CGFloat

    var body: some View {
        ZStack {
            Circle()
                .stroke(T.border, lineWidth: 1.5)
            Circle()
                .trim(from: 0, to: progress)
                .stroke(T.seal, style: StrokeStyle(lineWidth: 1.5, lineCap: .round))
                .rotationEffect(.degrees(-90))
        }
        .frame(width: size, height: size)
    }
}
