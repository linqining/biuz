import SwiftUI

/// 设置（Tab「设置」根）：用户卡 + 服务器与账户分组 + 四分组设置行（行高 48）
struct SettingsView: View {
    @Environment(AppRouter.self) private var router
    @Environment(AppSettingsModel.self) private var settings
    @Environment(AppSession.self) private var session
    @Environment(\.scenePhase) private var scenePhase

    /// 模态呈现时的关闭回调（未配对连接根页的齿轮 sheet）。tab 根页传 nil——
    /// 底栏在场时不需要左上角返回（2026-11-25 用户报「点击返回会话很丑」）。
    var onClose: (() -> Void)? = nil
    /// 模态呈现时接管子页路由压栈（nil = Tab 内常规走 `router.pushSettings`）
    var onNavigate: ((SettingsRoute) -> Void)? = nil

    private func refreshNotificationAuthorization() async {
        let status = await NotificationService.shared.authorizationStatus()
        notificationAuthDenied = (status == .denied)
    }

    private func navigateTo(_ route: SettingsRoute) {
        if let onNavigate {
            onNavigate(route)
        } else {
            router.pushSettings(route)
        }
    }

    /// 关于区 · 桌面宿主信息（system.info 只读投影：platform + homedir；连接态拉取，
    /// 断开/未连接不渲染；读取失败如实呈「未获取」——联调排障省口头确认）
    @State private var desktopHostLine: String?
    /// 开发者模式隐藏开关：设置页品牌行连点 7 次切换（正经产品默认态不在设置页
    /// 暴露「开发者」概念）；计数无超时窗，E2E 连点 7 次即可稳定触发
    @State private var brandTapCount = 0
    @State private var developerModeAnnouncement: String?
    @State private var notificationAuthDenied = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: T.sp4) {
                userAccountCard
                serverAccountGroup
                settingGroups
                // 关于区 · 桌面宿主（P3-11B system.info；连接态呈现，含失败态文案）
                if let desktopHostLine {
                    Text(desktopHostLine)
                        .font(T.mono(11))
                        .foregroundColor(T.text3)
                        .frame(maxWidth: .infinity, alignment: .center)
                        .accessibilityIdentifier("12-desktop-host")
                }
                HStack(spacing: T.sp2) {
                    AgentAvatar(size: 22)
                    Text("朱批")
                        .font(T.fontSerif(22, .semibold))
                        .foregroundColor(T.text)
                }
                .frame(maxWidth: .infinity, alignment: .center)
                .padding(.top, T.sp2)
                .onTapGesture { handleBrandTap() }
                Text("朱批 for iOS · 指令经桌面端执行")
                    .font(T.font(11))
                    .foregroundColor(T.text3)
                    .frame(maxWidth: .infinity, alignment: .center)
                    .accessibilityIdentifier("12-foot-data-source")
                // HIDDEN(开发者模式)：品牌行连点 7 次切换开发者模式（连接页手动输入 /
                // 桌面端指引 / 令牌说明等开发向入口的总开关）；切换后临时公告 2.5s 自动退场
                // （具名解绑：`if let developerModeAnnouncement` 影子名与 .task 内属性赋值
                // 同名会触发 Swift 前端断言崩溃，2026-10-08 构建实证）
                if let announcement = developerModeAnnouncement {
                    Text(announcement)
                        .font(T.font(11, .semibold))
                        .foregroundColor(T.accentText)
                        .frame(maxWidth: .infinity, alignment: .center)
                        .accessibilityIdentifier("12-dev-announce")
                        .task {
                            try? await Task.sleep(for: .seconds(2.5))
                            developerModeAnnouncement = nil
                        }
                }
                // 品牌名独立可测锚点（e2e 断言 App 自我指称，works-with 桌面端描述性引用另行表述）
                Text("朱批 · 为 ZCode 社区版桌面端打造的移动遥控台")
                    .font(T.font(11))
                    .foregroundColor(T.text3)
                    .frame(maxWidth: .infinity, alignment: .center)
                    .accessibilityIdentifier("12-brand-name")
                    .onTapGesture { handleBrandTap() }
            }
            .padding(.horizontal, T.sp4)
            .padding(.top, T.sp2)
            // 关于区宿主信息与流内开关随连接态重拉（连接成功/断开均刷新呈现，消除本地与远端脑裂）
            .task(id: session.isConnected) {
                await loadDesktopHostInfo()
                await syncRemoteStreamSettingsIfConnected()
            }
            .task { await refreshNotificationAuthorization() }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active {
                    Task { await refreshNotificationAuthorization() }
                }
            }
            // 底部呼吸缓冲：TabBar 已由 RootView.safeAreaInset 避让，模态页无底栏，保留 sp4 即可
            .padding(.bottom, T.sp4)
        }
        .scrollIndicators(.hidden)
        .background(T.bg)
        .navigationTitle("")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            // 左上角只在**模态呈现**（未配对根页的齿轮 sheet）时给关闭钮：sheet 里没有
            // 底栏也没有系统返回，必须有出口。tab 根页不给任何左上角返回——底栏三 tab
            // 本身就是出入口（2026-11-25 用户裁决「不需要左上角的返回会话」，连带修
            // AppRouter.isPushing 按选中 tab 判定栈深：从会话 push 页跳设置 tab 时底栏
            // 不再被会话栈藏掉）。
            if let onClose {
                ToolbarItem(placement: .topBarLeading) {
                    Button(action: onClose) {
                        Image(systemName: "xmark")
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundColor(T.text)
                            .frame(minWidth: 44, minHeight: 44, alignment: .leading)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("12-act-close-settings")
                }
            }
            ToolbarItem(placement: .principal) {
                Text("设置").font(T.font(17, .bold)).foregroundColor(T.text)
            }
        }
        .navigationDestination(for: SettingsRoute.self) { route in
            destination(for: route)
        }
    }

    // MARK: 设备连接分组（P-09：账户行并入顶部用户卡，本组专注电脑配对与连接）

    @ViewBuilder
    private var serverAccountGroup: some View {
        let server = session.savedServer
        VStack(alignment: .leading, spacing: T.sp2) {
            HStack(spacing: 8) {
                Text("设备连接")
                    .font(T.font(12, .semibold))
                    .foregroundColor(T.text3)
                    .padding(.leading, 2)
            }
            VStack(spacing: 0) {
                Button {
                    navigateTo(.devices)
                } label: {
                    sessionRow(
                        icon: "laptopcomputer.and.iphone",
                        title: "设备与配对",
                        subtitle: pairingSubtitle,
                        online: nil,
                        value: pairingValue)
                }
                .accessibilityIdentifier("12-row-pairing")
                Divider().overlay(T.border)
                // 服务器详情 & 访问令牌 = 技术诊断面（收进开发者模式）
                if settings.effectiveDeveloperMode, let server {
                    Button {
                        navigateTo(.serverDetail)
                    } label: {
                        sessionRow(
                            icon: "laptopcomputer.and.iphone",
                            title: "服务器",
                            subtitle: server.name ?? server.displayName,
                            online: true,
                            value: session.isConnected ? "已连接" : "已保存")
                    }
                    .accessibilityIdentifier("l4-row-server")
                    Divider().overlay(T.border)
                    Button {
                        if let onClose {
                            onClose()
                            Task { @MainActor in
                                try? await Task.sleep(nanoseconds: 450_000_000)
                                session.requestConnectFlow(editTokenOnly: true)
                            }
                        } else {
                            session.requestConnectFlow(editTokenOnly: true)
                        }
                    } label: {
                        sessionRow(
                            icon: "key",
                            title: "访问令牌",
                            subtitle: server.token.isEmpty
                                ? "免鉴权（--no-token）· Keychain"
                                : "Keychain · \(OAuthCredentialStore.mask(server.token))",
                            online: nil,
                            value: "更新")
                    }
                    .accessibilityIdentifier("l4-row-token")
                    Divider().overlay(T.border)
                }
                Button {
                    if let onClose {
                        onClose()
                    } else {
                        session.requestConnectFlow(editTokenOnly: false)
                    }
                } label: {
                    sessionRow(
                        icon: "qrcode.viewfinder",
                        title: "添加服务器",
                        subtitle: settings.effectiveDeveloperMode
                            ? String(localized: "扫码 / 剪贴板 / 手动输入")
                            : String(localized: "扫描电脑端二维码配对"),
                        online: nil,
                        value: nil)
                }
                .accessibilityIdentifier("l4-row-add")
            }
            .background(T.bgCard)
            .clipShape(RoundedRectangle(cornerRadius: T.rL))
            .overlay(RoundedRectangle(cornerRadius: T.rL).stroke(T.border, lineWidth: 1))
        }
    }

    private var accountValue: String {
        // String(localized:) 查表（en 态 Signed in/Signed out/Expired）——此前裸中文经
        // sessionRow 纯 Text 直出，en 态与用户卡「Signed out」同屏残留中文（Language
        // test02 存量断言，a3a3870 起即矛盾；语言套件未进门禁故长期未暴露）
        if session.oauthUserInfo == nil { return String(localized: "未登录") }
        return session.isOAuthExpired ? String(localized: "已过期") : String(localized: "已登录")
    }

    /// 品牌行连点 7 次 → 翻转开发者模式（经典隐藏开关；无超时窗，逐次点击均计数）
    private func handleBrandTap() {
        brandTapCount += 1
        guard brandTapCount >= 7 else { return }
        brandTapCount = 0
        let turnedOn = !settings.value.developerMode
        settings.update { $0.developerMode = turnedOn }
        developerModeAnnouncement = turnedOn
            ? String(localized: "开发者模式已开启")
            : String(localized: "开发者模式已关闭")
        UINotificationFeedbackGenerator().notificationOccurred(.success)
    }

    /// 行内容（identifier 由调用处的 Button 持有，保证 e2e firstMatch 命中带完整 label 的按钮元素）
    private func sessionRow(icon: String, title: String, subtitle: String,
                            online: Bool?, value: String?) -> some View {
        HStack(spacing: T.sp2) {
            rowLeading(icon: icon)
            VStack(alignment: .leading, spacing: 1) {
                // G-007 同口径（2026-11-25 Language test02 实证）：Text(_ String) 不查
                // 本地化表——H1 重构后「设备与配对」行 en 态直出中文。包装恢复 xcstrings
                // 查表（zh 回退键原文不变；en 命中 "Devices & pairing"）。subtitle 为
                // 动态值保持直出（包装会把动态值当键查，误命中风险）。
                Text(LocalizedStringKey(title))
                    .font(T.font(15))
                    .foregroundColor(T.text)
                HStack(spacing: 4) {
                    if let online {
                        ProbeDot(reachable: online)
                    }
                    Text(subtitle)
                        .font(T.font(12))
                        .foregroundColor(T.text3)
                        .lineLimit(1)
                }
            }
            Spacer()
            if let value {
                Text(value)
                    .font(T.font(12))
                    .foregroundColor(T.text3)
                    .lineLimit(1)
            }
            Image(systemName: "chevron.right")
                .font(.system(size: 12, weight: .semibold))
                .foregroundColor(T.text3)
        }
        .padding(.horizontal, T.sp3)
        .frame(minHeight: 48)
        .contentShape(Rectangle())
    }

    // MARK: - 用户卡（头像 + Coding Plan 徽章 + 额度条）
    // 连接态额度绑真实数据（usage-stats.getCodingPlanUsageSnapshot：5 小时条数窗为
    // 主窗口）；无数据不渲染进度条与百分比、明细恒诚实文案「额度未获取」（H10：
    // 68%/「本月 500 条中的 340 条…」演示串永久移除——付费承诺性假信息）

    private var usagePercentRemaining: Double {
        session.codingPlanUsage?.percentRemaining ?? 0
    }

    private var usagePercentText: String {
        "\(Int((usagePercentRemaining * 100).rounded()))%"
    }

    /// 是否有真实额度数据（无 → 进度条与百分比整块不渲染，H10）
    private var hasRealUsage: Bool {
        session.codingPlanUsage?.percentRemaining != nil
    }

    private var usageDetailText: String {
        if let usage = session.codingPlanUsage {
            var parts: [String] = []
            if let used = usage.used, let limit = usage.limit {
                parts.append(String(localized: "5 小时窗已用 \(used) / \(limit) 条"))
            } else if let percent = usage.percentRemaining {
                parts.append(String(localized: "已用 \(Int(((1 - percent) * 100).rounded()))%"))
            }
            // 其余窗口摘要（跳过已在首段呈现的 5 小时主窗，保留每周 / 工具调用 TIME_LIMIT / MCP 等次窗）
            let primaryLabel = (usage.windows.first { $0.label == String(localized: "5 小时") }
                ?? usage.windows.first)?.label
            for window in usage.windows where window.label != primaryLabel {
                if let percentUsed = window.percentUsed {
                    parts.append("\(window.label) \(Int(percentUsed.rounded()))%")
                }
            }
            if let resetsAt = usage.resetsAtText {
                parts.append(String(localized: "\(resetsAt) 重置"))
            }
            if parts.isEmpty {
                return String(localized: "桌面端未返回额度明细")
            }
            return parts.joined(separator: " · ")
        }
        return String(localized: "额度未获取 · 连接后自动刷新")
    }

    /// P-09：用户卡与账户管理合一（消除顶部用户卡与原「电脑与账户 → 账户」双处重复，同时完整保留 12-usercard 与 l4-row-account 独立无障碍锚点）
    private var userAccountCard: some View {
        VStack(spacing: 0) {
            userCardContent
                .padding(T.sp4)
                .accessibilityIdentifier("12-usercard")
            Divider().overlay(T.border)
            Button {
                navigateTo(.serverAccount)
            } label: {
                sessionRow(
                    icon: "person",
                    title: "账户",
                    subtitle: session.oauthUserInfo.map { "Coding Plan · \($0.displayName)" }
                        ?? String(localized: "连接桌面端无需登录"),
                    online: nil,
                    value: accountValue)
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("l4-row-account")
        }
        .background(T.bgCard)
        .clipShape(RoundedRectangle(cornerRadius: T.rL))
        .overlay(RoundedRectangle(cornerRadius: T.rL).stroke(T.border, lineWidth: 1))
        .task(id: session.isConnected) {
            if session.isConnected {
                await session.refreshCodingPlanUsage()
                session.refreshDesktopReadonlyInfoInBackground()
            }
        }
    }

    private var userCardContent: some View {
        VStack(alignment: .leading, spacing: T.sp3) {
            HStack(spacing: T.sp3) {
                AgentAvatar(size: 56)
                VStack(alignment: .leading, spacing: 4) {
                    let displayName = session.oauthUserInfo?.displayName ?? String(localized: "未登录")
                    Text(displayName)
                        .font(T.font(17, .bold))
                        .foregroundColor(T.text)
                    if let username = session.oauthUserInfo?.username, !username.isEmpty {
                        let subtitle = username.caseInsensitiveCompare(displayName) == .orderedSame
                            ? "Z.ai · \(String(localized: "已登录"))"
                            : "@\(username) · \(String(localized: "已登录"))"
                        Text(subtitle)
                            .font(T.mono(11))
                            .foregroundColor(T.text3)
                            .lineLimit(1)
                    }
                    if session.oauthUserInfo != nil {
                        HStack(spacing: 4) {
                            Image(systemName: "bolt.fill").font(.system(size: 9))
                            Text("Coding Plan").font(T.font(11, .semibold))
                        }
                        .foregroundColor(T.onAccent)
                        .padding(.horizontal, T.sp2)
                        .padding(.vertical, 2)
                        .frame(minHeight: 18)
                        .background(T.accent)
                        .clipShape(Capsule())
                    }
                }
                Spacer()
            }
            VStack(alignment: .leading, spacing: 5) {
                if hasRealUsage {
                    HStack {
                        Text("剩余额度")
                            .font(T.font(12))
                            .foregroundColor(T.text3)
                        Spacer()
                        Text(usagePercentText)
                            .font(T.mono(11, .semibold))
                            .foregroundColor(T.accentText)
                    }
                    ThinProgressBar(progress: usagePercentRemaining, height: 5, tint: T.accent)
                }
                Text(usageDetailText)
                    .font(T.font(11))
                    .foregroundColor(T.text3)
            }
        }
    }

    // MARK: - 分组

    /// 关于区 · 桌面宿主信息（system 频道 info 无参只读；web 消费点 e.homedir/e.platform
    /// ——bundle 逆向 DirectoryBrowser/终端初始化两处同键）。失败如实呈「未获取」。
    /// P-09：连接桌面端时同步拉取 `messageStreamShowReasoning` 与 `messageStreamShowTodos`，
    /// 将本地偏好与远端 `setting` 统一到同一真值源（消除 3 处重复开关脑裂）
    private func syncRemoteStreamSettingsIfConnected() async {
        guard case .connected = session.mode, session.connection.isActive else { return }
        guard let result = try? await session.connection.call("setting", "get", .json(.object([:]))) else { return }
        let dict = result.jsonValue?["settings"]?.objectValue
            ?? result.jsonValue?["values"]?.objectValue
            ?? result.jsonValue?.objectValue ?? [:]
        let remoteReasoning = dict["messageStreamShowReasoning"]?.boolValue
        let remoteTodos = dict["messageStreamShowTodos"]?.boolValue
        if remoteReasoning != nil || remoteTodos != nil {
            settings.update {
                if let remoteReasoning { $0.showThinkingProcess = remoteReasoning }
                if let remoteTodos { $0.showTodosInStream = remoteTodos }
            }
        }
    }

    private func loadDesktopHostInfo() async {
        let connection = session.connection
        guard connection.isActive else {
            desktopHostLine = nil
            return
        }
        do {
            let result = try await connection.call("system", "info", .undefined)
            let json = result.jsonValue
            let platform = json?["platform"]?.stringValue
            let homedir = json?["homedir"]?.stringValue
            if platform == nil, (homedir == nil || !settings.effectiveDeveloperMode) {
                desktopHostLine = platform.map(Self.platformLabel(_:)).map {
                    String(localized: "桌面宿主 \($0)")
                } ?? String(localized: "桌面宿主信息未返回")
            } else {
                // 普通用户隐藏本机 /Users/... 绝对路径，开发者模式才展示 homedir 与底层错误原文
                let parts = [
                    platform.map(Self.platformLabel(_:)),
                    settings.effectiveDeveloperMode ? homedir : nil,
                ].compactMap { $0 }
                desktopHostLine = String(localized: "桌面宿主 \(parts.joined(separator: " · "))")
            }
        } catch {
            desktopHostLine = settings.effectiveDeveloperMode
                ? String(localized: "桌面宿主信息未获取 · \(String(String(describing: error).prefix(120)))")
                : String(localized: "桌面宿主信息未返回")
        }
    }

    /// platform 原值（node process.platform 口径：darwin/win32/linux…）→ 展示标签
    private static func platformLabel(_ raw: String) -> String {
        switch raw {
        case "darwin": return "macOS"
        case "win32", "win64": return "Windows"
        case "linux": return "Linux"
        default: return raw
        }
    }

    /// G-034：设备行副标题绑真实连接态——仅显示可证实的在线设备（不再硬编码假在线）
    private var pairingSubtitle: String {
        if case .connected(let server) = session.mode {
            return String(localized: "\(server.name ?? server.displayAddress) 在线")
        }
        return "未连接桌面端"
    }

    /// G-034：在线数与实际连接数一致（中继/局域网同一时刻至多 1 条连接）
    private var pairingValue: String {
        let paired = ServerRegistry.servers.count
        if case .connected = session.mode {
            return String(localized: "\(paired) 台已配对 · 1 台在线")
        }
        return String(localized: "\(paired) 台已配对 · 0 台在线")
    }

    private var settingGroups: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            group("基础设置") {
                navRow(route: .model, icon: "cpu", title: "模型设置",
                       subtitle: nil, value: settings.value.model, identifier: "12-row-model")
                navRow(route: .appearance, icon: "circle.lefthalf.filled", title: "外观",
                       subtitle: nil, value: settings.value.appearance.label, identifier: "12-row-appearance")
                navRow(route: .language, icon: "globe", title: "语言",
                       subtitle: nil, value: settings.value.language, identifier: "12-row-language")
                toggleRow(icon: "bell", title: "通知", subtitle: "任务完成 / 待审批 / 失败本地推送",
                          isOn: Binding(
                            get: { settings.value.notificationsEnabled },
                            set: { newValue in
                                settings.update { $0.notificationsEnabled = newValue }
                                if newValue {
                                    Task {
                                        await NotificationService.shared.requestEnable()
                                        await refreshNotificationAuthorization()
                                    }
                                }
                            }),
                          identifier: "12-row-notify")
                if settings.value.notificationsEnabled && notificationAuthDenied {
                    HStack(spacing: T.sp2) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .font(.system(size: 13))
                            .foregroundColor(T.orange)
                        Text("系统通知权限已关闭，无法收到待审批与完成提醒")
                            .font(T.font(12))
                            .foregroundColor(T.text2)
                            .fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: T.sp2)
                        Button {
                            if let url = URL(string: UIApplication.openSettingsURLString) {
                                UIApplication.shared.open(url)
                            }
                        } label: {
                            Text("去系统设置开启")
                                .font(T.font(12, .semibold))
                                .foregroundColor(T.seal)
                                .frame(minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .accessibilityIdentifier("12-act-notify-open-settings")
                    }
                    .padding(.horizontal, T.sp3)
                    .padding(.vertical, T.sp1)
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("12-notify-denied-banner")
                }
                // P-09：流内思考过程与待办卡唯一入口（本地 AppSettings 与连接态桌面 setting.update 同步双写）
                toggleRow(icon: "brain", title: "显示思考过程", subtitle: "关闭时会话页每轮只保留首条思考（已连接时同步桌面端）",
                          isOn: Binding(
                            get: { settings.value.showThinkingProcess },
                            set: { newValue in
                                settings.update { $0.showThinkingProcess = newValue }
                                if case .connected = session.mode {
                                    let connection = session.connection
                                    Task {
                                        _ = try? await connection.call(
                                            "setting", "update",
                                            .json(.object(["messageStreamShowReasoning": .bool(newValue)])))
                                    }
                                }
                            }),
                          identifier: "12-row-thinking")
                toggleRow(icon: "list.checklist", title: "消息流显示待办卡", subtitle: "开启后 TodoWrite 工具卡在会话流内展开（已连接时同步桌面端）",
                          isOn: Binding(
                            get: { settings.value.showTodosInStream },
                            set: { newValue in
                                settings.update { $0.showTodosInStream = newValue }
                                if case .connected = session.mode {
                                    let connection = session.connection
                                    Task {
                                        _ = try? await connection.call(
                                            "setting", "update",
                                            .json(.object(["messageStreamShowTodos": .bool(newValue)])))
                                    }
                                }
                            }),
                          identifier: "12-row-stream-todos")
            }
            group("数据与统计") {
                navRow(route: .usage, icon: "chart.bar", title: "用量统计",
                       subtitle: String(localized: "连接后同步桌面用量"),
                       value: nil, identifier: "12-row-usage")
                navRow(route: .memory, icon: "brain", title: "记忆",
                       subtitle: String(localized: "连接后同步桌面记忆"),
                       value: nil, identifier: "12-row-memory")
                navRow(route: .projects, icon: "folder", title: "项目",
                       subtitle: String(localized: "侧栏项目与已移除项目（只读）"),
                       value: nil, identifier: "18-row-projects")
            }
            group("Agent 能力") {
                // P-09：空壳不可点「个性化」行已移除；钩子/自动归档与存储清理/IM Bot/诊断日志收归开发者模式
                navRow(route: .skills, icon: "wand.and.stars", title: "技能",
                       subtitle: String(localized: "连接后同步桌面技能"),
                       value: nil, identifier: "12-row-skills")
                navRow(route: .mcp, icon: "server.rack", title: "MCP",
                       subtitle: String(localized: "连接后同步桌面 MCP"),
                       value: nil, identifier: "12-row-mcp")
                navRow(route: .subagents, icon: "cpu", title: "子智能体",
                       subtitle: String(localized: "子智能体定义清单（只读）"),
                       value: nil, identifier: "26-row-subagents")
                navRow(route: .plugins, icon: "puzzlepiece.extension", title: "插件商店",
                       subtitle: nil, value: nil, badge: "New", identifier: "12-row-plugins")
                navRow(route: .automation, icon: "clock.badge.checkmark", title: "自动化",
                       subtitle: "定时任务与触发器", value: nil, badge: "Beta", identifier: "12-row-automation")
                navRow(route: .savedWorkflows, icon: "flowchart.fill", title: String(localized: "工作流库"),
                       subtitle: String(localized: "已保存工作流与最近运行"), value: nil, identifier: "12-row-workflows")
                navRow(route: .offPeakTasks, icon: "moon.stars", title: "错峰任务",
                       subtitle: String(localized: "低峰期排队的后台任务"), value: nil, identifier: "12-row-offpeak")
                navRow(route: .behaviorSettings, icon: "slider.horizontal.3", title: "行为设置",
                       subtitle: String(localized: "审批响应与提问自动继续（桌面侧）"),
                       value: nil, identifier: "12-row-behavior")
                navRow(route: .desktopSettings, icon: "desktopcomputer", title: "桌面设置",
                       subtitle: session.isConnected ? String(localized: "读取与修改远程 Agent 设置") : String(localized: "连接桌面端后可读写"),
                       value: nil, identifier: "12-row-desktop-settings")
            }
            // P-09：低频运维 / 开发者诊断项统一收归开发者模式（7 套 E2E 携带 -ZCodeDevMode 保持可见）
            if settings.effectiveDeveloperMode {
                group("开发者") {
                    navRow(route: .bots, icon: "app.badge.filled", title: "IM Bot",
                           subtitle: "微信 / 飞书 / Telegram 通道 · 桌面端托管",
                           value: nil, identifier: "12-row-bot")
                    navRow(route: .hooks, icon: "anchor", title: "钩子",
                           subtitle: String(localized: "任务生命周期钩子（只读）"),
                           value: nil, identifier: "24-row-hooks")
                    navRow(route: .autoArchive, icon: "archivebox", title: "自动归档",
                           subtitle: String(localized: "旧任务按保留时长自动归档（桌面侧设置）"),
                           value: nil, identifier: "12-row-auto-archive")
                    navRow(route: .diagnostics, icon: "stethoscope", title: "诊断与日志",
                           subtitle: "导出连接日志用于问题反馈", value: nil, identifier: "12-row-diagnostics")
                    toggleRow(icon: "hammer.fill", title: "开发者模式",
                              subtitle: "连接页显示手动输入 / 桌面端开启指引 / 令牌说明",
                              isOn: Binding(
                                get: { settings.value.developerMode },
                                set: { newValue in settings.update { $0.developerMode = newValue } }),
                              identifier: "12-row-dev-mode")
                }
            }
        }
    }

    @ViewBuilder
    func destination(for route: SettingsRoute) -> some View {
        switch route {
        case .model: ModelSettingsView()
        case .appearance: AppearanceSettingsView()
        case .language: LanguageSettingsView()
        case .serverAccount: ServerAccountConfigView()
        // P2 批次只读页（写面均维持 ReadOnlyGate 拦截）
        case .savedWorkflows:
            RemoteCapabilityListPage(capability: .savedWorkflows, title: String(localized: "工作流库"), icon: "flowchart.fill")
        case .offPeakTasks:
            RemoteCapabilityListPage(capability: .offPeak, title: "错峰任务", icon: "moon.stars")
        case .feedbackTickets:
            // HIDDEN(对齐修复): 入口行已隐藏，此分支不可达；switch 穷尽性无 default 且
            // SettingsRoute.feedbackTickets case 保留（防路由枚举连锁改动，隐藏入口 H1），故本分支留存编译
            RemoteCapabilityListPage(capability: .feedback, title: "反馈工单", icon: "ladybug")
        case .serverDetail: ServerDetailView()
        case .devices: DevicesPage() // G-034/G-059：真实连接态 + 多机切换，替换硬编码假在线
        case .bots: BotManagementView() // G-001：真实列表/运行态（桌面 botsService 读面），替换静态假数据
        case .usage: UsageStatsView() // G-041/G-042：App 用量真值 + 重置机会卡，替换演示占位
        case .memory:
            // G-011：连接态接桌面只读清单（listProjectMemories）；未连接路由未连接空态
            // （H9：原 GenericListPage 演示清单为假数据，已删）
            if session.isConnected {
                RemoteCapabilityListPage(capability: .memory, title: "记忆", icon: "brain")
            } else {
                NotConnectedCapabilityPage(icon: "brain", title: "记忆")
            }
        case .skills:
            // G-011：连接态接桌面技能目录只读读面（getSkillReferenceCatalog）；启停写面维持拦截
            if session.isConnected {
                RemoteCapabilityListPage(capability: .skills, title: "技能", icon: "wand.and.stars")
            } else {
                NotConnectedCapabilityPage(icon: "wand.and.stars", title: "技能")
            }
        case .mcp:
            // G-011：连接态接 MCP 服务器状态只读读面（listMcpServerStatuses）；启停写面维持拦截
            if session.isConnected {
                RemoteCapabilityListPage(capability: .mcp, title: "MCP", icon: "server.rack")
            } else {
                NotConnectedCapabilityPage(icon: "server.rack", title: "MCP")
            }
        case .plugins:
            // G-011：连接态接插件清单读面（listPlugins）；P3-11 卸载已接（长按菜单 +
            // 确认弹层，zcode-agent.uninstallPlugin 桌面代执行）；P3-11B 市场目录 +
            // 安装已接（getPluginsOverview availablePlugins + installPlugin 确认弹层）
            if session.isConnected {
                RemoteCapabilityListPage(capability: .plugins, title: "插件商店", icon: "puzzlepiece.extension")
            } else {
                NotConnectedCapabilityPage(icon: "puzzlepiece.extension", title: "插件商店")
            }
        case .automation: AutomationsView() // G-016：真实列表+运行历史（zcode-agent listAutomations），替换硬编码占位
        case .desktopSettings: DesktopSettingsPage() // P3-11C：settingService get/update（修改带确认弹层）
        case .autoArchive: AutoArchiveSettingsPage() // G43：自动归档（setting 频道两键）
        case .behaviorSettings: BehaviorSettingsPage() // G41：行为设置（setting 频道五键）
        // 027/024/026/018 四页（上游取证 2026-11-10；RemoteSettingsExtrasViews.swift）
        case .personalization: PersonalizationGuidePage() // web LocalOnlyPersonalizationHint 同口径，零服务调用
        case .hooks: HooksPage() // hooks.loadHooks 只读清单（saveHooks 写面 gate 拦截）
        case .subagents: SubagentsPage() // subagents.list 只读清单（写面 gate 拦截）
        case .projects: ProjectsPage() // project.readTree 只读第一波（写面暂不接）
        case .diagnostics: DiagnosticsExportView() // G-061
        }
    }

    private func group<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            // G-007：String 参传入时 Text(_ String) 不查本地化表——包装 LocalizedStringKey
            // 恢复 xcstrings 查表（navRow 同口径；「开发者」等新分组与既有 en 条目依赖）
            Text(LocalizedStringKey(title))
                .font(T.font(12, .semibold))
                .foregroundColor(T.text3)
                .padding(.leading, 2)
            VStack(spacing: 0) {
                content()
            }
            .background(T.bgCard)
            .clipShape(RoundedRectangle(cornerRadius: T.rL))
            // 卡面与纸底同值（T.bg == T.bgCard），层次靠单层 1pt 墨描边
            .overlay(RoundedRectangle(cornerRadius: T.rL).stroke(T.border, lineWidth: 1))
        }
    }

    private func navRow(route: SettingsRoute, icon: String, title: String,
                        subtitle: String?, value: String?, badge: String? = nil,
                        identifier: String) -> some View {
        Button {
            navigateTo(route)
        } label: {
            rowContent(icon: icon, title: title, subtitle: subtitle) {
                if let badge {
                    StatusPill(text: badge, kind: .tag, compact: true)
                }
                if let value {
                    Text(value)
                        .font(T.font(12))
                        .foregroundColor(T.text3)
                        .lineLimit(1)
                }
                Image(systemName: "chevron.right")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(T.text3)
            }
        }
        .accessibilityIdentifier(identifier)
    }

    private func inlineInfoRow(icon: String, title: String, subtitle: String,
                               identifier: String) -> some View {
        HStack(spacing: T.sp2) {
            rowLeading(icon: icon)
            VStack(alignment: .leading, spacing: 2) {
                Text(LocalizedStringKey(title))
                    .font(T.font(15))
                    .foregroundColor(T.text)
                Text(LocalizedStringKey(subtitle))
                    .font(T.font(12))
                    .foregroundColor(T.text3)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, T.sp3)
        .padding(.vertical, T.sp2)
        .frame(minHeight: 48)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(identifier)
    }

    private func toggleRow(icon: String, title: String, subtitle: String,
                           isOn: Binding<Bool>, identifier: String) -> some View {
        HStack(spacing: T.sp2) {
            rowLeading(icon: icon)
            VStack(alignment: .leading, spacing: 1) {
                // G-007：包装 LocalizedStringKey 恢复 xcstrings 查表（navRow 同口径）
                Text(LocalizedStringKey(title)).font(T.font(15)).foregroundColor(T.text)
                Text(LocalizedStringKey(subtitle))
                    .font(T.font(12))
                    .foregroundColor(T.text3)
                    .lineLimit(1)
            }
            Spacer()
            Toggle("", isOn: isOn)
                .labelsHidden()
                .tint(T.seal)
        }
        .padding(.horizontal, T.sp3)
        .frame(minHeight: 48)
        .accessibilityIdentifier(identifier)
    }

    @ViewBuilder
    private func rowContent<Trailing: View>(icon: String, title: String,
                                            subtitle: String?, @ViewBuilder trailing: () -> Trailing) -> some View {
        HStack(spacing: T.sp2) {
            rowLeading(icon: icon)
            VStack(alignment: .leading, spacing: 1) {
                // G-007：title/subtitle 经 String 参传入时 Text(_ String) 不查本地化表——
                // 包装 LocalizedStringKey 恢复 xcstrings 查表（zh-Hans 源语言查表回退键原文，
                // zh 断言不变；en 态命中 en 列）
                Text(LocalizedStringKey(title))
                    .font(T.font(15))
                    .foregroundColor(T.text)
                if let subtitle {
                    Text(LocalizedStringKey(subtitle))
                        .font(T.font(12))
                        .foregroundColor(T.text3)
                        .lineLimit(1)
                }
            }
            Spacer()
            trailing()
        }
        .padding(.horizontal, T.sp3)
        .frame(minHeight: 48)
    }

    /// 行首图标（带兜底）：`Image(systemName:)` 对**无效符号名静默渲染空白**——
    /// 用户看到的「部分配置项没有图标」就是几行符号名在当前系统版本不存在
    /// （2026-11-25 报障）。这里校验后兜底到通用字形，并把失效名落 diag 便于替换。
    private func rowLeading(icon: String) -> some View {
        Group {
            if UIImage(systemName: icon) != nil {
                Image(systemName: icon)
            } else {
                Image(systemName: "circle.grid.2x2")
                    .onAppear {
                        guard UserDefaults.standard.string(forKey: "diag.wf.mode") != nil else { return }
                        var seen = UserDefaults.standard.stringArray(forKey: "diag.settings.badIcons") ?? []
                        if !seen.contains(icon) {
                            seen.append(icon)
                            UserDefaults.standard.set(seen, forKey: "diag.settings.badIcons")
                        }
                    }
            }
        }
        .font(.system(size: 14))
        .foregroundColor(T.accentText)
        .frame(width: 30)
    }
}

