import SwiftUI
import os
import Network

// MARK: - 桌面端只读信息模型（oauth / usage-stats 投影）

/// 桌面端 OAuth 登录展示态：provider 名单 + 当前 provider + 登录用户/过期态。
/// 纯只读（boundaryNotes ① 安全面）；不消费桌面凭据本体。
struct DesktopOAuthInfo: Equatable {
    var providers: [String] = []
    var activeProvider: String?
    var authenticated = false
    var requiresReauthentication = false
    var userName: String?
    var userHandle: String?
}

/// Coding Plan 用量只读投影（SettingsView 用户卡连接态数据源；无数据 UI 不渲染
/// 进度条与百分比——H10，不再回退演示值）
struct CodingPlanUsageInfo: Equatable {
    var percentRemaining: Double?
    var used: Int?
    var limit: Int?
    var unitText: String?
    var resetsAtText: String?
    /// 全部额度窗口（getCodingPlanUsageSnapshot quota.limits：5 小时/每周/每月；
    /// 此前只取首个窗口导致「额度不正确」且缺 5h/周/月分窗与重置时间）
    var windows: [CodingPlanQuotaWindow] = []
    /// 重置卡（getCodingPlanResetStatus；nil = 未取到）
    var resetCards: CodingPlanResetCards?
}

/// 重置卡信息（2026-10-05 取证：availableFiveHourResets/availableWeekResets 数组 +
/// latestFiveHourResetHistory/latestWeekResetHistory.usedAt + hasUnreadHistory）
struct CodingPlanResetCards: Equatable {
    var fiveHourCount: Int = 0
    var weekCount: Int = 0
    /// 最早过期（5 小时卡组）——功能上 5h/周卡分别作用于对应窗口，分开展示
    var fiveHourEarliestText: String?
    /// 最早过期（周卡组）
    var weekEarliestText: String?
    /// 最近一次使用（5h 窗）
    var lastFiveHourUsedText: String?
    /// 最近一次使用（周窗）
    var lastWeekUsedText: String?
}

/// 单个额度窗口（level 词表宽容映射：five-hour/weekly/monthly）
struct CodingPlanQuotaWindow: Equatable, Identifiable {
    var level: String
    var label: String
    var used: Int?
    var limit: Int?
    var unit: String?
    var percentUsed: Double?
    var resetsAtText: String?
    /// id 用 label（同 type 的两个窗——5 小时/每周都叫 TOKENS_LIMIT——level 作 id
    /// 会触发 SwiftUI 重复 id 双渲染：第二行被画成第一行，用户见「两个 5 小时」）
    var id: String { label.isEmpty ? level : label }

    /// 剩余比例（0~1；无 percentage 时由 used/limit 推导）
    var percentRemaining: Double? {
        if let percentUsed {
            return max(0, min(1, 1 - percentUsed / 100))
        }
        guard let used, let limit, limit > 0 else { return nil }
        return max(0, min(1, Double(limit - used) / Double(limit)))
    }
}

/// 套餐权益条目（usage-stats.getEntitlementSnapshot 的 subscription.details[] 元素；
/// web $Fe 同构：productName 为主名，expireTime 已过期的条目过滤不展示）
struct CodingPlanEntitlement: Equatable, Identifiable {
    var name: String
    /// 数值/额度文案（web 回执无此层，恒 nil；保留渲染位）
    var value: String?
    var detail: String?
    var id: String { name }
}

/// 套餐权益快照（P3-9 额度页；2026-10-06 按 web 口径重写——审查报告 B-5）：
/// nil = 调用失败/未连接（UI 诚实降级）；noPlan = 未订阅套餐（web 空态判定）；
/// entitlements 空 = 调用成功但无在期订阅条目（UI 不渲染子块）
struct CodingPlanEntitlementInfo: Equatable {
    /// 套餐档位（web IAt 同构：quota.level 优先，回落 subscription.details[0].productName）
    var tier: String?
    var entitlements: [CodingPlanEntitlement] = []
    /// unavailableReason === "no_plan"（未订阅套餐——web 空态文案口径）
    var noPlan = false
    /// 其他不可用原因（not_configured/not_authenticated/unavailable 等；noPlan 时冗余）
    var unavailableReason: String?
    /// 顶层 remaining（web 仅做在场判定；单位语义未取证，原样字符串透出）
    var remainingText: String?
    /// mcpQuota.aggregate 原始形态（§11.2：MCP 配额只在 entitlement 快照——
    /// usage-stats.ts:80-86/269-280 实证 usage 快照无此键；web 消费
    /// resolveMcpQuotaLimit(effectiveEntitlementSnapshot)。供 usage 窗口
    /// 合并阶段造「ZCode MCP」行）
    var mcpQuotaAggregate: JSONValue? = nil
}

/// 使用统计快照（usage-stats.getAppUsageSnapshot；桌面「使用统计」页同源数据）
struct AppUsageInfo: Equatable {
    var summary: AppUsageSummary
    var models: [AppUsageModelSlice]
    var daily: [AppUsageDailyPoint]
    var tools: [AppUsageToolStat]
}

struct AppUsageSummary: Equatable {
    var totalTokens: Double?
    var peakDayTokens: Double?
    var longestSessionMs: Int?
    var currentStreakDays: Int?
    var longestStreakDays: Int?
    var totalSessions: Int?
    var totalTurns: Int?
    var activeDays: Int?
    var cacheHitRate: Double?
    var favoriteModelId: String?
    var favoriteModelShare: Double?
}

/// 模型用量占比（桌面 donut 的移动端等价呈现：占比条 + 百分比）
struct AppUsageModelSlice: Equatable, Identifiable {
    var modelId: String
    var totalTokens: Double
    var share: Double?
    var id: String { modelId }
}

/// 每日各模型 token（趋势折线数据点；date=yyyy-MM-dd）
struct AppUsageDailyPoint: Equatable {
    var date: String
    var byModel: [String: Double]
}

/// 工具调用统计
struct AppUsageToolStat: Equatable, Identifiable {
    var toolName: String
    var callCount: Int
    var avgDurationMs: Double
    var errorRate: Double?
    var id: String { toolName }
}

/// 会话排队消息（桌面 composer 上方的 pending 队列；state.queue 同源投影）
struct RemoteQueueItem: Equatable, Identifiable {
    /// queueItemId（sendQueuedNow/editQueueItem/deleteQueueItem/reorderQueueItem 的定位键）
    var id: String
    var text: String
    /// delivery.admitted（"queue"=排队等待 / "guide"=引导模式待发）
    var admitted: String?
    /// 排队项种类（"/compact" compact 队列项角标）
    var isCompact: Bool = false
    /// 附带文件名列表（web ConversationQueuePanel 附件名预览）
    var attachmentNames: [String] = []
    /// 编辑锁（CLI 内存权威【实证·上游仓 snapshot.ts:218-227】：冻结期间该项不能
    /// 删除/重排/立即发送，自动续跑停在该项前；缺省 = 未锁。editorId 标识单个
    /// 编辑器实例（clientId 同设备多窗口共享，不能单独作为锁归属））
    var editLock: QueueItemEditLock?

    var isGuide: Bool { admitted == "guide" }
    /// 锁定判定（web ConversationQueuePanel editLocked 同口径：有 editLock 即锁定行，
    /// 归属由 UI 层按 editorId + 本端编辑态细分 self/other）
    var isEditLocked: Bool { editLock != nil }
}

/// 队列项编辑锁（snapshot.ts:220-227 strict 三键；inputOrigin 由 Host 注入仅展示用）
struct QueueItemEditLock: Equatable {
    var editorId: String
    var clientId: String
    var inputOrigin: String?
}

struct ConversationQueueInfo: Equatable {
    var items: [RemoteQueueItem]
    /// 自动排空（桌面 queue.autoDrain；setAutoDrain 命令切换）
    var autoDrain: Bool
    var pauseReason: String? = nil
}

// MARK: - 应用会话装配（OAuth 账户层 + 桌面配对连接层 + Store 装配策略）

/// 装配策略：
/// - 连接成功 → 真实 API 实现 Store 协议（remote 三件）；
/// - 断线/连接中 → 保留现有 Store 引用（断线保留最后快照，不回落引导页）；
/// - 未配对/连接失败 → 空实现 Store（无任何 Mock 假数据；未配对=连接引导页为根，
///   失败=空状态与重试引导）。
@MainActor
@Observable
final class AppSession {

    enum Mode: Equatable {
        case demo                              // 未配对（连接引导页为根）
        case connecting(ServerConfig)          // 配对连接中
        case connected(ServerConfig)           // 已连接（真实 Store）
        case connectFailed(ServerConfig, ConnectError) // 连接失败（空数据 + 红横幅重试）
        case disconnected(ServerConfig, String) // 曾连接后断线（保留最后快照 + 橙横幅）
    }

    /// 008 版本提示：桌面实际版本与配对链接声明不一致时的「桌面当前版本」（nil = 无提示）。
    /// web 同口径见 `webRemoteControlVersion.ts:26-52`；Android 对位 `VersionGuard.kt`。
    private(set) var versionMismatch: String?

    #if DEBUG
    /// 调试缝：`-ZCodeDebugAccount <显示名>` 注入内存态账户（不落 Keychain），
    /// 用于无真实登录时验证 007 账号行 / 切换账号闭环。
    func applyDebugAccountIfNeeded(arguments: [String]) {
        guard let index = arguments.firstIndex(of: "-ZCodeDebugAccount"),
              index + 1 < arguments.count else { return }
        let name = arguments[index + 1]
        oauthTokenSet = OAuthTokenSet(accessToken: "debug", zcodeJwtToken: "debug", expiresAt: nil)
        oauthUserInfo = OAuthUserInfo(id: "debug", username: name, displayName: name, avatarUrl: nil)
    }
    #endif

    #if DEBUG
    /// 调试缝：`-ZCodeDebugVersionMismatch <version>` 直接置版本提示（仅 DEBUG 生效）。
    /// 用于无登录态/无旧链接时验证 008 阻断层的渲染与「重新加载」闭环。
    func applyDebugVersionMismatchIfNeeded(arguments: [String]) {
        guard let index = arguments.firstIndex(of: "-ZCodeDebugVersionMismatch"),
              index + 1 < arguments.count else { return }
        versionMismatch = arguments[index + 1]
    }

    /// 调试缝：`-ZCodeDebugJWT <真实 zcode JWT>` 种入 Keychain tokenSet（仅 DEBUG，
    /// 走正常 save 路径使中继 V2 的 JWT→一次性 token 交换可用）。用于真实模型验证轮：
    /// JWT 由桌面端同账号 OAuth 授权流取得（2026-11-25 真实模型验证闭环），
    /// 非本机登录者不可用。无 userInfo 显示名时账户行显示 JWT 首段截断。
    func applyDebugJWTIfNeeded(arguments: [String]) {
        guard let index = arguments.firstIndex(of: "-ZCodeDebugJWT"),
              index + 1 < arguments.count else { return }
        let jwt = arguments[index + 1]
        guard !jwt.isEmpty, jwt.contains("."), !jwt.hasPrefix("debug") else { return }
        let tokenSet = OAuthTokenSet(accessToken: jwt, zcodeJwtToken: jwt, expiresAt: nil)
        let userInfo = OAuthUserInfo(id: "debug-jwt", username: "debug-jwt",
                                     displayName: "已登录（调试注入）", avatarUrl: nil)
        oauthTokenSet = tokenSet
        oauthUserInfo = userInfo
        try? OAuthCredentialStore.save(tokenSet: tokenSet, userInfo: userInfo)
    }
    #endif

    /// 用户确认「重新加载」：把实际桌面版本回写进已保存链接，再重连。
    /// （web 是把 app_version 改写进 URL；不回写会「旧链接重连必再次不一致」死循环）
    func confirmVersionReload() {
        guard let version = versionMismatch else { return }
        if case .connected(let server) = mode, var relay = server.relay {
            relay.desktopAppVersion = version
            var updated = server
            updated.relay = relay
            ServerRegistry.upsert(updated)
        }
        versionMismatch = nil
    }

    // MARK: 账户层（OAuth tokenSet）

    private(set) var oauthTokenSet: OAuthTokenSet?
    private(set) var oauthUserInfo: OAuthUserInfo?
    /// 账户层凭据**读取失败**的语义原因（nil = 正常或本来就没登录）。
    /// 2026-11-19 新增：把「钥匙串不可用 / 需授权」与「真的没登录」区分开，
    /// 设置页据此显示「登录态已保留，解锁后重试」而不是「未登录」
    /// （web `systemCredentialCipher.ts:67-75`：系统库锁定不能冒充登录失效）。
    private(set) var oauthCredentialFailure: CredentialFailureReason?
    /// 订阅视图刷新用（「刷新额度」触发重算过期判定）
    var oauthSessionVersion = 0

