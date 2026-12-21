package cn.zhupi.android.connection

// 直译自 ios/ZCodeMobileApp/Sources/Services/Remote/AppSession.swift（1358 行）：
// 应用会话装配层——连接生命周期（五态 Mode）+ Store 装配策略 + 桌面端只读信息
// （oauth / usage-stats 投影）+ 服务器注册表接线 + 多工作区枚举。
//
// 装配策略（对齐修复后，iOS 原文 :164-170 逐字）：
// - 连接成功 → 真实 API 实现 Store 协议（remote 面）；
// - 断线/连接中 → 保留现有 Store 引用（断线保留最后快照，不回落引导页——iOS 13-③
//   黄色横幅口径：mode 切 Disconnected 但不 teardown）；
// - 未配对/连接失败 → Empty*Store 空实现（**未连接 ≠ 演示**：无假数据；未配对=连接
//   引导页为根，失败=空数据 + 红横幅重试）。
// 红线（交接 §0-4 / AGENTS §5-13）：Mock 演示数据仅测试用途，正式路径永不装配——
// Android 侧自 M1 起即无任何 Mock Store 编译引用，本类不存在演示装配分支。
//
// 并发模型适配（docs/Android开发交接.md §2.2）：
// - Swift @MainActor @Observable → StateFlow 投影（mode/storeSurface/桌面只读四投影）；
//   回调改写（onConnectionDropped）在连接层后台线程到达，StateFlow 写入线程安全；
// - UserDefaults diag.* → [diagListener] 钩子（键名与 iOS 同名；:app 接线落 logcat/
//   文件，缺省静默）+ [diagModeEnabled] 守卫（iOS diag.wf.mode 在场判定的对等口径）；
// - ProcessInfo.arguments → 构造参数 [startupArguments]（App 进程无 argv 面；:app 由
//   启动 intent/instrumentation args 注入）；
// - `String(localized:)` → 同串字面量（同 Models.kt 文件头约定）。
//
// 未移植面（如实挂账，非本批范围）：
// - OAuth 账户层（OAuthTokenSet/OAuthCredentialStore/Keychain、handleOAuthSuccess/
//   logout/autoConnectAfterLogin 登录直达）：Android 无 OAuth 模型与凭据存储，登录 UI
//   未开工（协议面不受影响——连接层凭据只走 ServerConfig.token/relay.passHash）；
// - usage-stats 投影在本类自有承载（iOS AppSession usageStatsCall 同位直译）：
//   codingPlanUsage/entitlements/useCodingPlanResetCard，UI 数据源恒为本类
// - iOS P1 重连缓存迁移（exportCaches/adoptCaches）：Android RemoteConversationStore
//   未移植该对方法，重连即重建行缓存（同批 iOS Task { adoptCaches } 面如实挂账）。

import cn.zhupi.android.protocol.relay.RelayLinkConfig
import cn.zhupi.android.protocol.ConnectURLParser
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.protocol.JSONObjectBuilder
import cn.zhupi.android.protocol.JsonParseException
import cn.zhupi.android.protocol.RPCChannelTransport
import cn.zhupi.android.protocol.RPCError
import cn.zhupi.android.protocol.RPCValue
import cn.zhupi.android.protocol.EventSubscription
import cn.zhupi.android.store.ConversationStore
import cn.zhupi.android.store.EmptyConversationStore
import cn.zhupi.android.store.EmptyFileStore
import cn.zhupi.android.store.EmptyTaskStore
import cn.zhupi.android.store.FileStore
import cn.zhupi.android.store.RemoteConversationStore
import cn.zhupi.android.store.RemoteFileStore
import cn.zhupi.android.store.RemoteSessionsIndexStore
import cn.zhupi.android.store.RemoteTaskStore
import cn.zhupi.android.store.StoreWorkspaceInfo
import cn.zhupi.android.store.WorkflowMirrorStore
import cn.zhupi.android.store.TaskStore
import java.net.HttpURLConnection
import java.net.URL
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

// MARK: - 桌面端只读信息模型（oauth / usage-stats 投影；AppSession.swift:4-160 直译）

/** 桌面端 OAuth 登录展示态：provider 名单 + 当前 provider + 登录用户/过期态（纯只读安全面）。 */
data class DesktopOAuthInfo(
    val providers: List<String> = emptyList(),
    val activeProvider: String? = null,
    val authenticated: Boolean = false,
    val requiresReauthentication: Boolean = false,
    val userName: String? = null,
    val userHandle: String? = null,
)

/**
 * 单个额度窗口（level 词表宽容映射：five-hour/weekly/monthly）。
 * iOS SwiftUI Identifiable 的 id 用 label——同 type 两窗（5 小时/每周都叫 TOKENS_LIMIT）
 * 以 level 作 id 会重复渲染（原文 :56-58 注）；Android 列表渲染沿用 label 键约定。
 */
data class CodingPlanQuotaWindow(
    val level: String,
    val label: String,
    val used: Int? = null,
    val limit: Int? = null,
    val unit: String? = null,
    val percentUsed: Double? = null,
    val resetsAtText: String? = null,
) {
    /** 剩余比例（0~1；无 percentage 时由 used/limit 推导；原文 :61-67 同式）。 */
    val percentRemaining: Double?
        get() {
            percentUsed?.let { return (1 - it / 100).coerceIn(0.0, 1.0) }
            val usedValue = used ?: return null
            val limitValue = limit ?: return null
            if (limitValue <= 0) return null
            return ((limitValue - usedValue).toDouble() / limitValue.toDouble()).coerceIn(0.0, 1.0)
        }
}

/** 重置卡信息（2026-10-05 取证：available*Resets 数组 + latest*ResetHistory.usedAt + 分组最早过期）。 */
data class CodingPlanResetCards(
    val fiveHourCount: Int = 0,
    val weekCount: Int = 0,
    /** 最早过期（5 小时卡组）——5h/周卡分别作用于对应窗口，分开展示（用户裁决不合并取最早） */
    val fiveHourEarliestText: String? = null,
    /** 最早过期（周卡组） */
    val weekEarliestText: String? = null,
    /** 最近一次使用（5h 窗） */
    val lastFiveHourUsedText: String? = null,
    /** 最近一次使用（周窗） */
    val lastWeekUsedText: String? = null,
)

/** Coding Plan 用量只读投影（设置用户卡数据源；无数据 UI 不渲染进度条——H10，不回退演示值）。 */
data class CodingPlanUsageInfo(
    val percentRemaining: Double? = null,
    val used: Int? = null,
    val limit: Int? = null,
    val unitText: String? = null,
    val resetsAtText: String? = null,
    /** 全部额度窗口（quota.limits：5 小时/每周/每月；此前只取首窗致「额度不正确」） */
    val windows: List<CodingPlanQuotaWindow> = emptyList(),
    /** 重置卡（getCodingPlanResetStatus；null = 未取到） */
    val resetCards: CodingPlanResetCards? = null,
)

/** 套餐权益条目（getEntitlementSnapshot subscription.details[]；web $Fe 同构，过期条目过滤）。 */
data class CodingPlanEntitlement(
    val name: String,
    /** 数值/额度文案（web 回执无此层，恒 null；保留渲染位） */
    val value: String? = null,
    val detail: String? = null,
)

/**
 * 套餐权益快照（P3-9 额度页；web 口径审查报告 B-5）：null = 调用失败/未连接（诚实降级）；
 * noPlan = 未订阅套餐（web 空态判定）；entitlements 空 = 成功但无在期条目（不渲染子块）。
 */
data class CodingPlanEntitlementInfo(
    /** 套餐档位（web IAt 同构：quota.level 优先，回落 subscription.details[0].productName） */
    val tier: String? = null,
    val entitlements: List<CodingPlanEntitlement> = emptyList(),
    /** unavailableReason === "no_plan"（未订阅套餐——web 空态文案口径） */
    val noPlan: Boolean = false,
    /** 其他不可用原因（not_configured/not_authenticated/unavailable 等） */
    val unavailableReason: String? = null,
    /** 顶层 remaining（web 仅做在场判定；单位语义未取证，原样透出） */
    val remainingText: String? = null,
    /** mcpQuota.aggregate 原始形态（§11.2：MCP 配额只在 entitlement 快照——
     * usage-stats.ts:80-86/269-280 实证 usage 快照无此键；供 usage 窗口合并造「ZCode MCP」行） */
    val mcpQuotaAggregate: JSONValue? = null,
)

/** 使用统计快照（usage-stats.getAppUsageSnapshot；桌面「使用统计」页同源数据）。 */
data class AppUsageInfo(
    val summary: AppUsageSummary,
    val models: List<AppUsageModelSlice>,
    val daily: List<AppUsageDailyPoint>,
    val tools: List<AppUsageToolStat>,
)

data class AppUsageSummary(
    val totalTokens: Double? = null,
    val peakDayTokens: Double? = null,
    val longestSessionMs: Int? = null,
    val currentStreakDays: Int? = null,
    val longestStreakDays: Int? = null,
    val totalSessions: Int? = null,
    val totalTurns: Int? = null,
    val activeDays: Int? = null,
    val cacheHitRate: Double? = null,
    val favoriteModelId: String? = null,
    val favoriteModelShare: Double? = null,
)

/** 模型用量占比（桌面 donut 的移动端等价呈现：占比条 + 百分比）。 */
data class AppUsageModelSlice(
    val modelId: String,
    val totalTokens: Double,
    val share: Double? = null,
)

/** 每日各模型 token（趋势折线数据点；date=yyyy-MM-dd）。 */
data class AppUsageDailyPoint(
    val date: String,
    val byModel: Map<String, Double>,
)

/** 工具调用统计。 */
data class AppUsageToolStat(
    val toolName: String,
    val callCount: Int,
    val avgDurationMs: Double,
    val errorRate: Double? = null,
)

// MARK: - 应用会话装配（iOS AppSession.swift:162-1358 主体直译）

/**
 * Store 装配面（iOS remoteConversationStore/remoteTaskStore/remoteFileStore 三可选属性 +
 * storeEpoch 的 Kotlin 承载）：字段恒非空——未连接/失败态即 Empty 三件（红线：无 Mock，
 * 读面空、写面如实失败），UI 永不判空；换源绑定以 [epoch] 为 key（视图/ViewModel 按
 * store 实例重建，防永久抱空 store——iOS .task(id: storeEpoch) 环境值换绑同语义）。
 *
 * 连接态三件 = 真实实现（iOS assembleRemoteStores 同构）：
 * - conversation = [RemoteConversationStore]（行读/发送/审批/信封命令面；会话列表读面
 *   委托 sessions-index 订阅直供——:store 承载口径）；
 * - task = RemoteTaskStore（审批/停止经 RemoteConversationBridge 注入上者）；
 * - file = RemoteFileStore（会话维度变更经 FileConversationAnchor 注入上者）。
 */
data class StoreSurface(
    val epoch: Int,
    val conversation: ConversationStore,
    val task: TaskStore,
    val file: FileStore,
    /** sessions-index 订阅面（连接态非空：列表失败文本 conversationsLoadFailure 的读源） */
    val sessionsIndex: RemoteSessionsIndexStore?,
    /** 装配时工作区（未连接 null） */
    val workspace: ServerWorkspaceInfo?,
) {
    companion object {
        fun empty(epoch: Int): StoreSurface = StoreSurface(
            epoch = epoch,
            conversation = EmptyConversationStore(),
            task = EmptyTaskStore(),
            file = EmptyFileStore(),
            sessionsIndex = null,
            workspace = null,
        )
    }
}

/**
 * :store 的 RPCChannelTransport 适配：一切调用转发 [ZCodeServerConnection].call/listen——
 * ReadOnlyGate 出口拦截与握手自愈对 Store 调用面同等生效（工程纪律 §5-5 唯一出口；
 * 未连接时 listen 返回空句柄：Store 的 subscribe 调用随即 NotConnected 失败走各自兜底链，
 * 语义与 iOS「未连接 listen 得空订阅」一致）。
 */
internal class ConnectionTransport(
    private val connection: ZCodeServerConnection,
) : RPCChannelTransport {
    override suspend fun call(
        channel: String,
        command: String,
        arg: RPCValue,
        timeout: kotlin.time.Duration,
    ): RPCValue = connection.call(channel, command, arg, timeout)

    override suspend fun listen(
        channel: String,
        event: String,
        arg: RPCValue,
        handler: (RPCValue) -> Unit,
        onError: ((RPCError) -> Unit)?,
    ): EventSubscription = connection.listen(channel, event, arg, handler, onError)
        ?: EventSubscription { }

    override suspend fun disconnect() = connection.disconnect()
}

/**
 * 应用会话装配（iOS @MainActor @Observable AppSession 直译）。
 * 生命周期：init（E2E 复位先于凭据加载）→ bootstrap（冷启动自动重连）→ connect/
 * cancelConnecting/reconnect/updateToken/deleteServer → assembleStores/teardownStores。
 */