// MARK: - 模型设置（真实持久化）

struct ModelSettingsView: View {
    @Environment(AppSettingsModel.self) private var settings
    @Environment(\.conversationStore) private var conversationStore
    @Environment(AppSession.self) private var session
    /// 连接态：模型清单与当前绑定来自桌面 model-selection 通道（与桌面列表一致），
    /// 列表**只读展示**（H12：绑定由桌面端决定，切换入口在会话输入区）；
    /// 未连接/演示回退本地缺省清单（离线偏好，可点选本地落态）。
    @State private var remoteModels: [String] = []
    @State private var remoteActiveModel: String?
    @State private var usedRemoteList = false
    /// H12 连接态只读行的点按提示（2026-10-08 用户复报「模型也不能切换」：静默
    /// 不响应观感即死交互——上游 model-selection 频道只有读面（providerFacadeServices.ts
    /// :95-98 getView+onDidChange），桌面默认绑定走本地配置文件（NodeModelSelectionConfig
    /// Repository）无远程写接口；会话输入区模型胶囊（switchModelConfig 会话级）才是
    /// 真实切换面，点按一行提示引导）
    @State private var modelTapHint: String?
    @State private var modelTapHintClear: Task<Void, Never>?

    /// P3-11B 供应商连接态行（provider-settings.getView 只读投影）：全部 provider 的
    /// accountState.availability（available|unavailable|unknown）+ unavailableReason
    /// （web 消费点 providers[].accountState?.availability === 'available' 等，bundle
    /// 逆向 N8/JHt 映射模型）。只读展示，写面（personal provider 增删改）维持拦截。
    struct ProviderConnection: Identifiable {
        let providerId: String
        /// 桌面回执展示名（【实证·上游仓 provider/facades.ts:149-151】
        /// ProviderSettingsProviderView extends Pick<ProviderConfigRule, "providerName"|"templateId">；
        /// 缺席 = 走内置 id 中文映射，再缺席原样 id——2026-10-08 用户报障「供应商没翻译」）
        let providerName: String?
        let availability: String?
        let unavailableReason: String?
        var id: String { providerId }
    }

