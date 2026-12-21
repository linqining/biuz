import SwiftUI

/// 根视图：三 Tab（会话/待批/设置）+ 自定义 Tab 栏（徽章 + 毛玻璃 + 安全区）
/// + Push 时隐藏 Tab 栏。
/// 2026-11-25 重设计裁决 R2：任务看板与全局文件 tab 撤除——「更改」「文件」收进会话页，
/// 「待批」独立成 tab（跨会话审批收件箱，design/design-spec.md §3.1）。
struct RootView: View {
    @Environment(AppRouter.self) private var router
    @Environment(TabBadges.self) private var badges
    @Environment(AppSession.self) private var session
    @Environment(\.conversationStore) private var conversationStore
    @Environment(\.scenePhase) private var scenePhase
    // 连接引导根页（L1 资产复用——自带导航栈 + 扫码 cover + 帮助 push）
    @State private var connectPath: [ConnectFlowView.ConnectRoute] = []
    @State private var showScanner = false
    @State private var scannerUpdateToken = false
    /// 未配对根页的设置入口（用户反馈「这一屏没有退出按钮」：设置 sheet 从根页可达）
    @State private var showConnectSettings = false
    @State private var connectSettingsPath: [SettingsRoute] = []
    /// 连不上时越过闸门查看离线缓存（2026-11-25 用户裁决「连不上什么功能都没意义」——
    /// 默认整屏闸门，只留一个明确的「查看离线缓存」出口，连上后自动收起）
    @State private var allowOfflineBrowsing = false
    /// P-04：当前内存中是否确有非空会话缓存可看（无缓存时隐藏「查看离线缓存」，避免点进空白页）
    @State private var hasOfflineCache = false
    /// P-12：前台唤醒 / 新增待批顶部胶囊横幅状态
    @State private var wakeBannerCount: Int?
    @State private var lastObservedPendingCount: Int?
    @State private var pendingSessionIDs: Set<String> = []
    @State private var didEnterBackground = false
    @State private var wakeBannerDismissTask: Task<Void, Never>?
    /// 底栏（横幅 + tab 栏）safeAreaInset 内容的实测高度；0 = 底栏未渲染
    @State private var bottomBarInsetHeight: CGFloat = 0