    /// 凭据读取失败的说明文案（空串 = 无异常，供设置页/诊断面直接上屏）。
    var oauthCredentialFailureMessage: String {
        guard let oauthCredentialFailure else { return "" }
        return CredentialReadPolicy.message(for: oauthCredentialFailure)
    }

    /// 重新读取账户层凭据（设置页「重试读取」入口）。
    /// 语义同启动路径：不可用只记录原因并**保留**数据，只有 corrupt 才清理。
    func reloadOAuthCredentials() {
        switch OAuthCredentialStore.readCredentials() {
        case let .value(readResult):
            oauthTokenSet = readResult.tokenSet
            oauthUserInfo = readResult.userInfo
            oauthCredentialFailure = nil
        case .absent:
            oauthTokenSet = nil
            oauthUserInfo = nil
            oauthCredentialFailure = nil
        case let .failed(reason):
            oauthCredentialFailure = reason
            OAuthCredentialStore.purgeIfRecoverable(reason)
        }
        oauthSessionVersion += 1
    }

    var isOAuthLoggedIn: Bool {
        guard let tokenSet = oauthTokenSet else { return false }
        return !OAuthCredentialStore.isExpired(tokenSet)
    }

    var isOAuthExpired: Bool {
        guard let tokenSet = oauthTokenSet else { return false }
        return OAuthCredentialStore.isExpired(tokenSet)
    }

    // MARK: 连接层

    private(set) var mode: Mode = .demo
    let connection = ZCodeServerConnection()

    /// 掉线自动重连状态（UI 横幅数据源；LAN 由 AppSession 重试，Relay 由传输层内部重试）
    private(set) var isAutoReconnecting = false
    private(set) var autoReconnectAttempt = 0
    private(set) var autoReconnectMax = 0
    private(set) var autoReconnectFailureDetail: String?
    private var autoReconnectTask: Task<Void, Never>?
    /// Relay 最近一次恢复时间：抑制「进度回调晚于成功回调」造成的回跳 connecting。
    private var lastRelayReconnectAt: Date?

    // MARK: 全局流程唤起（登录主页 / 连接流程；由设置页、失败横幅等入口触发）

    enum PresentedFlow: Equatable {
        case login
        /// 连接流程 cover。initialScan=登录页「扫码连接桌面端」直达扫码
        /// （2026-11-25 用户裁决：登录页在 Android 结构上并列入口两选项——
        /// 账号登录 + 扫码连接桌面端；扫码不再绕 L1 一步）
        case connect(editTokenOnly: Bool, initialScan: Bool)
    }

    var presentedFlow: PresentedFlow?

    func requestLoginFlow() {
        presentedFlow = .login
    }

    func requestConnectFlow(editTokenOnly: Bool, initialScan: Bool = false) {
        presentedFlow = .connect(editTokenOnly: editTokenOnly, initialScan: initialScan)
    }

    func dismissFlow() {
        presentedFlow = nil
    }

    /// 连接成功后装配的真实 Store（未连接时为 nil，UI 走 mock 环境值）
    private(set) var remoteConversationStore: RemoteConversationStore?
    private(set) var remoteTaskStore: RemoteTaskStore?
    private(set) var remoteFileStore: RemoteFileStore?

    /// Store 装配世代（P3-10 多工作区切换）：assembleRemoteStores 成功与
    /// teardownRemoteStores 时 +1。App 层环境值换绑挂载点（ZCodeMobileApp 以
    /// .task(id: storeEpoch) 驱动 syncStoresWithSession 重跑）——同 .connected 内换
    /// 工作区不改变 mode（Mode: Equatable 只含 ServerConfig），需 epoch 变化触发环境值
    /// 换绑，Store 新实例再经各页 .task(id: ObjectIdentifier(store)) 自动重拉
    private(set) var storeEpoch = 0

    /// 当前装配的工作区路径（P1 重连缓存迁移判定用：teardown 清空；同路径重连
    /// =export/adopt 行缓存跨 Store 重建保留，异路径=工作区切换不迁移）
    private var assembledWorkspacePath: String?

    // MARK: 桌面端只读信息（oauth / usage-stats 只读面；连接态拉取，断开清空）

    /// 桌面端 OAuth 登录展示态（getProviders/getActiveProvider/restoreCachedSessionState
    /// 三只读投影；不消费桌面凭据本体）
    private(set) var desktopOAuthInfo: DesktopOAuthInfo?
    /// Coding Plan 用量只读投影（getCodingPlanUsageSnapshot/getCodingPlanResetStatus）
    private(set) var codingPlanUsage: CodingPlanUsageInfo?
    /// 套餐权益只读投影（getEntitlementSnapshot；P3-9 额度页「当前套餐权益」子块数据源）
    private(set) var codingPlanEntitlements: CodingPlanEntitlementInfo?

    /// 是否已连接桌面端（便捷属性：横幅/DiffActionBar/入口 gating 用；
    /// P2ExtrasViews 各页私有 isConnected 先例上移统一）
    var isConnected: Bool {
        if case .connected = mode { return true }
        return false
    }

    var connectProgress: ConnectProgress? {
        if case .connecting = mode {
            if case .connecting(let progress) = connection.state { return progress }
        }
        return nil
    }

    var connectLogs: [ConnectLogLine] {
        connection.logs
    }

    /// 已保存服务器（最近连接一台，L4 多台口径：N>1 跳最近连接）
    var savedServer: ServerConfig? {
        ServerRegistry.selectedServer ?? ServerRegistry.servers.first
    }

    init() {
        LaunchProbe.mark("session.init.start")
        // 断线回落（13-③ 黄色横幅）：连接成功后 WS/中继通道意外中断 → mode 切
        // .disconnected（不 teardown——remote Store 与缓存快照保留，RootView 展示
        // 「已断开 · 显示断线前的数据 · 重连」）；重连动作走 reconnect()（横幅重试
        // 同入口）。手动断开/连接期失败不经此路径。
        connection.onConnectionDropped = { [weak self] detail in
            guard let self else { return }
            switch self.mode {
            case .connected(let server):
                if server.relay != nil {
                    // 中继传输层已做过 6 次内部退避重连；这里只落断线态（保留快照）。
                    self.lastRelayReconnectAt = nil
                    self.mode = .disconnected(server, detail)
                } else {
                    // LAN 直连无传输层重连：AppSession 接管 6 次退避重试。
                    self.startAutoReconnect(server: server, detail: detail)
                }
            case .connecting(let server) where self.isAutoReconnecting:
                // Relay 内部重连最终失败（mode 已被进度回调置为 connecting）；
                // LAN 的重复 drop 回调在自动重试期间忽略（首个回调已启动 loop）。
                if server.relay != nil {
                    self.cancelAutoReconnect()
                    self.mode = .disconnected(server, detail)
                }
            default:
                break
            }
        }
        // Relay 传输层内部重连：只更新 UI 横幅（不重复跑 AppSession 的 LAN 重试循环）
        connection.onRelayReconnecting = { [weak self] attempt, max in
            self?.relayReconnecting(attempt: attempt, max: max)
        }
        connection.onRelayReconnected = { [weak self] in
            self?.relayReconnected()
        }
        // 工作区清单推送（P3-10 workspace-list-updated）：清单本体已由 connection 回写
        // serverInfo（切换器菜单联动）；此处刷新任务聚合清单（键级整体替换口径）
        connection.onWorkspaceListUpdated = { [weak self] workspaces in
            guard let self else { return }
            Task {
                await self.remoteConversationStore?.setAllWorkspaces(workspaces)
            }
        }
        // E2E 钩子：须先于凭据加载执行（Keychain 跨进程启动持久，门禁用例需「未配置/未登录」起点）
        Self.performE2EStateResetIfNeeded()
        // 三分读取（web loadSessionSnapshot 同构）：没有 → 登录页；不可用 → 保留数据 + 可观测；
        // 确坏 → 唯一允许清理的分支（CredentialReadPolicy.canPurge）
        LaunchProbe.mark("session.keychain.start")
        switch OAuthCredentialStore.readCredentials() {
        case let .value(readResult):
            oauthTokenSet = readResult.tokenSet
            oauthUserInfo = readResult.userInfo
            oauthCredentialFailure = nil
        case .absent:
            oauthCredentialFailure = nil
        case let .failed(reason):
            oauthCredentialFailure = reason
            // 只有 corrupt 才清（web `isCredentialDecryptError` 白名单）；
            // unavailable/authFailed 一律保留 Keychain 数据（不静默丢登录）
            OAuthCredentialStore.purgeIfRecoverable(reason)
        }
        LaunchProbe.mark("session.keychain.end")
        // F-1②：网络恢复触发掉线自动重连（Android ConnectivityManager onAvailable →
        // onNetworkRestored 同构）。监视器启动即上报一次当前路径——那时 mode 尚未掉线，无副作用。
        startNetworkPathMonitor()
    }

    /// E2E 专用：仅在启动参数携带 `-ZCodeE2EResetState` 时清空本机凭据态
    /// （账户层 tokenSet + 服务器注册表），保证登录/配对用例可重复、无顺序依赖；
    /// 不携带该参数时为空操作，不影响任何业务路径。
    static func performE2EStateResetIfNeeded(arguments: [String] = ProcessInfo.processInfo.arguments) {
        guard arguments.contains("-ZCodeE2EResetState") else { return }
        OAuthCredentialStore.clear()
        for server in ServerRegistry.servers {
            ServerRegistry.remove(id: server.id)
        }
        // 语言偏好一并复位（P1 语言切换持久化后，保证用例间无顺序依赖）
        UserDefaults.standard.removeObject(forKey: "AppleLanguages")
        // 设置档一并复位（外观/模型/开发者模式等 zcode.settings.v1）：上一用例经品牌行
        // 7 连击开启的开发者模式若残留，后续「简洁连接页」断言即假红。时序安全：本函数
        // 于 AppSession 属性初始化器中执行，先于 ZCodeMobileApp.init 的 AppSettingsModel 加载
        UserDefaults.standard.removeObject(forKey: UserDefaultsSettingsStore.storageKey)
        // 来源过滤档位一并复位（会话列表 chips 持久化键）：门禁轮次中被强杀的用例会把
        // 「云端沙盒/我的 Mac」档残留到下次冷启——cloud 档隐藏 source=="mac" 的全部行，
        // 后续用例的「演示行/替身行在场」首断言即全军覆没（第 1 轮门禁 Matrix test01/
        // Feature test03~06 实证）。复位到「全部」= 列表用例的确定性起点。
        UserDefaults.standard.removeObject(forKey: "list.sourceFilter.v1")
        // 执行目标偏好一并复位（chat.target.*：per-conversation + 全局默认）：上一轮
        // 选过的「E2E-Relay-Mac」残留会让下一轮的胶囊开局即回显 Mac——目标选择器用例
        // 的「初始云端沙盒」前提与「菜单候选命中」判定全部失真（本轮门禁 Feature
        // test07 line754 实证）。清空后回退云端沙盒 = 选择器用例的确定性起点。
        for key in UserDefaults.standard.dictionaryRepresentation().keys
        where key.hasPrefix("chat.target.") {
            UserDefaults.standard.removeObject(forKey: key)
        }
    }

    // MARK: 冷启动