    @State private var providerRows: [ProviderConnection] = []
    @State private var providerLoadFailed = false
    @State private var providersLoaded = false

    private let fallbackModels = ["GLM-5.3", "GLM-5", "GLM-4.7"]

    private var models: [String] { usedRemoteList && !remoteModels.isEmpty ? remoteModels : fallbackModels }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: T.sp4) {
                section("模型") {
                    ForEach(models, id: \.self) { item in
                        if usedRemoteList {
                            // H12（U-8）：连接态列表只读展示——模型绑定由桌面端决定；
                            // 上游无远程写接口（见 modelTapHint 注释），点按一行提示
                            // 引导到会话输入区（原「视觉不动、不响应」改显式反馈）
                            Button {
                                showModelTapHint()
                            } label: {
                                HStack {
                                    Text(item)
                                        .font(T.font(15, .medium))
                                        .foregroundColor(isActiveModel(item) ? T.text : T.text2)
                                    Spacer()
                                    if isActiveModel(item) {
                                        Image(systemName: "checkmark")
                                            .font(.system(size: 13, weight: .bold))
                                            .foregroundColor(T.accent)
                                    }
                                }
                                .padding(.horizontal, T.sp3)
                                .frame(minHeight: 48)
                            }
                            .accessibilityIdentifier("12-model-\(item)")
                        } else {
                            Button {
                                settings.update { $0.model = item }
                            } label: {
                                HStack {
                                    Text(item)
                                        .font(T.font(15, .medium))
                                        .foregroundColor(T.text)
                                    Spacer()
                                    if isActiveModel(item) {
                                        Image(systemName: "checkmark")
                                            .font(.system(size: 13, weight: .bold))
                                            .foregroundColor(T.accent)
                                    }
                                }
                                .padding(.horizontal, T.sp3)
                                .frame(minHeight: 48)
                            }
                            .accessibilityIdentifier("12-model-\(item)")
                        }
                    }
                }
                // H12：状态说明行——连接态声明绑定权威源；未连接态声明本地偏好语义
                Text(usedRemoteList
                     ? String(localized: "当前绑定由桌面端决定 · 在会话输入区切换模型")
                     : String(localized: "离线偏好，连接后以桌面清单为准"))
                    .font(T.font(12))
                    .foregroundColor(T.text3)
                // H12 点按提示（3s 自动清除，ChatView switchHint 同款口径）
                if let modelTapHint {
                    Text(modelTapHint)
                        .font(T.font(12))
                        .foregroundColor(T.orange)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityIdentifier("12-model-tap-hint")
                }
                // P3-11B 供应商连接状态（provider-settings.getView 只读；连接态呈现）
                if session.isConnected {
                    providerConnectionSection
                }
                // P-09：已连接态隐藏仅写本地偏好的误导性思考等级分段器，明确引导至会话输入区按会话切换
                if session.isConnected || usedRemoteList {
                    section("思考等级") {
                        HStack(spacing: T.sp2) {
                            Image(systemName: "brain")
                                .font(.system(size: 14))
                                .foregroundColor(T.accentText)
                                .frame(width: 24)
                            Text(String(localized: "思考等级按会话独立生效，请在会话输入框底部点思考胶囊切换（新建会话时亦可在表单中预设）。"))
                                .font(T.font(13))
                                .foregroundColor(T.text2)
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: 0)
                        }
                        .padding(T.sp3)
                        .accessibilityIdentifier("12-thought-per-session-hint")
                    }
                } else {
                    section("思考等级") {
                        ZSegmentedPicker(
                            items: ThoughtLevel.allCases,
                            label: \.label,
                            selection: Binding(
                                get: { settings.value.thoughtLevel },
                                set: { newValue in settings.update { $0.thoughtLevel = newValue } }),
                            identifierPrefix: "12-seg-thought")
                    }
                    Text("思考等级越高，Agent 推理越深入，但响应更慢、额度消耗更快。")
                        .font(T.font(12))
                        .foregroundColor(T.text3)
                }
            }
            .padding(T.sp4)
        }
        .background(T.bg)
        .navigationTitle("模型设置")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: ObjectIdentifier(conversationStore)) {
            guard let remote = conversationStore as? RemoteConversationStore,
                  let info = await remote.modelSelectionView(), !info.models.isEmpty else {
                remoteModels = []
                remoteActiveModel = nil
                usedRemoteList = false
                return
            }
            remoteModels = info.models
            remoteActiveModel = info.activeModel
            usedRemoteList = true
        }
        // 连接态变化时重取（task(id:) 首次出现即执行；避免开页未连接→随后连接停在加载态）
        .task(id: session.isConnected) { await loadProviderConnections() }
    }

    /// 只读模型行点按提示（3s 自动清除；ChatView showSwitchHint 同款口径）
    private func showModelTapHint() {
        modelTapHintClear?.cancel()
        modelTapHint = String(localized: "连接态由桌面端绑定 · 请在会话输入区点模型胶囊切换")
        modelTapHintClear = Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { modelTapHint = nil }
        }
    }

    // MARK: P3-11B 供应商连接状态（provider-settings.getView 只读面）

    /// provider-settings 频道 getView 无参调用（web providerSettingsService.getView()
    /// 同参；gate 该频道仅拦写命令，读面放行）。回执 providers[] 键组【移植·bundle 逆向】：
    /// {providerId, providerName?, enabled?, executable?, accountState?: {availability,
    /// unavailableReason?, connectionKey?, current?}, effectiveConfig: {access…}, …}——
    /// 移动端只读消费 providerId + accountState 两键，缺键宽容（无 accountState = 未知态）。
    private func loadProviderConnections() async {
        let connection = session.connection
        guard connection.isActive else {
            providerRows = []
            providerLoadFailed = false
            providersLoaded = false
            return
        }
        do {
            let result = try await connection.call("provider-settings", "getView", .undefined)
            providerRows = (result.jsonValue?["providers"]?.arrayValue ?? []).compactMap { item in
                guard let d = item.objectValue,
                      let providerId = d["providerId"]?.stringValue else { return nil }
                let state = d["accountState"]?.objectValue
                return ProviderConnection(
                    providerId: providerId,
                    providerName: d["providerName"]?.stringValue,
                    availability: state?["availability"]?.stringValue,
                    unavailableReason: state?["unavailableReason"]?.stringValue)
            }
            providerLoadFailed = false
            providersLoaded = true
        } catch {
            // 读面失败态：清空 + 失败标记（section 呈如实文案，不臆造连接态）
            providerRows = []
            providerLoadFailed = true
            providersLoaded = true
        }
    }

    /// availability 原值 → 胶囊（web 三值词表：available/unavailable/unknown）
    private static func availabilityPill(_ provider: ProviderConnection) -> StatusPill {
        switch provider.availability {
        case "available":
            return StatusPill(text: String(localized: "可用"), kind: .done, compact: true)
        case "unavailable":
            return StatusPill(text: String(localized: "不可用"), kind: .err, compact: true)
        default: // "unknown" / accountState 缺席
            return StatusPill(text: String(localized: "未知"), kind: .wait, compact: true)
        }
    }

    /// 供应商行展示名回退序：providerName（桌面权威）→ 内置 id 中文映射 → 原样 id。
    /// 内置六 id【实证·上游仓 shared/src/model-provider-types.ts:7-14 BUILTIN_MODEL_
    /// PROVIDER_IDS】；品牌词逐字取自 id（zai→Z.ai、bigmodel→BigModel），档位词与
    /// 模型面板套餐分组（parseModelSelectionView planName）同口径
    static func providerDisplayName(_ provider: ProviderConnection) -> String {
        // trim 判空与上游同语义（config-service.ts:204 providerName?.trim() || null——
        // 空白串视同缺席，防止旧数据残留空白名）
        if let name = provider.providerName?.trimmingCharacters(in: .whitespaces), !name.isEmpty {
            return name
        }
        switch provider.providerId {
        case "account:zai-individual-coding-plan":
            return String(localized: "Z.ai 个人套餐")
        case "account:zai-team-coding-plan":
            return String(localized: "Z.ai 团队套餐")
        case "account:zai-start-plan":
            return String(localized: "Z.ai 体验套餐")
        case "account:bigmodel-individual-coding-plan":
            return String(localized: "BigModel 个人套餐")
        case "account:bigmodel-team-coding-plan":
            return String(localized: "BigModel 团队套餐")
        case "account:bigmodel-start-plan":
            return String(localized: "BigModel 体验套餐")
        default:
            return provider.providerId
        }
    }

    /// 拒因中文化（【实证·上游仓 shared/src/account-provider-state.ts:7-11】
    /// accountProviderUnavailableReasonSchema 四值；credential-failed 语义=凭据获取/
    /// 校验失败，不能据此断言 OAuth 已失效——注释逐字）；未知值原样透出（宽容解析
    /// ≠协议事实，§4.3）
    static func unavailableReasonText(_ reason: String?) -> String? {
        switch reason {
        case "not-authenticated":
            return String(localized: "未认证")
        case "not-connected":
            return String(localized: "未连接")
        case "credential-failed":
            return String(localized: "凭据校验失败")
        case "not-entitled":
            return String(localized: "未订阅该套餐")
        default:
            return reason
        }
    }

    @ViewBuilder
    private var providerConnectionSection: some View {
        section("供应商连接状态") {
            if !providerRows.isEmpty {
                ForEach(providerRows) { provider in
                    HStack(spacing: T.sp2) {
                        Image(systemName: "checkmark.seal")
                            .font(.system(size: 14))
                            .foregroundColor(T.accentText)
                            .frame(width: 30)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(Self.providerDisplayName(provider))
                                .font(T.font(15))
                                .foregroundColor(T.text)
                                .lineLimit(1)
                            if let reason = Self.unavailableReasonText(provider.unavailableReason),
                               !reason.isEmpty {
                                Text(reason)
                                    .font(T.font(12))
                                    .foregroundColor(T.text3)
                                    .lineLimit(1)
                            }
                        }
                        Spacer()
                        Self.availabilityPill(provider)
                    }
                    .padding(.horizontal, T.sp3)
                    .frame(minHeight: 48)
                    .accessibilityIdentifier("12-provider-row-\(provider.providerId)")
                }
            } else if providersLoaded, providerLoadFailed {
                Text(String(localized: "供应商连接状态读取失败 · 下拉或稍后重进本页重试"))
                    .font(T.font(12))
                    .foregroundColor(T.red)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(T.sp3)
                    .accessibilityIdentifier("12-provider-failed")
            } else if providersLoaded {
                Text(String(localized: "桌面端未返回供应商清单"))
                    .font(T.font(12))
                    .foregroundColor(T.text3)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(T.sp3)
                    .accessibilityIdentifier("12-provider-empty")
            } else {
                HStack(spacing: T.sp2) {
                    ProgressView().scaleEffect(0.7)
                    Text(String(localized: "正在读取供应商状态…"))
                        .font(T.font(12))
                        .foregroundColor(T.text3)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(T.sp3)
                .accessibilityIdentifier("12-provider-loading")
            }
        }
    }

    /// 连接态打勾以桌面绑定为准；本地偏好仅用于演示/离线回退清单
    private func isActiveModel(_ item: String) -> Bool {
        if usedRemoteList, let active = remoteActiveModel {
            return item == active
        }
        return settings.value.model == item
    }

    @ViewBuilder
    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            Text(title).font(T.font(12, .semibold)).foregroundColor(T.text3).padding(.leading, 2)
            VStack(spacing: 0) { content() }
                .background(T.bgCard)
                .clipShape(RoundedRectangle(cornerRadius: T.rL))
        }
    }
}