    var body: some View {
        ZStack(alignment: .bottom) {
            if showsConnectRoot {
                connectRoot
            } else if needsConnectionGate {
                // 连不上时不给「三 tab 空列表」这种没意义的界面：整屏重连/加载页
                ReconnectLoadingPage(
                    session: session,
                    hasOfflineCache: hasOfflineCache,
                    onBrowseOffline: { allowOfflineBrowsing = true })
            } else {
                // Tab 切换无动画直达、保留各栈滚动位置；PendingApprovalsView 已迁至 ScrollView，
                // 不再触发 List/UICollectionView 隐层吃点问题，三 Tab 一并常驻零重载闪烁。
                ZStack {
                    chatTab
                        .opacity(router.selectedTab == .chat ? 1 : 0)
                        .allowsHitTesting(router.selectedTab == .chat)
                        .accessibilityHidden(router.selectedTab != .chat)
                    approvalsTab
                        .opacity(router.selectedTab == .approvals ? 1 : 0)
                        .allowsHitTesting(router.selectedTab == .approvals)
                        .accessibilityHidden(router.selectedTab != .approvals)
                    settingsTab
                        .opacity(router.selectedTab == .settings ? 1 : 0)
                        .allowsHitTesting(router.selectedTab == .settings)
                        .accessibilityHidden(router.selectedTab != .settings)
                }
            }

            // 008-版本提示：桌面版本与配对链接声明不一致 → 阻断式（web 同口径，只能重新加载）
            if let desktopVersion = session.versionMismatch {
                VersionNoticeOverlay(desktopVersion: desktopVersion) {
                    session.confirmVersionReload()
                    Task { await session.reconnect() }
                }
            }
        }
        .overlay(alignment: .top) {
            if let count = wakeBannerCount,
               count > 0,
               !showsConnectRoot,
               !needsConnectionGate,
               router.selectedTab != .approvals {
                PendingApprovalWakeBanner(
                    count: count,
                    onOpenApprovals: {
                        dismissWakeBanner()
                        router.selectedTab = .approvals
                    },
                    onDismiss: {
                        dismissWakeBanner()
                    }
                )
                .padding(.horizontal, T.sp4)
                .padding(.top, T.sp2)
                .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        // 底栏（连接横幅 + tab 栏）改 safeAreaInset 承载（2026-11-25 三 tab 重构）：
        // 原为 ZStack 底部**覆盖层**——列表末行可以一直停在 tab 栏底下，行的可访问性
        // 帧落在 tab 栏区域内（实测帧 y=777–830 vs tab 栏 779+，行中心正压「待批」键），
        // tap 全被 tab 栏吞掉（test20 门禁红：点行无反应）。safeAreaInset 让所有 tab
        // 内容自动避让底栏，末行永远可点可读；push 详情态不渲染底栏（既有的
        // 2026-10-07「横幅压 composer」修复语义保持——不占位即全高）。
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if !router.isPushing && !showsConnectRoot && !needsConnectionGate {
                VStack(spacing: 0) {
                    // 连接状态横幅（13-③ 离线/OAuth 失败：弱底 + 描边 + 图标 + 动作文）。
                    // push 详情态由 ChatView safeAreaInset 插入式承载（model 单源
                    // ConnectionBanner.model(for:)），此处不重复渲染
                    if let banner = connectionBanner {
                        ConnectionBanner(model: banner)
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                    ZCodeTabBar()
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
                // 底栏实际占位高度实测（不含被背景延伸盖住的安全区）：供 Tab 根页
                // ScrollView 对账补差（TabRootBottomAvoidance——设置/待批两页作为
                // NavigationStack 根视图收不到本 inset，2026-12-19 走查实测）
                .background {
                    GeometryReader { geometry in
                        Color.clear
                            .onChange(of: geometry.size.height, initial: true) { _, height in
                                bottomBarInsetHeight = height
                            }
                    }
                }
            }
        }
        .environment(\.bottomBarInsetHeight, bottomBarInsetHeight)
        .animation(.easeOut(duration: 0.22), value: router.isPushing)
        .animation(.easeOut(duration: 0.2), value: wakeBannerCount)
        .onChange(of: router.selectedTab) { _, tab in
            if tab == .approvals {
                dismissWakeBanner()
            }
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .background:
                didEnterBackground = true
            case .active:
                guard didEnterBackground else { break }
                didEnterBackground = false
                if PendingApprovalWakePolicy.shouldPresentOnForegroundReturn(
                    pendingCount: badges.pendingApprovals,
                    selectedTab: router.selectedTab,
                    activeChatConversationID: activeChatConversationID,
                    pendingSessionIDs: pendingSessionIDs
                ) {
                    presentWakeBanner(count: badges.pendingApprovals)
                }
            default:
                break
            }
        }
        // 连上即撤「离线浏览」豁免：下次断线重新拦（否则一次放行永久放行）
        .onChange(of: session.mode) { _, newMode in
            if case .connected = newMode { allowOfflineBrowsing = false }
            Task { await refreshOfflineCacheAvailability() }
        }
        // mock→remote 换源后重绑观察器（store 换实例时角标重算——Empty↔remote 换源
        // 同口径；单任务绑定，避免原 .task + .task(id:) 双并发观察）
        .task(id: ObjectIdentifier(conversationStore)) {
            await refreshOfflineCacheAvailability()
            await observeConversationBadges()
        }
    }

    private func refreshOfflineCacheAvailability() async {
        if let remote = conversationStore as? RemoteConversationStore {
            hasOfflineCache = await remote.hasNonEmptyCachedConversations()
        } else if let remote = session.remoteConversationStore {
            hasOfflineCache = await remote.hasNonEmptyCachedConversations()
        } else {
            hasOfflineCache = false
        }
    }

    // MARK: - 未连接根页（连接引导）

    /// 根页替换条件：未配对（demo），或连接中且从未连上（remote Store 无实例——
    /// 含冷启动自动重连与根页/cover 发起的连接，叠加整层连接中反馈）；断线重连
    /// （有快照）保持三 Tab。
    private var showsConnectRoot: Bool {
        switch session.mode {
        case .demo:
            return true
        case .connecting:
            return session.remoteConversationStore == nil
        default:
            return false
        }
    }

    /// 根页版连接引导（复用 L1 ConnectHomeView 资产；与 cover 场景的三处差异：
    /// 无 ✕ 关闭钮——根页无处可关；自带 NavigationStack/扫码 cover；
    /// 连接中由本层 overlay 整层 ConnectingView 承担，失败后回落三 Tab + 红横幅）
    private var connectRoot: some View {
        NavigationStack(path: $connectPath) {
            ConnectHomeView(
                onScan: { scannerUpdateToken = false; showScanner = true },
                onManual: { connectPath.append(.manual(tokenFocusOnly: false)) },
                onHelp: { connectPath.append(.help) },
                onFilled: { /* 剪贴板一键填充在 ConnectHomeView 内直接发起连接 */ })
            // 退出入口（用户 2026-10-06「这一屏没有退出按钮」）：未配对根页是终态页，
            // 无处可「关」，但设置（账号/服务器管理）必须可达——齿轮开 Settings sheet。
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        showConnectSettings = true
                    } label: {
                        Image(systemName: "gearshape")
                            .font(.system(size: 15, weight: .semibold))
                    }
                    .accessibilityIdentifier("00-connect-root-settings")
                }
            }
            .navigationDestination(for: ConnectFlowView.ConnectRoute.self) { route in
                switch route {
                case .manual(let tokenFocusOnly):
                    ManualConnectView(tokenFocusOnly: tokenFocusOnly)
                case .help:
                    ConnectHelpView()
                }
            }
            .sheet(isPresented: $showConnectSettings, onDismiss: { connectSettingsPath = [] }) {
                NavigationStack(path: $connectSettingsPath) {
                    // 模态呈现：绑定独立路径并在内部导航，底栏不在场时左上角给关闭钮
                    SettingsView(
                        onClose: { showConnectSettings = false },
                        onNavigate: { connectSettingsPath.append($0) })
                }
            }
        }
        .overlay {
            if case .connecting = session.mode {
                ConnectingView(onCancel: { session.cancelConnecting() })
                    .transition(.opacity)
            }
        }
        .animation(.easeOut(duration: 0.22), value: session.mode)
        .fullScreenCover(isPresented: $showScanner) {
            ScanView(
                updateTokenMode: scannerUpdateToken,
                onClose: { showScanner = false },
                onManual: {
                    let tokenOnly = scannerUpdateToken
                    showScanner = false
                    session.cancelConnecting()
                    connectPath = [.manual(tokenFocusOnly: tokenOnly)]
                })
        }
    }

    private var chatTab: some View {
        NavigationStack(path: Binding(get: { router.chatPath }, set: { router.chatPath = $0 })) {
            ConversationListView()
                .navigationDestination(for: ChatRoute.self) { route in
                    switch route {
                    case .chat(let id):
                        ChatView(conversationID: id)
                    }
                }
        }
    }

    private var approvalsTab: some View {
        NavigationStack(path: Binding(get: { router.approvalsPath }, set: { router.approvalsPath = $0 })) {
            PendingApprovalsView()
                // 独立路由类型（ApprovalChatRoute）：与会话栈同时挂载，共用 ChatRoute
                // 会重复注册 navigationDestination（push 歧义——test20 门禁实证）
                .navigationDestination(for: ApprovalChatRoute.self) { route in
                    switch route {
                    case .chat(let id):
                        ChatView(conversationID: id)
                    }
                }
        }
    }

    private var settingsTab: some View {
        NavigationStack(path: Binding(get: { router.settingsPath }, set: { router.settingsPath = $0 })) {
            // SettingsView 自身已注册 `.navigationDestination(for: SettingsRoute.self)`（与
            // connectSettingsSheet 共享同一目标表），此处不再重复挂接避免栈内双注册告警。
            SettingsView()
        }
    }

    /// 连接闸门：已配对但当前没连上（连接中 / 失败 / 断线）→ 整屏 loading/重连页。
    /// 未配对走 connectRoot（首连引导），此处不重复；用户点「查看离线缓存」时让行。
    private var needsConnectionGate: Bool {
        guard !allowOfflineBrowsing else { return false }
        switch session.mode {
        case .connecting, .connectFailed, .disconnected: return true
        case .demo, .connected: return false
        }
    }

    // MARK: - 连接状态横幅（错误 UI：连接失败 / 断线 / 断线重连中）

    private var connectionBanner: ConnectionBanner.Model? {
        ConnectionBanner.model(for: session)
    }

    // MARK: - 角标数据源（会话未读 + 跨会话待批合计，单流一次遍历）

    private func observeConversationBadges() async {
        for await event in conversationStore.observeConversations() {
            if case .conversationsReplaced(let list) = event {
                hasOfflineCache = !list.isEmpty
                badges.unreadChats = list.reduce(0) { $0 + $1.unreadCount }
                let nextPending = list.reduce(0) { $0 + $1.pendingApprovalCount }
                let nextPendingIDs = Set(list.filter { $0.pendingApprovalCount > 0 }.map(\.id))
                let prevPending = lastObservedPendingCount
                badges.pendingApprovals = nextPending
                pendingSessionIDs = nextPendingIDs
                lastObservedPendingCount = nextPending

                if nextPending == 0 {
                    dismissWakeBanner()
                } else if PendingApprovalWakePolicy.shouldPresentOnCountChange(
                    previousCount: prevPending,
                    newCount: nextPending,
                    selectedTab: router.selectedTab,
                    activeChatConversationID: activeChatConversationID,
                    pendingSessionIDs: nextPendingIDs
                ) {
                    presentWakeBanner(count: nextPending)
                } else if wakeBannerCount != nil {
                    wakeBannerCount = nextPending
                }
            }
        }
    }

    private var activeChatConversationID: String? {
        guard router.selectedTab == .chat,
              case .chat(let id) = router.chatPath.last else {
            return nil
        }
        return id
    }

    private func presentWakeBanner(count: Int) {
        guard count > 0 else { return }
        wakeBannerDismissTask?.cancel()
        wakeBannerCount = count
        wakeBannerDismissTask = Task { @MainActor in
            try? await Task.sleep(for: .seconds(6))
            if !Task.isCancelled {
                wakeBannerCount = nil
            }
        }
    }

    private func dismissWakeBanner() {
        wakeBannerDismissTask?.cancel()
        wakeBannerDismissTask = nil
        wakeBannerCount = nil
    }
}