    /// 冷启动：已配置服务器 → 后台自动重连（失败空态 + 红横幅重试）；未配置 → 连接
    /// 引导页为根（demo 态，无假数据）。
    /// QA/E2E 钩子：`-ZCodeOpenLoginFlow` 直开 O1 登录主页；`-ZCodeOpenConnectFlow` 直开 L1 连接页；
    /// `-ZCodeRelayLink <url>` 解析中继配对链接并直接发起云中继连接（无 UI 驱动的真机验证，
    /// 模式同 -ZCodeOpenConnectFlow；链接失效保持演示态）。
    func bootstrap() async {
        let arguments = ProcessInfo.processInfo.arguments
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            let relayHost = Self.relayLinkArgument(from: arguments).flatMap { URL(string: $0)?.host } ?? "nil"
            UserDefaults.standard.set("args=\(arguments.count) relayHost=\(relayHost)", forKey: "diag.args")
        }
        if arguments.contains("-ZCodeOpenLoginFlow") {
            presentedFlow = .login
        } else if arguments.contains("-ZCodeOpenConnectFlow") {
            presentedFlow = .connect(editTokenOnly: false, initialScan: false)
        } else if let relayURL = Self.relayLinkArgument(from: arguments) {
            await connectRelayLink(relayURL)
            return
        }
        // Keychain 在冷启动瞬间偶发 errSecMissingEntitlement（模拟器已知抖动），
        // ServerRegistry 会把读取错误吞成空数组 → 误判"未配置"进演示模式；
        // 短退避重读 3 次再判定。
        var server = savedServer
        if server == nil {
            for _ in 0..<3 {
                try? await Task.sleep(nanoseconds: 600_000_000)
                server = savedServer
                if server != nil { break }
            }
        }
        LaunchProbe.mark(server != nil ? "bootstrap: server found" : "bootstrap: no server → demo")
        if let server {
            UserDefaults.standard.set("bootstrap: relay=\(server.relay != nil) count=\(ServerRegistry.servers.count) host=\(server.host):\(server.port)", forKey: "diag.lastConnect")
            mode = .connecting(server)
            await connectToSaved(server)
        } else {
            UserDefaults.standard.set("bootstrap: savedServer=nil(含重试) servers=\(ServerRegistry.servers.count) selected=\(ServerRegistry.selectedServerID ?? "nil") → demo", forKey: "diag.lastConnect")
            mode = .demo
        }
    }

    /// `-ZCodeRelayLink <url>` 取值（相邻参数；纯函数不触 UI 态）
    nonisolated static func relayLinkArgument(from arguments: [String]) -> String? {
        guard let index = arguments.firstIndex(of: "-ZCodeRelayLink"),
              index + 1 < arguments.count else { return nil }
        let value = arguments[index + 1]
        return value.hasPrefix("-") ? nil : value
    }

    /// 中继链接直连入口（调试钩子 / L1 粘贴链接共用）：解析 → 持久化 → 连接
    func connectRelayLink(_ rawLink: String) async {
        guard let link = ConnectURLParser.parseRelayLink(rawLink) else {
            mode = .demo
            return
        }
        // 中继服务器在注册表内按 mid/sid 复用（重复连接不膨胀列表）
        let existing = ServerRegistry.servers.first { $0.relay?.deviceSid == link.deviceSid }
        let server = ServerConfig(
            id: existing?.id ?? UUID().uuidString,
            name: existing?.name,
            host: link.endpointHost ?? "zcode.z.ai",
            port: 443,
            useTLS: true,
            token: "",
            lastConnectedAt: existing?.lastConnectedAt,
            preferredWorkspacePath: existing?.preferredWorkspacePath,
            relay: link)
        mode = .connecting(server)
        // 持久化（本函数注释所诺的第二步，此前遗漏）：连接前置写入注册表——失败也保留
        // 设备，OAuth 直达自动连接与 Composer 目标菜单（ExecutionTargetStore.machines）
        // 均以注册表 relay 项为准（门禁实测：漏 upsert 导致「暂未发现已配对的桌面设备」
        // 误引导与目标菜单缺 E2E-Relay-Mac 候选）
        ServerRegistry.upsert(server)
        await connectToSaved(server)
    }

    private func connectOnce(_ server: ServerConfig) async -> Result<ServerRemoteInfo, ConnectError> {
        if server.relay != nil {
            return await connection.connectRelay(to: server)
        }
        return await connection.connect(to: server, preferredWorkspace: server.preferredWorkspacePath)
    }

    private func connectToSaved(_ server: ServerConfig) async {
        var result = await connectOnce(server)
        // 云中继链路偶发瞬断（桌面端重启/网络抖动）：短退避自动重试两次再判失败
        if case .failure = result, server.relay != nil {
            for delayNs: UInt64 in [2_000_000_000, 4_000_000_000] {
                try? await Task.sleep(nanoseconds: delayNs)
                result = await connectOnce(server)
                if case .success = result { break }
            }
        }
        switch result {
        case .success(let info):
            await finishConnected(server: server, info: info)
            // 诊断探针（-ZCodeDiagQueueCASProbe new）：PTY 受限期间队列 CAS/模型选择
            // schema 的活体验证入口——连接就绪后一次性运行，ack 落 diag.qcas.N；
            // （-ZCodeDiagStopProbe new）stop 命令信封活体验证，ack 落 diag.stop.N
            let probeArgs = ProcessInfo.processInfo.arguments
            func probeTarget(_ flag: String) -> String? {
                guard let i = probeArgs.firstIndex(of: flag),
                      i + 1 < probeArgs.count else { return nil }
                return probeArgs[i + 1]
            }
            if let target = probeTarget("-ZCodeDiagQueueCASProbe") {
                Task { [weak self] in
                    try? await Task.sleep(nanoseconds: 2_500_000_000) // stores/订阅就绪
                    guard let self else { return }
                    await self.remoteConversationStore?.runQueueCASProbeDiag(target: target)
                }
            }
            if let target = probeTarget("-ZCodeDiagStopProbe") {
                Task { [weak self] in
                    try? await Task.sleep(nanoseconds: 2_500_000_000)
                    guard let self else { return }
                    await self.remoteConversationStore?.runStopProbeDiag(target: target)
                }
            }
            if probeArgs.contains("-ZCodeDiagCleanupProbe") {
                Task { [weak self] in
                    try? await Task.sleep(nanoseconds: 2_500_000_000)
                    guard let self else { return }
                    await self.remoteConversationStore?.runCleanupProbeDiag()
                }
            }
        case .failure(let error):
            LaunchProbe.mark("connectFailed: \(error.headline)")
            UserDefaults.standard.set("failed: relay=\(server.relay != nil) host=\(server.host):\(server.port) error=\(String(describing: error))", forKey: "diag.lastConnect")
            // 断线重连失败保留最后快照：曾连接过 → 回断线态；
            // 从未连上 → 连接失败空数据态（旧行为）。
            if remoteConversationStore != nil {
                mode = .disconnected(server, error.headline)
            } else {
                teardownRemoteStores()
                mode = .connectFailed(server, error)
            }
        }
    }

    /// 连接成功的统一落点（首连/手动重连/自动重连共用）：装配 Store → connected →
    /// 收起登录/连接流程 → 更新注册表。
    private func finishConnected(server: ServerConfig, info: ServerRemoteInfo) async {
        cancelAutoReconnect()
        // 先装配 Store 再切 mode（装配完成后 UI 才切换数据源）
        await assembleRemoteStores(info: info, workspace: connection.workspace)
        LaunchProbe.mark("stores.assembled")
        // 落点服务器（与下面写进注册表的是同一份）由 mode 持有：重连门页的「上次连接」
        // （RootView.lastConnectedLine）只读 mode 里的服务器——此前 mode 拿的是连接前的旧对象，
        // 活体掉线后门页显示的是上上次的连接时间、首次连接后掉线则整行缺失（冷启连接失败路径
        // 从注册表重读，所以走查 W05 一直测不到；2026-12-21 Android 终版包掉线实证发现，
        // Android applyConnectSuccess 同修）。
        let updated = Self.connectedLandingServer(server, desktopName: info.name)
        mode = .connected(updated)
        LaunchProbe.mark("connected")
        Task { await NotificationService.shared.requestAuthorizationIfNeeded() }
        // 008 版本守卫：链接声明 vs 实际桌面版本（web webRemoteControlVersion 同口径）
        versionMismatch = VersionGuard.mismatch(
            linkVersion: server.relay?.desktopAppVersion,
            desktopVersion: info.version)
        // 连接成功即收起连接流程（L2 五步完成的落点 = 已连接主界面；冷启动自动重连时本就无流程在展示）
        if presentedFlow != nil {
            dismissFlow()
        }
        ServerRegistry.upsert(updated)
        ServerRegistry.selectedServerID = updated.id
        UserDefaults.standard.set("connected: relay=\(server.relay != nil)", forKey: "diag.lastConnect")
        // 桌面端只读信息（oauth 登录展示态 + Coding Plan 用量）后台拉取；失败各字段保持 nil
        Task { await refreshDesktopReadonlyInfo() }
    }

    /// 连接成功的落点服务器：记本次连接时间，名称缺省时回填桌面端自报名（与 `ServerRegistry.upsert`
    /// 写入的是同一份；其余字段原样）。
    static func connectedLandingServer(
        _ server: ServerConfig, desktopName: String?, now: Date = Date()
    ) -> ServerConfig {
        var updated = server
        updated.lastConnectedAt = now
        if updated.name == nil { updated.name = desktopName }
        return updated
    }

    /// 连接态拉取桌面只读信息（oauth 三读 + usage-stats 两读 + 多 workspace 枚举探测）；
    /// 断开/重连时刷新
    func refreshDesktopReadonlyInfo() async {
        guard connection.isActive else {
            desktopOAuthInfo = nil
            codingPlanUsage = nil
            codingPlanEntitlements = nil
            appUsageSnapshot = nil
            return
        }
        desktopOAuthInfo = await Self.fetchDesktopOAuthInfo(connection: connection)
        let usageOutcome = await Self.fetchCodingPlanUsage(connection: connection)
        if let resolved = usageOutcome.source {
            resolvedCodingPlanSource = resolved
        }
        codingPlanUsage = usageOutcome.usage
        appUsageSnapshot = await Self.fetchAppUsageSnapshot(connection: connection)
        // 权益快照顺读链末位（usage-stats 对并发快照请求拒绝——见 usageStatsCall 注释，
        // 与上方两读保持串行，不 async let）
        codingPlanEntitlements = await Self.fetchCodingPlanEntitlements(
            connection: connection,
            source: resolvedCodingPlanSource)
        mergeMcpQuotaWindow()
        await probeRemoteControlBootstrap()
    }

    /// 「ZCode MCP」窗口合并（§11.2：mcpQuota 只在 entitlement 快照——
    /// resolveMcpQuotaLimit(effectiveEntitlementSnapshot)，codingPlanQuota
    /// Presentation.ts:61-65【实证·上游仓】；此前从 usage 快照读恒 nil，
    /// MCP 额度行永远不渲染）
    private func mergeMcpQuotaWindow() {
        guard let aggregate = codingPlanEntitlements?.mcpQuotaAggregate?.objectValue,
              var usage = codingPlanUsage else { return }
        guard !usage.windows.contains(where: { $0.level == "MCP" }) else { return }
        if let window = Self.makeMcpQuotaWindow(aggregate) {
            usage.windows.append(window)
            codingPlanUsage = usage
        }
    }

    /// mcpQuota.aggregate → 窗口行（ currentValue/usage/nextResetTime 同
    /// makeWindow 口径——fetchCodingPlanUsage 内局部函数的静态化副本）
    private static func makeMcpQuotaWindow(_ d: [String: JSONValue]) -> CodingPlanQuotaWindow? {
        var window = CodingPlanQuotaWindow(
            level: "MCP",
            label: String(localized: "ZCode MCP"),
            used: d["currentValue"]?.intValue,
            limit: d["usage"]?.intValue,
            unit: d["currentValue"] != nil ? String(localized: "条") : nil,
            percentUsed: nil,
            resetsAtText: nil)
        // 【实证·上游仓 codingPlanQuotaPresentation.ts:61-82】：mcpQuota.aggregate 同为 UsageQuotaLimit，
        // percentage 为 0–100 已用百分数，不得再 ×100
        if let pct = d["percentage"]?.doubleValue, pct.isFinite {
            window.percentUsed = max(0, min(100, pct))
        }
        if let nextReset = d["nextResetTime"]?.doubleValue, nextReset > 0 {
            window.resetsAtText = Self.shortFormatter.string(
                from: Date(timeIntervalSince1970: nextReset / 1000))
        }
        return window
    }

    /// Coding Plan 额度单项重拉（用量页主卡快路径，2026-10-08 报障「用量要等很久」：
    /// 原链 5 段串行 RPC 全部完成才撤 loading——桌面繁忙/中继高延迟时最坏数分钟转圈）。
    /// 失败不清既有缓存值（读面 last-good 纪律）。
    func refreshCodingPlanUsage() async {
        guard connection.isActive else { return }
        let outcome = await Self.fetchCodingPlanUsage(connection: connection)
        if let resolved = outcome.source {
            resolvedCodingPlanSource = resolved
        }
        codingPlanUsage = outcome.usage
        mergeMcpQuotaWindow()
    }

    /// 只读链后台合并句柄（usage-stats 拒并发快照请求——在途不重发，完成自清）
    private var readonlyBackgroundTask: Task<Void, Never>?

    /// 只读链后台补全（用量页主卡先行渲染后调用）
    func refreshDesktopReadonlyInfoInBackground() {
        guard readonlyBackgroundTask == nil else { return }
        readonlyBackgroundTask = Task { [weak self] in
            await self?.refreshDesktopReadonlyInfo()
            self?.readonlyBackgroundTask = nil
        }
    }

    /// 多 workspace 枚举探测（web 远控 REST 面，2026-10-06 bundle 取证）：
    /// `GET {relayOrigin}/api/remote-control/windows/bootstrap/{token}` →
    /// `{workspaces, tasks, mobileViewState|initialViewState}`——web 端工作区切换器
    /// 数据源（listWorkspaces 即此端点，非 relay 命令通道）。web 的 token 来自页面
    /// 参数 remoteControlToken；移动端以配对链接 sid 试探（是否同 token 族由回执定）：
    /// 2xx → diag 落 workspace 清单（多 workspace 接线依据）；401/404 → diag 落
    /// 状态码（token 不同族实据）。GET 只读，无副作用。
    private func probeRemoteControlBootstrap() async {
        guard let relay = savedServer?.relay, !relay.deviceSid.isEmpty,
              let server = savedServer else { return }
        let origin = server.useTLS ? "https://\(server.host)" : "http://\(server.host)"
        guard let url = URL(string: "\(origin)/api/remote-control/windows/bootstrap/\(relay.deviceSid)") else { return }
        var request = URLRequest(url: url)
        request.timeoutInterval = 12
        do {
            let (data, response) = try await URLSession.shared.data(for: request)
            let status = (response as? HTTPURLResponse)?.statusCode ?? -1
            if let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                let workspaces = json["workspaces"] as? [[String: Any]] ?? []
                let paths = workspaces.compactMap {
                    ($0["workspacePath"] as? String) ?? ($0["path"] as? String) ?? ($0["workspaceKey"] as? String)
                }
                let firstShape = workspaces.first.flatMap { try? JSONSerialization.data(withJSONObject: $0) }
                    .flatMap { String(data: $0, encoding: .utf8) } ?? "-"
                UserDefaults.standard.set(
                    "status=\(status) topKeys=\(json.keys.sorted().joined(separator: "|"))"
                        + " workspaces=\(workspaces.count) [\(paths.joined(separator: " | ").prefix(300))]"
                        + " first=\(firstShape.prefix(300))",
                    forKey: "diag.remote.bootstrap")
            } else {
                UserDefaults.standard.set(
                    "status=\(status) body=\(String(data: data, encoding: .utf8)?.prefix(200) ?? "?")",
                    forKey: "diag.remote.bootstrap")
            }
        } catch {
            UserDefaults.standard.set(
                "ERR \(String(describing: error).prefix(200))", forKey: "diag.remote.bootstrap")
        }
        UserDefaults.standard.synchronize()
    }

    /// 使用统计快照（usage-stats.getAppUsageSnapshot {range, timeZone}；
    /// 桌面「使用统计」页同源：summary 指标 + models 占比 + dailyModelUsage 趋势 + tools）
    private(set) var appUsageSnapshot: AppUsageInfo?

    private static func fetchAppUsageSnapshot(connection: ZCodeServerConnection) async -> AppUsageInfo? {
        var builder = JSONObjectBuilder()
        builder.set("range", "30d")
        builder.set("timeZone", TimeZone.current.identifier)
        guard let result = try? await usageStatsCall(connection, "getAppUsageSnapshot", builder.fields),
              let dict = result.jsonValue?.objectValue else {
            return nil
        }
        var summary = AppUsageSummary()
        if let s = dict["summary"]?.objectValue {
            summary = AppUsageSummary(
                totalTokens: s["totalTokens"]?.doubleValue,
                peakDayTokens: s["peakDayTokens"]?.doubleValue,
                longestSessionMs: s["longestSessionMs"]?.intValue,
                currentStreakDays: s["currentStreakDays"]?.intValue,
                longestStreakDays: s["longestStreakDays"]?.intValue,
                totalSessions: s["totalSessions"]?.intValue,
                totalTurns: s["totalTurns"]?.intValue,
                activeDays: s["activeDays"]?.intValue,
                cacheHitRate: s["cacheHitRate"]?.doubleValue,
                favoriteModelId: s["favoriteModel"]?.objectValue?["modelId"]?.stringValue,
                favoriteModelShare: s["favoriteModel"]?.objectValue?["share"]?.doubleValue)
        }
        let models: [AppUsageModelSlice] = (dict["models"]?.arrayValue ?? []).compactMap { m in
            guard let d = m.objectValue, let modelId = d["modelId"]?.stringValue else { return nil }
            return AppUsageModelSlice(
                modelId: modelId,
                totalTokens: d["totalTokens"]?.doubleValue ?? 0,
                share: d["share"]?.doubleValue)
        }
        let daily: [AppUsageDailyPoint] = (dict["dailyModelUsage"]?.arrayValue ?? []).compactMap { point in
            guard let d = point.objectValue, let date = d["date"]?.stringValue else { return nil }
            var byModel: [String: Double] = [:]
            for entry in d["models"]?.arrayValue ?? [] {
                guard let e = entry.objectValue, let modelId = e["modelId"]?.stringValue else { continue }
                byModel[modelId] = e["totalTokens"]?.doubleValue ?? 0
            }
            return AppUsageDailyPoint(date: date, byModel: byModel)
        }
        let tools: [AppUsageToolStat] = (dict["tools"]?.arrayValue ?? []).compactMap { t in
            guard let d = t.objectValue, let toolName = d["toolName"]?.stringValue else { return nil }
            return AppUsageToolStat(
                toolName: toolName,
                callCount: d["callCount"]?.intValue ?? 0,
                avgDurationMs: d["avgDurationMs"]?.doubleValue ?? 0,
                errorRate: d["errorRate"]?.doubleValue)
        }
        guard summary.totalTokens != nil || !models.isEmpty || !daily.isEmpty else { return nil }
        return AppUsageInfo(summary: summary, models: models, daily: daily, tools: tools)
    }

    /// oauth 只读三接口 → 展示态（provider 名单/当前 provider/登录用户与过期态）。
    /// 全部失败容忍（逐一 try?），任一成功即产出。
    private static func fetchDesktopOAuthInfo(connection: ZCodeServerConnection) async -> DesktopOAuthInfo? {
        var info = DesktopOAuthInfo()
        if let providersResult = try? await connection.call("oauth", "getProviders", .undefined) {
            let json = providersResult.jsonValue
            info.providers = (json?.arrayValue ?? json?["providers"]?.arrayValue ?? [])
                .compactMap { $0.stringValue ?? $0.objectValue?["providerId"]?.stringValue ?? $0.objectValue?["name"]?.stringValue }
        }
        if let activeResult = try? await connection.call("oauth", "getActiveProvider", .undefined) {
            let json = activeResult.jsonValue
            info.activeProvider = json?.stringValue
                ?? json?["providerId"]?.stringValue
                ?? json?["name"]?.stringValue
        }
        if let stateResult = try? await connection.call("oauth", "restoreCachedSessionState", .undefined),
           let dict = stateResult.jsonValue?.objectValue {
            switch dict["status"]?.stringValue {
            case "authenticated":
                info.authenticated = true
                let userInfo = dict["userInfo"]?.objectValue ?? dict["user"]?.objectValue
                info.userName = userInfo?["displayName"]?.stringValue
                info.userHandle = userInfo?["username"]?.stringValue
            case "reauthentication-required":
                info.authenticated = false
                info.requiresReauthentication = true
            default:
                info.authenticated = false
            }
        }
        if info.providers.isEmpty, info.activeProvider == nil,
           !info.authenticated, !info.requiresReauthentication {
            return nil
        }
        return info
    }

    /// usage-stats 两读 → 用量投影。accountAccess 按个人 Coding Plan 固定形态
    /// （zcodeProviderAccountAccessSchema：zai / individual-coding-plan）。
    /// 请求被服务端拒绝时投影为 nil（UI 走「额度未获取」诚实文案，H10）。
    /// usage-stats 读面统一入口：桌面端对并发快照请求拒绝（"Request in progress,
    /// please wait"——连接刷新与用量页 task 竞态时实测），首败 1.2s 退避重试一次
    /// （同 loadOlder 中继瞬断口径）；重试仍败则原错误上抛（调用方取证）。
    private static func usageStatsCall(
        _ connection: ZCodeServerConnection, _ command: String,
        _ args: [String: JSONValue]) async throws -> RPCValue {
        do {
            return try await connection.call("usage-stats", command, .json(.object(args)))
        } catch {
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            return try await connection.call("usage-stats", command, .json(.object(args)))
        }
    }

    // MARK: usage-stats Coding Plan 动态源解析（F8 对齐上游 codingPlanUsageSources.ts & codingPlanQuotaPresentation.ts）

    struct CodingPlanSourceTarget: Equatable {
        let providerId: String
        let accountAccess: JSONValue
    }

    static let codingPlanProviderID = "account:zai-individual-coding-plan"

    static let codingPlanAccountAccess: JSONValue = .object([
        "type": .string("zhipu-account"),
        "family": .string("zai"),
        "planKind": .string("individual-coding-plan"),
    ])

    private var resolvedCodingPlanSource = CodingPlanSourceTarget(
        providerId: AppSession.codingPlanProviderID,
        accountAccess: AppSession.codingPlanAccountAccess)

    var activeCodingPlanProviderID: String { resolvedCodingPlanSource.providerId }
    var activeCodingPlanAccountAccess: JSONValue { resolvedCodingPlanSource.accountAccess }

    static func buildCodingPlanCandidates(from settings: [String: JSONValue]?) -> [CodingPlanSourceTarget] {
        var candidates: [CodingPlanSourceTarget] = []
        var seenKeys: Set<String> = []
        func append(_ providerId: String, _ access: [String: JSONValue]) {
            let key = "\(providerId)|\(access["family"]?.stringValue ?? "")|\(access["planKind"]?.stringValue ?? "")|\(access["productId"]?.stringValue ?? "")|\(access["organizationId"]?.stringValue ?? "")|\(access["projectId"]?.stringValue ?? "")"
            guard seenKeys.insert(key).inserted else { return }
            candidates.append(CodingPlanSourceTarget(providerId: providerId, accountAccess: .object(access)))
        }
        let preferredFamily = settings?["providerFamilyDomain"]?.stringValue?.lowercased() == "bigmodel"
            ? "bigmodel" : "zai"
        let orderedFamilies = preferredFamily == "bigmodel" ? ["bigmodel", "zai"] : ["zai", "bigmodel"]
        let selections = settings?["providerFamilyConnectionSelections"]?.objectValue

        for family in orderedFamilies {
            if let sel = selections?[family]?.objectValue,
               let kind = sel["kind"]?.stringValue {
                switch kind {
                case "team-coding-plan":
                    var access: [String: JSONValue] = [
                        "type": .string("zhipu-account"),
                        "family": .string(family),
                        "planKind": .string("team-coding-plan"),
                    ]
                    if let pid = sel["productId"]?.stringValue, !pid.isEmpty { access["productId"] = .string(pid) }
                    if let oid = sel["organizationId"]?.stringValue, !oid.isEmpty { access["organizationId"] = .string(oid) }
                    if let prj = sel["projectId"]?.stringValue, !prj.isEmpty { access["projectId"] = .string(prj) }
                    append("account:\(family)-team-coding-plan", access)
                case "start-plan":
                    append("account:\(family)-start-plan", [
                        "type": .string("zhipu-account"),
                        "family": .string(family),
                        "planKind": .string("start-plan"),
                    ])
                case "individual-coding-plan":
                    append("account:\(family)-individual-coding-plan", [
                        "type": .string("zhipu-account"),
                        "family": .string(family),
                        "planKind": .string("individual-coding-plan"),
                    ])
                default:
                    break
                }
            }
        }
        for family in orderedFamilies {
            append("account:\(family)-individual-coding-plan", [
                "type": .string("zhipu-account"),
                "family": .string(family),
                "planKind": .string("individual-coding-plan"),
            ])
            append("account:\(family)-start-plan", [
                "type": .string("zhipu-account"),
                "family": .string(family),
                "planKind": .string("start-plan"),
            ])
        }
        return candidates
    }

    static func isSameCodingPlanLimitCategory(_ limitType: String, queryType: String) -> Bool {
        let lhs = limitType.uppercased()
        let rhs = queryType.uppercased()
        if lhs == rhs { return true }
        let tokenTypes: Set<String> = ["TOKENS_LIMIT", "CREDIT_LIMIT"]
        return tokenTypes.contains(lhs) && tokenTypes.contains(rhs)
    }

    static func codingPlanRemainingPercent(_ dict: [String: JSONValue]?) -> Double? {
        guard let pct = dict?["percentage"]?.doubleValue, pct.isFinite else { return nil }
        return max(0, min(100, 100 - pct))
    }

    private static func fetchCodingPlanUsage(
        connection: ZCodeServerConnection
    ) async -> (usage: CodingPlanUsageInfo?, source: CodingPlanSourceTarget?) {
        let settingsDict: [String: JSONValue]? = (try? await connection.call("setting", "get", .json(.object([:]))))
            .flatMap { val in
                let obj = val.jsonValue?.objectValue
                return obj?["settings"]?.objectValue ?? obj?["data"]?.objectValue ?? obj
            }
        let candidates = buildCodingPlanCandidates(from: settingsDict)
        var chosenSource = candidates.first ?? CodingPlanSourceTarget(
            providerId: Self.codingPlanProviderID,
            accountAccess: Self.codingPlanAccountAccess)
        var snapshotDict: [String: JSONValue]? = nil

        for candidate in candidates {
            var builder = JSONObjectBuilder()
            builder.set("range", "30d")
            builder.set("preferredProviderId", candidate.providerId)
            builder.set("accountAccess", candidate.accountAccess)
            builder.set("timeZone", TimeZone.current.identifier)
            do {
                let res = try await usageStatsCall(connection, "getCodingPlanUsageSnapshot", builder.fields)
                if let dict = res.jsonValue?.objectValue {
                    let limits = dict["quota"]?.objectValue?["limits"]?.arrayValue ?? []
                    let hasQuota = !limits.isEmpty || dict["quota"]?.objectValue != nil
                    if hasQuota {
                        snapshotDict = dict
                        chosenSource = candidate
                        break
                    }
                    if snapshotDict == nil {
                        snapshotDict = dict
                        chosenSource = candidate
                    }
                }
            } catch {
                if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
                    UserDefaults.standard.set(
                        "err=\(String(describing: error).prefix(500))", forKey: "diag.usage.snapshot.error")
                    UserDefaults.standard.synchronize()
                }
            }
        }

        var usage = CodingPlanUsageInfo()
        if let dict = snapshotDict {
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil,
               UserDefaults.standard.string(forKey: "diag.usage.snapshot") == nil {
                UserDefaults.standard.set(
                    String(describing: dict), forKey: "diag.usage.snapshot")
            }
            let limits = dict["quota"]?.objectValue?["limits"]?.arrayValue ?? []

            func findLimit(_ type: String, unit: Int, number: Int? = nil) -> JSONValue? {
                for limit in limits {
                    guard let d = limit.objectValue,
                          let limitType = d["type"]?.stringValue,
                          Self.isSameCodingPlanLimitCategory(limitType, queryType: type),
                          d["unit"]?.intValue == unit else { continue }
                    if let number, d["number"]?.intValue != number { continue }
                    return limit
                }
                return nil
            }

            func remainingPercent(_ d: [String: JSONValue]?) -> Double? {
                Self.codingPlanRemainingPercent(d)
            }

            func makeWindow(_ label: String, _ d: [String: JSONValue]?) -> CodingPlanQuotaWindow? {
                guard let d else { return nil }
                var window = CodingPlanQuotaWindow(
                    level: d["type"]?.stringValue ?? "window",
                    label: label,
                    used: d["currentValue"]?.intValue,
                    limit: d["usage"]?.intValue,
                    unit: d["currentValue"] != nil ? String(localized: "条") : nil,
                    percentUsed: nil,
                    resetsAtText: nil)
                if let remaining = remainingPercent(d) {
                    window.percentUsed = 100 - remaining // struct: percentRemaining=1-percentUsed/100
                }
                if let nextReset = d["nextResetTime"]?.doubleValue, nextReset > 0 {
                    window.resetsAtText = Self.shortFormatter.string(
                        from: Date(timeIntervalSince1970: nextReset / 1000))
                }
                return window
            }

            var windows: [CodingPlanQuotaWindow] = []
            if let w = makeWindow(String(localized: "5 小时"),
                                  findLimit("TOKENS_LIMIT", unit: 3, number: 5)?.objectValue) { windows.append(w) }
            if let w = makeWindow(String(localized: "每周"),
                                  findLimit("TOKENS_LIMIT", unit: 6)?.objectValue) { windows.append(w) }
            if let w = makeWindow(String(localized: "工具调用"),
                                  findLimit("TIME_LIMIT", unit: 5, number: 1)?.objectValue) { windows.append(w) }
            // 未识别条目回退 generic 行（web：slice(0,3)，label「额度」）
            if windows.isEmpty {
                for d in limits.prefix(3).compactMap({ $0.objectValue }) {
                    let type = d["type"]?.stringValue ?? ""
                    if let w = makeWindow(type.isEmpty ? String(localized: "额度") : type, d) {
                        windows.append(w)
                    }
                }
            }
            usage.windows = windows
            // ZCode MCP 窗口不在此读（§11.2：mcpQuota 只在 entitlement 快照——
            // 此前从 usage 快照读恒 nil 致该行永不渲染；合并见 mergeMcpQuotaWindow）
            // 套餐档位（quota.level："max" 等）记入 unitText 供卡片角标
            usage.unitText = dict["quota"]?.objectValue?["level"]?.stringValue
            // 主窗口（legacy 字段兼容 SettingsView 用户卡）：5 小时窗优先
            let primary = usage.windows.first { $0.label == String(localized: "5 小时") }
                ?? usage.windows.first
            if let primary {
                usage.used = primary.used
                usage.limit = primary.limit
                usage.percentRemaining = primary.percentRemaining
                usage.resetsAtText = primary.resetsAtText
            }
        }
        var resetBuilder = JSONObjectBuilder()
        resetBuilder.set("preferredProviderId", chosenSource.providerId)
        resetBuilder.set("accountAccess", chosenSource.accountAccess)
        if let dict = try? await usageStatsCall(
            connection, "getCodingPlanResetStatus", resetBuilder.fields),
           let dict = dict.jsonValue?.objectValue {
            // 取证（一次性）：重置卡全量形态
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil,
               UserDefaults.standard.string(forKey: "diag.usage.reset") == nil {
                UserDefaults.standard.set(
                    String(describing: dict).prefix(1200), forKey: "diag.usage.reset")
            }
            // 重置卡全量解析：5h/周两组可用卡 + 最早过期 + 最近使用历史
            var cards = CodingPlanResetCards()
            let fiveHour = dict["availableFiveHourResets"]?.arrayValue ?? []
            let week = dict["availableWeekResets"]?.arrayValue ?? []
            cards.fiveHourCount = fiveHour.count
            cards.weekCount = week.count
            // 过期时间按组分开展示（5h 卡只重置 5h 窗、周卡只重置周窗，语义不同
            // ——用户裁决：不能合并取最早）
            func earliestText(_ group: [JSONValue]) -> String? {
                group.compactMap { $0.objectValue?["expireAt"]?.doubleValue }
                    .filter { $0 > 0 }
                    .min()
                    .map { Self.shortFormatter.string(from: Date(timeIntervalSince1970: $0 / 1000)) }
            }
            cards.fiveHourEarliestText = earliestText(fiveHour)
            cards.weekEarliestText = earliestText(week)
            if let usedAt = dict["latestFiveHourResetHistory"]?.objectValue?["usedAt"]?.doubleValue,
               usedAt > 0 {
                cards.lastFiveHourUsedText = Self.shortFormatter.string(
                    from: Date(timeIntervalSince1970: usedAt / 1000))
            }
            if let usedAt = dict["latestWeekResetHistory"]?.objectValue?["usedAt"]?.doubleValue,
               usedAt > 0 {
                cards.lastWeekUsedText = Self.shortFormatter.string(
                    from: Date(timeIntervalSince1970: usedAt / 1000))
            }
            usage.resetCards = cards
            // 注意：usage.resetsAtText 保留额度窗口自身 nextResetTime（自动重置时间）；
            // 重置卡的 expireAt 是「卡过期时间」，语义不同——不能覆写（曾致用户卡显示
            // 卡过期日当额度重置日，数据对不上）
        }
        // 取证（一次性）：App 用量统计快照（summary/模型趋势/工具用量形状定位）
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil,
           UserDefaults.standard.string(forKey: "diag.usage.app") == nil {
            var appBuilder = JSONObjectBuilder()
            appBuilder.set("range", "30d")
            appBuilder.set("timeZone", TimeZone.current.identifier)
            if let result = try? await connection.call(
                "usage-stats", "getAppUsageSnapshot", .json(.object(appBuilder.fields))),
               let json = result.jsonValue {
                // 聚焦未取证数组的首元素形状
                var report = "topKeys=\(json.objectValue?.keys.sorted().joined(separator: "|") ?? "?")"
                for key in ["dailyModelUsage", "heatmap"] {
                    if let array = json[key]?.arrayValue {
                        report += " || \(key)(\(array.count)) first=\(String(describing: array.first).prefix(600))"
                        if array.count > 1 {
                            report += " second=\(String(describing: array[1]).prefix(200))"
                        }
                    }
                }
                UserDefaults.standard.set(String(report.prefix(2400)), forKey: "diag.usage.app")
            }
        }
        let resolvedUsage: CodingPlanUsageInfo? =
            (usage.used != nil || usage.limit != nil || usage.percentRemaining != nil || !usage.windows.isEmpty) ? usage : nil
        return (resolvedUsage, snapshotDict != nil ? chosenSource : nil)
    }

    /// 套餐权益快照（usage-stats.getEntitlementSnapshot；P3-9 额度页）。
    /// 入参与回执均按 web 口径【实证·bundle 逆向 2026-10-06，审查报告 B-5——原记录
    /// 「仅 {preferredProviderId} + 回执 entitlements[]|benefits[]|features[]|items[]
    /// 列表宽容解析」整体推翻：回执无任何列表键，旧解析在任何路径下都落空】：
    /// 入参六键 {includeSubscription:true, preferredProviderId, accountAccess,
    /// allowDisabledPreferredProvider:true, requirePreferredProvider:true,
    /// allowEnvApiKey:false}；回执 {provider, authenticated?, unavailableReason?,
    /// quota:{level,limits}, subscription:{details:[{productName,productId,
    /// expireTime?}]}, remaining?}。
    /// 调用失败 → nil；成功但无在期订阅条目 → 空 entitlements（UI 不渲染子块）。
    /// 诊断：diag.usage.entitlement 一次性原始回执（diag.wf.mode 存在才写；§11 登记，验收后清理）。
    private static func fetchCodingPlanEntitlements(
        connection: ZCodeServerConnection,
        source: CodingPlanSourceTarget
    ) async -> CodingPlanEntitlementInfo? {
        var builder = JSONObjectBuilder()
        builder.set("includeSubscription", true)
        builder.set("preferredProviderId", source.providerId)
        builder.set("accountAccess", source.accountAccess)
        builder.set("allowDisabledPreferredProvider", true)
        builder.set("requirePreferredProvider", true)
        builder.set("allowEnvApiKey", false)
        let result: RPCValue?
        do {
            result = try await usageStatsCall(connection, "getEntitlementSnapshot", builder.fields)
        } catch {
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
                UserDefaults.standard.set(
                    String("err=\(String(describing: error).prefix(500))"), forKey: "diag.usage.entitlement")
                UserDefaults.standard.synchronize()
            }
            return nil
        }
        guard let json = result?.jsonValue else { return CodingPlanEntitlementInfo(tier: nil, entitlements: []) }
        let dict = json.objectValue
        // 一次性取证：原始回执形态（下次连真桌面验收后回写 §9.10 并清理诊断键）
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil,
           UserDefaults.standard.string(forKey: "diag.usage.entitlement") == nil {
            UserDefaults.standard.set(
                String(String(describing: json).prefix(2000)), forKey: "diag.usage.entitlement")
            UserDefaults.standard.synchronize()
        }
        var info = CodingPlanEntitlementInfo(tier: nil, entitlements: [])
        info.unavailableReason = dict?["unavailableReason"]?.stringValue
        info.noPlan = info.unavailableReason == "no_plan"
        // authenticated 显式为 false 时无订阅可言（web $Fe 同构过滤）；键缺席视为已认证
        let authenticated = dict?["authenticated"]?.boolValue ?? true
        let details = authenticated
            ? (dict?["subscription"]?.objectValue?["details"]?.arrayValue ?? [])
            : []
        // 权益条目 = subscription.details[]（web $Fe：过期条目按 expireTime 过滤；
        // 名称取 productName，缺席回落 productId）
        let entitlements: [CodingPlanEntitlement] = details.compactMap { item in
            guard let d = item.objectValue else { return nil }
            let name = d["productName"]?.stringValue ?? d["productId"]?.stringValue
            guard let name, !name.isEmpty, !Self.entitlementEntryExpired(d["expireTime"]) else { return nil }
            let detail = Self.entitlementEntryDate(d["expireTime"]).map {
                String(localized: "\(Self.shortFormatter.string(from: $0)) 前有效")
            }
            return CodingPlanEntitlement(name: name, value: nil, detail: detail)
        }
        // 档位（web IAt 同构）：quota.level 优先，回落首个条目名
        info.tier = dict?["quota"]?.objectValue?["level"]?.stringValue
            ?? entitlements.first?.name
        info.entitlements = entitlements
        // 顶层 remaining（web 仅做在场判定；单位语义未取证，原样透出不加解释）
        if let remaining = dict?["remaining"], !remaining.isNull {
            info.remainingText = remaining.stringValue
                ?? remaining.intValue.map { String($0) }
                ?? remaining.doubleValue.map { String(format: "%g", $0) }
        }
        // mcpQuota 原始形态透出（§11.2：usage 窗口合并阶段消费）
        info.mcpQuotaAggregate = dict?["mcpQuota"]?.objectValue?["aggregate"]
        return info
    }

    /// subscription.details[].expireTime → Date（web Date.parse 同构 = ISO 字符串；
    /// 数字形态宽容按毫秒时间戳）。返回 nil = 无法解析（不过滤、不展示）
    private static func entitlementEntryDate(_ value: JSONValue?) -> Date? {
        if let ms = value?.doubleValue, ms > 0 {
            return Date(timeIntervalSince1970: ms / 1000)
        }
        if let text = value?.stringValue {
            if let date = Self.isoMilliFormatter.date(from: text) {
                return date
            }
            return Self.isoFormatter.date(from: text)
        }
        return nil
    }

    private static func entitlementEntryExpired(_ value: JSONValue?) -> Bool {
        guard let date = Self.entitlementEntryDate(value) else { return false }
        return date <= Date()
    }

    private static let isoMilliFormatter: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }()

    private static let isoFormatter: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        return formatter
    }()

    private static let shortFormatter: DateFormatter = {
        let formatter = DateFormatter()
        // 日期 pattern 跟随 App 生效语言：中文保留「M 月 d 日 HH:mm」原貌，其余语言走模板
        // （英文「Dec 25, 00:40」）——写死中文 pattern 在英文 locale 直出「12 月 25 日 00:40」
        //（2026-12-20 走查第 3 轮英文轮实拍：用量额度重置时间）
        formatter.locale = Locale.current
        if Locale.current.language.languageCode?.identifier == "zh" {
            formatter.dateFormat = "M 月 d 日 HH:mm"
        } else {
            formatter.setLocalizedDateFormatFromTemplate("MMMdHm")
        }
        return formatter
    }()

    // MARK: 重置卡（usage-stats 三步；web 端 resetType ∈ FIVE_HOUR|WEEK）

    enum CodingPlanResetType: String {
        case fiveHour = "FIVE_HOUR"
        case week = "WEEK"
    }

    private static let usageStatsLogger = Logger(subsystem: "cn.zhupi.mobile", category: "usage-stats")

    /// 使用重置卡（桌面代执行三步，web reset-cards 同构；用户要求仅接线不自动触发）。
    /// 参数口径【实证·bundle 逆向 2026-10-06，审查报告 B-6——原嵌套 scope 形态推翻】：
    /// web 端「scope」只是前端内存变量名/去重键（序列化键 b1e 只用于 Map 缓存），服务端
    /// 三步全部平铺：
    /// ① requestCodingPlanResetOpportunity {preferredProviderId, accountAccess, idempotencyKey}
    /// ② useCodingPlanReset {preferredProviderId, accountAccess, idempotencyKey, resetType}
    /// ③ markCodingPlanResetHistoryRead {preferredProviderId, accountAccess}
    /// 成功后刷新额度/重置状态投影；返回用户可读反馈（nil = 成功）
    func useCodingPlanResetCard(type: CodingPlanResetType) async -> String? {
        guard connection.isActive else {
            return String(localized: "未连接桌面端")
        }
        let idempotencyKey = UUID().uuidString
        // ① 幂等探测领取机会（web 手动路径同构：探测失败不阻断用卡，仅记日志——
        // 用卡资格以先前的 getCodingPlanResetStatus 读数为准，UI 按钮本就以它 gating）
        var request = JSONObjectBuilder()
        request.set("preferredProviderId", resolvedCodingPlanSource.providerId)
        request.set("accountAccess", resolvedCodingPlanSource.accountAccess)
        request.set("idempotencyKey", idempotencyKey)
        do {
            _ = try await Self.usageStatsCall(
                connection, "requestCodingPlanResetOpportunity", request.fields)
        } catch {
            Self.usageStatsLogger.warning(
                "requestCodingPlanResetOpportunity 失败（不阻断用卡）: \(error.localizedDescription)")
        }
        // ② 使用重置卡（平铺四键；失败如实回传 UI）
        var use = JSONObjectBuilder()
        use.set("preferredProviderId", resolvedCodingPlanSource.providerId)
        use.set("accountAccess", resolvedCodingPlanSource.accountAccess)
        use.set("idempotencyKey", idempotencyKey)
        use.set("resetType", type.rawValue)
        do {
            _ = try await Self.usageStatsCall(connection, "useCodingPlanReset", use.fields)
        } catch {
            return String(localized: "领取失败 · \(rpcFailureReason(error))")
        }
        // ③ 清历史未读角标（web fire-and-forget 同构：失败仅记日志，不影响用卡结果）
        var mark = JSONObjectBuilder()
        mark.set("preferredProviderId", resolvedCodingPlanSource.providerId)
        mark.set("accountAccess", resolvedCodingPlanSource.accountAccess)
        do {
            _ = try await Self.usageStatsCall(
                connection, "markCodingPlanResetHistoryRead", mark.fields)
        } catch {
            Self.usageStatsLogger.warning(
                "markCodingPlanResetHistoryRead 失败（不影响用卡结果）: \(error.localizedDescription)")
        }
        // 额度/重置状态回流刷新
        await refreshDesktopReadonlyInfo()
        return nil
    }

    // MARK: 配对流程（L1 → L2 → 成功/失败）

    func connect(server: ServerConfig) async {
        versionMismatch = nil
        cancelAutoReconnect()
        mode = .connecting(server)
        await connectToSaved(server)
    }

    func cancelConnecting() {
        cancelAutoReconnect()
        // 取消落态按场景分流（防快照丢失）：从未连上（remote Store 无
        // 实例）→ .demo（回连接引导页——无数据可保留）；断线重连中取消 →
        // .disconnected（快照保留 + 橙横幅 detail「已取消重连」，可随时再点重连）
        switch mode {
        case .connected:
            // 已连接态从设置进入「添加服务器 / 更新令牌」流程页后点 ✕：此前落 else →
            // .demo，cover 收起即退回未配对连接引导根页，当前连接被 UI 层丢弃
            // （2026-12-19 UI 走查实证：设置页「添加服务器」「访问令牌」之后的行全部
            // 不可达）。已连接没有在途连接可取消，保持现状。
            // 连接层同样不得动：connection.cancelConnecting() 会 teardown 传输并置
            // state=.idle——只保 mode 不保连接 = 「假连接」（mode 仍报 .connected 而
            // socket 已断：其后技能/MCP/插件/记忆页全部落「未连接桌面端」、读写面齐报
            // RPCError，2026-12-20 走查第 3 轮实证——首修只分流了 mode，漏了这一句）。
            break
        case .connecting(let server) where remoteConversationStore != nil:
            connection.cancelConnecting()
            mode = .disconnected(server, String(localized: "已取消重连"))
        default:
            connection.cancelConnecting()
            mode = .demo
        }
    }

    /// L3「重新扫码更新令牌」：以新令牌更新已存服务器并重连
    func updateToken(for server: ServerConfig, token: String) async {
        var updated = server
        updated.token = token
        ServerRegistry.upsert(updated)
        await connect(server: updated)
    }

    /// L5 删除服务器：清 Keychain 令牌与最近连接记录（二次确认后调用）
    ///
    /// 2026-11-27 修正：原实现无条件断开 + teardown + 落 demo——多设备场景下删除
    /// **另一台**闲置记录会把当前正在用的连接一起掐断（设备与配对页列出多台时即可
    /// 复现）。Android `deleteServer` 同缺陷，双端同修。现语义：只有删的就是当前
    /// 连接/连接中/失败/断线所指那台才断连落 demo；删别的记录只清册。
    func deleteServer(_ server: ServerConfig) {
        ServerRegistry.remove(id: server.id)
        let activeServerID: String? = {
            switch mode {
            case .connected(let s), .connecting(let s), .disconnected(let s, _),
                 .connectFailed(let s, _):
                return s.id
            case .demo:
                return nil
            }
        }()
        guard activeServerID == server.id else { return }
        connection.disconnect()
        teardownRemoteStores()
        mode = .demo
    }

    /// 前台恢复存活探测（2026-11-28 根修「后台回来卡正在同步会话」）。
    ///
    /// 根因（专项诊断实证）：iOS 挂起进程后 LAN WebSocket 半开，`receive` 永不回调
    /// 错误 → `ZCodeServerConnection.state` 停在 `.connected`、`isActive` 恒 true
    /// （ZCodeServerConnection.swift:307-310）→ `onConnectionDropped` 不触发 → UI
    /// 全程「以为已连接」，而 `ChannelClient` 全文**无 sendPing、无 idle 看门狗**
    /// → 没有任何机制能发现这条死连接。此后任何 `conversations()` 的串行 await
    /// 都排在这条死 socket 后面（26 工作区 × 30s 超时链 ≈ 13 分钟）。
    ///
    /// **`isActive` 不能作判据**（死连接下恒 true，这正是本 bug 核心）。故用一次
    /// 带短超时的真实只读 RPC 探活：拿到回执才算活。
    ///
    /// - 返回 true = 连接健在（不打断用户）。
    /// - 返回 false = 已调 [reconnect] 重建链路（旧 socket 与陈旧订阅簿记一并作废）。
    @discardableResult
    func probeAndRecoverIfNeeded(timeout: TimeInterval = 5) async -> Bool {
        guard case .connected = mode else { return false }
        // `listSessions` 必填 workspacePath（上游 zcodeAgent.ts:293-297），缺参会被桌面拒收导致每次切前台误重连；
        // 若当前工作区未知则退回无参 `system.info` 探活。
        do {
            if let ws = connection.workspace, !ws.path.isEmpty {
                var builder = JSONObjectBuilder()
                builder.set("workspacePath", ws.path)
                if let identity = ws.workspaceIdentity, !identity.isEmpty {
                    builder.set("workspaceIdentity", identity)
                }
                builder.set("runtimePolicy", "existing-only")
                builder.set("limit", 1)
                _ = try await connection.call(
                    "zcode-agent", "listSessions", .json(.object(builder.fields)), timeout: timeout)
            } else {
                _ = try await connection.call("system", "info", .undefined, timeout: timeout)
            }
            return true
        } catch {
            // 服务端明确回执的 fault（方法未实现 / 参数被拒 / 权限）= 连接是活的，不重连
            // （Android 2026-12-20 模拟器走查实证同构：fault 当死连接 → 重连互相 teardown
            // → 假「连不上电脑」门页；上方注释「缺参会被桌面拒收导致每次切前台误重连」
            // 是同一类病）。只有传输层失败（超时 / 连接关闭 / 未连接）才视为死连接。
            if let rpc = error as? RPCError, !rpc.isTransportFailure { return true }
            // 超时/传输错误 = 死连接（也可能是桌面真的慢）：一律重连，因为
            // 「以为连着其实没连」是用户可见的卡死
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
                UserDefaults.standard.set(
                    "probe failed → reconnect: \(String(describing: error).prefix(160))",
                    forKey: "diag.foregroundProbe")
            }
            await reconnect()
            return false
        }
    }

    /// 重连单飞标记（见 [reconnect]）
    private var reconnectInFlight = false

    /// 断线重连（横幅「重试」/存活探测/自动重连失败后的手动入口）。**单飞**：已有重连
    /// 在途时本次直接合并返回（在途的那次会交付一条全新连接）——两次重连重叠会互相
    /// disconnect/teardown，健康连接被掐断后落「连不上电脑」门页（Android 2026-12-20
    /// 模拟器走查实证：连续切页两次探测各触发一次重连；双端同修）。
    func reconnect() async {
        cancelAutoReconnect()
        guard let server = savedServer, !reconnectInFlight else { return }
        reconnectInFlight = true
        defer { reconnectInFlight = false }
        await connect(server: server)
    }

    /// LAN 掉线后的自动重连：6 次退避（0/2/4/8/10/10s），期间 mode=.connecting
    /// （RootView 横幅显示“正在自动重连 n/6”+取消），成功后恢复 connected；
    /// 全部失败落 .disconnected（保留快照，可手动重连）。
    private func startAutoReconnect(server: ServerConfig, detail: String) {
        cancelAutoReconnect()
        lastAutoReconnectStartedAt = Date()
        lastRelayReconnectAt = nil
        isAutoReconnecting = true
        autoReconnectMax = 6
        autoReconnectAttempt = 0
        autoReconnectFailureDetail = detail
        mode = .connecting(server)
        autoReconnectTask = Task { [weak self] in
            guard let self else { return }
            let delays: [UInt64] = [0, 2, 4, 8, 10, 10]
            for (index, delay) in delays.enumerated() {
                if Task.isCancelled { return }
                if delay > 0 {
                    try? await Task.sleep(nanoseconds: delay * 1_000_000_000)
                }
                if Task.isCancelled { return }
                self.autoReconnectAttempt = index + 1
                self.mode = .connecting(server)
                let result = await self.connectOnce(server)
                if Task.isCancelled { return }
                switch result {
                case .success(let info):
                    await self.finishConnected(server: server, info: info)
                    self.cancelAutoReconnect()
                    return
                case .failure(let error):
                    self.autoReconnectFailureDetail = error.headline
                }
            }
            self.isAutoReconnecting = false
            self.autoReconnectTask = nil
            self.mode = .disconnected(
                server,
                String(localized: "自动重连失败 · \(self.autoReconnectFailureDetail ?? detail)"))
        }
    }

    /// 取消自动重连（用户点横幅取消 / 手动重连 / 连接流程接管）
    func cancelAutoReconnect() {
        autoReconnectTask?.cancel()
        autoReconnectTask = nil
        isAutoReconnecting = false
        autoReconnectAttempt = 0
        autoReconnectMax = 0
    }

    // MARK: - F-1② 网络恢复触发（Android AppSession.onNetworkRestored 同构）

    /// 最近一轮自动重连的启动时刻（网络恢复触发的节流基准）
    private var lastAutoReconnectStartedAt: Date?
    /// 网络恢复触发的最小间隔（两轮自动重连之间；网络抖动 / 路径回调突发只算一次）
    static let autoReconnectMinInterval: TimeInterval = 10
    private let networkPathMonitor = NWPathMonitor()
    private var networkPathMonitorStarted = false

    /// 启动网络路径监视：`.satisfied` 边沿 → [reconnectAfterNetworkRestored] 判定。
    /// NWPathMonitor 回调在后台队列到达，统一跳回 MainActor 再碰会话状态。
    private func startNetworkPathMonitor() {
        guard !networkPathMonitorStarted else { return }
        networkPathMonitorStarted = true
        networkPathMonitor.pathUpdateHandler = { [weak self] path in
            guard path.status == .satisfied else { return }
            Task { @MainActor [weak self] in
                _ = await self?.reconnectAfterNetworkRestored()
            }
        }
        networkPathMonitor.start(queue: DispatchQueue(label: "cn.zhupi.mobile.network-path"))
    }

    /// 网络恢复触发判定（纯函数，单测直测 [networkRestoredTriggersReconnect]）：
    /// 只在「曾连接后掉线、自动重连窗口已耗尽」的 `.disconnected` 态触发——网络断得比 34s
    /// 窗口更久时，此前两端都只能手动重连或切后台回来（2026-12-21 模拟器走查 r15：断网
    /// 40s 后恢复，门页不动）。`.connectFailed`（从未连上）不在此面：那条路走手动重连的
    /// 失败计数与换路 sheet；自动重连进行中不重复起循环。
    static func networkRestoredTriggersReconnect(
        mode: Mode,
        isAutoReconnecting: Bool,
        lastStartedAt: Date?,
        now: Date
    ) -> Bool {
        guard case .disconnected = mode else { return false }
        guard !isAutoReconnecting else { return false }
        if let lastStartedAt, now.timeIntervalSince(lastStartedAt) < autoReconnectMinInterval {
            return false
        }
        return true
    }

    /// @return true = 已启动一轮自动重连
    @discardableResult
    func reconnectAfterNetworkRestored(now: Date = Date()) async -> Bool {
        guard Self.networkRestoredTriggersReconnect(
            mode: mode,
            isAutoReconnecting: isAutoReconnecting,
            lastStartedAt: lastAutoReconnectStartedAt,
            now: now
        ) else { return false }
        guard case .disconnected(let server, let detail) = mode else { return false }
        startAutoReconnect(server: server, detail: detail)
        return true
    }

    /// Relay 传输层内部重连进度（Attempt n/max）：横幅提示；成功后恢复 connected。
    func relayReconnecting(attempt: Int, max: Int) {
        if let last = lastRelayReconnectAt, Date().timeIntervalSince(last) < 3 {
            return // 成功回调已先到，忽略迟到的进度回调
        }
        let server: ServerConfig
        switch mode {
        case .connected(let current):
            server = current
        case .connecting(let current) where isAutoReconnecting:
            server = current
        default:
            return
        }
        guard server.relay != nil else { return }
        isAutoReconnecting = true
        autoReconnectAttempt = attempt
        autoReconnectMax = max
        mode = .connecting(server)
    }

    func relayReconnected() {
        lastRelayReconnectAt = Date()
        isAutoReconnecting = false
        autoReconnectAttempt = 0
        autoReconnectMax = 0
        switch mode {
        case .connecting(let server) where server.relay != nil:
            mode = .connected(server)
            Task { await NotificationService.shared.requestAuthorizationIfNeeded() }
        case .connected:
            break
        default:
            break
        }
    }

    // MARK: OAuth

    func handleOAuthSuccess(tokenSet: OAuthTokenSet, userInfo: OAuthUserInfo) {
        oauthTokenSet = tokenSet
        oauthUserInfo = userInfo
        oauthSessionVersion += 1
        // Keychain 写入已在流程内完成（OAuthLoginFlow 内部 save 成功后才回调成功）
    }

    // MARK: 登录直达会话（项 1）

    /// 登录后设备直达结果（OAuthSuccessView 呈现）
    enum AutoConnectOutcome: Equatable {
        case connected              // 已连上桌面端（cover 由 dismissFlow 收起，直达主界面）
        case noPairedDevice         // 无已配对设备、剪贴板亦无链接 → 引导粘贴链接
        case needsSelection([RelayDeviceSummary]) // 多个在线设备 → 用户选一个
        case failed(String)         // 尝试了已知设备/链接但连接失败 → 引导 + 上次目标
    }

    /// Relay V2 账号设备目录条目（GET /api/v1/remote/device；字段与上游
    /// web-remote-relay contract.ts `WebRemoteControlRelayV2Device` 逐字对应）。
    struct RelayDeviceSummary: Identifiable, Equatable {
        var deviceSid: String
        var deviceMid: String
        var online: Bool
        var createdAt: Int?
        var name: String?
        var platform: String?
        var version: String?

        var id: String { deviceSid }
        var displayName: String {
            let trimmed = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return trimmed.isEmpty ? deviceMid : trimmed
        }
    }

    /// 006 多实例：同 MID 设备组（web WebRemoteControlDeviceGroup 同构，
    /// web-remote-control/contract.ts:6-12）；组内保留全部在线 SID。
    struct RelayDeviceGroup: Identifiable, Equatable {
        let deviceMid: String
        var name: String?
        var platform: String?
        var onlineConnections: [RelayDeviceSummary]

        var id: String { deviceMid }
        var displayName: String { name ?? deviceMid }
        /// 同 MID 在线实例 ≥2 时需要 006 选择 sheet（web sheet 触发口径）
        var needsInstanceSheet: Bool { onlineConnections.count >= 2 }
    }

    /// web `groupWebRemoteControlDevices`（webRemoteControlDeviceGroups.ts:12-56）
    /// 直译：排序 online 优先 → 无名靠后 → name → mid → sid；MID 聚合；
    /// 在线 SID 全保留；离线记录不生成连接。
    /// 纯函数无状态——nonisolated 供单测/非主线程调用
    nonisolated static func groupDevicesByMid(_ devices: [RelayDeviceSummary]) -> [RelayDeviceGroup] {
        let sorted = devices.sorted { a, b in
            let aName = (a.name ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let bName = (b.name ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if a.online != b.online { return a.online }
            if (aName.isEmpty) != (bName.isEmpty) { return !aName.isEmpty }
            if aName != bName { return aName < bName }
            if a.deviceMid != b.deviceMid { return a.deviceMid < b.deviceMid }
            return a.deviceSid < b.deviceSid
        }
        var groups: [String: RelayDeviceGroup] = [:]
        var order: [String] = []
        for record in sorted {
            let key = record.deviceMid
            if groups[key] == nil {
                groups[key] = RelayDeviceGroup(
                    deviceMid: key,
                    name: record.name?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
                        ? record.name?.trimmingCharacters(in: .whitespacesAndNewlines) : nil,
                    platform: nil,
                    onlineConnections: [])
                order.append(key)
            }
            var group = groups[key]!
            if group.platform == nil,
               let platform = record.platform?.trimmingCharacters(in: .whitespacesAndNewlines),
               !platform.isEmpty {
                group.platform = platform
            }
            if record.online {
                group.onlineConnections.append(record)
            }
            groups[key] = group
        }
        return order.compactMap { groups[$0] }
    }

    /// 登录成功后自动发现设备并连接（P0·登录直达会话）。
    ///
    /// 官方 web（webRemoteControlEntry.ts）顺序：设备目录 → 最近 SID 在线优先 →
    /// 最近 MID 唯一在线 → 唯一在线设备；多设备让用户选。移动端对齐：
    /// ① 设备目录（Relay V2 GET /api/v1/remote/device，JWT）可用时按官方规则选；
    /// ② 目录不可用（旧服务/网络）回退 ServerRegistry 已配对中继；
    /// ③ 再回退剪贴板配对链接（E2E 禁用）。
    func autoConnectAfterLogin() async -> AutoConnectOutcome {
        // 登录流程背后可能已完成已保存服务器的自动连接（bootstrap 与登录 cover 并行）
        if case .connected = mode { return .connected }
        if let devices = await fetchRelayDevices() {
            let online = devices.filter(\.online)
            // 最近成功连接过的中继设备（ServerRegistry）优先；等价官方 web 的 last SID。
            let savedSid = ServerRegistry.servers
                .filter { $0.relay != nil }
                .sorted { ($0.lastConnectedAt ?? .distantPast) > ($1.lastConnectedAt ?? .distantPast) }
                .compactMap { $0.relay?.deviceSid }
                .first
            let lastSid = UserDefaults.standard.string(forKey: Self.lastRelayDeviceSidKey)
            let lastMid = UserDefaults.standard.string(forKey: Self.lastRelayDeviceMidKey)
            if let match = Self.selectAutoConnectDevice(
                devices: devices, savedSid: savedSid, lastSid: lastSid, lastMid: lastMid) {
                return await connectAfterLogin(match)
            }
            if online.count > 1 {
                UserDefaults.standard.set(
                    "autoConnect: devices=\(devices.count) online=\(online.count) → selection",
                    forKey: "diag.autoConnect")
                return .needsSelection(online)
            }
            // 目录 0 台在线：继续走本地已配对中继/剪贴板兜底（可能目录刚刷新或账号不一致）
            UserDefaults.standard.set(
                "autoConnect: devices=\(devices.count) online=0 → local fallback",
                forKey: "diag.autoConnect")
        }

        let relayServers = ServerRegistry.servers
            .filter { $0.relay != nil }
            .sorted { ($0.lastConnectedAt ?? .distantPast) > ($1.lastConnectedAt ?? .distantPast) }
        if let target = relayServers.first {
            UserDefaults.standard.set(
                "autoConnect: relay \(target.displayName) sid=\(target.relay?.deviceSid ?? "?")",
                forKey: "diag.autoConnect")
            await connect(server: target)
            if case .connected = mode {
                rememberRelayDevice(sid: target.relay?.deviceSid, mid: target.relay?.deviceMid)
                return .connected
            }
            // 失败：清理失败覆盖态回引导底座（demo），交由引导 UI（不静默、不留半开连接）
            cancelConnecting()
            return .failed(target.displayName)
        }
        // 安全边界（S1）：禁止登录后静默读取系统剪贴板并自动建连——防止任意第三方链接借登录自动外发 JWT。
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            UserDefaults.standard.set("autoConnect: no paired device", forKey: "diag.autoConnect")
        }
        return .noPairedDevice
    }

    /// 连接设备目录中的一台设备（OAuthSuccessView 多设备选择/自动落点共用）。
    @discardableResult
    func connectRelayDevice(_ device: RelayDeviceSummary) async -> AutoConnectOutcome {
        await connectAfterLogin(device)
    }

    /// 官方 web `resolveAutoConnectSid` 的移动端等价：saved SID → last SID → last MID
    /// 唯一在线 → 唯一在线设备；多设备无偏好返回 nil（由 UI 让用户选）。
    nonisolated static func selectAutoConnectDevice(
        devices: [RelayDeviceSummary],
        savedSid: String?,
        lastSid: String?,
        lastMid: String?
    ) -> RelayDeviceSummary? {
        let online = devices.filter(\.online)
        if let savedSid, let match = online.first(where: { $0.deviceSid == savedSid }) {
            return match
        }
        if let lastSid, let match = online.first(where: { $0.deviceSid == lastSid }) {
            return match
        }
        if let lastMid {
            let sameMid = online.filter { $0.deviceMid == lastMid }
            if sameMid.count == 1 { return sameMid[0] }
        }
        if online.count == 1 { return online[0] }
        return nil
    }

    private func connectAfterLogin(_ device: RelayDeviceSummary) async -> AutoConnectOutcome {
        let existing = ServerRegistry.servers.first { $0.relay?.deviceSid == device.deviceSid }
        // 目录来自 Relay V2：已有 V1 hash 配置不能复用（端点/鉴权不同），统一合成 V2 链接。
        let link = (existing?.relay?.isV2 == true ? existing?.relay : nil)
            ?? Self.relayLink(for: device)
        let server = ServerConfig(
            id: existing?.id ?? UUID().uuidString,
            name: existing?.name ?? device.name,
            host: link.endpointHost ?? "zcode.z.ai",
            port: URL(string: link.wssURL)?.port ?? (link.wssURL.lowercased().hasPrefix("ws://") ? 80 : 443),
            useTLS: link.wssURL.lowercased().hasPrefix("wss://"),
            token: "",
            lastConnectedAt: existing?.lastConnectedAt,
            preferredWorkspacePath: existing?.preferredWorkspacePath,
            relay: link)
        UserDefaults.standard.set(
            "autoConnect: device \(device.displayName) sid=\(device.deviceSid)",
            forKey: "diag.autoConnect")
        await connect(server: server)
        if case .connected = mode {
            rememberRelayDevice(sid: device.deviceSid, mid: device.deviceMid)
            return .connected
        }
        cancelConnecting()
        return .failed(device.displayName)
    }

    private static func relayLink(for device: RelayDeviceSummary) -> RelayLinkConfig {
        let origin = URL(string: OAuthConfig.resolve().tokenOrigin)
        let host = origin?.host ?? "zcode.z.ai"
        let scheme = origin?.scheme?.lowercased() == "http" ? "ws" : "wss"
        var components = URLComponents()
        components.scheme = scheme
        components.host = host
        components.port = origin?.port
        components.path = "/api/v1/remote/ws2"
        return RelayLinkConfig(
            wssURL: components.url?.absoluteString ?? "wss://zcode.z.ai/api/v1/remote/ws2",
            machineName: device.name,
            deviceSid: device.deviceSid,
            passHash: nil,
            desktopAppVersion: device.version,
            protocolVersion: 2,
            deviceMid: device.deviceMid)
    }

    /// GET /api/v1/remote/device（Relay V2 账号设备目录）。失败/旧服务返回 nil，
    /// 由调用方回退本地已配对中继（不把目录不可用误报为「没有设备」）。
    private func fetchRelayDevices() async -> [RelayDeviceSummary]? {
        // E2E reset 默认禁用目录探测，避免替身未实现该端点时改变既有登录用例轨迹；
        // 新门禁显式 `-ZCodeE2EAutoConnectDevices` 打开。
        let args = ProcessInfo.processInfo.arguments
        if args.contains("-ZCodeE2EResetState"),
           !args.contains("-ZCodeE2EAutoConnectDevices") {
            return nil
        }
        guard let jwt = OAuthCredentialStore.tokenSet?.zcodeJwtToken,
              !jwt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return nil
        }
        let origin = OAuthConfig.resolve().tokenOrigin
        let base = origin.hasSuffix("/") ? String(origin.dropLast()) : origin
        guard let url = URL(string: base + "/api/v1/remote/device") else { return nil }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(jwt)", forHTTPHeaderField: "Authorization")
        request.timeoutInterval = 12
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              (json["code"] as? Int) == 0,
              let rows = json["data"] as? [[String: Any]] else {
            return nil
        }
        return rows.compactMap { row in
            guard let sid = row["device_sid"] as? String, !sid.isEmpty,
                  let mid = row["device_mid"] as? String, !mid.isEmpty else { return nil }
            let meta = row["meta"] as? [String: Any] ?? [:]
            return RelayDeviceSummary(
                deviceSid: sid,
                deviceMid: mid,
                online: row["online"] as? Bool ?? false,
                createdAt: row["created_at"] as? Int,
                name: meta["name"] as? String,
                platform: meta["platform"] as? String,
                version: meta["version"] as? String)
        }
    }

    private static let lastRelayDeviceSidKey = "relay.lastDeviceSid"
    private static let lastRelayDeviceMidKey = "relay.lastDeviceMid"

    private func rememberRelayDevice(sid: String?, mid: String?) {
        if let sid, !sid.isEmpty {
            UserDefaults.standard.set(sid, forKey: Self.lastRelayDeviceSidKey)
        }
        if let mid, !mid.isEmpty {
            UserDefaults.standard.set(mid, forKey: Self.lastRelayDeviceMidKey)
        }
    }

    /// 退出登录：仅清账户层 tokenSet，不动已保存服务器与连接令牌（9.5 两层凭据模型）
    func logout() {
        OAuthCredentialStore.clear()
        oauthTokenSet = nil
        oauthUserInfo = nil
        oauthCredentialFailure = nil
        oauthSessionVersion += 1
    }

    // MARK: Store 装配

    private func assembleRemoteStores(info: ServerRemoteInfo, workspace: ServerWorkspaceInfo?) async {
        UserDefaults.standard.set("assemble: workspace=\(workspace == nil ? "nil!" : (workspace?.path ?? "?")) info=\(String(describing: info).prefix(200))", forKey: "diag.assemble")
        guard let workspace else { return }
        // P1/M6 重连缓存迁移：同工作区重连时先同步完成行/消息缓存采纳（不迁 conversationStateRevisions，
        // 且已采纳会话记入 fullResyncSnapshotsPending 待首帧整表替换），再公开新 Store 并递增
        // storeEpoch，杜绝异步 adoptCaches 覆写重连后已到达新快照的竞态；工作区切换不迁移。
        let previousConversationStore = remoteConversationStore
        let reuseCaches = assembledWorkspacePath == workspace.path
        let conversationStore = RemoteConversationStore(connection: connection, workspace: workspace)
        assembledWorkspacePath = workspace.path
        if let previousConversationStore, reuseCaches {
            let caches = await previousConversationStore.exportCaches()
            await conversationStore.adoptCaches(caches)
        }
        // 多 workspace：连接期 workspace-list-response 采集的桌面全部工作区回写
        // （聚合任务列表用；active 在首位，单 workspace 行为不变）。store 是 actor，
        // 经 actor 方法回写（跨 actor 隔离）
        let workspaces = info.workspaces
        Task {
            await conversationStore.setAllWorkspaces(workspaces)
            let bootstrapTasks = await connection.relayBootstrapTasks
            // ⑤切换器枚举源（bootstrapWorkspaces 文档）：派生与注入同源同批
            bootstrapWorkspaces = Self.deriveBootstrapWorkspaces(bootstrapTasks)
            await conversationStore.setBootstrapTasks(bootstrapTasks)
        }
        remoteConversationStore = conversationStore
        remoteTaskStore = RemoteTaskStore(connection: connection, workspace: workspace, conversationStore: conversationStore)
        remoteFileStore = RemoteFileStore(connection: connection, workspace: workspace, conversationStore: conversationStore)
        _ = info
        // 世代 +1：触发 .task(id: storeEpoch) 重跑 syncStoresWithSession 完成环境值换绑
        //（P3-10 同 .connected 内换工作区时 mode 不变，靠 epoch 驱动）
        storeEpoch += 1
    }

    private func teardownRemoteStores() {
        remoteConversationStore = nil
        remoteTaskStore = nil
        remoteFileStore = nil
        desktopOAuthInfo = nil
        codingPlanUsage = nil
        codingPlanEntitlements = nil
        bootstrapWorkspaces = []
        assembledWorkspacePath = nil
        storeEpoch += 1
    }

    // MARK: 多工作区切换（P3-10）

    /// bootstrap.tasks 派生的工作区清单（⑤切换器枚举源，2026-10-06）：装配时自
    /// connection.relayBootstrapTasks 派生，断开清空。workspace-list-request 只回桌面
    /// 当前打开的工作区（AGENTS §6 v1.5 实测清单=1，非枚举源），跨工作区枚举只能靠
    /// bootstrap.tasks（实测 256 行/26 工作区，web「所有项目目录」同源）。
    private(set) var bootstrapWorkspaces: [ServerWorkspaceInfo] = []

    /// bootstrap.tasks → 工作区条目（web 同构【移植·bundle 逆向】：任务行按键
    /// `workspaceIdentity?.trim()||workspacePath` 归组进工作区，键即 workspaceKey
    /// ——bundle tc/Ia 同款公式；行内 workspaceIdentity 可选）。按 path 去重保序；
    /// label 取路径末段（Conversation.projectName 同款口径）。
    nonisolated static func deriveBootstrapWorkspaces(_ tasks: JSONValue?) -> [ServerWorkspaceInfo] {
        guard let items = tasks?.arrayValue else { return [] }
        var byPath: [String: ServerWorkspaceInfo] = [:]
        var order: [String] = []
        for item in items {
            guard let d = item.objectValue, let path = d["workspacePath"]?.stringValue,
                  !path.isEmpty else { continue }
            let identity = d["workspaceIdentity"]?.stringValue?
                .trimmingCharacters(in: .whitespacesAndNewlines)
            if byPath[path] == nil {
                byPath[path] = ServerWorkspaceInfo(
                    path: path,
                    label: path.split(separator: "/").last.map(String.init),
                    workspaceIdentity: identity?.isEmpty == false ? identity : nil)
                order.append(path)
            } else if let identity, !identity.isEmpty,
                      byPath[path]?.workspaceIdentity == nil {
                // 同工作区多行：补首个非空身份（远端工作区判别键，切换反查用）
                byPath[path]?.workspaceIdentity = identity
            }
        }
        return order.compactMap { byPath[$0] }
    }

    /// 切换器清单（⑤修复，2026-10-06 真机报障「切换器只剩 mtt_mobile」）：连接层采集
    /// 清单（workspace-list-response/updated，C-15 canBridge 已过滤、active 首位）∪
    /// bootstrap.tasks 派生全量，按 path 去重。派生条目无 kind 字段，按 C-15「kind
    /// 缺席视为非 remote」恒可桥（web 对任务归组的工作区同口径，不过滤）。
    var switcherWorkspaces: [ServerWorkspaceInfo] {
        var merged: [ServerWorkspaceInfo] = []
        var seenPaths: Set<String> = []
        for entry in connection.serverInfo?.workspaces ?? [] where !seenPaths.contains(entry.path) {
            seenPaths.insert(entry.path)
            merged.append(entry)
        }
        for entry in bootstrapWorkspaces where !seenPaths.contains(entry.path) {
            seenPaths.insert(entry.path)
            merged.append(entry)
        }
        return merged
    }

    /// 切换在途守卫（并发切换串行化，P3-10 §10.3）：上一笔切换事务未完成时新请求
    /// 拒绝并提示——切换器 UI 的 isSwitching 禁用只覆盖单视图入口，此处为会话级
    /// 纵深防御（切换器之外的未来入口/竞态复入不得把 Store/桥留中间态）
    private var isSwitchingWorkspace = false

    /// 切换活动工作区（中继连接）：connection.switchRelayWorkspace（桥重开 →
    /// 订阅重定向 → workspace-config 重订）→ 以新工作区重跑 assembleRemoteStores，
    /// epoch 触发环境值换绑（各页经新 Store 实例自动 loading → 新数据，会话/文件/
    /// 任务三面板同换视角）。返回 nil = 成功；非 nil = 用户可读失败原因（含底层
    /// detail；失败时原工作区 Store、connection.workspace 与桥均保持不动——
    /// 失败口径由 connection 层桥回滚保证，RelayChannelClient.switchBridgeWorkspace）。
    func switchWorkspace(to target: ServerWorkspaceInfo) async -> String? {
        guard case .connected = mode else {
            return String(localized: "未连接桌面端")
        }
        guard !isSwitchingWorkspace else {
            return String(localized: "已有工作区切换在进行中，请稍后再试")
        }
        isSwitchingWorkspace = true
        defer { isSwitchingWorkspace = false }
        switch await connection.switchRelayWorkspace(to: target) {
        case .success(let workspace):
            // 完成后复核连接态：切换在途期间断线/重连会重装配 Store（connectToSaved），
            // 迟到的成功事务不得覆盖重连链路的新 Store——重连自会以正确工作区装配
            guard case .connected = mode, let info = connection.serverInfo else {
                return String(localized: "切换结果未落定 · 连接已变化，请重试")
            }
            await assembleRemoteStores(info: info, workspace: workspace)
            return nil
        case .failure(let error):
            // 失败带出底层原因（原 Store/工作区不动）；.transport 携桥层原文
            //（桌面拒绝 reason / 超时 / 并发拒绝），其余形态回退 headline
            let detail: String
            if case .transport(let message) = error { detail = message }
            else { detail = error.headline }
            return String(localized: "切换失败 · 已保持当前工作区（\(detail)）")
        }
    }

    // MARK: 连接测试（L4-B：1.5s 超时，仅探测不建 WS）

    func testConnection(to server: ServerConfig) async -> ServerInfoClient.ProbeResult {
        await ServerInfoClient.probe(server: server, timeout: 1.5)
    }

    /// 在线探测点（L1/L4：1.5s 超时，绿=可达 / 灰=不可达 / 半透明=未探测）。
    /// 中继服务器无 /api/server-info HTTP 面（在线性由连接态体现），跳过探测。
    func probeSavedServer() async -> ServerInfoClient.ProbeResult? {
        guard let server = savedServer else { return nil }
        if server.relay != nil { return nil }
        return await testConnection(to: server)
    }
}