// MARK: - 外观设置（即时生效 + 持久化）

/// G42 残面 代码预览设置区（web settingsCodePreview.tsx:121-253 移动端同构——
/// fontSizePx 12–20 档 slider + 行号/换行两 Switch；主题双键 TinySyntax 无 shiki
/// 主题面不投影，登记差异。持久 = CodePreviewSettings（web 同词面键））。
struct CodePreviewSettingsSection: View {
    @State private var values = CodePreviewSettings.read()

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            Text("代码预览")
                .font(T.font(13, .semibold))
                .foregroundColor(T.text)
                .padding(.top, T.sp2)
            HStack {
                Text(String(localized: "预览字号"))
                    .font(T.font(13))
                    .foregroundColor(T.text)
                Spacer()
                Text("\(Int(values.fontSizePx)) px")
                    .font(T.mono(12))
                    .foregroundColor(T.text2)
                    .accessibilityIdentifier("12-code-preview-px")
            }
            Slider(
                value: Binding(
                    get: { values.fontSizePx },
                    set: { newValue in
                        values.fontSizePx = newValue.rounded()
                        CodePreviewSettings.write(values)
                    }),
                in: 12...20,
                step: 1)
                .accessibilityIdentifier("12-code-preview-size-slider")
            Toggle(String(localized: "显示行号"), isOn: Binding(
                get: { values.showLineNumbers },
                set: { newValue in
                    values.showLineNumbers = newValue
                    CodePreviewSettings.write(values)
                }))
                .font(T.font(13))
                .foregroundColor(T.text)
                .tint(T.seal)
                .accessibilityIdentifier("12-code-preview-line-numbers")
            Toggle(String(localized: "长行换行"), isOn: Binding(
                get: { values.wrapLongLines },
                set: { newValue in
                    values.wrapLongLines = newValue
                    CodePreviewSettings.write(values)
                }))
                .font(T.font(13))
                .foregroundColor(T.text)
                .tint(T.seal)
                .accessibilityIdentifier("12-code-preview-wrap")
        }
    }
}