// MARK: - 连不上时的整屏页（重连 / 首次连接 loading）
//
// 2026-11-25 用户裁决：「断网应该自动重连，像 web 那样有个 loading 页」+
//「连不上什么功能都没意义」——此前断网只出一条底部横幅，三 tab 照常可点，点进去
// 全是空列表。现改为整屏接管：品牌位 + 状态 + 进度 + 主 CTA（立即重连 / 取消），
// 只保留「查看离线缓存」一个明确的越权出口（连上自动复位）。
//
// 与 web 的口径对齐：连接中/重连中有进度，失败有原因原文（不折叠成一句话含糊过去），
// 不提供任何依赖桌面的功能入口（审批/会话/设置都在闸门之外）。

struct ReconnectLoadingPage: View {
    let session: AppSession
    var hasOfflineCache: Bool = false
    let onBrowseOffline: () -> Void
    @State private var busy = false

    private var server: ServerConfig? {
        switch session.mode {
        case .connecting(let s), .connected(let s),
             .connectFailed(let s, _), .disconnected(let s, _):
            return s
        case .demo:
            return nil
        }
    }

    private var failureText: String? {
        if case .connectFailed(_, let error) = session.mode { return error.headline }
        if case .disconnected(_, let reason) = session.mode, !reason.isEmpty { return reason }
        return nil
    }