class AppSession(
    /** iOS Bundle.main CFBundleShortVersionString 的构造参数对应物（透传连接握手 appVersion）。 */
    val appVersion: String = ZCodeServerConnection.DEFAULT_APP_VERSION,
    /** 服务器注册表持久化后端（:app 注入 SharedPreferences 承接；测试注入内存实现）。 */
    registryPersistence: ServerRegistryPersistence = InMemoryServerRegistryPersistence(),
    /** 启动参数（iOS ProcessInfo.arguments 对应物；E2E/诊断钩子从此读取）。 */
    val startupArguments: List<String> = emptyList(),
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /**
     * 中继 bootstrap.tasks 数据源（iOS connection.relayBootstrapTasks 的注入面）：M6 中继
     * 客户端落位后由装配方回填；局域网直连恒 null = 不注水（iOS 非 中继连接为 nil 同口径）。
     */
    var bootstrapTasksProvider: (suspend () -> JSONValue?)? = null,
    /**
     * OAuth 账户凭据持久化后端（iOS Keychain 对应物；:app 注入 Keystore 加密实现，
     * 测试注入内存实现）。与连接凭据（ServerRegistry）是两套独立存储。
     */
    oauthPersistence: OAuthCredentialPersistence = InMemoryOAuthCredentialPersistence(),
    /**
     * 工作流状态镜像持久化后端（iOS `wf.runs.mirror.<id>` UserDefaults 对应物；
     * :app 注入 SharedPreferences 实现，确保冷启动快照未到前仍可水合工作流卡片）。
     */
    private val workflowMirrorStore: WorkflowMirrorStore? = null,
    /**
     * F-1 掉线自动重连的退避序列（毫秒；iOS `delays [0, 2, 4, 8, 10, 10]` 同值）。测试注入
     * 短序列——默认全序列 34s，单测等不起。
     */
    private val autoReconnectDelaysMs: LongArray = longArrayOf(0, 2_000, 4_000, 8_000, 10_000, 10_000),
    /** 自动重连节流用的时钟（测试注入虚拟时钟）。 */
    private val autoReconnectClock: () -> Long = { System.currentTimeMillis() },
) {

    // MARK: 连接五态（iOS enum Mode 直译；Swift Equatable → Kotlin data class 值相等）

    sealed class Mode {
        /** 未配对（连接引导页为根；无演示数据——Mock 红线） */
        data object Demo : Mode()

        data class Connecting(val server: ServerConfig) : Mode()

        data class Connected(val server: ServerConfig) : Mode()

        /** 连接失败（空数据 + 红横幅重试） */
        data class ConnectFailed(val server: ServerConfig, val error: ConnectError) : Mode()

        /** 曾连接后断线（保留最后快照 + 橙横幅重连） */
        data class Disconnected(val server: ServerConfig, val detail: String) : Mode()
    }

    // MARK: 连接层

    private val _mode = MutableStateFlow<Mode>(Mode.Demo)

    /**
     * 连续连接失败计数（2026-11-26 用户裁决 A：连败 2 次自动弹「换一种方式」sheet；
     * 连接成功清零。门页据此自动呈现换路建议，避免在死路上反复重试）。
     */
    var consecutiveConnectFailures: Int = 0
        private set

    /** iOS @Observable mode 的 Kotlin 投影（UI collectAsState 承接刷新）。 */
    val mode: StateFlow<Mode>
        get() = _mode

    val connection: ZCodeServerConnection = ZCodeServerConnection(appVersion = appVersion)

    // MARK: Store 装配面（P3-10 世代语义）

    private val _storeSurface = MutableStateFlow(StoreSurface.empty(epoch = 0))

    /**
     * Store 装配面（未连接 = Empty 三件）。装配成功与 teardown 时 epoch +1——UI 层以
     * epoch/实例为 key 重挂观察流（iOS storeEpoch 驱动 .task 重跑同语义）。
     */
    val storeSurface: StateFlow<StoreSurface>
        get() = _storeSurface

    /** Store 装配世代（iOS storeEpoch 直译；= storeSurface.value.epoch）。 */
    val storeEpoch: Int
        get() = _storeSurface.value.epoch

    /** 当前装配的工作区路径（P1 重连缓存迁移判定用：teardown 清空；迁移面随 M3 接入）。 */
    private var assembledWorkspacePath: String? = null

    /** 会话级纵深防御守卫（switchWorkspace 并发切换串行化，iOS :1309 直译）。 */
    private var isSwitchingWorkspace = false

    /** 断线保留快照判定用（iOS `remoteConversationStore != nil` 的具名承载）。 */
    private var storesAssembled = false

    // MARK: 桌面端只读信息（oauth / usage-stats 只读面；连接态拉取，断开清空）

    private val _desktopOAuthInfo = MutableStateFlow<DesktopOAuthInfo?>(null)
    val desktopOAuthInfo: StateFlow<DesktopOAuthInfo?>
        get() = _desktopOAuthInfo

    private val _codingPlanUsage = MutableStateFlow<CodingPlanUsageInfo?>(null)
    val codingPlanUsage: StateFlow<CodingPlanUsageInfo?>
        get() = _codingPlanUsage

    private val _codingPlanEntitlements = MutableStateFlow<CodingPlanEntitlementInfo?>(null)
    val codingPlanEntitlements: StateFlow<CodingPlanEntitlementInfo?>
        get() = _codingPlanEntitlements

    private val _appUsageSnapshot = MutableStateFlow<AppUsageInfo?>(null)
    val appUsageSnapshot: StateFlow<AppUsageInfo?>
        get() = _appUsageSnapshot

    // MARK: 多工作区枚举（⑤切换器派生源；bootstrap.tasks 面见 assembleStores）

    private val _bootstrapWorkspaces = MutableStateFlow<List<ServerWorkspaceInfo>>(emptyList())

    /** bootstrap.tasks 派生的工作区清单（装配时派生，断开清空；iOS :1258 直译）。 */
    val bootstrapWorkspaces: StateFlow<List<ServerWorkspaceInfo>>
        get() = _bootstrapWorkspaces

    // MARK: 诊断承载（iOS UserDefaults diag.* 的 Kotlin 钩子；键名与 iOS 同名）

    /**
     * 诊断写出点（键名与 iOS diag.* 同名；缺省 null = 静默）。:app 装配层接线到
     * logcat/文件；与 iOS 一致，诊断键不承载业务逻辑。
     */
    var diagListener: ((key: String, value: String) -> Unit)? = null

    /** iOS `UserDefaults.standard.string(forKey: "diag.wf.mode") != nil` 的对等口径：
     * 启动参数携 -ZCodeDiag* 前缀即开（取证用 one-shot diag 键由此 gating）。 */
    private val diagModeEnabled: Boolean =
        startupArguments.any { it.startsWith("-ZCodeDiag") }

    private fun diag(key: String, value: String) {
        diagListener?.invoke(key, value)
    }

    // MARK: 注册表与便捷投影

    private val registry: ServerRegistry = ServerRegistry(registryPersistence)

    /** 已保存服务器（最近连接一台，L4 多台口径：N>1 跳最近连接）。 */
    val savedServer: ServerConfig?
        get() = registry.selectedServer ?: registry.servers.firstOrNull()

    /** 是否已连接桌面端（横幅/入口 gating 便捷属性）。 */
    val isConnected: Boolean
        get() = _mode.value is Mode.Connected

    /** 连接中进度（仅 mode=Connecting 时透出；iOS connectProgress 同守卫）。 */
    val connectProgress: ConnectProgress?
        get() {
            if (_mode.value !is Mode.Connecting) return null
            return (connection.state.value as? ZCodeServerConnection.ConnectionState.Connecting)?.progress
        }

    /** 连接日志（最近 40 条快照副本；L2 面板数据源）。 */
    val connectLogs: List<ConnectLogLine>
        get() = connection.logs()

    /**
     * 已保存服务器只读快照（诊断导出 servers 行数据源；iOS ServerRegistry.servers
     * 对位——2026-11-25 Android↔iOS 一致性收敛轮 D18 诊断页）。
     */
    val savedServers: List<ServerConfig>
        get() = registry.servers

    /**
     * 注册表变更代数（UI 重组键）。
     *
     * [savedServers] 是持久化直读计算属性，Compose 观察不到——设备页「本机已配对」列表
     * 曾因此停在进入时的快照（扫码新增设备后不刷新，2026-11-27 用户报障根因之二）。
     * 页面 `collectAsStateWithLifecycle` 本流并以其为 `remember` 键即可。
     */
    val serverRegistryRevision: kotlinx.coroutines.flow.StateFlow<Int>
        get() = registry.revision

    private val scope = CoroutineScope(SupervisorJob() + backgroundDispatcher)

    // MARK: - OAuth 账户层（iOS AppSession.swift:1276-1514 同构）
    //
    // 与连接凭据（ServerRegistry）是两套独立凭据：退出登录只清账户层，不动已保存服务器。

    private val oauthConfig = OAuthConfig.resolve(startupArguments)
    val oauthCredentials: OAuthCredentialStore = OAuthCredentialStore(oauthPersistence)
    private val oauthClient = ZaiOAuthClient(oauthConfig)
    private val deviceCatalog = RelayDeviceCatalog()
    private val sharePreviewClient = SharePreviewClient()

    /** 桌面版本与链接声明不一致时的「桌面当前版本」（非 null = 需阻断提示）。 */
    private val _versionMismatch = MutableStateFlow<String?>(null)
    val versionMismatch: StateFlow<String?> = _versionMismatch

    /**
     * 用户确认「重新加载」：把**实际桌面版本回写进已保存链接**再重连。
     *
     * web 的做法是把 `app_version` 改写到 URL 后 navigate（`webRemoteControlVersion.ts:38-46`）；
     * 移动端等价于改写 `relay.desktopAppVersion`。缺少这一步会死循环——用旧版本链接重连必然再次不一致。
     */
    fun confirmVersionReload() {
        val version = _versionMismatch.value ?: return
        val server = (_mode.value as? Mode.Connected)?.server
        if (server != null) {
            val relay = server.relay
            if (relay != null) {
                registry.upsert(server.copy(relay = relay.copy(desktopAppVersion = version)))
            }
        }
        _versionMismatch.value = null
    }

    private val _oauthSessionVersion = MutableStateFlow(0)
    val oauthSessionVersion: StateFlow<Int> = _oauthSessionVersion

    /** 进行中的授权（provider + nonce）：回调时必须与 state 里的 nonce 对上。 */
    @Volatile
    private var pendingOAuth: Pair<OAuthProviderId, String>? = null

    @Volatile
    private var lastRelayDeviceSid: String? = null

    @Volatile
    private var lastRelayDeviceMid: String? = null

    val oauthTokenSet: OAuthTokenSet?
        get() = oauthCredentials.tokenSet

    val oauthUserInfo: OAuthUserInfo?
        get() = oauthCredentials.userInfo

    val isLoggedIn: Boolean
        get() = oauthCredentials.tokenSet != null

    val isOAuthExpired: Boolean
        get() = oauthCredentials.tokenSet?.let { oauthCredentials.isExpired(it) } ?: false

    /**
     * 账户层凭据**读取失败**原因（null = 正常或本来没登录）。
     * 2026-11-19 新增：把「密钥失效/换设备/存储不可用」与「真的没登录」区分开——
     * 未登录 UI 不得把前者显示成「未登录」，否则用户以为登录态丢了
     * （web `systemCredentialCipher.ts:67-75` 同纪律）。
     */
    val oauthCredentialReadFailure: OAuthCredentialReadFailure?
        get() = oauthCredentials.lastReadFailure

    /** 读失败的可执行说明（空串 = 无异常），UI 直接上屏。APP-DIFF[D017] platform: 移动端为单行/卡片形态。 */
    val oauthCredentialFailureMessage: String
        get() = oauthCredentials.lastReadFailure
            ?.let { CredentialReadPolicy.message(it) }
            .orEmpty()

    /** 重试读取账户层凭据（登录/设置页「重试」入口）；语义同构造期，不可用时不清理。 */
    fun reloadOAuthCredentials() {
        oauthCredentials.reload()
        _oauthSessionVersion.value += 1
    }

    /** 登录后设备直达结果（iOS `AutoConnectOutcome`；UI 据此渲染）。 */
    sealed class AutoConnectOutcome {
        data object Connected : AutoConnectOutcome()

        data object NoPairedDevice : AutoConnectOutcome()

        data class NeedsSelection(val devices: List<RelayDeviceSummary>) : AutoConnectOutcome()

        data class Failed(val target: String) : AutoConnectOutcome()
    }

    /** ① 发起授权：返回授权 URL（UI 用 WebView 打开），并记下 nonce 供回调校验。 */
    fun beginOAuth(provider: OAuthProviderId): String {
        val nonce = UUID.randomUUID().toString()
        pendingOAuth = provider to nonce
        return oauthClient.buildAuthorizeUrl(provider, OAuthStateCodec.buildState(nonce))
    }

    /**
     * ② 回调落地：校验 state → 用 code 换 token → 落凭据 → 推送登录态。
     * 任一环节失败抛 [OAuthException]（调用方按五态呈现文案，不吞错）。
     */
    @Throws(OAuthException::class)
    suspend fun completeOAuth(
        callbackUrl: String,
        cookieHeader: String? = null,
    ): OAuthCredentialStore.Credentials {
        val params = oauthClient.parseCallbackParams(callbackUrl)
        val pending = pendingOAuth
        val actualNonce = OAuthStateCodec.nonce(params.state)
        if (pending == null || actualNonce == null || actualNonce != pending.second) {
            throw OAuthException.StateMismatch()
        }
        params.error?.let { throw OAuthException.ServerError(it) }
        val code = params.code ?: throw OAuthException.ServerError("授权回调缺少 code")
        val credentials = oauthClient.exchangeToken(
            provider = pending.first,
            code = code,
            state = params.state,
            cookieHeader = cookieHeader,
        )
        oauthCredentials.save(credentials.tokenSet, credentials.userInfo)
        pendingOAuth = null
        _oauthSessionVersion.value += 1
        return credentials
    }

    /**
     * **调试专用**：直接注入账户凭据，跳过 OAuth 交换。
     *
     * 只在 debug 构建的「开发者」入口暴露（release 无入口）——用于无账号密码时验证
     * 设备目录 / Relay V2 链路。id 取 JWT 载荷的 user_id/sub，不编造身份。
     */
    fun injectCredentials(accessToken: String, zcodeJwtToken: String, displayName: String) {
        val payload = zcodeJwtToken.split('.').getOrNull(1)?.let { body ->
            runCatching {
                val padded = body.replace('-', '+').replace('_', '/') + "=".repeat((4 - body.length % 4) % 4)
                cn.zhupi.android.protocol.JSONValue.parse(java.util.Base64.getDecoder().decode(padded))
            }.getOrNull()
        }
        val id = payload?.get("user_id")?.stringValue ?: payload?.get("sub")?.stringValue ?: "unknown"
        oauthCredentials.save(
            OAuthTokenSet(accessToken = accessToken, zcodeJwtToken = zcodeJwtToken, expiresAt = null),
            OAuthUserInfo(id = id, username = displayName, displayName = displayName, avatarUrl = null),
        )
        _oauthSessionVersion.value += 1
    }

    /** 凭据已由调用方落盘后的状态推送（iOS `handleOAuthSuccess`）。 */
    fun handleOAuthSuccess(tokenSet: OAuthTokenSet, userInfo: OAuthUserInfo) {
        oauthCredentials.save(tokenSet, userInfo)
        _oauthSessionVersion.value += 1
    }

    /** 退出登录：仅清账户层 tokenSet，不动已保存服务器与连接令牌。 */
    fun logout() {
        oauthCredentials.clear()
        pendingOAuth = null
        _oauthSessionVersion.value += 1
    }

    /**
     * 登录成功后自动发现设备并连接（iOS `autoConnectAfterLogin` :1318-1376）。
     *
     * 顺序：设备目录（JWT）按官方规则选 → 多在线设备让用户选 → 目录不可用则回退本地已配对中继。
     */
    suspend fun autoConnectAfterLogin(): AutoConnectOutcome {
        if (_mode.value is Mode.Connected) return AutoConnectOutcome.Connected

        val devices = kotlinx.coroutines.withContext(Dispatchers.IO) { fetchRelayDevices() }
        if (devices != null) {
            val online = devices.filter { it.online }
            val savedSid = registry.servers
                .filter { it.relay != null }
                .sortedByDescending { it.lastConnectedAt ?: Long.MIN_VALUE }
                .mapNotNull { it.relay?.deviceSid }
                .firstOrNull()
            val match = RelayDeviceCatalog.selectAutoConnectDevice(
                devices = devices,
                savedSid = savedSid,
                lastSid = lastRelayDeviceSid,
                lastMid = lastRelayDeviceMid,
            )
            if (match != null) return connectRelayDevice(match)
            if (online.size > 1) return AutoConnectOutcome.NeedsSelection(online)
        }

        val target = registry.servers
            .filter { it.relay != null }
            .sortedByDescending { it.lastConnectedAt ?: Long.MIN_VALUE }
            .firstOrNull()
            ?: return AutoConnectOutcome.NoPairedDevice
        connect(target)
        if (_mode.value is Mode.Connected) {
            rememberRelayDevice(target.relay?.deviceSid, target.relay?.deviceMid)
            return AutoConnectOutcome.Connected
        }
        cancelConnecting()
        return AutoConnectOutcome.Failed(target.name ?: target.host)
    }

    /** 连接设备目录中的一台设备（自动落点与多设备选择共用）。 */
    suspend fun connectRelayDevice(device: RelayDeviceSummary): AutoConnectOutcome {
        val existing = registry.servers.firstOrNull { it.relay?.deviceSid == device.deviceSid }
        // 目录来自 Relay V2：已有 V1 hash 配置不能复用（端点/鉴权不同），统一合成 V2 链接
        val link = existing?.relay?.takeIf { it.isV2 } ?: relayLinkFor(device)
        val server = ServerConfig(
            id = existing?.id ?: UUID.randomUUID().toString(),
            name = existing?.name ?: device.name,
            host = link.endpointHost ?: "zcode.z.ai",
            port = 443,
            useTLS = link.wssURL.lowercase().startsWith("wss://"),
            token = "",
            lastConnectedAt = existing?.lastConnectedAt,
            preferredWorkspacePath = existing?.preferredWorkspacePath,
            relay = link,
        )
        connect(server)
        if (_mode.value is Mode.Connected) {
            rememberRelayDevice(device.deviceSid, device.deviceMid)
            return AutoConnectOutcome.Connected
        }
        cancelConnecting()
        return AutoConnectOutcome.Failed(device.displayName)
    }

    /** 由设备目录条目合成 V2 中继链接（iOS `relayLink(for:)` :1434-1451）。 */
    private fun relayLinkFor(device: RelayDeviceSummary): RelayLinkConfig {
        val origin = oauthConfig.tokenOrigin
        val host = runCatching { java.net.URI(origin).host }.getOrNull() ?: "zcode.z.ai"
        val scheme = if (origin.lowercase().startsWith("http://")) "ws" else "wss"
        return RelayLinkConfig(
            wssURL = "$scheme://$host/api/v1/remote/ws2",
            machineName = device.name,
            deviceSid = device.deviceSid,
            passHash = null,
            desktopAppVersion = device.version,
            protocolVersion = 2,
            deviceMid = device.deviceMid,
        )
    }

    /**
     * 分享预览（009）：带登录态时附 Bearer，公开分享未登录也照常可看（服务端 401/403 判定）。
     * 失败抛 [SharePreviewError]，由页面如实上屏。
     */
    @Throws(SharePreviewError::class)
    suspend fun loadSharePreview(shareCode: String): SharePreview =
        sharePreviewClient.load(shareCode, oauthCredentials.tokenSet?.zcodeJwtToken)

    /** 设备目录（003 设备列表页数据源）：未登录返回 null；失败返回 null（页面如实呈现）。 */
    suspend fun loadRelayDevices(): List<RelayDeviceSummary>? =
        // OkHttp 同步调用必须离开主线程（否则 NetworkOnMainThreadException——实测踩坑）
        kotlinx.coroutines.withContext(Dispatchers.IO) { fetchRelayDevices() }

    /** 拉设备目录；任何失败返回 null（不代表「没有设备」，调用方要回退本地）。 */
    private suspend fun fetchRelayDevices(): List<RelayDeviceSummary>? {
        val jwt = oauthCredentials.tokenSet?.zcodeJwtToken?.trim().orEmpty()
        if (jwt.isEmpty()) return null
        return deviceCatalog.fetch(oauthConfig.tokenOrigin, jwt)
    }

    private fun rememberRelayDevice(sid: String?, mid: String?) {
        if (!sid.isNullOrEmpty()) lastRelayDeviceSid = sid
        if (!mid.isNullOrEmpty()) lastRelayDeviceMid = mid
    }

    init {
        // Relay V2：每次（重）连现取 JWT（账号层凭据；未登录返回 null → V2 连接如实报
        // 「需要登录 Z.ai 账号」，不静默降级）
        connection.relayJwtProvider = { oauthCredentials.tokenSet?.zcodeJwtToken }
        // 断线回落（iOS 13-③ 黄色横幅）：曾连接后通道意外中断 → mode 切 Disconnected
        // （不 teardown——Store 与缓存快照保留，UI 展示「已断开 · 显示断线前的数据 · 重连」）；
        // 重连动作走 reconnect/connect（横幅重试同入口）。手动断开/连接期失败不经此路径。
        //
        // F-1（2026-12-21 走查 r15 实证：模拟器虚拟 Wi-Fi 掉线 → 立刻落「连不上电脑」门页、
        // 零重试；iOS 自 13-③ 起就有 6 次退避自动重连，Android 一直缺失）：局域网直连 →
        // AppSession 接管退避重连 [startAutoReconnect]；中继链路传输层已内部重连 6 次
        // （RelayTransport.maxReconnectAttempts）才回落，这里不再叠加（iOS 同分流）。
        connection.onConnectionDropped = { detail ->
            val current = _mode.value
            if (current is Mode.Connected) {
                _mode.value = Mode.Disconnected(current.server, detail)
                if (current.server.relay == null) startAutoReconnect(current.server, detail)
            }
        }
        // 工作区清单推送（P3-10 workspace-list-updated）：清单本体已由 connection 回写
        // serverInfo（切换器菜单联动）；此处回写会话 Store 聚合清单（iOS :304-309 直译
        // —— membership scope 枚举/identity 反查/聚合任务列表的活体清单源，键级整体替换）
        connection.onWorkspaceListUpdated = { workspaces ->
            (_storeSurface.value.conversation as? RemoteConversationStore)?.allWorkspaces =
                workspaces.map { it.toStoreWorkspace() }
        }
        // E2E 钩子：须先于凭据加载执行（iOS :310-315 同序；OAuth 凭据加载随 OAuth 层
        // 移植接入，当前无操作）。
        performE2EStateResetIfNeeded()
    }

    /**
     * E2E 专用：仅在启动参数携带 `-ZCodeE2EResetState` 时清空本机凭据态（服务器注册表），
     * 保证登录/配对用例可重复、无顺序依赖；不携带该参数时为空操作。
     * iOS 同函数的 UserDefaults 各复位键（语言偏好/设置档/列表过滤档/chat.target.*）随
     * 对应 Store 移植时在此追加（键名保持 iOS 同名）。
     */
    fun performE2EStateResetIfNeeded(arguments: List<String> = startupArguments) {
        if (!arguments.contains(E2E_RESET_STATE_ARGUMENT)) return
        registry.clear()
    }

    // MARK: 冷启动（iOS bootstrap :348-393 直译）

    /**
     * 冷启动：已配置服务器 → 后台自动重连（失败空态 + 红横幅重试）；未配置 → 连接
     * 引导页为根（demo 态，无假数据）。
     * QA/E2E 钩子：`-ZCodeOpenLoginFlow` 直开登录主页（OAuth UI 挂账，当前仅吞参保序）；
     * `-ZCodeOpenConnectFlow` 直开连接页（Android 连接页即根路由，吞参保序）；
     * `-ZCodeRelayLink <url>` 解析中继配对链接并直接发起云中继连接（链接失效保持演示态）。
     */
    suspend fun bootstrap() {
        val arguments = startupArguments
        diag("diag.args", "args=${arguments.size} relayArg=${relayLinkArgument(arguments) ?: "nil"}")
        when {
            arguments.contains("-ZCodeOpenLoginFlow") -> {
                // OAuth 登录主页随 OAuth 层移接入；当前保序吞参（保持 demo 根）
            }
            arguments.contains("-ZCodeOpenConnectFlow") -> {
                // Android 连接页即导航根（NavHost startDestination），无需流程弹层
            }
            else -> {
                val relayURL = relayLinkArgument(arguments)
                if (relayURL != null) {
                    connectRelayLink(relayURL)
                    return
                }
            }
        }
        // iOS Keychain 冷启动 errSecMissingEntitlement 抖动的短退避重读（模拟器已知抖动）；
        // Android SharedPreferences 无该缺陷，重读保序直译（无害幂等）。
        var server = savedServer
        if (server == null) {
            repeat(3) {
                delay(600)
                server = savedServer
                if (server != null) return@repeat
            }
        }
        val target = server
        if (target != null) {
            diag(
                "diag.lastConnect",
                "bootstrap: relay=${target.relay != null} count=${registry.servers.size} host=${target.host}:${target.port}",
            )
            _mode.value = Mode.Connecting(target)
            connectToSaved(target)
        } else {
            diag(
                "diag.lastConnect",
                "bootstrap: savedServer=nil(含重试) servers=${registry.servers.size} selected=${registry.selectedServerId ?: "nil"} → demo",
            )
            _mode.value = Mode.Demo
        }
    }

    // `relayLinkArgument` 承载于 companion（M1 静态面原位；类体内免限定名直呼同函数）。

    /**
     * 中继链接直连入口（调试钩子 / L1 粘贴链接共用）：解析 → 持久化 → 连接。
     * 建链本体随 :relay M6 落位——[connectOnce] 对中继配置如实失败，mode 落 ConnectFailed。
     */
    suspend fun connectRelayLink(rawLink: String) {
        val link = ConnectURLParser.parseRelayLink(rawLink)
        if (link == null) {
            _mode.value = Mode.Demo
            return
        }
        // 中继服务器在注册表内按 mid/sid 复用（重复连接不膨胀列表）
        val existing = registry.servers.firstOrNull { it.relay?.deviceSid == link.deviceSid }
        val server = ServerConfig(
            id = existing?.id ?: UUID.randomUUID().toString(),
            name = existing?.name,
            host = link.endpointHost ?: "zcode.z.ai",
            port = 443,
            useTLS = true,
            token = "",
            lastConnectedAt = existing?.lastConnectedAt,
            preferredWorkspacePath = existing?.preferredWorkspacePath,
            relay = link,
        )
        _mode.value = Mode.Connecting(server)
        // 连接前置写入注册表（iOS :414-418 注：失败也保留设备，自动连接与目标菜单均以
        // 注册表 relay 项为准；漏 upsert 曾致「暂未发现已配对的桌面设备」误引导）
        registry.upsert(server)
        connectToSaved(server)
    }

    private suspend fun connectOnce(server: ServerConfig): ConnectResult {
        // iOS 分支 connectRelay(to:)（AppSession.swift:422-425）：中继配置 → 云中继链路
        // （WS + auth 握手 → bootstrap → workspace 桥），不静默按局域网五步打 wss 面
        if (server.relay != null) {
            return connection.connectRelay(server)
        }
        return connection.connect(server = server, preferredWorkspace = server.preferredWorkspacePath)
    }

    private suspend fun connectToSaved(server: ServerConfig) = withContext(backgroundDispatcher) {
        // 全连接入口（手动 Fill-and-connect / 扫码 / 冷启自动重连 / 中继链接）单点收敛：
        // UI 层经 rememberCoroutineScope(Main) 直调 connect 时，server-info 探测
        // （HttpURLConnection）必须离开主线程——Android 主线程禁网络
        // （NetworkOnMainThreadException 被旧 catch 吞成 Timeout 假象，手动连接
        // 链路从未真正可用；iOS 无此限制，Kotlin 直译踩坑。2026-11-21 ghost hint
        // 模拟器 UI 轮实测真因，错误面上屏取证）。
        var result = connectOnce(server)
        // 云中继链路偶发瞬断（桌面端重启/网络抖动）：短退避自动重试两次再判失败（iOS :431-438）
        if (result is ConnectResult.Failure && server.relay != null) {
            for (delayMs in longArrayOf(2_000, 4_000)) {
                delay(delayMs)
                result = connectOnce(server)
                if (result is ConnectResult.Success) break
            }
        }
        when (result) {
            is ConnectResult.Success -> applyConnectSuccess(server, result.info)
            is ConnectResult.Failure -> {
                diag(
                    "diag.lastConnect",
                    "failed: relay=${server.relay != null} host=${server.host}:${server.port} error=${result.error.codeLine}",
                )
                teardownStores()
                consecutiveConnectFailures += 1
                _mode.value = Mode.ConnectFailed(server, result.error)
            }
        }
    }

    /**
     * 连接成功的统一落点（首连 / 手动重连 / 掉线自动重连共用；iOS finishConnected 同构）：
     * 装配 Store → Connected → 版本守卫 → 注册表收口。
     */
    private suspend fun applyConnectSuccess(server: ServerConfig, info: ServerRemoteInfo) {
        // bootstrap.tasks 注水源（iOS assembleRemoteStores 内
        // connection.relayBootstrapTasks 同源，AppSession.swift:1226；先于
        // assembleStores 赋值——装配协程读取该 provider）。
        // 2026-11-23：不再限定 relay——LAN 直连时 relayBootstrapTasks 恒 null，
        // 赋值无副作用；放开后未来 LAN 握手若补 bootstrap 可直接生效。
        bootstrapTasksProvider = { connection.relayBootstrapTasks }
        // 先装配 Store 再切 mode（iOS :441 注：装配完成后 UI 才切换数据源）
        val connected = connection.state.value
            as? ZCodeServerConnection.ConnectionState.Connected
        assembleStores(workspace = connected?.workspace ?: return)
        // 落点服务器 = 注册表收口后的同一份（名称回填 + 本次连接时间），由 mode 持有：掉线门页的
        // 「上次连接」只读 mode 里的服务器（ReconnectGateScreen.server）——此前 mode 拿的是连接前的
        // 旧对象，门页显示的是上上次的连接时间（2026-12-21 终版包掉线实证；iOS finishConnected 同修）。
        var updated = server.copy(lastConnectedAt = System.currentTimeMillis())
        if (updated.name == null) {
            updated = updated.copy(name = info.name)
        }
        _mode.value = Mode.Connected(updated)
        // 版本守卫（web webRemoteControlVersion：链接声明 vs 实际桌面版本）
        val mismatch = VersionGuard.mismatch(
            linkVersion = server.relay?.desktopAppVersion,
            desktopVersion = info.version,
        )
        println("[朱批] version guard link=" + server.relay?.desktopAppVersion +
            " actual=" + info.version + " mismatch=" + mismatch)
        _versionMismatch.value = mismatch
        // 连接成功收口：注册表更新（名称回填 + 最近连接时间 + 选中台）
        consecutiveConnectFailures = 0
        // 上一轮「自动重连失败」原因随成功连接作废（门页只在 Disconnected 读它，已连接态不得残留旧原因）
        _lastAutoReconnectError.value = null
        registry.upsert(updated)
        registry.selectedServerId = updated.id
        diag("diag.lastConnect", "connected: relay=${server.relay != null}")
        // 桌面端只读信息（oauth 登录展示态 + Coding Plan 用量）后台拉取；失败各字段保持 null
        scope.launch { refreshDesktopReadonlyInfo() }
    }

    // MARK: 配对流程（L1 → L2 → 成功/失败；iOS :1095-1135 直译）

    suspend fun connect(server: ServerConfig) {
        // 手动连接 / 扫码 / 中继链接接管：在途的掉线自动重连让位（iOS reconnect() 首行同构）
        settleAutoReconnect()
        _versionMismatch.value = null
        // 连接前置写入注册表（iOS ScanView:239 / ConnectFlowView:752 / connectRelayLink:569
        // 三个入口各自的「先 upsert 再连」在此单点收敛）：失败也保留设备——设备列表、
        // 自动连接、目标菜单均以注册表为准。此前 Android 只在 connectToSaved 成功分支
        // 回写，扫码得到的局域网设备一旦连接失败就彻底不落册（2026-11-27 用户报
        // 「扫码添加另一台设备没有添加到设备列表」根因之一）。
        registry.upsert(server)
        _mode.value = Mode.Connecting(server)
        connectToSaved(server)
    }

    fun cancelConnecting() {
        val current = _mode.value
        // F-1：掉线自动重连在途时取消 = 连同退避循环一并停掉（只掐当前这次尝试、循环
        // 2s 后再起一次 = 「取消」按钮失灵）。已连接态下循环已结束，此调用无副作用
        // （§5-25：已连接态连接层与 mode 都保持现状）。
        cancelAutoReconnect()
        // 已连接态没有在途连接可取消：连接层与 mode 都保持现状（与 iOS 2026-12-19 走查
        // 根修同构——iOS 此前在已连接态从设置进入「添加服务器 / 更新令牌」流程页后点 ✕
        // 会落 Demo，cover 收起即退回未配对引导页）。Android 现有调用方都已按
        // Mode.Connecting 守卫，此处兜底防新调用方复现同一缺陷。连接层也必须一并守卫：
        // connection.cancelConnecting() 会 teardown 传输并置 Idle，只保 mode 不保连接 =
        // 「假连接」（iOS 2026-12-20 走查第 3 轮实证：其后页面齐落「未连接桌面端」）。
        if (current !is Mode.Connected) connection.cancelConnecting()
        // 取消落态按场景分流（防快照丢失）：从未连上（无 Store 实例）→
        // .demo（回连接引导页——无数据可保留）；断线重连中取消 → .disconnected（快照保留 +
        // 橙横幅「已取消重连」，可随时再点重连）
        _mode.value = when {
            current is Mode.Connected -> current
            storesAssembled && current is Mode.Connecting ->
                Mode.Disconnected(current.server, "已取消重连")
            else -> Mode.Demo
        }
    }

    /** L3「重新扫码更新令牌」：以新令牌更新已存服务器并重连。 */
    suspend fun updateToken(server: ServerConfig, token: String) {
        val updated = server.copy(token = token)
        registry.upsert(updated)
        connect(server = updated)
    }

    /**
     * L5 删除服务器：清注册表记录与令牌（二次确认后调用）。
     *
     * 2026-11-27 修正：原实现无条件断开 + teardown + 落 Demo——多设备场景下删除
     * **另一台**闲置记录会把当前正在用的连接一起掐断（设备页新增「本机已配对」
     * 列表后立即可复现：删掉列表里的离线电脑，正在连的那台也掉线）。iOS
     * `deleteServer`（AppSession.swift:1291-1296）同缺陷，双端同修。
     * 现语义：只有删的就是当前连接/失败/断线所指那台才断连落 Demo；删别的记录
     * 只清册（mode 与 Store 快照原样保留）。
     */
    fun deleteServer(server: ServerConfig) {
        registry.remove(id = server.id)
        val activeServerId = when (val m = _mode.value) {
            is Mode.Connected -> m.server.id
            is Mode.Connecting -> m.server.id
            is Mode.Disconnected -> m.server.id
            is Mode.ConnectFailed -> m.server.id
            Mode.Demo -> null
        }
        if (activeServerId != server.id) return
        connection.disconnect()
        teardownStores()
        _mode.value = Mode.Demo
    }

    /**
     * 前台恢复存活探测（2026-11-28 根修「后台回来卡正在同步会话」；iOS
     * `probeAndRecoverIfNeeded` 同构）。
     *
     * 根因：进程被系统挂起后 LAN WebSocket 半开，OkHttp 的 onFailure 不回调 →
     * `mode` 停在 Connected、`isActive` 恒 true → UI 全程「以为已连接」。
     * **`isActive` 不能作判据**（死连接下恒 true）。故用一次带短超时的真实只读
     * RPC 探活，**传输层失败**（超时 / 连接关闭 / 未连接）才 reconnect() 重建链路。
     *
     * 服务端明确回执的 fault 不算死连接（2026-12-20 Android 模拟器走查实证）：此前
     * `catch (_: Exception)` 一律重连——替身未实现 listSessions，探测每必 fault →
     * 每次探测都重连；叠加根宿主生命周期观察者随路由变化反复重建（新观察者注册时
     * 框架补发 ON_START）= **每次切页都探测**，两个重连互相 teardown，健康连接被
     * 掐断后落「连不上电脑」门页。能收到 fault 回执 = 连接是活的，判据见
     * [cn.zhupi.android.protocol.RPCError.isTransportFailure]。
     *
     * @return true = 健在（不打扰）；false = 已触发重连
     */
    suspend fun probeAndRecoverIfNeeded(timeoutMs: Long = 5_000): Boolean {
        if (_mode.value !is Mode.Connected) return false
        return try {
            val ws = connection.workspace
            if (ws != null && ws.path.isNotEmpty()) {
                val fields = LinkedHashMap<String, JSONValue>()
                fields["workspacePath"] = JSONValue.Str(ws.path)
                ws.workspaceIdentity?.takeIf { it.isNotEmpty() }?.let {
                    fields["workspaceIdentity"] = JSONValue.Str(it)
                }
                fields["runtimePolicy"] = JSONValue.Str("existing-only")
                fields["limit"] = JSONValue.Int(1)
                connection.call(
                    "zcode-agent",
                    "listSessions",
                    RPCValue.json(JSONValue.Obj(fields)),
                    timeout = timeoutMs.milliseconds,
                )
            } else {
                connection.call("system", "info", RPCValue.Undefined, timeout = timeoutMs.milliseconds)
            }
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is cn.zhupi.android.protocol.RPCError && !e.isTransportFailure) {
                // 服务端 fault 回执（方法未实现 / 参数被拒 / 权限）= 连接健在
                return true
            }
            // 超时/传输错误 = 死连接（也可能桌面真慢）：重连——
            // 而「以为连着其实没连」是用户可见卡死
            reconnect()
            false
        }
    }

    private val reconnectInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 断线重连（横幅「重试」/存活探测）。**单飞**：已有重连在途时本次直接合并返回
     * （在途的那次会交付一条全新连接）——两次重连重叠会互相 disconnect/teardown，
     * 后果是健康连接被掐断后落「连不上电脑」门页（2026-12-20 模拟器走查实证：
     * 连续两次切页各触发一次探测重连）。
     */
    suspend fun reconnect() {
        val server = savedServer ?: return
        if (!reconnectInFlight.compareAndSet(false, true)) return
        try {
            connect(server = server)
        } finally {
            reconnectInFlight.set(false)
        }
    }

    // MARK: F-1 掉线自动重连 + 网络恢复触发（iOS startAutoReconnect / cancelAutoReconnect 同构）

    /** 在途（或已取消仍在收尾）的自动重连协程；完成时自清。 */
    @Volatile private var autoReconnectJob: Job? = null
    private val _isAutoReconnecting = MutableStateFlow(false)
    /** 掉线自动重连进行中（门页进度「n/6」的数据源；iOS isAutoReconnecting 同构）。 */
    val isAutoReconnecting: StateFlow<Boolean> = _isAutoReconnecting
    private val _autoReconnectAttempt = MutableStateFlow(0)
    /** 当前第几次尝试（1 起；iOS autoReconnectAttempt 同构）。 */
    val autoReconnectAttempt: StateFlow<Int> = _autoReconnectAttempt
    /** 自动重连总次数（iOS autoReconnectMax=6 同值）。 */
    val autoReconnectMax: Int get() = autoReconnectDelaysMs.size
    private val _lastAutoReconnectError = MutableStateFlow<ConnectError?>(null)
    /** 最近一轮自动重连耗尽时的末次失败（门页「自动重连失败 · 原因」；null = 无）。 */
    val lastAutoReconnectError: StateFlow<ConnectError?> = _lastAutoReconnectError
    private var lastAutoReconnectStartedAtMs: Long = Long.MIN_VALUE / 4

    /**
     * 局域网掉线后的自动重连：6 次退避（0/2/4/8/10/10s），期间 mode=Connecting（门页显示
     * 「连接已断开 · 正在重连… n/6」+ 取消），成功后恢复 Connected；全部失败落 Disconnected
     * （快照保留，可手动重连 / 等网络恢复再触发）。**不计入** consecutiveConnectFailures、
     * 失败不 teardown——自动尝试是「静默补偿」，耗尽后的可见状态与掉线瞬间一致，不会
     * 无人操作就弹「换一种方式」。
     *
     * 每次尝试直走 [connectOnce]（不经 [connect]——那会先取消本循环）。
     */
    private fun startAutoReconnect(server: ServerConfig, detail: String) {
        cancelAutoReconnect()
        lastAutoReconnectStartedAtMs = autoReconnectClock()
        _lastAutoReconnectError.value = null
        _isAutoReconnecting.value = true
        _mode.value = Mode.Connecting(server)
        val job = scope.launch {
            var failureDetail = detail
            var lastError: ConnectError? = null
            for ((index, delayMs) in autoReconnectDelaysMs.withIndex()) {
                if (delayMs > 0) delay(delayMs)
                ensureActive()
                _autoReconnectAttempt.value = index + 1
                _mode.value = Mode.Connecting(server)
                val result = withContext(backgroundDispatcher) { connectOnce(server) }
                ensureActive()
                when (result) {
                    is ConnectResult.Success -> {
                        applyConnectSuccess(server, result.info)
                        cancelAutoReconnect()
                        return@launch
                    }
                    is ConnectResult.Failure -> {
                        lastError = result.error
                        failureDetail = result.error.headline
                    }
                }
            }
            _isAutoReconnecting.value = false
            _autoReconnectAttempt.value = 0
            _lastAutoReconnectError.value = lastError
            _mode.value = Mode.Disconnected(server, failureDetail)
        }
        autoReconnectJob = job
        job.invokeOnCompletion {
            if (autoReconnectJob === job) autoReconnectJob = null
        }
    }

    /**
     * 取消自动重连（用户点门页「取消」/ 手动重连 / 连接流程接管）。只取消、不清引用：
     * 在途的那一次尝试可能还在收尾（连接层探测不是协作式取消），[connect] 需要等它落定
     * 再开新连接。**返回被取消的协程**供调用方 join。
     */
    fun cancelAutoReconnect(): Job? {
        val job = autoReconnectJob
        job?.cancel()
        _isAutoReconnecting.value = false
        _autoReconnectAttempt.value = 0
        return job
    }

    /**
     * F-1②：网络恢复触发（:app 的 ConnectivityManager `onAvailable` → 此处；iOS
     * NWPathMonitor 同构）。只在「曾连接后掉线、自动重连窗口已耗尽」的 Disconnected 态触发
     * ——网络断得比 34s 窗口更久时，此前两端都只能手动重连或切后台回来（2026-12-21
     * 模拟器走查 r15：断网 40s 后恢复，门页不动）。ConnectFailed（从未连上）不在此面：
     * 那条路走手动重连的失败计数与换路 sheet。10s 节流：网络抖动 / 回调突发只算一次。
     *
     * @return true = 已启动一轮自动重连
     */
    fun onNetworkRestored(): Boolean {
        val current = _mode.value
        if (current !is Mode.Disconnected) return false
        if (savedServer == null) return false
        val now = autoReconnectClock()
        if (now - lastAutoReconnectStartedAtMs < AUTO_RECONNECT_MIN_INTERVAL_MS) return false
        startAutoReconnect(current.server, current.detail)
        return true
    }

    /**
     * F-1②：掉线自动重连在途或仍在收尾时，手动连接前先停循环并等这次尝试落定——连接层
     * 没有并发连接互斥，旧尝试晚到会盖掉新连接（§5-28③ 同族时序坑）。尝试内探测
     * 3s×2 + 1s 退避，8s 上限兜底，不卡死手动连接。
     */
    private suspend fun settleAutoReconnect() {
        cancelAutoReconnect()?.let { pending -> withTimeoutOrNull(AUTO_RECONNECT_SETTLE_TIMEOUT_MS) { pending.join() } }
    }


    // MARK: 桌面端只读信息拉取链（iOS :493-1093 直译）

    /**
     * 连接态拉取桌面只读信息（oauth 三读 + usage-stats 两读 + 多 workspace 枚举探测）；
     * 断开/重连时刷新。usage-stats 串行（桌面拒绝并发快照请求——usageStatsCall 注）。
     */
    suspend fun refreshDesktopReadonlyInfo() {
        if (!connection.isActive) {
            _desktopOAuthInfo.value = null
            _codingPlanUsage.value = null
            _codingPlanEntitlements.value = null
            _appUsageSnapshot.value = null
            return
        }
        _desktopOAuthInfo.value = fetchDesktopOAuthInfo(connection)
        _codingPlanUsage.value = fetchCodingPlanUsage(connection)
        _appUsageSnapshot.value = fetchAppUsageSnapshot(connection)
        // 权益快照顺读链末位（usage-stats 对并发快照请求拒绝——与上方两读保持串行）
        _codingPlanEntitlements.value = fetchCodingPlanEntitlements(connection)
        mergeMcpQuotaWindow()
        probeRemoteControlBootstrap()
    }

    /** 只读链后台补全（用量页主卡先行渲染后调用；在途不重发，完成自清——iOS :557-567）。 */
    fun refreshDesktopReadonlyInfoInBackground() {
        synchronized(this) {
            if (readonlyBackgroundJob != null) return
            readonlyBackgroundJob = scope.launch {
                refreshDesktopReadonlyInfo()
                synchronized(this@AppSession) { readonlyBackgroundJob = null }
            }
        }
    }

    private var readonlyBackgroundJob: Job? = null

    /** 「ZCode MCP」窗口合并（§11.2：mcpQuota 只在 entitlement 快照——此前从 usage 快照读恒 nil）。 */
    private fun mergeMcpQuotaWindow() {
        val aggregate = _codingPlanEntitlements.value?.mcpQuotaAggregate?.objectValue ?: return
        val usage = _codingPlanUsage.value ?: return
        if (usage.windows.any { it.level == "MCP" }) return
        val window = makeMcpQuotaWindow(aggregate) ?: return
        _codingPlanUsage.value = usage.copy(windows = usage.windows + window)
    }

    /** mcpQuota.aggregate → 窗口行（currentValue/usage/nextResetTime 同 makeWindow 口径）。 */
    private fun makeMcpQuotaWindow(d: Map<String, JSONValue>): CodingPlanQuotaWindow? {
        var window = CodingPlanQuotaWindow(
            level = "MCP",
            label = "ZCode MCP",
            used = d["currentValue"].countValue(),
            limit = d["usage"].countValue(),
            unit = if (d["currentValue"] != null) "条" else null,
            percentUsed = null,
            resetsAtText = null,
        )
        // 【实证·上游仓 codingPlanQuotaPresentation.ts:61-82】：mcpQuota.aggregate percentage 为 0–100 已用百分数，不得 ×100
        val pct = d["percentage"]?.doubleValue
        if (pct != null && pct.isFinite()) {
            window = window.copy(percentUsed = pct.coerceIn(0.0, 100.0))
        }
        val nextReset = d["nextResetTime"].millisValue()
        if (nextReset != null && nextReset > 0) {
            window = window.copy(resetsAtText = shortFormat(nextReset))
        }
        return window
    }

    /** Coding Plan 额度单项重拉（用量页主卡快路径；失败不清既有缓存值——读面 last-good 纪律）。 */
    suspend fun refreshCodingPlanUsage() {
        if (!connection.isActive) return
        _codingPlanUsage.value = fetchCodingPlanUsage(connection)
        mergeMcpQuotaWindow()
    }

    /** 使用重置卡（桌面代执行三步，web reset-cards 同构；仅接线不自动触发）。返回用户可读反馈（null = 成功）。 */
    suspend fun useCodingPlanResetCard(type: CodingPlanResetType): String? {
        if (!connection.isActive) {
            return "未连接桌面端"
        }
        val idempotencyKey = UUID.randomUUID().toString()
        // ① 幂等探测领取机会（使用动态解析的 active Coding Plan 源）
        val activeSource = resolvedCodingPlanSource
        try {
            usageStatsCall(
                connection,
                "requestCodingPlanResetOpportunity",
                JSONObjectBuilder.build {
                    set("preferredProviderId", activeSource.providerId)
                    set("accountAccess", activeSource.accountAccess)
                    set("idempotencyKey", idempotencyKey)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            println("[usage-stats] requestCodingPlanResetOpportunity 失败（不阻断用卡）: ${e.message}")
        }
        // ② 使用重置卡（平铺四键；失败如实回传 UI）
        try {
            usageStatsCall(
                connection,
                "useCodingPlanReset",
                JSONObjectBuilder.build {
                    set("preferredProviderId", activeSource.providerId)
                    set("accountAccess", activeSource.accountAccess)
                    set("idempotencyKey", idempotencyKey)
                    set("resetType", type.rawValue)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return "领取失败 · ${e.message ?: e.toString()}"
        }
        // ③ 清历史未读角标（web fire-and-forget 同构：失败仅记日志，不影响用卡结果）
        try {
            usageStatsCall(
                connection,
                "markCodingPlanResetHistoryRead",
                JSONObjectBuilder.build {
                    set("preferredProviderId", activeSource.providerId)
                    set("accountAccess", activeSource.accountAccess)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            println("[usage-stats] markCodingPlanResetHistoryRead 失败（不影响用卡结果）: ${e.message}")
        }
        // 额度/重置状态回流刷新
        refreshDesktopReadonlyInfo()
        return null
    }

    /**
     * usage-stats 读面统一入口：桌面端对并发快照请求拒绝（"Request in progress,
     * please wait"——连接刷新与用量页 task 竞态时实测），首败 1.2s 退避重试一次
     * （同 loadOlder 中继瞬断口径）；重试仍败则原错误上抛（调用方取证）。
     */
    private suspend fun usageStatsCall(connection: ZCodeServerConnection, command: String, args: JSONValue): RPCValue {
        return try {
            connection.call("usage-stats", command, RPCValue.json(args))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            delay(1_200)
            connection.call("usage-stats", command, RPCValue.json(args))
        }
    }

    /** oauth 只读三接口 → 展示态（provider 名单/当前 provider/登录用户与过期态）。全部失败容忍（逐一容错），任一成功即产出。 */
    private suspend fun fetchDesktopOAuthInfo(connection: ZCodeServerConnection): DesktopOAuthInfo? {
        var info = DesktopOAuthInfo()
        runCatching { connection.call("oauth", "getProviders") }.getOrNull()?.let { providersResult ->
            val json = providersResult.jsonValue
            val list = json?.arrayValue ?: json?.get("providers")?.arrayValue ?: emptyList()
            info = info.copy(
                providers = list.mapNotNull { item ->
                    item.stringValue
                        ?: item.objectValue?.get("providerId")?.stringValue
                        ?: item.objectValue?.get("name")?.stringValue
                },
            )
        }
        runCatching { connection.call("oauth", "getActiveProvider") }.getOrNull()?.let { activeResult ->
            val json = activeResult.jsonValue
            info = info.copy(
                activeProvider = json?.stringValue
                    ?: json?.get("providerId")?.stringValue
                    ?: json?.get("name")?.stringValue,
            )
        }
        runCatching { connection.call("oauth", "restoreCachedSessionState") }.getOrNull()
            ?.let { stateResult ->
                val dict = stateResult.jsonValue?.objectValue ?: return@let
                when (dict["status"]?.stringValue) {
                    "authenticated" -> {
                        info = info.copy(authenticated = true)
                        val userInfo = dict["userInfo"]?.objectValue ?: dict["user"]?.objectValue
                        info = info.copy(
                            userName = userInfo?.get("displayName")?.stringValue,
                            userHandle = userInfo?.get("username")?.stringValue,
                        )
                    }
                    "reauthentication-required" -> {
                        info = info.copy(authenticated = false, requiresReauthentication = true)
                    }
                    else -> {
                        info = info.copy(authenticated = false)
                    }
                }
            }
        if (info.providers.isEmpty() && info.activeProvider == null &&
            !info.authenticated && !info.requiresReauthentication
        ) {
            return null
        }
        return info
    }

    /** 使用统计快照（usage-stats.getAppUsageSnapshot {range, timeZone}；桌面同源：summary + models + daily + tools）。 */
    private suspend fun fetchAppUsageSnapshot(connection: ZCodeServerConnection): AppUsageInfo? {
        val args = JSONObjectBuilder.build {
            set("range", "30d")
            set("timeZone", TimeZone.getDefault().id)
        }
        val dict = runCatching { usageStatsCall(connection, "getAppUsageSnapshot", args) }
            .getOrNull()?.jsonValue?.objectValue ?: return null
        // 取证（一次性）：App 用量统计快照原始形态（diag 模式才写；§11 登记口径）
        if (diagModeEnabled) {
            diag(
                "diag.usage.app",
                "topKeys=${dict.keys.sorted().joinToString("|")} ${dict.toString().take(2000)}",
            )
        }
        var summary = AppUsageSummary()
        dict["summary"]?.objectValue?.let { s ->
            summary = AppUsageSummary(
                totalTokens = s["totalTokens"]?.doubleValue,
                peakDayTokens = s["peakDayTokens"]?.doubleValue,
                longestSessionMs = s["longestSessionMs"].countValue(),
                currentStreakDays = s["currentStreakDays"].countValue(),
                longestStreakDays = s["longestStreakDays"].countValue(),
                totalSessions = s["totalSessions"].countValue(),
                totalTurns = s["totalTurns"].countValue(),
                activeDays = s["activeDays"].countValue(),
                cacheHitRate = s["cacheHitRate"]?.doubleValue,
                favoriteModelId = s["favoriteModel"]?.objectValue?.get("modelId")?.stringValue,
                favoriteModelShare = s["favoriteModel"]?.objectValue?.get("share")?.doubleValue,
            )
        }
        val models = (dict["models"]?.arrayValue ?: emptyList()).mapNotNull { m ->
            val d = m.objectValue ?: return@mapNotNull null
            val modelId = d["modelId"]?.stringValue ?: return@mapNotNull null
            AppUsageModelSlice(
                modelId = modelId,
                totalTokens = d["totalTokens"]?.doubleValue ?: 0.0,
                share = d["share"]?.doubleValue,
            )
        }
        val daily = (dict["dailyModelUsage"]?.arrayValue ?: emptyList()).mapNotNull { point ->
            val d = point.objectValue ?: return@mapNotNull null
            val date = d["date"]?.stringValue ?: return@mapNotNull null
            val byModel = LinkedHashMap<String, Double>()
            for (entry in d["models"]?.arrayValue ?: emptyList()) {
                val e = entry.objectValue ?: continue
                val modelId = e["modelId"]?.stringValue ?: continue
                byModel[modelId] = e["totalTokens"]?.doubleValue ?: 0.0
            }
            AppUsageDailyPoint(date = date, byModel = byModel)
        }
        val tools = (dict["tools"]?.arrayValue ?: emptyList()).mapNotNull { t ->
            val d = t.objectValue ?: return@mapNotNull null
            val toolName = d["toolName"]?.stringValue ?: return@mapNotNull null
            AppUsageToolStat(
                toolName = toolName,
                callCount = d["callCount"].countValue() ?: 0,
                avgDurationMs = d["avgDurationMs"]?.doubleValue ?: 0.0,
                errorRate = d["errorRate"]?.doubleValue,
            )
        }
        if (summary.totalTokens == null && models.isEmpty() && daily.isEmpty()) return null
        return AppUsageInfo(summary = summary, models = models, daily = daily, tools = tools)
    }

    // MARK: usage-stats Coding Plan 动态源解析（F8 对齐上游 codingPlanUsageSources.ts & codingPlanQuotaPresentation.ts）

    data class CodingPlanSourceTarget(
        val providerId: String,
        val accountAccess: JSONValue,
    )

    @Volatile
    private var resolvedCodingPlanSource: CodingPlanSourceTarget = CodingPlanSourceTarget(
        providerId = CODING_PLAN_PROVIDER_ID,
        accountAccess = CODING_PLAN_ACCOUNT_ACCESS,
    )

    val codingPlanProviderID: String
        get() = resolvedCodingPlanSource.providerId

    val codingPlanAccountAccess: JSONValue
        get() = resolvedCodingPlanSource.accountAccess

    private suspend fun fetchCodingPlanUsage(connection: ZCodeServerConnection): CodingPlanUsageInfo? {
        val settingsDict: Map<String, JSONValue>? = runCatching {
            val raw = connection.call("setting", "get", RPCValue.json(JSONValue.Obj(emptyMap()))).jsonValue?.objectValue
            raw?.get("settings")?.objectValue ?: raw?.get("data")?.objectValue ?: raw
        }.getOrNull()
        val candidates = buildCodingPlanCandidates(settingsDict)
        var chosenSource = candidates.firstOrNull() ?: resolvedCodingPlanSource
        var snapshotDict: Map<String, JSONValue>? = null

        for (candidate in candidates) {
            val snapshotArgs = JSONObjectBuilder.build {
                set("range", "30d")
                set("preferredProviderId", candidate.providerId)
                set("accountAccess", candidate.accountAccess)
                set("timeZone", TimeZone.getDefault().id)
            }
            try {
                val dict = usageStatsCall(connection, "getCodingPlanUsageSnapshot", snapshotArgs).jsonValue?.objectValue
                if (dict != null) {
                    val limits = dict["quota"]?.objectValue?.get("limits")?.arrayValue ?: emptyList()
                    val hasQuota = limits.isNotEmpty() || dict["quota"]?.objectValue != null
                    if (hasQuota) {
                        snapshotDict = dict
                        chosenSource = candidate
                        break
                    }
                    if (snapshotDict == null) {
                        snapshotDict = dict
                        chosenSource = candidate
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (diagModeEnabled) {
                    diag("diag.usage.snapshot.error", "err=${(e.message ?: e.toString()).take(500)}")
                }
            }
        }
        if (snapshotDict != null) {
            resolvedCodingPlanSource = chosenSource
        }

        var usage = CodingPlanUsageInfo()
        if (snapshotDict != null) {
            if (diagModeEnabled) {
                diag("diag.usage.snapshot", snapshotDict.toString())
            }
            val windows = parseQuotaWindows(snapshotDict["quota"])
            usage = usage.copy(windows = windows)
            // ZCode MCP 窗口不在此读（§11.2：mcpQuota 只在 entitlement 快照；合并见
            // mergeMcpQuotaWindow）。套餐档位（quota.level："max" 等）记入 unitText 供卡片角标
            usage = usage.copy(unitText = snapshotDict["quota"]?.objectValue?.get("level")?.stringValue)
            // 主窗口（legacy 字段兼容用户卡）：5 小时窗优先
            val primary = usage.windows.firstOrNull { it.label == "5 小时" } ?: usage.windows.firstOrNull()
            if (primary != null) {
                usage = usage.copy(
                    used = primary.used,
                    limit = primary.limit,
                    percentRemaining = primary.percentRemaining,
                    resetsAtText = primary.resetsAtText,
                )
            }
        }
        val resetDict = runCatching {
            usageStatsCall(
                connection,
                "getCodingPlanResetStatus",
                JSONObjectBuilder.build {
                    set("preferredProviderId", chosenSource.providerId)
                    set("accountAccess", chosenSource.accountAccess)
                },
            )
        }.getOrNull()?.jsonValue?.objectValue
        if (resetDict != null) {
            // 取证（一次性）：重置卡全量形态
            if (diagModeEnabled) {
                diag("diag.usage.reset", resetDict.toString().take(1200))
            }
            usage = usage.copy(resetCards = parseResetStatus(resetDict))
            // 注意：usage.resetsAtText 保留额度窗口自身 nextResetTime（自动重置时间）；
            // 重置卡的 expireAt 是「卡过期时间」，语义不同——不能覆写（曾致用户卡显示
            // 卡过期日当额度重置日，数据对不上）
        }
        // 取证（一次性）：App 用量统计快照形状由 fetchAppUsageSnapshot 在 diag 模式下落
        // diag.usage.app（iOS :898-919 同批取证键，避免同链重复 RPC）
        return if (usage.used != null || usage.limit != null || usage.percentRemaining != null) usage else null
    }

    /**
     * 套餐权益快照（usage-stats.getEntitlementSnapshot；P3-9 额度页；web 口径 B-5）。
     * 入参六键 {includeSubscription:true, preferredProviderId, accountAccess,
     * allowDisabledPreferredProvider:true, requirePreferredProvider:true, allowEnvApiKey:false}；
     * 回执 {provider, authenticated?, unavailableReason?, quota:{level,limits},
     * subscription:{details:[{productName,productId,expireTime?}]}, remaining?}。
     * 调用失败 → null；成功但无在期订阅条目 → 空 entitlements（UI 不渲染子块）。
     */
    private suspend fun fetchCodingPlanEntitlements(connection: ZCodeServerConnection): CodingPlanEntitlementInfo? {
        val activeSource = resolvedCodingPlanSource
        val args = JSONObjectBuilder.build {
            set("includeSubscription", true)
            set("preferredProviderId", activeSource.providerId)
            set("accountAccess", activeSource.accountAccess)
            set("allowDisabledPreferredProvider", true)
            set("requirePreferredProvider", true)
            set("allowEnvApiKey", false)
        }
        val result: RPCValue? = try {
            usageStatsCall(connection, "getEntitlementSnapshot", args)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (diagModeEnabled) {
                diag("diag.usage.entitlement", "err=${(e.message ?: e.toString()).take(500)}")
            }
            null
        }
        if (result == null) return null // 调用失败 → nil（UI 诚实降级，iOS :945-951 同口径）
        // 成功但回执无 json → 空 entitlements（UI 不渲染子块；iOS :953 同口径）
        val dict: Map<String, JSONValue> = result.jsonValue?.objectValue
            ?: return CodingPlanEntitlementInfo()
        // 取证（一次性）：原始回执形态（真桌面验收后回写 §9.10 并清理诊断键）
        if (diagModeEnabled) {
            diag("diag.usage.entitlement", dict.toString().take(2000))
        }
        return parseEntitlementSnapshot(result.jsonValue)
    }

    /**
     * subscription.details[].expireTime → epoch 毫秒（web Date.parse 同构 = ISO 字符串；
     * 数字形态宽容按毫秒时间戳）。返回 null = 无法解析（不过滤、不展示）。
     */
    private fun entitlementEntryDate(value: JSONValue?): Date? {
        value.millisValue()?.let { ms -> if (ms > 0) return Date(ms) }
        val text = value?.stringValue ?: return null
        val epochMs = parseIsoEpochMs(text) ?: return null
        return Date(epochMs)
    }

    private fun entitlementEntryExpired(value: JSONValue?): Boolean {
        val date = entitlementEntryDate(value) ?: return false
        return date.time <= System.currentTimeMillis()
    }

    // MARK: 多 workspace 枚举探测（web 远控 REST 面，2026-10-06 bundle 取证；iOS :569-608 直译）

    /**
     * `GET {relayOrigin}/api/remote-control/windows/bootstrap/{token}` →
     * `{workspaces, tasks, mobileViewState|initialViewState}`——web 端工作区切换器数据源。
     * 移动端以配对链接 sid 试探：2xx → diag 落 workspace 清单；401/404 → diag 落状态码。
     * GET 只读，无副作用。
     */
    private suspend fun probeRemoteControlBootstrap() {
        val relay = savedServer?.relay
        val server = savedServer
        if (relay == null || relay.deviceSid.isEmpty() || server == null) return
        val origin = if (server.useTLS) "https://${server.host}" else "http://${server.host}"
        var urlConnection: HttpURLConnection? = null
        try {
            val url = URL("$origin/api/remote-control/windows/bootstrap/${relay.deviceSid}")
            val conn = url.openConnection() as HttpURLConnection
            urlConnection = conn
            conn.requestMethod = "GET"
            conn.connectTimeout = 12_000
            conn.readTimeout = 12_000
            val status = conn.responseCode
            val body = try {
                conn.inputStream.use { it.readBytes() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                ByteArray(0)
            }
            val json = try {
                JSONValue.parse(body)
            } catch (e: JsonParseException) {
                null
            }
            val dict = json?.objectValue
            if (dict != null) {
                val workspaces = dict["workspaces"]?.arrayValue ?: emptyList()
                val paths = workspaces.mapNotNull { item ->
                    item.objectValue?.get("workspacePath")?.stringValue
                        ?: item.objectValue?.get("path")?.stringValue
                        ?: item.objectValue?.get("workspaceKey")?.stringValue
                }
                diag(
                    "diag.remote.bootstrap",
                    "status=$status topKeys=${dict.keys.sorted().joinToString("|")}" +
                        " workspaces=${workspaces.size} [${paths.joinToString(" | ").take(300)}]",
                )
            } else {
                diag("diag.remote.bootstrap", "status=$status body=${body.decodeToString().take(200)}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            diag("diag.remote.bootstrap", "ERR ${(e.message ?: e.toString()).take(200)}")
        } finally {
            runCatching { urlConnection?.disconnect() }
        }
    }

    // MARK: Store 装配（iOS assembleRemoteStores/teardownRemoteStores :1203-1250 直译）

    /**
     * 连接成功装配（iOS 同名直译；先于 mode=.connected 执行——装配完成后 UI 才切数据源）。
     * - sessions-index 订阅面 + 任务 Store 走 [ConnectionTransport]（唯一出口，ReadOnlyGate
     *   出口拦截与握手自愈对 Store 调用面同等生效）；
     * - conversation = [RemoteConversationStore]（行读/发送/审批/信封命令面全量接入；
     *   列表读面委托 sessionsIndex 直读；帧面=连接本体 implements ConversationFrameSurface；
     *   clientId=握手注册值构造注入——A2 全生命周期单一来源）；
     * - 任务 Store 审批/停止经 RemoteConversationBridge、文件 Store 会话维度变更经
     *   FileConversationAnchor，均注入同一会话 Store 实例（iOS 同构三 Store 同批）；
     * - iOS P1 重连缓存迁移（exportCaches/adoptCaches）未移植——重连即重建行缓存；
     * - 多 workspace 回写两源（iOS Task { setAllWorkspaces/setBootstrapTasks } 同批）：
     *   连接层采集清单 + bootstrap.tasks 派生工作区（membership scope 枚举源）；
     * - bootstrap.tasks 派生清单 + 直入会话表（iOS Task { setBootstrapTasks } 同批）——中继
     *   bootstrap 面 M6 经 [bootstrapTasksProvider] 注入，局域网直连恒 null = 不注水。
     */
    private fun assembleStores(workspace: ServerWorkspaceInfo) {
        diag("diag.assemble", "assemble: workspace=${workspace.path}")
        val previous = _storeSurface.value
        val transport = ConnectionTransport(connection)
        val storeWorkspace = StoreWorkspaceInfo(
            path = workspace.path,
            label = workspace.label,
            workspaceIdentity = workspace.workspaceIdentity,
        )
        val sessionsIndex = RemoteSessionsIndexStore(
            transport = transport,
            workspace = storeWorkspace,
            backgroundDispatcher = backgroundDispatcher,
        )
        sessionsIndex.diagListener = { key, value -> diagListener?.invoke(key, value) }
        val conversationStore = RemoteConversationStore(
            transport = transport,
            // 帧面=连接本体：四件方法签名与 ConversationFrameSurface 逐字一致（A8+陷阱④
            // 帧 handler 先于 subscribe 注册的次序由 Store 内部序保证）
            frameSurface = connection,
            workspace = storeWorkspace,
            sessionsIndex = sessionsIndex,
            clientId = connection.registeredClientId,
            // 3.17.2 输入预测能力门：hello.capabilities.inputPrediction === true 才发
            // （装配先于 mode=.connected，握手已完成——hello 已定案；iOS 同口径）
            inputPredictionEnabled = connection.inputPredictionAvailable(),
            backgroundDispatcher = backgroundDispatcher,
        )
        conversationStore.diagListener = { key, value -> diagListener?.invoke(key, value) }
        conversationStore.workflowMirrorStore = workflowMirrorStore
        // 多 workspace：连接期 workspace-list-response 采集的桌面全部工作区回写
        // （聚合任务列表 + membership scope 枚举 + identity 反查；iOS setAllWorkspaces :441-443）
        conversationStore.allWorkspaces = connection.serverInfo?.workspaces?.map { it.toStoreWorkspace() }
            ?: emptyList()
        val taskStore = RemoteTaskStore(
            transport = transport,
            workspace = storeWorkspace,
            // 审批（resolvePermission）/停止（stopTurn）/行投影经桥注入——不再恒 Undelivered
            conversationStore = conversationStore,
            backgroundDispatcher = backgroundDispatcher,
        )
        taskStore.diagListener = { key, value -> diagListener?.invoke(key, value) }
        val fileStore = RemoteFileStore(
            transport = transport,
            workspace = storeWorkspace,
            // 会话维度变更（sessionDiffFiles）的水位/归属寻址注入
            conversationAnchor = conversationStore,
            backgroundDispatcher = backgroundDispatcher,
        )
        fileStore.diagListener = { key, value -> diagListener?.invoke(key, value) }
        // G52 重连缓存采纳（2026-11-25 与 iOS AppSession.swift:1703-1704 同口径）：
        // 同工作区重建 Store 时行/消息/state 投影与会话表从旧实例迁移——重连后首开
        // 命中缓存即渲染，不等订阅与全量拉取；跨工作区不采纳（归属面不同）
        runBlocking {
            runCatching {
                val prevConversation = previous.conversation as? RemoteConversationStore
                val prevIndex = previous.sessionsIndex
                if (prevConversation != null && previous.workspace?.path == workspace.path) {
                    conversationStore.adoptCaches(prevConversation.exportCaches())
                }
                if (prevIndex != null && previous.workspace?.path == workspace.path) {
                    sessionsIndex.adoptCaches(prevIndex)
                }
            }
        }
        _storeSurface.value = StoreSurface(
            epoch = previous.epoch + 1,
            conversation = conversationStore,
            task = taskStore,
            file = fileStore,
            sessionsIndex = sessionsIndex,
            workspace = workspace,
        )
        storesAssembled = true
        assembledWorkspacePath = workspace.path
        scope.launch {
            val tasks = runCatching { bootstrapTasksProvider?.invoke() }.getOrNull()
            _bootstrapWorkspaces.value = deriveBootstrapWorkspaces(tasks)
            sessionsIndex.setBootstrapTasks(tasks)
            // bootstrap 派生工作区（membership scope 枚举第二源；iOS setBootstrapTasks 同批）
            conversationStore.bootstrapWorkspaces = deriveBootstrapWorkspaces(tasks).map { it.toStoreWorkspace() }
        }
    }

    /** 连接层工作区条目 → :store 工作区条目（三处回写共用映射）。 */
    private fun ServerWorkspaceInfo.toStoreWorkspace() = StoreWorkspaceInfo(
        path = path,
        label = label,
        workspaceIdentity = workspaceIdentity,
    )

    /**
     * 旧 Store 显式释放（iOS deinit 兜底的 Kotlin 对应物；仅在 [teardownStores] 调用）：
     * 真退订（携 subscriptionId，桌面侧订阅单调增长——缺省退订=泄漏）+ file-watcher
     * unwatch + 订阅面撤销。**重装配路径不调用**：assembleStores 前桥已重开/传输已拆
     * （teardownTransport 清空 frameHandlers 注册表，旧订阅随桥消亡），异步 dispose 的
     * removeFrameHandler 会与新 Store 的同名 topic handler 竞态（陷阱④同类静默丢帧）；
     * iOS 重装配同样直接丢弃旧 Store 不退订（AppSession.swift:1225 口径）。
     */
    private fun disposeStoreStores(surface: StoreSurface) {
        val conversation = surface.conversation as? RemoteConversationStore
        val file = surface.file as? RemoteFileStore
        val index = surface.sessionsIndex
        if (conversation == null && file == null && index == null) return
        scope.launch {
            if (conversation != null) runCatching { conversation.dispose() }
            if (file != null) runCatching { file.dispose() }
            if (index != null) runCatching { index.dispose() }
        }
    }

    private fun teardownStores() {
        // 未连接/连接失败 = Empty 三件（红线：读面空、写面如实失败，无 Mock）；
        // epoch +1 驱动 UI 换源重绑（防旧视图永久抱已失效 Store 实例）
        val previous = _storeSurface.value
        disposeStoreStores(previous)
        _storeSurface.value = StoreSurface.empty(epoch = previous.epoch + 1)
        storesAssembled = false
        _desktopOAuthInfo.value = null
        _codingPlanUsage.value = null
        _codingPlanEntitlements.value = null
        _bootstrapWorkspaces.value = emptyList()
        assembledWorkspacePath = null
    }

    // MARK: 多工作区切换（P3-10；iOS :1252-1343 直译）

    /** 切换器清单：连接层采集清单（workspace-list-response/updated，active 首位）∪
     * bootstrap.tasks 派生全量，按 path 去重保序（iOS :1292-1304 同序）。 */
    val switcherWorkspaces: List<ServerWorkspaceInfo>
        get() {
            val merged = ArrayList<ServerWorkspaceInfo>()
            val seenPaths = HashSet<String>()
            connection.serverInfo?.workspaces?.forEach { entry ->
                if (seenPaths.add(entry.path)) merged.add(entry)
            }
            _bootstrapWorkspaces.value.forEach { entry ->
                if (seenPaths.add(entry.path)) merged.add(entry)
            }
            return merged
        }

    /**
     * 切换活动工作区（iOS :1317-1343 直译；iOS connection.switchRelayWorkspace 属中继链路，
     * 局域网直连无该面——iOS supportsWorkspaceSwitching=false 时切换器 UI 即隐藏）。
     * 守卫链直译：未连接拒、并发切换拒、不支持拒（用户可读失败原因）；失败时原工作区
     * Store/桥均保持不动。M6 完成路径：桥重开 → 订阅重定向 → 以新工作区重跑
     * [assembleStores]（旧工作区 Store 随面替换丢弃——桥重开已回收订阅，不迁移缓存）。
     */
    suspend fun switchWorkspace(target: ServerWorkspaceInfo): String? {
        if (_mode.value !is Mode.Connected) {
            return "未连接桌面端"
        }
        if (isSwitchingWorkspace) {
            return "已有工作区切换在进行中，请稍后再试"
        }
        isSwitchingWorkspace = true
        try {
            // M6 完成路径（iOS :1317-1343 直译）：connection.switchRelayWorkspace（桥重开 →
            // 订阅重定向 → workspace-config 重订）成功后复核连接态（切换在途断线会重装配
            // Store，迟到成功不得覆盖重连链路新 Store）→ 以新工作区重跑 assembleStores
            //（epoch 触发 UI 换绑）→ return null；失败保持当前工作区并带出底层 detail。
            when (val result = connection.switchRelayWorkspace(target)) {
                is WorkspaceSwitchResult.Success -> {
                    val current = _mode.value
                    val info = connection.serverInfo
                    if (current !is Mode.Connected || info == null) {
                        return "切换结果未落定 · 连接已变化，请重试"
                    }
                    assembleStores(workspace = result.workspace)
                    return null
                }
                is WorkspaceSwitchResult.Failure -> {
                    // 失败带出底层原因（原 Store/工作区不动）；.Transport 携桥层原文
                    //（桌面拒绝 reason / 超时 / 并发拒绝），其余形态回退 headline
                    val detail = (result.error as? ConnectError.Transport)?.detail
                        ?: result.error.headline
                    return "切换失败 · 已保持当前工作区（$detail）"
                }
            }
        } finally {
            isSwitchingWorkspace = false
        }
    }

    // MARK: 连接测试（L4-B：1.5s 超时，仅探测不建 WS；iOS :1345-1357 直译）

    suspend fun testConnection(server: ServerConfig): ServerInfoClient.ProbeResult =
        ServerInfoClient.probe(server = server, timeoutMs = 1_500)

    /**
     * 在线探测点（L1/L4：1.5s 超时，绿=可达 / 灰=不可达 / 半透明=未探测）。
     * 中继服务器无 /api/server-info HTTP 面（在线性由连接态体现），跳过探测。
     */
    suspend fun probeSavedServer(): ServerInfoClient.ProbeResult? {
        val server = savedServer ?: return null
        if (server.relay != null) return null
        return testConnection(server)
    }

    companion object {
        /** 网络恢复触发的最小间隔（两轮自动重连之间；F-1② 节流）。 */
        private const val AUTO_RECONNECT_MIN_INTERVAL_MS = 10_000L

        /** 手动连接前等在途自动重连尝试落地的上限（探测 3s×2 + 1s 退避之外留余量）。 */
        private const val AUTO_RECONNECT_SETTLE_TIMEOUT_MS = 8_000L

        /** E2E 状态复位开关（iOS -ZCodeE2EResetState 同名）。 */
        const val E2E_RESET_STATE_ARGUMENT = "-ZCodeE2EResetState"

        /** `-ZCodeRelayLink` 启动参数键（M1 静态面原字面量）。 */
        private const val RELAY_LINK_ARGUMENT = "-ZCodeRelayLink"

        /** usage-stats 个人 Coding Plan 统一参数（iOS codingPlanProviderID :723 直译）。 */
        private const val CODING_PLAN_PROVIDER_ID = "account:zai-individual-coding-plan"

        /** web 端 accountAccess 统一形状【实证·bundle 逆向】（iOS :730-734 直译）。 */
        private val CODING_PLAN_ACCOUNT_ACCESS: JSONValue = JSONValue.Obj(
            linkedMapOf(
                "type" to JSONValue.Str("zhipu-account"),
                "family" to JSONValue.Str("zai"),
                "planKind" to JSONValue.Str("individual-coding-plan"),
            ),
        )

        fun buildCodingPlanCandidates(settings: Map<String, JSONValue>?): List<CodingPlanSourceTarget> {
            val out = ArrayList<CodingPlanSourceTarget>()
            val seen = HashSet<String>()
            fun add(providerId: String, access: Map<String, JSONValue>) {
                val key = "$providerId|${access["family"]?.stringValue.orEmpty()}|${access["planKind"]?.stringValue.orEmpty()}|" +
                    "${access["productId"]?.stringValue.orEmpty()}|${access["organizationId"]?.stringValue.orEmpty()}|" +
                    "${access["projectId"]?.stringValue.orEmpty()}"
                if (seen.add(key)) out.add(CodingPlanSourceTarget(providerId, JSONValue.Obj(access)))
            }
            val preferred = if (settings?.get("providerFamilyDomain")?.stringValue?.lowercase() == "bigmodel") {
                "bigmodel"
            } else {
                "zai"
            }
            val families = if (preferred == "bigmodel") listOf("bigmodel", "zai") else listOf("zai", "bigmodel")
            val selections = settings?.get("providerFamilyConnectionSelections")?.objectValue
            for (family in families) {
                val sel = selections?.get(family)?.objectValue ?: continue
                when (sel["kind"]?.stringValue) {
                    "team-coding-plan" -> {
                        val access = LinkedHashMap<String, JSONValue>()
                        access["type"] = JSONValue.Str("zhipu-account")
                        access["family"] = JSONValue.Str(family)
                        access["planKind"] = JSONValue.Str("team-coding-plan")
                        sel["productId"]?.stringValue?.takeIf { it.isNotEmpty() }?.let { access["productId"] = JSONValue.Str(it) }
                        sel["organizationId"]?.stringValue?.takeIf { it.isNotEmpty() }?.let { access["organizationId"] = JSONValue.Str(it) }
                        sel["projectId"]?.stringValue?.takeIf { it.isNotEmpty() }?.let { access["projectId"] = JSONValue.Str(it) }
                        add("account:$family-team-coding-plan", access)
                    }
                    "start-plan" -> add(
                        "account:$family-start-plan",
                        mapOf(
                            "type" to JSONValue.Str("zhipu-account"),
                            "family" to JSONValue.Str(family),
                            "planKind" to JSONValue.Str("start-plan"),
                        ),
                    )
                    "individual-coding-plan" -> add(
                        "account:$family-individual-coding-plan",
                        mapOf(
                            "type" to JSONValue.Str("zhipu-account"),
                            "family" to JSONValue.Str(family),
                            "planKind" to JSONValue.Str("individual-coding-plan"),
                        ),
                    )
                }
            }
            for (family in families) {
                add(
                    "account:$family-individual-coding-plan",
                    mapOf(
                        "type" to JSONValue.Str("zhipu-account"),
                        "family" to JSONValue.Str(family),
                        "planKind" to JSONValue.Str("individual-coding-plan"),
                    ),
                )
                add(
                    "account:$family-start-plan",
                    mapOf(
                        "type" to JSONValue.Str("zhipu-account"),
                        "family" to JSONValue.Str(family),
                        "planKind" to JSONValue.Str("start-plan"),
                    ),
                )
            }
            return out
        }

        fun isSameCodingPlanLimitCategory(limitType: String, queryType: String): Boolean {
            val lhs = limitType.uppercase()
            val rhs = queryType.uppercase()
            if (lhs == rhs) return true
            val tokenTypes = setOf("TOKENS_LIMIT", "CREDIT_LIMIT")
            return lhs in tokenTypes && rhs in tokenTypes
        }

        fun codingPlanRemainingPercent(dict: Map<String, JSONValue>?): Double? {
            val pct = dict?.get("percentage")?.doubleValue ?: return null
            if (!pct.isFinite()) return null
            return (100.0 - pct).coerceIn(0.0, 100.0)
        }

        /** 解析 quota.limits[] → 规范序三窗口（5 小时 / 每周 / 工具调用，未命中兜底 generic ≤3）。 */
        fun parseQuotaWindows(quota: JSONValue?): List<CodingPlanQuotaWindow> {
            val limits = quota?.objectValue?.get("limits")?.arrayValue ?: return emptyList()
            fun findLimit(type: String, unit: Int, number: Int? = null): Map<String, JSONValue>? {
                for (limit in limits) {
                    val d = limit.objectValue ?: continue
                    val limitType = d["type"]?.stringValue ?: continue
                    if (!isSameCodingPlanLimitCategory(limitType, type)) continue
                    if (d["unit"]?.intValue != unit) continue
                    if (number != null && d["number"]?.intValue != number) continue
                    return d
                }
                return null
            }
            fun makeWindow(label: String, d: Map<String, JSONValue>?): CodingPlanQuotaWindow? {
                if (d == null) return null
                var window = CodingPlanQuotaWindow(
                    level = d["type"]?.stringValue ?: "window",
                    label = label,
                    used = d["currentValue"].countValue(),
                    limit = d["usage"].countValue(),
                    unit = if (d["currentValue"] != null) "条" else null,
                    percentUsed = null,
                    resetsAtText = null,
                )
                val remaining = codingPlanRemainingPercent(d)
                if (remaining != null) {
                    window = window.copy(percentUsed = 100.0 - remaining)
                }
                val nextReset = d["nextResetTime"].millisValue()
                if (nextReset != null && nextReset > 0) {
                    window = window.copy(resetsAtText = shortFormat(nextReset))
                }
                return window
            }
            val windows = ArrayList<CodingPlanQuotaWindow>()
            makeWindow("5 小时", findLimit("TOKENS_LIMIT", unit = 3, number = 5))?.let { windows.add(it) }
            makeWindow("每周", findLimit("TOKENS_LIMIT", unit = 6))?.let { windows.add(it) }
            makeWindow("工具调用", findLimit("TIME_LIMIT", unit = 5, number = 1))?.let { windows.add(it) }
            if (windows.isEmpty()) {
                for (d in limits.take(3).mapNotNull { it.objectValue }) {
                    val type = d["type"]?.stringValue ?: ""
                    makeWindow(if (type.isEmpty()) "额度" else type, d)?.let { windows.add(it) }
                }
            }
            return windows
        }

        /** 解析 getCodingPlanResetStatus 回执 → 5h/周两组重置卡（分组不合并）。 */
        fun parseResetStatus(resetDict: Map<String, JSONValue>): CodingPlanResetCards {
            var cards = CodingPlanResetCards()
            val fiveHour = resetDict["availableFiveHourResets"]?.arrayValue ?: emptyList()
            val week = resetDict["availableWeekResets"]?.arrayValue ?: emptyList()
            cards = cards.copy(fiveHourCount = fiveHour.size, weekCount = week.size)
            fun earliestText(group: List<JSONValue>): String? =
                group.mapNotNull { it.objectValue?.get("expireAt").millisValue() }
                    .filter { it > 0 }
                    .minOrNull()
                    ?.let { shortFormat(it) }
            cards = cards.copy(
                fiveHourEarliestText = earliestText(fiveHour),
                weekEarliestText = earliestText(week),
            )
            val lastFiveHourUsed = resetDict["latestFiveHourResetHistory"]?.objectValue?.get("usedAt").millisValue()
            if (lastFiveHourUsed != null && lastFiveHourUsed > 0) {
                cards = cards.copy(lastFiveHourUsedText = shortFormat(lastFiveHourUsed))
            }
            val lastWeekUsed = resetDict["latestWeekResetHistory"]?.objectValue?.get("usedAt").millisValue()
            if (lastWeekUsed != null && lastWeekUsed > 0) {
                cards = cards.copy(lastWeekUsedText = shortFormat(lastWeekUsed))
            }
            return cards
        }

        /** 解析 getEntitlementSnapshot 回执（B-5：档位=quota.level、条目=subscription.details[]）。 */
        fun parseEntitlementSnapshot(json: JSONValue?, nowMs: Long = System.currentTimeMillis()): CodingPlanEntitlementInfo {
            val dict = json?.objectValue ?: return CodingPlanEntitlementInfo()
            fun entryDate(value: JSONValue?): Date? {
                value.millisValue()?.let { ms -> if (ms > 0) return Date(ms) }
                val text = value?.stringValue ?: return null
                val epochMs = parseIsoEpochMs(text) ?: return null
                return Date(epochMs)
            }
            var info = CodingPlanEntitlementInfo()
            info = info.copy(unavailableReason = dict["unavailableReason"]?.stringValue)
            info = info.copy(noPlan = info.unavailableReason == "no_plan")
            val authenticated = dict["authenticated"]?.boolValue ?: true
            val details = if (authenticated) {
                dict["subscription"]?.objectValue?.get("details")?.arrayValue ?: emptyList()
            } else {
                emptyList()
            }
            val entitlements = details.mapNotNull { item ->
                val d = item.objectValue ?: return@mapNotNull null
                val name = d["productName"]?.stringValue ?: d["productId"]?.stringValue
                val exp = entryDate(d["expireTime"])
                if (name.isNullOrEmpty() || (exp != null && exp.time <= nowMs)) return@mapNotNull null
                val detail = exp?.let { "${shortFormat(it.time)} 前有效" }
                CodingPlanEntitlement(name = name, value = null, detail = detail)
            }
            info = info.copy(
                tier = dict["quota"]?.objectValue?.get("level")?.stringValue ?: entitlements.firstOrNull()?.name,
                entitlements = entitlements,
            )
            val remaining = dict["remaining"]
            if (remaining != null && !remaining.isNull) {
                info = info.copy(
                    remainingText = remaining.stringValue
                        ?: (remaining as? JSONValue.Int)?.value?.toString()
                        ?: remaining.doubleValue?.let { "%g".format(it) },
                )
            }
            info = info.copy(mcpQuotaAggregate = dict["mcpQuota"]?.objectValue?.get("aggregate"))
            return info
        }

        /** 重置卡 resetType 词表（web 端 FIVE_HOUR|WEEK；iOS :1035-1038 直译）。 */
        enum class CodingPlanResetType(val rawValue: String) {
            FIVE_HOUR("FIVE_HOUR"),
            WEEK("WEEK"),
        }

        /**
         * bootstrap.tasks → 工作区条目（web 同构【移植·bundle 逆向】：任务行按键
         * `workspaceIdentity?.trim()||workspacePath` 归组进工作区；行内 workspaceIdentity
         * 可选）。按 path 去重保序；label 取路径末段（iOS Conversation.projectName 同款口径）。
         */
        fun deriveBootstrapWorkspaces(tasks: JSONValue?): List<ServerWorkspaceInfo> {
            val items = tasks?.arrayValue ?: return emptyList()
            val byPath = LinkedHashMap<String, ServerWorkspaceInfo>()
            for (item in items) {
                val d = item.objectValue ?: continue
                val path = d["workspacePath"]?.stringValue ?: continue
                if (path.isEmpty()) continue
                val identity = d["workspaceIdentity"]?.stringValue?.trim()
                val existing = byPath[path]
                if (existing == null) {
                    byPath[path] = ServerWorkspaceInfo(
                        path = path,
                        label = path.split("/").filter { it.isNotEmpty() }.lastOrNull(),
                        workspaceIdentity = identity?.takeIf { it.isNotEmpty() },
                    )
                } else if (!identity.isNullOrEmpty() && existing.workspaceIdentity == null) {
                    // 同工作区多行：补首个非空身份（远端工作区判别键，切换反查用）
                    byPath[path] = existing.copy(workspaceIdentity = identity)
                }
            }
            return byPath.values.toList()
        }

        /** `-ZCodeRelayLink <url>` 取值（相邻参数；纯函数不触 UI 态；iOS :388-393 直译）。 */
        fun relayLinkArgument(from: List<String>): String? {
            val index = from.indexOf(RELAY_LINK_ARGUMENT)
            if (index < 0 || index + 1 >= from.size) return null
            val value = from[index + 1]
            return if (value.startsWith("-")) null else value
        }

        /** 短格式（iOS shortFormatter "M 月 d 日 HH:mm" 直译；SimpleDateFormat 非线程安全 → 每次新建）。 */
        internal fun shortFormat(epochMs: Long): String =
            SimpleDateFormat("M 月 d 日 HH:mm", Locale.CHINA).format(Date(epochMs))

        /**
         * ISO 8601 → epoch 毫秒（web Date.parse 同构；含/不含毫秒、'Z' 或 ±HH(:MM)? 时区）。
         * Android 无 Foundation ISO8601DateFormatter，手写归一 + SimpleDateFormat 承载。
         */
        internal fun parseIsoEpochMs(raw: String): Long? {
            var text = raw.trim()
            if (text.isEmpty()) return null
            // 'Z' → +0000（SimpleDateFormat 'Z'（RFC 822）全 API 级可解析）
            if (text.endsWith("Z") || text.endsWith("z")) {
                text = text.substring(0, text.length - 1) + "+0000"
            }
            // ±HH:MM → ±HHMM（RFC 822 无冒号形态归一）
            text = text.replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")
            // 毫秒位归一到 3 位（.123456 → .123；无小数秒走无毫秒 pattern）
            val hasMillis = Regex("\\.\\d").containsMatchIn(text)
            if (hasMillis) {
                text = text.replace(Regex("\\.(\\d{3})\\d+")) { match ->
                    "." + match.groupValues[1]
                }
            }
            val pattern = if (hasMillis) "yyyy-MM-dd'T'HH:mm:ss.SSSZ" else "yyyy-MM-dd'T'HH:mm:ssZ"
            return try {
                val format = SimpleDateFormat(pattern, Locale.US)
                format.timeZone = TimeZone.getTimeZone("UTC")
                format.parse(text)?.time
            } catch (e: ParseException) {
                null
            }
        }
    }
}

// MARK: - JSON 数值宽容读（文件级私有；JSONValue.Int 32 位值域——毫秒时间戳/issuedAt/
// revisionAtDecision 一律走 double/Long 路径，M1 残留 deviations 摘要口径）

/** 毫秒时间戳宽容读（越界整值 double 恒走此路径，防 Int32 静默回绕）。 */
private fun JSONValue?.millisValue(): Long? {
    val d = this?.doubleValue ?: return null
    if (d != kotlin.math.floor(d) || d.isInfinite()) return null
    return d.toLong()
}

/** 计数字段宽容读（同 32 位值域纪律；越界整值返回 null 不回绕）。 */
private fun JSONValue?.countValue(): Int? {
    val d = this?.doubleValue ?: return null
    if (d < Int.MIN_VALUE || d > Int.MAX_VALUE) return null
    if (d != kotlin.math.floor(d)) return null
    return d.toInt()
}