struct AppearanceSettingsView: View {
    @Environment(AppSettingsModel.self) private var settings

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: T.sp4) {
                // P-09：外观页仅保留一套干净的浅色/深色/跟随系统单选列表（移除冗余分段控件），保留 12-appearance-* 锚点
                VStack(spacing: 0) {
                    ForEach(Array(AppearanceMode.allCases.enumerated()), id: \.element.id) { index, mode in
                        Button {
                            settings.update { $0.appearance = mode }
                        } label: {
                            HStack {
                                Text(mode.label)
                                    .font(T.font(15, .medium))
                                    .foregroundColor(T.text)
                                Spacer()
                                if settings.value.appearance == mode {
                                    Image(systemName: "checkmark")
                                        .font(.system(size: 13, weight: .bold))
                                        .foregroundColor(T.accent)
                                }
                            }
                            .padding(.horizontal, T.sp3)
                            .frame(minHeight: 48)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("12-appearance-\(mode.rawValue)")
                        if index < AppearanceMode.allCases.count - 1 {
                            Divider().overlay(T.border)
                        }
                    }
                }
                .background(T.bgCard)
                .clipShape(RoundedRectangle(cornerRadius: T.rL))
                .overlay(RoundedRectangle(cornerRadius: T.rL).stroke(T.border, lineWidth: 1))
                Text("默认使用浅色主题；选择「跟随系统」后随系统深浅变化即时换肤，选择固定档则始终保持该主题。")
                    .font(T.font(12))
                    .foregroundColor(T.text3)
                // F9：界面字号（12–20 px，默认 14 px；写入 UiFontSize.px 实时刷新全端）
                UiFontSizeSettingsSection()
                // G42 残面：代码预览设置（web codePreviewSettings 三键——字号/行号/换行；
                // 本地偏好同词面，主题双键 TinySyntax 无 shiki 面不投影）
                CodePreviewSettingsSection()
            }
            .padding(T.sp4)
        }
        .background(T.bg)
        .navigationTitle("外观")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// F9：界面字号设置卡（对齐 Android AppearanceScreen 与上游 uiFontSize.ts 12–20px 默认 14px）