    private var title: String {
        switch session.mode {
        case .connecting where session.isAutoReconnecting:
            return String(localized: "连接已断开 · 正在重连…")
        case .connecting:
            return String(localized: "正在连接桌面端…")
        case .connectFailed:
            return String(localized: "连不上桌面端")
        case .disconnected:
            return String(localized: "已与桌面端断开")
        default:
            return String(localized: "正在连接桌面端…")
        }
    }

    private var detail: String {
        let name = server?.displayName ?? ""
        switch session.mode {
        case .connecting where session.isAutoReconnecting:
            return "\(session.autoReconnectAttempt)/\(session.autoReconnectMax) · \(name)"
        case .connecting:
            return name
        case .connectFailed, .disconnected:
            return failureText.map { "\(name) · \($0)" } ?? name
        default:
            return name
        }
    }

    private var isConnecting: Bool {
        if case .connecting = session.mode { return true }
        return false
    }

    private var isRelayAuthRequired: Bool {
        if case .connectFailed(_, let err) = session.mode { return err.isRelayAuthRequired }
        return false
    }

    private var isUnauthorizedToken: Bool {
        if case .connectFailed(_, let err) = session.mode,
           case .http(let status, _) = err, status == 401 {
            return true
        }
        return false
    }

    private var lastConnectedLine: String? {
        guard !isConnecting, let last = server?.lastConnectedAt else { return nil }
        return String(localized: "上次连接：") + Self.lastConnectedFormatter.localizedString(for: last, relativeTo: Date())
    }