private struct UiFontSizeSettingsSection: View {
    private let choices: [Int] = [12, 13, 14, 16, 18, 20]
    @State private var selectedPx: Int = Int(UiFontSize.px.rounded())

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            HStack {
                Text(String(localized: "界面字号"))
                    .font(T.font(13, .semibold))
                    .foregroundColor(T.text2)
                Spacer()
                Text("\(selectedPx) px")
                    .font(T.mono(12))
                    .foregroundColor(T.text3)
            }
            HStack(spacing: T.sp1) {
                ForEach(choices, id: \.self) { px in
                    Button {
                        selectedPx = px
                        UiFontSize.px = CGFloat(px)
                    } label: {
                        Text("\(px)")
                            .font(T.mono(12, selectedPx == px ? .semibold : .regular))
                            .foregroundColor(selectedPx == px ? T.onAccent : T.text2)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(selectedPx == px ? T.accent : T.bgInput)
                            .clipShape(RoundedRectangle(cornerRadius: T.rS))
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("12-ui-font-size-\(px)")
                }
            }
        }
    }
}

// MARK: - 语言设置（G-008→P1 语言适配：真实切换链路——偏好持久化到 UserDefaults
// AppleLanguages，iOS 在下次启动时按其构建 Bundle 语言；修改后提示重启生效。
// 文案本地化由 Localizable.xcstrings（zh-Hans 源 + en）承载，跟随系统为默认。）