    private static let lastConnectedFormatter: RelativeDateTimeFormatter = {
        let f = RelativeDateTimeFormatter()
        f.unitsStyle = .short
        return f
    }()

    var body: some View {
        VStack(spacing: T.sp4) {
            Spacer(minLength: 0)
            ZCodeBrandMark(size: 64)
            Text("朱批")
                .font(T.fontSerif(22, .semibold))
                .foregroundColor(T.text)
            Spacer().frame(height: T.sp2)
            if isConnecting {
                ProgressView()
                    .progressViewStyle(.circular)
                    .tint(T.text3)
                    .scaleEffect(1.15)
            } else {
                Image(systemName: "wifi.exclamationmark")
                    .font(.system(size: 26, weight: .light))
                    .foregroundColor(T.text3)
            }
            Text(title)
                .font(T.font(15, .semibold))
                .foregroundColor(T.text)
                .multilineTextAlignment(.center)
            Text(detail)
                .font(T.mono(11))
                .foregroundColor(T.text3)
                .multilineTextAlignment(.center)
                .lineLimit(3)
                .padding(.horizontal, T.sp6)
                .accessibilityIdentifier("13-gate-detail")
            Spacer().frame(height: T.sp2)
            if isConnecting {
                Button {
                    session.cancelConnecting()
                } label: {
                    Text("取消")
                        .font(T.font(15, .semibold))
                        .foregroundColor(T.text2)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                }
                .buttonStyle(PressableButtonStyle())
                .accessibilityIdentifier("13-gate-cancel")
            } else {
                if isRelayAuthRequired {
                    Button {
                        session.requestLoginFlow()
                    } label: {
                        Text("登录 Z.ai 账号")
                            .font(T.font(15, .semibold))
                            .foregroundColor(T.onSeal)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .background(T.seal)
                            .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    }
                    .buttonStyle(PressableButtonStyle(ctaHaptic: true))
                    .accessibilityIdentifier("13-gate-login")
                } else if isUnauthorizedToken {
                    Button {
                        session.requestConnectFlow(editTokenOnly: true, initialScan: true)
                    } label: {
                        Text("重新扫码更新令牌")
                            .font(T.font(15, .semibold))
                            .foregroundColor(T.onSeal)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .background(T.seal)
                            .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    }
                    .buttonStyle(PressableButtonStyle(ctaHaptic: true))
                    .accessibilityIdentifier("13-gate-rescan")
                } else {
                    Button {
                        busy = true
                        Task { await session.reconnect(); busy = false }
                    } label: {
                        Text("立即重连")
                            .font(T.font(15, .semibold))
                            .foregroundColor(T.onSeal)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .background(T.seal)
                            .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    }
                    .buttonStyle(PressableButtonStyle(ctaHaptic: true))
                    .disabled(busy)
                    .opacity(busy ? 0.6 : 1)
                    .accessibilityIdentifier("13-gate-reconnect")
                }
                if !isUnauthorizedToken {
                    Button {
                        session.requestConnectFlow(editTokenOnly: false, initialScan: true)
                    } label: {
                        Text("重新扫码配对")
                            .font(T.font(14, .medium))
                            .foregroundColor(T.text2)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                    }
                    .buttonStyle(PressableButtonStyle())
                    .accessibilityIdentifier("13-gate-rescan")
                }
            }
            if hasOfflineCache {
                Button {
                    onBrowseOffline()
                } label: {
                    Text("查看离线缓存")
                        .font(T.font(13))
                        .foregroundColor(T.text3)
                        .frame(minHeight: 44)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("13-gate-offline")
            }
            if let lastConnectedLine {
                Text(lastConnectedLine)
                    .font(T.font(11))
                    .foregroundColor(T.text3)
                    .accessibilityIdentifier("13-gate-last-connected")
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, T.sp6)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        // 容器标识挂背景层：挂在整个 VStack 上会把全部子元素的 identifier 覆盖成
        // 「13-connection-gate」（iOS 27 a11y 树实拍——重连/重扫/离线缓存/上次连接
        // 五个锚点全部失名，走查与 E2E 按钮锚点查不到；2026-12-20 走查第 3 轮）
        .background(T.bg.ignoresSafeArea().accessibilityIdentifier("13-connection-gate"))
    }
}

// MARK: - 连接状态横幅（弱底 + 描边 + 图标 + 动作文；不复用任务状态胶囊）
// R5 去技术化（2026-11-25）：副行只留电脑名，不再拼 host:port / relay 地址——
// 普通用户只需要「哪台电脑、什么状态」，地址与传输细节在开发者模式诊断面看。

struct ConnectionBanner: View {
    struct Model {
        let icon: String
        let tint: Color
        let title: String
        let detail: String
        let action: String
        let onAction: () -> Void
        /// a11y identifier（connecting 横幅独立 id 13-banner-connecting；
        /// 默认值令既有失败/断线两态与全部 E2E 断言不变）
        var identifier: String = "13-banner-connection"
    }

    /// 三态横幅模型单源（connecting/connectFailed/disconnected）——RootView 底部
    /// （列表/tab 态）与 ChatView 详情态 composer 上方共用，避免两张皮
    static func model(for session: AppSession) -> Model? {
        switch session.mode {
        case .connecting(let server):
            // 断线重连中（快照在场，不打断浏览）；从未连上的
            // connecting 由根页/cover 整层 ConnectingView 承担，横幅不重复出现
            guard session.remoteConversationStore != nil else { return nil }
            if session.isAutoReconnecting {
                return Model(
                    icon: "arrow.triangle.2.circlepath", tint: T.orange,
                    title: String(localized: "连接已断开 · 正在自动重连…"),
                    detail: "\(session.autoReconnectAttempt)/\(session.autoReconnectMax) · \(server.displayName)",
                    action: String(localized: "取消"),
                    identifier: "13-banner-reconnecting") {
                    session.cancelConnecting()
                }
            }
            return Model(
                icon: "arrow.triangle.2.circlepath", tint: T.accent,
                title: String(localized: "正在连接桌面端…"),
                detail: server.displayName,
                action: String(localized: "取消"),
                identifier: "13-banner-connecting") {
                session.cancelConnecting()
            }
        case .connectFailed(_, let error):
            // 对齐修复（U-9）：删「已回退演示数据」——Mock 回退语义已消失，
            // 失败态为空数据 + 重试；换台入口在设置页「添加服务器」
            return Model(
                icon: "exclamationmark.triangle.fill", tint: T.red,
                title: String(localized: "桌面端连接失败"),
                detail: error.headline,
                action: String(localized: "重试")) {
                Task { await session.reconnect() }
            }
        case .disconnected(let server, _):
            // 断线保留最后快照：如实声明数据时点，写面由各页失败提示兜底；
            // 副行 = 电脑名（R5：原 detail 字串含传输细节，撤）
            return Model(
                icon: "wifi.exclamationmark", tint: T.orange,
                title: String(localized: "已断开 · 显示断线前的数据"),
                detail: server.displayName,
                action: String(localized: "重连")) {
                Task { await session.reconnect() }
            }
        default:
            return nil
        }
    }

    let model: Model

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: model.icon)
                .font(.system(size: 13))
                .foregroundColor(model.tint)
            VStack(alignment: .leading, spacing: 1) {
                Text(model.title)
                    .font(T.font(12, .semibold))
                    .foregroundColor(T.text)
                    .lineLimit(1)
                Text(model.detail)
                    .font(T.font(11))
                    .foregroundColor(T.text3)
                    .lineLimit(1)
            }
            Spacer()
            Button(action: model.onAction) {
                Text(model.action)
                    .font(T.font(13, .semibold))
                    .foregroundColor(T.accentText)
                    .padding(.horizontal, T.sp2)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
        }
        .padding(.leading, T.sp3)
        .padding(.trailing, T.sp1)
        .accessibilityIdentifier(model.identifier)
        .background(
            Rectangle()
                .fill(.ultraThinMaterial)
                .overlay(Rectangle().fill(T.tabbarBg))
                .overlay(alignment: .top) { Divider().overlay(model.tint.opacity(0.5)) }
        )
    }
}

// MARK: - 自定义 Tab 栏（顶部 7 + 热区 48 + 底部 6 + 安全区 ≈ 95px）

struct ZCodeTabBar: View {
    @Environment(AppRouter.self) private var router
    @Environment(TabBadges.self) private var badges

    var body: some View {
        VStack(spacing: 0) {
            Divider().overlay(T.border)
            HStack(spacing: 0) {
                ForEach(TabItemModel.all) { item in
                    tabButton(item)
                }
            }
            .padding(.top, 7)
            .padding(.bottom, 6)
        }
        // 平涂纸底（2026-11-25 用户「底部配色不协调」）：撤销毛玻璃+近白叠层——
        // ultraThinMaterial 会把底栏提亮成白条，与纸底内容区割裂；分隔只靠顶部 Divider
        .background(
            Rectangle()
                .fill(T.tabbarBg)
                .ignoresSafeArea(edges: .bottom)
        )
    }

    private func badgeCount(for tab: AppRouter.Tab) -> Int {
        switch tab {
        case .chat: return badges.unreadChats
        case .approvals: return badges.pendingApprovals
        case .settings: return 0
        }
    }

    private func badgeColor(for tab: AppRouter.Tab) -> Color {
        switch tab {
        case .chat: return T.orangeBright
        // 印色只给「要你落笔」的位置（design-spec §2）：待批角标朱磦
        case .approvals: return T.seal
        case .settings: return .clear
        }
    }