/// 应用语言偏好（AppleLanguages 持久化口径；system = 移除覆盖键，跟随系统）
enum AppLanguagePreference: String, CaseIterable, Identifiable {
    case system
    case zhHans = "zh-Hans"
    case english = "en"
    var id: String { rawValue }

    var label: String {
        switch self {
        case .system: return String(localized: "跟随系统")
        case .zhHans: return String(localized: "简体中文")
        case .english: return "English"
        }
    }

    static func current() -> AppLanguagePreference {
        if let first = UserDefaults.standard.stringArray(forKey: "AppleLanguages")?.first {
            if first.hasPrefix("zh") { return .zhHans }
            if first.hasPrefix("en") { return .english }
        }
        return .system
    }
}

struct LanguageSettingsView: View {
    @Environment(AppSettingsModel.self) private var settings
    @State private var selection: AppLanguagePreference = AppLanguagePreference.current()
    @State private var needsRestart = false

    /// 当前生效语言（AppleLanguages 覆盖优先，否则系统首选语言）
    private var effectiveLanguageLabel: String {
        let preferred = Locale.preferredLanguages.first ?? "zh-Hans"
        if preferred.hasPrefix("zh") { return String(localized: "简体中文") }
        if preferred.hasPrefix("en") { return "English" }
        return preferred
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: T.sp3) {
                VStack(spacing: 0) {
                    HStack(spacing: T.sp2) {
                        Image(systemName: "globe")
                            .font(.system(size: 14))
                            .foregroundColor(T.accentText)
                            .frame(width: 30)
                        Text("当前界面语言")
                            .font(T.font(15))
                            .foregroundColor(T.text)
                        Spacer()
                        Text(effectiveLanguageLabel)
                            .font(T.font(14, .semibold))
                            .foregroundColor(T.accentText)
                    }
                    .padding(.horizontal, T.sp3)
                    .frame(minHeight: 48)
                    .accessibilityIdentifier("12-language-system")
                }
                .background(T.bgCard)
                .clipShape(RoundedRectangle(cornerRadius: T.rL))

                VStack(spacing: 0) {
                    ForEach(AppLanguagePreference.allCases) { option in
                        Button {
                            apply(option)
                        } label: {
                            HStack {
                                Text(option.label)
                                    .font(T.font(15, .medium))
                                    .foregroundColor(T.text)
                                Spacer()
                                if selection == option {
                                    Image(systemName: "checkmark")
                                        .font(.system(size: 13, weight: .bold))
                                        .foregroundColor(T.accent)
                                }
                            }
                            .padding(.horizontal, T.sp3)
                            .frame(minHeight: 48)
                        }
                        .accessibilityIdentifier("12-language-\(option.rawValue)")
                    }
                }
                .background(T.bgCard)
                .clipShape(RoundedRectangle(cornerRadius: T.rL))

                if needsRestart {
                    HStack(spacing: T.sp2) {
                        Image(systemName: "arrow.triangle.2.circlepath")
                            .font(.system(size: 12))
                            .foregroundColor(T.orange)
                        Text("语言将在重启应用后完全生效")
                            .font(T.font(12, .semibold))
                            .foregroundColor(T.orange)
                        Spacer()
                    }
                    .padding(T.sp3)
                    .background(T.orangeDim)
                    .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    .accessibilityIdentifier("12-language-restart-hint")
                }

                VStack(alignment: .leading, spacing: T.sp2) {
                    Text("界面语言跟随系统")
                        .font(T.font(13, .semibold))
                        .foregroundColor(T.text3)
                    Text("默认随 iOS 系统语言自动切换（简体中文 / English）。选择固定语言后，朱批 将始终以该语言显示（重启生效）；文案覆盖范围见版本说明。")
                        .font(T.font(12))
                        .foregroundColor(T.text2)
                        .lineSpacing(4)
                }
                .padding(T.sp3)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(T.bgCard)
                .clipShape(RoundedRectangle(cornerRadius: T.rL))
            }
            .padding(T.sp4)
        }
        .background(T.bg)
        .navigationTitle("语言")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func apply(_ option: AppLanguagePreference) {
        guard option != selection else { return }
        selection = option
        switch option {
        case .system:
            UserDefaults.standard.removeObject(forKey: "AppleLanguages")
        case .zhHans:
            UserDefaults.standard.set(["zh-Hans"], forKey: "AppleLanguages")
        case .english:
            UserDefaults.standard.set(["en"], forKey: "AppleLanguages")
        }
        // 同步既有偏好字段（语言页展示 + 兼容旧存档语义；现已有本页消费点）
        let display = switch option {
        case .system: "跟随系统"
        case .zhHans: "简体中文"
        case .english: "English"
        }
        settings.update { $0.language = display }
        needsRestart = true
        UINotificationFeedbackGenerator().notificationOccurred(.success)
    }
}

// MARK: - 能力页未连接空态（H9：记忆/技能/MCP/插件商店四处复用；UsageStatsView 先例同构）

struct NotConnectedCapabilityPage: View {
    @Environment(AppSession.self) private var session
    let icon: String
    let title: String

    var body: some View {
        ScrollView {
            EmptyStateView(
                icon: icon,
                title: String(localized: "未连接桌面端"),
                detail: String(localized: "连接后可查看桌面端的\(title)"),
                cta: String(localized: "连接桌面端"),
                ctaAction: { session.requestConnectFlow(editTokenOnly: false) },
                ctaIdentifier: "12-cap-act-connect")
                .padding(.top, 96)
        }
        .scrollIndicators(.hidden)
        .background(T.bg)
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .accessibilityIdentifier("12-not-connected")
    }
}