    private func tabButton(_ item: TabItemModel) -> some View {
        let selected = router.selectedTab == item.tab
        let count = badgeCount(for: item.tab)
        return Button {
            router.selectedTab = item.tab
        } label: {
            VStack(spacing: 3) {
                ZStack(alignment: .topTrailing) {
                    // V-08：待批 tab 未选中且无待批时用松烟浅墨单色线框印章（避免朱砂红降透明度退化成肉粉色）；
                    // 选中或有待批项时渲染完整朱砂主印。
                    if item.tab == .approvals {
                        if selected || count > 0 {
                            Image("ZhupiSeal")
                                .resizable()
                                .scaledToFit()
                                .frame(width: 20, height: 20)
                                .frame(height: 24)
                        } else {
                            ZStack {
                                RoundedRectangle(cornerRadius: 4.5)
                                    .stroke(T.text3, lineWidth: 1.25)
                                    .frame(width: 19, height: 19)
                                Text(verbatim: "批")
                                    .font(T.fontSerif(12, .bold))
                                    .foregroundColor(T.text3)
                            }
                            .frame(height: 24)
                        }
                    } else {
                        Image(systemName: selected ? item.selectedIcon : item.icon)
                            .font(.system(size: 22))
                            .foregroundColor(selected ? T.accent : T.text3)
                            .frame(height: 24)
                    }
                    if count > 0 {
                        TabBadge(count: count, color: badgeColor(for: item.tab))
                            .offset(x: 12, y: -6)
                    }
                }
                Text(item.title)
                    .font(T.font(11, selected ? .semibold : .medium))
                    .foregroundColor(selected ? T.accent : T.text3)
            }
            .frame(maxWidth: .infinity, minHeight: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(item.identifier)
        .accessibilityLabel("\(item.title)\(count > 0 ? String(localized: "，\(count) 条未处理") : "")")
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

// MARK: - 008 版本提示（web webRemoteControlVersionNotice.tsx 同构）

/// 阻断式提示：遮罩吞掉背景点击，只有「重新加载」一个出口。
private struct VersionNoticeOverlay: View {
    let desktopVersion: String
    let onReload: () -> Void

    var body: some View {
        ZStack {
            Color.black.opacity(0.55)
                .ignoresSafeArea()
                .contentShape(Rectangle())
                .onTapGesture { /* 阻断式：点遮罩不关闭 */ }
            VStack(alignment: .leading, spacing: T.sp3) {
                Text("桌面版本已更新")
                    .font(T.font(17, .semibold))
                    .foregroundColor(T.text)
                Text("桌面当前版本为 \(desktopVersion)。任务操作已暂停，请重新加载以继续。未发送的附件不会保留。")
                    .font(T.font(13))
                    .foregroundColor(T.text2)
                    .fixedSize(horizontal: false, vertical: true)
                HStack {
                    Spacer()
                    Button(action: onReload) {
                        Text("重新加载")
                            .font(T.font(14, .semibold))
                            .foregroundColor(T.onAccent)
                            .padding(.horizontal, T.sp4)
                            .frame(minHeight: 44)
                            .background(T.accent)
                            .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    }
                    .buttonStyle(PressableButtonStyle())
                    .accessibilityIdentifier("08-version-reload")
                }
            }
            .padding(T.sp6)
            .frame(maxWidth: 340)
            .background(T.bgElevated)
            .clipShape(RoundedRectangle(cornerRadius: T.rL))
            .padding(.horizontal, T.sp4)
        }
        .accessibilityIdentifier("08-version-notice")
    }
}

// MARK: - P-12 前台待批唤醒胶囊与触发判定

enum PendingApprovalWakePolicy {
    static func shouldPresentOnForegroundReturn(
        pendingCount: Int,
        selectedTab: AppRouter.Tab,
        activeChatConversationID: String?,
        pendingSessionIDs: Set<String>
    ) -> Bool {
        guard pendingCount > 0, selectedTab != .approvals else { return false }
        if let activeID = activeChatConversationID,
           pendingSessionIDs.count == 1,
           pendingSessionIDs.contains(activeID) {
            return false
        }
        return true
    }

    static func shouldPresentOnCountChange(
        previousCount: Int?,
        newCount: Int,
        selectedTab: AppRouter.Tab,
        activeChatConversationID: String?,
        pendingSessionIDs: Set<String>
    ) -> Bool {
        guard let previousCount, newCount > previousCount else { return false }
        return shouldPresentOnForegroundReturn(
            pendingCount: newCount,
            selectedTab: selectedTab,
            activeChatConversationID: activeChatConversationID,
            pendingSessionIDs: pendingSessionIDs
        )
    }
}

private struct PendingApprovalWakeBanner: View {
    let count: Int
    let onOpenApprovals: () -> Void
    let onDismiss: () -> Void

    var body: some View {
        HStack(spacing: 0) {
            Button(action: onOpenApprovals) {
                HStack(spacing: T.sp2) {
                    AgentAvatar(size: 20)
                    Text(String(localized: "有 \(count) 项待朱批 · 立即处理 →"))
                        .font(T.font(13, .semibold))
                        .foregroundColor(T.text)
                        .lineLimit(1)
                }
                .padding(.leading, T.sp3)
                .padding(.trailing, T.sp2)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("00-wake-approvals-banner")

            Button(action: onDismiss) {
                Image(systemName: "xmark")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundColor(T.text3)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(String(localized: "关闭待批提醒"))
            .accessibilityIdentifier("00-wake-approvals-dismiss")
        }
        .background(T.bgElevated)
        .clipShape(Capsule())
        .overlay(Capsule().stroke(T.seal.opacity(0.42), lineWidth: 1))
        .shadow(color: Color.black.opacity(0.10), radius: 8, y: 3)
        .accessibilityElement(children: .contain)
    }
}
