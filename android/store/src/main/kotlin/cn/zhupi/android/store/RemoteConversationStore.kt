package cn.zhupi.android.store

// 直译自 ios/ZCodeMobileApp/Sources/Stores/Remote/RemoteConversationStore.swift（5646 行）的
// **订阅/快照/行投影面 + 发送面 + 写命令族**（:860-1908 消息 + 帧路由 + 行模型映射、
// :2023-2034 workspaceTarget、:2889-3016 交互读投影、:3286-3450 resync 族 + workflowRuns
// 表应用、发送面 :2036-2592、:2744-2782 markUnread/markRead、组织态 :2596-2739、
// v4 命令扩容族 :3848-4238/:4453-4501（队列五件/pauseGoal/resumeGoal/retryTurn/
// setAssistantFeedback/editUserQuery/switchModelConfig/switchCollaborationMode/
// setFollowupMode——sendCASWithRetry 三段自愈 + ensureStateRevision 内建）+ 模型面板
// getView 解析 :5261-5578）。会话列表读面（iOS :274-858，:store 已由
// RemoteSessionsIndexStore 承载）不在本文件。
//
// 并发模型适配（docs/Android开发交接.md §2.2，与 RemoteTaskStore.kt 同口径）：
// - Swift actor → Mutex 临界区；挂起点（RPC/屏障操作）一律在锁外，锁内只做纯内存读写；
// - iOS 帧 handler 内 `Task { }` 派发（无序）→ 单消费者 Channel 串行派发（帧序保序——
//   fromSeq 连续性判定（A10/A9 前置）依赖帧按到达序处理，并发 apply 会误判断档）；
// - UserDefaults diag.* → [diagListener] 回调（装配层 diag 模式接线；键名与 iOS 同名）。
//
// 连接面适配：iOS 持有 ZCodeServerConnection 强类型引用并直接调 setFrameHandler/
// ensureConversationFrameStream 等帧面四件；:store 不依赖 :connection（:connection → :store
// 单向），故帧面收敛为 [ConversationFrameSurface] 接口（方法名/签名与 :connection 已移植的
// ZCodeServerConnection 四件逐字一致——ZCodeServerConnection.kt:781/:966/:982/:991，装配轮
// 声明 implements 或包一层适配器即可接线，先例：RemoteTaskStore.RemoteConversationBridge）。
//
// 【30s keep-warm 会话租约池（用户裁决：镜像 web 缓存，别每次点击都重拉）】iOS
// closeConversation 立即真退订（RemoteConversationStore.swift:1068-1070）；上游 web 的
// sessionDataLayer 是引用计数 + 引用归零延迟退订【实证·上游仓 sessionDataLayer.ts:130-164，
// SESSION_DATA_LAYER_KEEP_WARM_MS=30_000 / E2E 1_000（:30-31）】——关页 ≠ 停订阅，30s 内
// 重开 pane 命中热缓存零重拉。Android 对位：closeConversation 起 30s 到期任务，到期才
// disposeConversation（携 subscriptionId 真退订）；租约期内 messages() 直接命中缓存
// （ensureConversationSubscribed 的已订阅守卫短路，rows 非空不再 rowsRange）。
//
// 红线对照（AGENTS §5 / 架构总纲 §7，逐条落点见各方法 KDoc）：
// - A7 订阅/读面按会话归属 workspacePath 寻址（applySessionTarget/workspaceTarget）；
// - A8+陷阱④ 帧 handler 与帧面流先于 subscribe 注册（ensureConversationSubscribed 序）；
// - A9 atLogEpoch 不符整批作废（loadHistory / handleConversationFrame epoch 换代整表替换）；
// - A10 快照/delta 键级整替不深合并（applyDelta / 快照 rows 合并语义）；
// - §5-7 回执取不到 subscriptionId = 自愈链失效，按错误处理（拒因上屏 + readSession 对账）；
// - §5-12 读面失败三态（loadFailures 与 last-good 共存）。

import cn.zhupi.android.protocol.AckActivationBarrier
import cn.zhupi.android.protocol.SubagentProjectionState
import cn.zhupi.android.protocol.WorkspaceMcpAdmissionState
import cn.zhupi.android.protocol.AutoArchiveSettings
import cn.zhupi.android.protocol.ArchivedTaskDeletionResult
import cn.zhupi.android.protocol.BackgroundBashOutputInfo
import cn.zhupi.android.protocol.WorkflowRunSavedRef
import cn.zhupi.android.protocol.WorkflowRunSaveOutcome
import cn.zhupi.android.protocol.SubagentRuntimeSummary
import cn.zhupi.android.protocol.ActivitySummaryDismissed
import cn.zhupi.android.protocol.BackgroundWorkSummary
import cn.zhupi.android.protocol.ArtifactRowInfo
import cn.zhupi.android.protocol.CasRevision
import cn.zhupi.android.protocol.ChatMessage
import cn.zhupi.android.protocol.CommandAck
import cn.zhupi.android.protocol.CommandSchemas
import cn.zhupi.android.protocol.ConversationCommandFactory
import cn.zhupi.android.protocol.ConversationCommandRequest
import cn.zhupi.android.protocol.Conversation
import cn.zhupi.android.protocol.TurnFileChanges
import cn.zhupi.android.protocol.EventSubscription
import cn.zhupi.android.protocol.ExecutorKind
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.protocol.MessageRole
import cn.zhupi.android.protocol.MessageStatus
import cn.zhupi.android.protocol.PlanItem
import cn.zhupi.android.protocol.PlanPanelSummary
import cn.zhupi.android.protocol.RemoteGoalSummary
import cn.zhupi.android.protocol.SubagentSessionSummary
import cn.zhupi.android.protocol.PSchema
import cn.zhupi.android.protocol.PValidator
import cn.zhupi.android.protocol.RemoteInteractionOption
import cn.zhupi.android.protocol.SessionErrorInfo
import cn.zhupi.android.protocol.ApiRetryState
import cn.zhupi.android.protocol.RemotePendingInteraction
import cn.zhupi.android.protocol.RemoteInteractionQuestion
import cn.zhupi.android.protocol.RPCChannelTransport
import cn.zhupi.android.protocol.RPCError
import cn.zhupi.android.protocol.RPCValue
import cn.zhupi.android.protocol.SubagentSummary
import cn.zhupi.android.protocol.SessionSubagentDirectory
import cn.zhupi.android.protocol.SubagentDirectoryItem
import cn.zhupi.android.protocol.HookExecutionInfo
import cn.zhupi.android.protocol.HookInvocationInfo
import cn.zhupi.android.protocol.TimelineMarkerInfo
import cn.zhupi.android.protocol.ThinkingContent
import cn.zhupi.android.protocol.ThinkingState
import cn.zhupi.android.protocol.TodoItem
import cn.zhupi.android.protocol.TodoState
import cn.zhupi.android.protocol.TurnFileChangeItem
import cn.zhupi.android.protocol.ToolCall
import cn.zhupi.android.protocol.ToolCallImage
import cn.zhupi.android.protocol.ToolCallStatus
import cn.zhupi.android.protocol.ToolKind
import cn.zhupi.android.protocol.SessionWorkflowRunSummary
import cn.zhupi.android.protocol.V4TopicFrame
import cn.zhupi.android.protocol.WorkflowActivitySummary
import cn.zhupi.android.protocol.WorkflowActorSummary
import cn.zhupi.android.protocol.WorkflowArtifactBrief
import cn.zhupi.android.protocol.WorkflowCompletionCard
import cn.zhupi.android.protocol.WorkflowCompletionArtifact
import cn.zhupi.android.protocol.WorkflowNodeSummary
import cn.zhupi.android.protocol.WorkflowRunSummary
import cn.zhupi.android.protocol.WorkflowStepStatus
import cn.zhupi.android.protocol.WorkspaceHookReviewItem
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// MARK: - 帧面（:connection ZCodeServerConnection 帧四件的 :store 侧接口化）

/**
 * conversation 帧面契约（iOS ZCodeServerConnection.swift:959/:1120/:1133/:1140 四件的接口化；
 * 方法签名与 :connection 已移植的 ZCodeServerConnection 逐字一致）。:store 不依赖 :connection
 * ——真实实现由装配层注入；单例共享注册表语义（同一 workspace 恒一路 eventListen，防双路
 * 帧复制把 row.delta 逐字追加翻倍）由实现方保证。
 */
interface ConversationFrameSurface {
    /**
     * 确保指定 workspace 的 conversation 帧流已注册（幂等）。会话订阅前调用——订阅按
     * 归属 workspace 寻址（A7）而帧 emitter 按 workspaceKey 分发，帧面不同 workspace 时
     * 快照/增量静默全丢（2026-10-08 真机实据 sess_e8677b05）。identity 型工作区必须携
     * identity（emitter 键 = identity || path）。
     */
    suspend fun ensureConversationFrameStream(workspacePath: String, workspaceIdentity: String? = null)

    /** 注册 topic 逻辑帧处理器（topic：conversation/&lt;sessionId&gt;）。必须先于 subscribe 调用。 */
    fun setFrameHandler(topic: String, handler: (V4TopicFrame) -> Unit)

    /** 反注册 topic 处理器（会话真退订时）。 */
    fun removeFrameHandler(topic: String)

    /** 注册 assembler 丢帧回调（key：conversation；多路分键回退基键由实现方负责）。 */
    fun setFrameDropHandler(key: String, handler: () -> Unit)

    /**
     * 确保指定 **跨工作区** sessions-index 帧流已注册（幂等；2026-11-26「桌面两会话
     * 进行中 App 只有一个转圈」根修）：桌面 dynamic 事件按 resolveWorkspaceKey =
     * identity || path 分 emitter 派发【实证·上游仓 zcodeAgentService.ts:1568-1596】，
     * 连接区单路 eventListen 收不到其它项目的 sessions-index 帧；web 侧栏正是逐
     * scope 订阅（useWorkspaceSessionsIndexItems + sessionsIndexRegistry 引用计数）。
     * [topic] = "sessions-index/<identity||path>"（服务端 topic 键）；实现方按
     * workspaceKey 分键重组（分片账本不跨流混用）并按 [topic] 分流帧。
     * 默认空实现 = 未接新面的替身/旧装配（跨区行退回 task-index 回填口径，不倒退）。
     */
    suspend fun ensureForeignSessionsIndexStream(
        workspacePath: String,
        workspaceIdentity: String? = null,
        topic: String,
    ) {}
}

/**
 * 工作流状态镜像持久化钩子（iOS persistWorkflowMirror/loadWorkflowMirror :3424-3437 的
 * 持久化抽象）：快照/增量一到即落盘（截尾 4 条），冷启动表空时水合，面板不再依赖
 * 投递时序。iOS 以 UserDefaults `wf.runs.mirror.<id>` 承载；Android :store 纯 JVM，
 * 实现由装配层提供（DataStore/Preferences + JsonCodec 序列化）。
 */
interface WorkflowMirrorStore {
    fun save(conversationId: String, runs: List<JSONValue>)

    fun load(conversationId: String): List<JSONValue>?
}

// MARK: - 远端会话存储：conversation v4 订阅 + 行模型 → ChatMessage

/**
 * 订阅/快照/行投影面（ConversationStore 的连接态真实实现第一批：读面 messages 族 +
 * 面板投影 + keep-warm 租约池；写命令面挂步骤 2，接入前写面走协议默认 = 如实失败）。
 */
class RemoteConversationStore(
    internal val transport: RPCChannelTransport,
    internal val frameSurface: ConversationFrameSurface,
    /** 连接 workspace（归属未知会话的寻址回退 = 旧口径，iOS :26-27 注释口径） */
    internal val workspace: StoreWorkspaceInfo,
    /**
     * sessions-index 订阅面（同模块已移植）：A7 寻址的「会话归属 workspacePath」查询源
     * （iOS 原文直读内部 sessions 表 :2024——Android 该表在 RemoteSessionsIndexStore，
     * 注入直读；null = 归属未知恒回退连接 workspace）。
     */
    internal val sessionsIndex: RemoteSessionsIndexStore? = null,
    /**
     * 握手注册 clientId（A2 全生命周期单一来源）：信封 clientId 必须逐字等于连接握手
     * 注册值（否则 fault.command.clientMismatch）。装配层从连接实例注入
     * （connection.registeredClientId）；Store 与连接同生命周期重建（adoptCaches 口径），
     * 构造注入即单一来源。
     */
    internal val clientId: String,
    /**
     * 3.17.2 输入预测能力门：hello.capabilities.inputPrediction === true 才发请求
     * （spec「手机端建议①」）。装配层在握手完成后从连接实例注入
     * （connection.inputPredictionAvailable()——iOS :250-253 同口径）；Store 与连接
     * 同生命周期重建，构造注入即单一来源。false = 恒 null（旧 Host / 未宣告）。
     */
    internal val inputPredictionEnabled: Boolean = false,
    backgroundDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /**
     * keep-warm 租约窗（毫秒）。上游 sessionDataLayer.ts:30-31：生产 30_000 / E2E 1_000；
     * 测试注入小值驱动到期。
     */
    internal val keepWarmMs: Long = DEFAULT_KEEP_WARM_MS,
    /**
     * 时钟源（仅标题兜底刷新窗等本地窗口计时用；信封 issuedAt 恒走系统墙钟——
     * 线缆事实不走注入面）。缺省系统墙钟；测试注入虚拟时钟驱动 15s 首试/10min 窗口。
     */
    internal val nowMs: () -> Long = { System.currentTimeMillis() },
) : ConversationStore, RemoteConversationBridge, FileConversationAnchor {
    // workspace-config 只读投影状态（快照/delta `config.updated` 键级整替——绝不深合并）。
    // **必须声明在 init 帧处理器注册之前**（2026-11-26 真机 NPE 根修）：connection 重放缓
    // 存在 setFrameHandler 注册即同步派发缓存帧，属性声明若落在源码后段，构造期回调打到的
    // 还是 null → MutableStateFlow.setValue NPE 闪退（连接即崩，seeker 实证）。
    internal val _workspaceConfigState = MutableStateFlow(WorkspaceConfigInfo())


    /** 会话行记录（M6：不可变 data class，避免导出快照浅拷贝后被 row.delta 跨实例原地修改）。 */
    data class RowRecord(val rowId: Int, val json: JSONValue)

    /** 订阅水位（快照 logEpoch + toSeq；resync base，缺 logEpoch 时传 null 全量）（iOS :178-179）。 */
    data class Watermark(val logEpoch: String?, val seq: Int)

    /** state.workflowRuns 表（G-008 通路 B；键级整替）（iOS :162）。 */
    data class WorkflowRunTable(val revision: Long, val runs: List<JSONValue>)

    /** 乐观回显在途用户消息（iOS :188-192 元组 → data class）。生产面（send）挂步骤 2。 */
    class PendingSend(val text: String, val anchor: Int, val commandId: String)

    // Swift actor 串行化的 Kotlin 等价物；锁内禁挂起（RPC/屏障/Flow emit 均在锁外或非挂起）。
    internal val mutex = Mutex()
    internal val scope = CoroutineScope(SupervisorJob() + backgroundDispatcher)
    // DROP_OLDEST：缺省 SUSPEND 会让慢收集器把 emit 反压进锁内（锁内禁挂起红线）；
    // UI 事件允许丢弃（订阅方以 messages() 全量重读兜底），iOS continuation.yield 满载丢弃同口径
    internal val events = MutableSharedFlow<ConversationEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    // MARK: 状态容器（iOS :41-233 订阅面子集；rowId 键控行模型 + 派生消息）

    internal val rows = HashMap<String, HashMap<Int, RowRecord>>()

    /**
     * 快照尾窗全序首行 rowId（2026-11-26 长会话首帧根修新增）：上游 wire 真值 = 快照
     * `rows` 为**尾窗对象形** `{window:[…], totalCount, firstRowId}`
     * 【实证·上游仓 snapshot.ts:511-520 rowsWindowSchema + conversationSnapshotSchema
     * rows 字段 :596；v3.14.3 起即对象形，a4b44451=v4.0.0 部署基线同】。
     * `window 首行 rowId == firstRowId ⇔ 已到顶`（上游 conversationProjectionStore.
     * hasOlderRows :255-260 同判定），是「还有更早历史」的权威判定——旧实现缺它只能
     * 靠 loadOlder 探测回收。生命周期与 rows 表同（keep-warm 存续；dispose 不清）。
     * 值缺省 = 快照未携（旧桌面/平数组形）→ [conversationHasOlder] 回 null，
     * UI 回退探针语义。
     */
    internal val conversationFirstRowIds = HashMap<String, Int>()

    /**
     * G52/M6 重连缓存导出/采纳：重连同工作区重建 Store 时行/消息/state 投影不丢。
     * **有意不迁移**：订阅 subscriptionId/水位/conversationStateRevisions/loadFailures
     * （不迁 revision 防无 logEpoch 时触发本地 CAS 拒发）；已采纳行缓存会话记入
     * fullResyncSnapshotsPending 保证重连首帧权威快照整表替换，不残留旧行。
     */
    data class ConversationCaches(
        val rows: Map<String, Map<Int, RowRecord>>,
        val messages: Map<String, List<ChatMessage>>,
        val snapshotState: Map<String, JSONValue>,
    )

    suspend fun exportCaches(): ConversationCaches = mutex.withLock {
        ConversationCaches(
            rows = rows.mapValues { HashMap(it.value) },
            messages = messages.mapValues { it.value.toList() },
            snapshotState = snapshotState.toMap(),
        )
    }

    suspend fun adoptCaches(caches: ConversationCaches) = mutex.withLock {
        for ((key, value) in caches.rows) {
            if (!rows.containsKey(key)) {
                rows[key] = HashMap(value)
                if (value.isNotEmpty()) {
                    fullResyncSnapshotsPending.add(key)
                }
            }
        }
        for ((key, value) in caches.messages) {
            messages.putIfAbsent(key, value)
        }
        for ((key, value) in caches.snapshotState) {
            snapshotState.putIfAbsent(key, value)
        }
        Unit
    }
    internal val messages = HashMap<String, List<ChatMessage>>()
    /** state.updated patch 合并目标（合并视图 = 嵌套 state ∪ 快照顶层扁平键，iOS :1298-1309） */
    internal val snapshotState = HashMap<String, JSONValue>()
    /** 会话 state revision（快照/state.updated 各自携带；CAS 类信封必须，步骤 2 消费） */
    internal val conversationStateRevisions = HashMap<String, Long>()
    /** 订阅水位（resync base） */
    internal val conversationWatermarks = HashMap<String, Watermark>()
    /** 会话加载失败文本（键级覆盖：任一环节成功即清除；null = 正常空会话）（iOS :53-57） */
    internal val loadFailures = HashMap<String, String?>()
    internal val conversationSubscriptions = HashMap<String, EventSubscription>()
    /** v4 订阅回执 subscriptionId（resync/丢帧自愈/退订的凭据；屏障激活判据） */
    internal val conversationSubscriptionIds = HashMap<String, String>()
    internal val pendingInteractions = HashMap<String, JSONValue>()
    /** 会话级模型选择（state.modelSelection 键级替换；桌面 composer 变更随 delta 到达） */
    internal val sessionModelSelections = HashMap<String, JSONValue>()
    /** 会话协作模式投影（state.config.mode 键级替换；上游 product-projection.ts:3785） */
    internal val sessionCollaborationModes = HashMap<String, String>()
    /** workflowRuns 状态表（state.workflowRuns 整键替换 + 专属增量 op）（iOS :162） */
    internal val workflowRunTables = HashMap<String, WorkflowRunTable>()
    /** 快照/增量 workflowRun 单数键（旧实现兼容；缺席保持既有缓存）（iOS :62-63） */
    internal val workflowRunStates = HashMap<String, JSONValue>()
    /** 触发表缺失全量 resync 去重（快照 state.workflowRuns 间歇缺席的一次性自愈；iOS :3222） */
    internal val workflowResyncTriggered = HashSet<String>()
    /** conversationWorkflowRunsV4 只读兜底去重（一次，失败不重复；iOS :3250 workflowRunFetched） */
    internal val workflowRunFetched = HashSet<String>()
    /** membership（pin/archive 组织态权威源）上次刷新时刻（30s 节流；iOS membershipRefreshedAt :302-308） */
    @Volatile
    internal var membershipRefreshedAt: Long? = null

    /**
     * workspace 事件订阅面（zcode-task.onDynamicWorkspaceEvent，**逐工作区**——
     * 桌面按 workspacePath 分 emitter 派发，连接区订阅收不到其它项目的置顶/归档
     * 变更；web useProjectTree.ts:385-386 也是逐 scope 订阅）。key = workspace path。
     */
    internal val workspaceEventHandles = ConcurrentHashMap<String, EventSubscription>()

    /** workspace 事件订阅建立的去重锁（防并发 conversations() 双订阅同一工作区）。 */
    internal val workspaceEventMutex = Mutex()

    /**
     * 跨工作区 sessions-index 订阅面（2026-11-26「两个转圈只显一个」根修）：
     * key = topicKey（identity||path）→ topic（"sessions-index/<topicKey>"）。只订
     * 非连接区 scope（连接区由 RemoteSessionsIndexStore 自有订阅承载建行面）。
     * 上游真值：web 侧栏逐 workspace 订阅 sessions-index、转圈只认实时 phase
     * （taskListRowActivity.ts:41-44「只采信 sessions-index 的实时 phase」）——
     * task-index 回填行的 status 永远是终态词表（taskIndexRepo rowToMeta：
     * cli_last_outcome ∈ completed/interrupted→completed/error，**上游无写 running
     * 通路**），跨区运行中会话的 phase 只有逐区订阅能到达。
     */
    internal val foreignSessionsIndexTopics = ConcurrentHashMap<String, String>()

    /** 跨区 sessions-index 订阅建立的去重锁（防并发 conversations() 双订阅）。 */
    internal val foreignSessionsMutex = Mutex()

    /** 订阅回执 subscriptionId（丢帧自愈 resync 凭据；key = topicKey；mutex 护）。 */
    internal val foreignSessionsSubscriptionIds = HashMap<String, String>()

    /** 丢帧自愈水位（resync base；key = topicKey；mutex 护）。 */
    internal val foreignSessionsWatermarks = HashMap<String, Watermark>()

    /** 最近一次 workspace 事件触发的立即刷新时刻（10s 合并窗——running 会话高频
     * task_status_changed 事件不逐条重拉；下一事件到达自然续期） */
    @Volatile
    internal var workspaceEventRefreshedAt: Long = 0L
    /**
     * 项目归属元数据（host-scope/逐工作区 listTaskList）上次刷新时刻。
     * sessions-index 行只有 workspaceId（上行 schema 冻结），workspacePath 只能由
     * task-index 行补齐——列表「按项目分组」的数据源（iOS mergeGlobalTaskIndex :501-599）。
     * **失败短退避（2026-11-23 真机实证）**：首次 `conversations()` 常撞连接建立/stale
     * 重连期——host 与逐区两路全空，若同样吃满 120s 长窗，用户在抖动连接下长期看不到
     * 分组。现按 [projectMetadataLastAttemptFailed] 区分：失败 15s 后即重试，成功才进
     * 120s 长窗（重连重建 Store 时本字段随实例复位，天然立即重试）。
     */
    @Volatile
    internal var projectMetadataRefreshedAt: Long? = null

    @Volatile
    internal var projectMetadataLastAttemptFailed: Boolean = false
    /** bootstrap 派生工作区清单（membership scope 枚举第二源；AppSession 装配后回写，iOS bootstrapWorkspaces） */
    @Volatile
    var bootstrapWorkspaces: List<StoreWorkspaceInfo> = emptyList()
    /**
     * 工作流状态镜像持久化钩子（iOS persistWorkflowMirror/loadWorkflowMirror 的
     * `wf.runs.mirror.<id>` UserDefaults 落盘；wf.runs.mirror.* 是 diag.* 键族中唯一承载
     * 业务逻辑的例外，AGENTS §4.6 已注明）。:store 为纯 JVM 模块——装配层接
     * DataStore/Preferences 承接；null = 仅内存（冷启动水合缺失仅影响「快照间歇缺席」
     * 场景的首屏时序）。
     */
    @Volatile
    var workflowMirrorStore: WorkflowMirrorStore? = null
    /** reasoning 行流式计时（消息ID → 流式开始时刻；streaming→done 换算 duration）（iOS :165-166） */
    internal val reasoningStartedAt = HashMap<String, Long>()
    internal val reasoningDuration = HashMap<String, Double>()
    /** 乐观回显在途用户消息（生产面挂步骤 2；消费面随 rebuildMessages 本批落位） */
    internal val pendingLocalSends = HashMap<String, LinkedHashMap<String, PendingSend>>()
    internal val lastYieldedMessages = HashMap<String, List<ChatMessage>>()
    /** forceFullResync（base=null）已发出、下一帧快照按全量语义整表替换的会话集（iOS :75） */
    internal val fullResyncSnapshotsPending = HashSet<String>()
    /** 重连 pending 兜底去重（每会话每次连接期最多一次全量补拉）（iOS :3288） */
    internal val pendingRecoveryRequested = HashSet<String>()
    /** workspace hook 审核补拉去重（同口径）（iOS :3291） */
    internal val hookReviewRecoveryRequested = HashSet<String>()
    /** 多 workspace 清单（identity 反查；AppSession 装配后回写，iOS setAllWorkspaces :441-443） */
    @Volatile
    var allWorkspaces: List<StoreWorkspaceInfo> = emptyList()

    /** 订阅回执竞态屏障（官方 ackActivationBarrier 镜像；M1 已有组件接线）（iOS :72）。 */
    internal val frameBarrier = AckActivationBarrier()

    /** 诊断钩子（iOS UserDefaults diag.* 承载；装配层 diag 模式接线，键名与 iOS 同名）。 */
    @Volatile
    var diagListener: ((key: String, value: String) -> Unit)? = null

    /**
     * workspace hook 审核补拉回调（iOS 快照 workspaceHookAdmission 检出后调
     * requestWorkspaceHookReview——写命令挂步骤 2，本批以回调承载；null = 不补拉）。
     */
    @Volatile
    var onHookReviewRecoveryNeeded: (suspend (conversationId: String, admission: JSONValue) -> Unit)? = null

    /** keep-warm 租约（conversationId → 到期退订任务；ConcurrentHashMap 免锁读写） */
    internal val keepWarmJobs = ConcurrentHashMap<String, Job>()

    // MARK: 发送面状态（iOS :125-128/:175-176/:203-204/:2128-2132/:2470/:2575-2581/:219/:222）

    /** 最近一次 sendText 桌面拒因（sendRejectionText 协议读面；成功发送即清除）（iOS :2128）。 */
    internal val sendRejections = HashMap<String, String>()

    /** held 态待确认标记（拒因 heldQueueDispositionRequired/guard.heldQueueConfirmationStale 置位）（iOS :2130-2132）。 */
    internal val heldQueuePending = HashMap<String, Boolean>()

    /** 发送后元数据兜底刷新窗（标题占位回填；epoch ms）（iOS :203-204）。 */
    internal val metaRefreshNextTry = HashMap<String, Long>()
    internal val metaRefreshDeadline = HashMap<String, Long>()

    /** 在途创建去重账本（A12 防双写；键见 createConversation）（iOS :2470）。 */
    internal val inFlightCreates = HashMap<String, CompletableDeferred<Conversation>>()

    /** 最近一次 createConversation 失败原文（空串 = 无）（iOS :2575-2576）。 */
    @Volatile
    internal var lastCreateFailure = ""

    /** 最近一次 sendCommand 传输层失败原文（RPCError.message/本地拒发描述；成功即清）（iOS :2580-2581）。 */
    @Volatile
    internal var lastCommandError = ""

    /** 任务元数据写（标记未读/置顶/改名）最近一次失败原文（空串 = 无；§5-12 写面禁静默）（iOS :221-222/:2626）。 */
    @Volatile
    internal var lastTaskWriteFailure = ""

    // MARK: v4 命令扩容族状态（iOS :3848-4238/:4453-4501 + ChatViewModel v1.33 护栏的 :store 承载）

    /**
     * 协作模式切换失败/未知态常驻错误行（nil = 无在案；区别于 3s 闪过的提示——
     * 「选了没有变化/点了没反应」报障直接根因。清除 = 下次权威成功切换 /
     * state.config.mode 投影对未知态定案）（iOS ChatViewModel.collaborationModeFailureText）。
     */
    internal val collaborationModeFailures = HashMap<String, String>()

    /**
     * 协作模式本地切换收敛护栏（value + 时刻）：ack 权威成功后、state.config.mode
     * 增量到达的间隙内旧投影不回闪（真机实证忙 turn 期间增量可滞后分钟级）
     * （iOS ChatViewModel.lastLocalModeSwitch 同款口径）。
     */
    internal val lastLocalModeSwitches = HashMap<String, Pair<String, Long>>()

    /**
     * 协作模式未知态回执（status 缺席/词表外）的切换目标值：state.config.mode 投影
     * 命中即定案并清失败行——落盘即与桌面真态脱钩且无读面时永不自愈
     * （2026-10-09「计划模式丢失」根因之一）（iOS ChatViewModel.pendingUnknownModeValue）。
     */
    internal val pendingUnknownModeValues = HashMap<String, String>()

    /**
     * model-selection.getView 缓存（workspace 级；**空清单不入缓存**——缓存命中即
     * 短路重拉，空清单锁死会让重试面永远命中空缓存）。onDidChange 到达即失效重拉。
     */
    @Volatile
    internal var modelSelectionCache: ModelSelectionInfo? = null

    /** 模型选择观察流（getView 成功非空才发布；onDidChange 失效后重拉发布）。 */
    internal val modelSelectionState = MutableStateFlow<ModelSelectionInfo?>(null)

    /** model-selection.onDidChange 订阅句柄（事件常驻；Store 与连接同生命周期重建）。 */
    internal var modelSelectionSubscription: EventSubscription? = null

    /** 归档/取消归档最近一次写失败原文（空串 = 无；失败完整回滚 + 原文上屏 §5-12）（iOS _lastArchiveFailureText）。 */
    @Volatile
    internal var lastArchiveFailure = ""

    /** 帧路由单消费者队列（handler 非 suspend lambda → 经此串行化，帧序保序）。 */
    internal data class FrameRoute(val conversationId: String, val frame: V4TopicFrame)

    internal val frameRoutes = Channel<FrameRoute>(Channel.UNLIMITED)
    /** M7：跨区 sessions-index FIFO 串行帧队列（替换并发 scope.launch 防止帧乱序） */
    internal val foreignFrameRoutes = Channel<Pair<String, V4TopicFrame>>(Channel.UNLIMITED)
    /** M7：每会话单飞订阅闸门 + 单调世代号（防并发订阅泄漏与迟到回执覆写） */
    internal val inFlightConversationSubscribes = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    internal val conversationSubscriptionGeneration = HashMap<String, Int>()
    /** M8：每会话单飞向上翻页闸门（防滚动抖动重复打同一游标） */
    internal val inFlightLoadOlder = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    init {
        scope.launch {
            for (route in frameRoutes) {
                routeConversationFrame(route.conversationId, route.frame)
            }
        }
        scope.launch {
            for ((topicKey, frame) in foreignFrameRoutes) {
                handleForeignSessionsIndexFrame(topicKey, frame)
            }
        }
        // workspace-config 帧处理器（connection 侧连接即订阅；Store 晚注册的快照/增量由
        // connection 重放缓存兜底，iOS ensureWorkspaceConfigHandler :6251-6256 同语义）。
        // Store 与连接同生命周期重建（adoptCaches 口径），单 workspace 单注册。
        frameSurface.setFrameHandler(
            "workspace-config/${workspace.path}",
            { handleWorkspaceConfigFrame(it) },
        )
    }


    override val isReadOnly: Boolean
        get() = true

    /**
     * 会话归属 workspace 解析：目标会话自带 workspacePath（sessions-index 行）优先；
     * override 次之（本批无调用方，保留 iOS 参数位）；归属未知回退连接 workspace。
     * identity：归属=连接 workspace 用连接身份，否则查 allWorkspaces 清单；解析不出不携键。
     */
    suspend fun workspaceTarget(sessionId: String?, overridePath: String?): Pair<String, String?> =
        workspaceTargetImpl(sessionId, overridePath)

    /** 会话归属 workspace 只读解析（跨 Store 复用面；iOS conversationWorkspaceTarget :1992-1994）。 */
    override suspend fun conversationWorkspaceTarget(sessionId: String): Pair<String, String?> =
        workspaceTarget(sessionId, null)

    /** 会话当前 revision/logEpoch 水位（步骤 2 CAS base 数据源；iOS :1998-2001）。 */
    override suspend fun conversationBaseWatermark(sessionId: String): Pair<Long, String> {
        val (revision, epoch) = mutex.withLock {
            (conversationStateRevisions[sessionId] ?: 0L) to (conversationWatermarks[sessionId]?.logEpoch)
        }
        return revision to (epoch ?: "0")
    }

    override suspend fun conversationLatestTurnTarget(sessionId: String): Pair<Int, String>? = mutex.withLock {
        val latest = snapshotState[sessionId]?.objectValue?.get("latestFileChanges")?.objectValue
        val lRowId = latest?.get("rowId")?.intValue
        val lEntityId = latest?.get("entityId")?.stringValue
        if (lRowId != null && !lEntityId.isNullOrEmpty()) {
            return@withLock lRowId to lEntityId
        }
        val table = rows[sessionId] ?: return@withLock null
        for (rowId in table.keys.sortedDescending()) {
            val d = table[rowId]?.json?.objectValue ?: continue
            if (d["kind"]?.stringValue != "turnHeader") continue
            val eid = d["entityId"]?.stringValue
            if (!eid.isNullOrEmpty()) {
                return@withLock rowId to eid
            }
        }
        null
    }

    /**
     * 当前消息投影（纯内存读，无订阅副作用——RemoteSessionsIndexStore.currentConversations
     * 同口径；诊断/断言面）。
     */
    suspend fun currentMessages(conversationId: String): List<ChatMessage> =
        mutex.withLock { messages[conversationId] ?: emptyList() }

    override suspend fun messages(conversationId: String): List<ChatMessage> =
        messagesImpl(conversationId)

    /**
     * 向上分页（iOS loadOlder :884-900 直译）：取 rows 最小 rowId 为游标拉更早一页，
     * rowId 字典天然拼接去重；返回是否还有更早数据。中继瞬断会让单页拉取静默失败
     * （表未增长且报无更多）：1.2s 退避重试一次。
     */
    override suspend fun loadOlder(conversationId: String): Boolean =
        loadOlderImpl(conversationId)

    /**
     * 精确「还有更早历史」判定（快照尾窗 firstRowId 驱动；上游 hasOlderRows
     * conversationProjectionStore.ts:255-260 同构）：行表非空且最小 rowId > firstRowId
     * ⇔ 有更早；最小 rowId == firstRowId ⇔ 已到顶（无更早）。返回 null = 快照未携
     * firstRowId（旧桌面/平数组形）——UI 回退探针语义（loadOlder 探测回收）。
     */
    override suspend fun conversationHasOlder(conversationId: String): Boolean? = mutex.withLock {
        val table = rows[conversationId]
        if (table.isNullOrEmpty()) return@withLock false
        val first = conversationFirstRowIds[conversationId] ?: return@withLock null
        table.keys.min() > first
    }

    /** 丢帧自愈全量对账（iOS resyncAllConversations :1045-1061 直译）。 */
    suspend fun resyncAllConversations() =
        resyncAllConversationsImpl()

    /**
     * 会话关闭（ConversationStore 协议面）。iOS 立即真退订（:1068-1070）；Android 按
     * keep-warm 租约池延迟退订（用户裁决镜像 web sessionDataLayer：引用归零后 30s 内
     * 重开命中热缓存零重拉）。租约期内重入（messages）撤销到期任务；到期真退订由
     * [disposeConversation] 承担（携 subscriptionId 精确退订 + 水位/revision/投影回收）。
     */
    override suspend fun closeConversation(conversationId: String) {
        keepWarmJobs[conversationId]?.cancel()
        keepWarmJobs[conversationId] = scope.launch {
            delay(keepWarmMs)
            keepWarmJobs.remove(conversationId)
            disposeConversation(conversationId)
        }
    }

    /** Store 级释放（连接拆卸时装配层调用）：跳过租约立即全部真退订并回收后台协程与订阅句柄。 */
    suspend fun dispose() {
        val ids = mutex.withLock { conversationSubscriptions.keys.toList() }
        for (id in ids) {
            keepWarmJobs.remove(id)?.cancel()
            disposeConversation(id)
        }
        for ((_, handle) in workspaceEventHandles) {
            handle.cancel()
        }
        workspaceEventHandles.clear()
        val foreignTopics = mutex.withLock {
            val topics = foreignSessionsIndexTopics.values.toList()
            foreignSessionsIndexTopics.clear()
            foreignSessionsSubscriptionIds.clear()
            topics
        }
        for (topic in foreignTopics) {
            frameSurface.removeFrameHandler(topic)
        }
        modelSelectionSubscription?.cancel()
        modelSelectionSubscription = null
        frameRoutes.close()
        foreignFrameRoutes.close()
        scope.cancel()
    }

    /**
     * 历史拉取/readSession 对账的 RPC 超时预算（iOS :1098-1102）：繁忙桌面单次调用可能
     * 超 30s（大型 workflow 执行实证），放大到 60s（仍有限，不为绕超时无限挂起 UI）。
     */
    internal val HISTORY_FETCH_TIMEOUT = 60.seconds

    /** 向上翻页单页预算（iOS :1104-1107）：翻页是滚顶触发的轻交互，快速失败交给「再点一次」。 */
    internal val PAGE_FETCH_TIMEOUT = 20.seconds

    /** 会话最近一次加载失败文本（null = 无失败——含「订阅/拉取都成功但行为空」的正常空会话）。 */
    override suspend fun conversationLoadFailure(conversationId: String): String? =
        mutex.withLock { loadFailures[conversationId] }

    /** 快照顶层扁平 state 键集（上游 conversationSnapshotSchema 扁平化；iOS :1298-1303 同集）。
     * v4.0.0 增补 `activitySummaryDismissed` / `completedActivityCount`（活动摘要）与
     * `workspaceMcpAdmission`（MCP 待审核提示条）——本集合是快照拷贝的白名单（见下方
     * hasState 循环），漏登记 = 全量快照静默丢键，表象「重连后活动摘要/提示条消失」
     * 【实证·上游仓 snapshot.ts:575-592】。 */
    internal val snapshotStateKeys = setOf(
        "control", "availability", "inputRouting", "meta", "sharedContextImport",
        "config", "modelTransition", "usage", "queue", "pendingInteractions",
        "pendingCommands", "backgroundWorks", "subagents", "workflowRuns", "runtimeInitialization",
        "activitySummaryDismissed", "activityAvatarDismissed", "completedActivityCount", "workspaceMcpAdmission",
        "goal", "plan", "workspaceHookAdmission", "latestFileChanges",
    )

    /** 从快照/op 信封提取 run 负载（多键宽容；无 run 形态返回 nil）（iOS :3439-3449 直译）。 */
    fun extractWorkflowRun(dict: Map<String, JSONValue>): JSONValue? {
        val candidate = dict["workflowRun"] ?: dict["run"] ?: dict["payload"] ?: dict["delta"]
        if (candidate != null) return candidate
        // 信封自身即 run 对象形态（含 runId/status 等特征键）
        val hasRunShape = dict.containsKey("runId") || dict.containsKey("workflowRunId") ||
            (dict.containsKey("status") && dict.containsKey("nodes"))
        return if (hasRunShape) JSONValue.Obj(dict) else null
    }

    /**
     * 无水位全量 resync（服务端重发全量快照，含 state.workflowRuns）。workspace 信封必须与
     * 订阅一致【实证·上游仓 zcodeAgentConnectionScope.resyncOwned：ownership 按
     * workspaceKey(params) 匹配订阅登记——缺 workspace/带错 workspace 都会
     * fault.subscription.notOwned】。
     */
    suspend fun forceFullResync(conversationId: String, subscriptionId: String) =
        forceFullResyncImpl(conversationId, subscriptionId)

    /** 主动全量 resync（ConversationStore 协议面：amend 停旧换新后拉新 run 用）。 */
    override suspend fun triggerResync(conversationId: String) {
        forceFullResyncForPending(conversationId)
    }

    /**
     * 「显示思考过程」（2026-11-25 与 iOS RemoteConversationStore.swift:179 同步：设置
     * 「显示思考过程」关闭时每轮只保留首条 reasoning——web
     * isConversationReasoningRowVisible.tsx:2052-2056 同构）。默认 true；设置页开关
     * 经 [setShowThinkingProcess] 写入（装配面由 App 层随 store 装配同步初值）。
     */
    @Volatile
    var showThinkingProcess = true

    /**
     * 设置写入（iOS ChatView.swift:141 随设置变更写入 + 触发重载同口径）：置标记后对
     * 全部已装配会话整体重建——差分事件由 [yieldMessageEventsLocked] 的共享前缀/收缩
     * 判定自动表达为 replaced（订阅方幂等替换，开关即时生效，无需重进会话）。
     */
    suspend fun setShowThinkingProcess(enabled: Boolean) =
        setShowThinkingProcessImpl(enabled)

    /**
     * 设置写入的非挂起入口（设置页开关回调直呼——UI 层无协程作用域；重建落在 store
     * 协程，锁内工作不占主线程）。语义同 [setShowThinkingProcess]。
     */
    fun setShowThinkingProcessInPlace(enabled: Boolean) {
        scope.launch { setShowThinkingProcess(enabled) }
    }

    /** 行 → 附件引用列表（G-014 宽容解析：attachments 数组（字符串或 {ref} 对象）、顶层 ref）（iOS :1791-1801）。 */
    fun extractAttachmentRefs(row: Map<String, JSONValue>): List<String> =
        extractAttachmentRefsImpl(row)

    /**
     * 行元数据游标提取（P1-3；C-1 修正：web 语义是 entityId 缺失即不出入口，
     * 无 turnId 回退——turnId 冒充 entityId 被服务端拒）。缺失/空串返回 null。（iOS :1807-1810）
     */
    fun rowEntityId(row: Map<String, JSONValue>): String? {
        val id = row["entityId"]?.stringValue ?: return null
        return id.ifEmpty { null }
    }

    /**
     * 行时间戳宽容解析（timestamp/createdAt/at/ts；毫秒数或 ISO 双形态）。
     * 缺失/不可解析回落到达时刻（历史快照一次性到达时到达时刻≠真实时间，仅作兜底）。
     */
    fun rowTimestamp(row: Map<String, JSONValue>): Long =
        rowTimestampImpl(row)

    /**
     * 行 → 工具结果图片列表（2026-11-27；iOS `extractToolResultImages` 同构）。
     *
     * **权威位置**：`output.display.media[]`，单项 `{mimeType, data(base64), artifactUri?}`，
     * wire 上限 4 条 / data ≤349528 字符【实证·上游仓 toolDisplay.ts:110-120】。
     *
     * 宽容三重（历史/变体兼容，失败一律降级为「没有这张图」而非崩）：
     * ① `display` 可能在 `output` 下，也可能抬到行顶层（`row.display`）—— 两处都试；
     * ② `media` 也可写作 `images`（上游 cuaScreenshotDetails 递归找 `{mimeType,data}` 的
     *    宽松口径【实证·cuaScreenshotDetails.ts:35-46】）；
     * ③ 只看 `image` 前缀的 MIME——video/pdf 有各自附件通道，混进来会渲染成坏图。
     */
    fun extractToolResultImages(row: Map<String, JSONValue>): List<ToolCallImage> =
        extractToolResultImagesImpl(row)

    /**
     * toolCall 行 → 工具卡消息（主会话 rebuildMessages 与子代理转录 actorTranscript
     * 共用同一份行映射，防两处漂移；iOS :1874-1907）。includeRetryCursor=false
     * （子代理只读转录）不带 entityId。
     */
    fun toolCallRowMessage(
        row: Map<String, JSONValue>,
        rowId: Int,
        id: String,
        includeRetryCursor: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): ChatMessage =
        toolCallRowMessageImpl(row, rowId, id, includeRetryCursor, timestampMs)

    /**
     * 轮维度文件变更明细（`conversationFileChangesV4`；2026-11-29 用户「一个文件已更改
     * 不能点开」——变更条此前是纯静态汇总，web 点开走本 RPC 拉每文件明细）。
     *
     * 【实证·上游仓 transport.ts:613-626 params strict + :629-648 回执 strict +
     * SessionPane.tsx:2550-2583 fetchFileChanges】：
     * - 参数 `{workspace 信封, sessionId, target:{rowId, entityId}, baseRevision, baseLogEpoch}`
     *   ——target 必须是 turnHeader 行游标成对提交（core.ts:11-17 row target 校验）；
     *   base* 取会话当前水位（web 同口径 SessionPane.tsx:2584-2587）
     * - 回执 `items[{path, additions, deletions, writeCount, toolNames, patches}]`；
     *   移动端首版取 path/additions/deletions（patches 为 hunk 结构，预览登记后续项）
     */
    suspend fun turnFileChanges(
        sessionId: String,
        targetRowId: Int,
        targetEntityId: String,
    ): List<TurnFileChangeItem> =
        turnFileChangesImpl(sessionId, targetRowId, targetEntityId)

    /** 会话当前投影错误（`control.lastError`；接口 [ConversationStore.sessionError] 实现）。 */
    override suspend fun sessionError(conversationId: String): SessionErrorInfo? = mutex.withLock {
        parseSessionError(snapshotState[conversationId]?.objectValue?.get("control")?.objectValue)
    }

    /** 会话当前 provider 重试态。 */
    override suspend fun apiRetryState(conversationId: String): ApiRetryState? = mutex.withLock {
        parseApiRetry(snapshotState[conversationId]?.objectValue?.get("control")?.objectValue)
    }

    /**
     * `state.control.lastError` → SessionErrorInfo（纯函数，单测锁定；iOS `parseSessionError` 同构）。
     *
     * 用户报障「执行错误在 app 端无显示」：web 把 `control.lastError` 渲染成常驻错误横幅
     * （`ChatErrorBanner`），双端此前**从未读这个键**——快照白名单里被整体保存但零消费点，
     * provider/runtime/tool/network 四类错误在移动端全部静默。
     *
     * 【实证·上游仓 SessionPane.tsx:506-523 `toComposerUiError` 字段直透 +
     * ChatErrorBanner.tsx:191-215】。message 为空即无错误（不画空横幅）。
     */
    fun parseSessionError(control: Map<String, JSONValue>?): cn.zhupi.android.protocol.SessionErrorInfo? =
        parseSessionErrorImpl(control)

    /** `state.control.apiRetry` → ApiRetryState（纯函数）。缺 attempt 视为无重试态。 */
    fun parseApiRetry(control: Map<String, JSONValue>?): cn.zhupi.android.protocol.ApiRetryState? =
        parseApiRetryImpl(control)

    /**
     * turnHeader 行 → 回合工时投影（纯函数，单测锁定；iOS `parseTurnWork` 同构）。
     *
     * 【实证·上游仓 conversationTurnWorkSegments.ts:11-48 + protocol-spec 4.4.2】
     * 规则逐条对齐 web `resolveConversationTurnWorkStatus` / `resolveConversationTurnWorkDurationMs`：
     * - `executionKind == "controlOnly"` → null（compact/modelChange 控制轮不显工时）
     * - 时长：`activeMs` 优先（排除等待的权威工时）→ 否则 `endedAt - startedAt`（≥0）
     *   → 否则 null（运行中由 UI 用 startedAt 对当前时钟求差；**完成态绝不吃当前时钟**）
     * - 状态：`state == running` → Running；`completedInterrupted`/`failed` → Interrupted；
     *   其余 → Completed
     * - 全无工时信息且非运行 → null（不画空状态行）
     */
    fun parseTurnWork(row: Map<String, JSONValue>): cn.zhupi.android.protocol.TurnWorkStatus? =
        parseTurnWorkImpl(row)

    /**
     * turnHeader 行 → 工作流完成卡（纯函数；只认四件齐备【实证·上游仓
     * workflowTurnCompletion.ts:35-49 同缝】：origin=="backgroundResult"、
     * originMeta.backgroundSource=="workflow"、载荷 kind=="terminal" 且 status=="completed"
     * （errored/stopped 不画卡——通知行已说错误））。name 取 originMeta.title（CLI
     * workflowTaskSubject 权威，不本地化）；artifacts 上界 8 由服务端保证，客户端不再裁。
     * （iOS :1518-1547）
     */
    fun parseWorkflowCompletionRow(row: Map<String, JSONValue>): WorkflowCompletionCard? =
        parseWorkflowCompletionRowImpl(row)

    /** 会话 state → [TodoItem]（M9 对齐 iOS 与上游 v4 snapshot.ts:504-507：优先 state.plan.items，兜底 todos/todoGroups.todos）。 */
    fun parseStateTodos(state: JSONValue?): List<TodoItem>? {
        val dict = state?.objectValue ?: return null
        val planItems = dict["plan"]?.objectValue?.get("items")?.arrayValue
        if (planItems != null) {
            val parsedPlan = parseTodoItems(planItems, "plan-item")
            if (parsedPlan != null) return parsedPlan
            if (planItems.isNotEmpty()) return null
        }
        val items = dict["todos"]?.arrayValue
            ?: dict["todoGroups"]?.objectValue?.get("todos")?.arrayValue
            ?: emptyList()
        return parseTodoItems(items, "state-todo")
    }

    /** 行级 todo/plan 兜底解析：行内 todos/items/steps/plan 数组，或行本身即单条 todo（iOS :1923-1941）。 */
    fun parseTodoRow(row: Map<String, JSONValue>, rowId: Int): List<TodoItem>? =
        parseTodoRowImpl(row, rowId)

    /** 步骤状态宽容映射：completed→done；in_progress/running→now；failed/error→failed（Zhupi 扩展）（iOS :1963-1970）。 */
    fun mapTodoStatus(raw: String): TodoState = when (raw.lowercase()) {
        "completed", "done", "success" -> TodoState.done
        "in_progress", "inprogress", "running", "active", "now" -> TodoState.now
        "failed", "error", "cancelled", "aborted" -> TodoState.failed
        else -> TodoState.todo
    }

    /**
     * 该会话当前某类挂起交互的**解析投影**（kinds 例 ["permission"]；null = 无）。
     * RemoteConversationBridge 面（RemoteTaskStore 审批链以 interaction.id 应答）。
     */
    override suspend fun currentPendingInteraction(
        conversationId: String,
        kinds: List<String>,
    ): RemotePendingInteraction? =
        currentPendingInteractionImpl(conversationId, kinds)

    /** pendingInteractions 数组 → 移动端投影（审批卡数据源）（iOS :2898-2901）。 */
    override suspend fun pendingInteractionList(conversationId: String): List<RemotePendingInteraction> {
        val array = mutex.withLock { pendingInteractions[conversationId] }?.arrayValue ?: return emptyList()
        return array.mapNotNull { parseInteraction(it) }
    }

    /**
     * 交互投影解析（宽容：id/interactionId 二选一；命令/路径/影响/title/options 就近取）
     * （iOS :2904-2975 直译，含 2026-10-08 plan_approval schema 归位与 G-017 planText 宽容链）。
     */
    fun parseInteraction(json: JSONValue): RemotePendingInteraction? =
        parseInteractionImpl(json)

    /**
     * 3.17.2 输入预测（ghost hint）真实实现（iOS RemoteConversationStore.inputPrediction
     * :2924-2964 直译）。只读、无状态查询：请求 = 会话 target（A7 寻址）+ revision
     * （当前 state 缓存，参与服务端缓存键）+ draft（≤4000 截断；空省略 = 预测下一条
     * 完整输入）+ requestId（≤128，原样回声供 VM 丢过期）【实证·上游仓
     * docs/web-remote-control/mobile-input-prediction.md 线格式 +
     * zcode-protocol-v4/input-prediction/contract.ts strict schema】。
     * 手机侧超时 25s 略长于 CLI 20s（spec 手机端建议④——让服务端降级结果先到达）。
     * service 层失败统一回 unavailable 不抛错；RPC 错误（断连/超时）按 spec 失败语义
     * 「任何异常 = 无 hint」吞掉返回 null，不提示用户、不重试。
     */
    override suspend fun inputPrediction(conversationId: String, draft: String, requestId: String): InputPredictionResult? =
        inputPredictionImpl(conversationId, draft, requestId)

    /**
     * 输入预测回执解析（contract.ts 回执宽容读面）：decision 必填（缺席/形状不识别
     * → null 无 hint）；candidates {text, confidence} 逐元素宽容；requestId 原样回声
     * ——过期丢弃（requestId 非最新 / 草稿已变）由 VM 承担（spec「手机端建议③」）。
     */
    fun parseInputPrediction(json: JSONValue?, revision: Long): InputPredictionResult? =
        parseInputPredictionImpl(json, revision)

    /**
     * workspaceHookReview 审核项宽容解析（iOS :2982-3008）：列表键链
     * reviewItems|items|hooks|reviewFlowItems（payload 优先、顶层次之）；元素 id 链
     * reviewItemId|id|hookId（reviewItemId 为 web 应答键实证，排首位）。
     * 解析不出任何项 → 空数组（卡片呈「审核项未同步」+ 重发请求入口，不虚构条目）。
     */
    fun parseHookReviewItems(
        payload: Map<String, JSONValue>,
        dict: Map<String, JSONValue>,
    ): List<WorkspaceHookReviewItem> =
        parseHookReviewItemsImpl(payload, dict)

    /** 交互 id 宽容解析（id / interactionId / payload.interactionId）（iOS :3011-3016）。 */
    fun interactionIdOf(json: JSONValue): String? {
        val dict = json.objectValue ?: return null
        return dict["id"]?.stringValue
            ?: dict["interactionId"]?.stringValue
            ?: dict["payload"]?.objectValue?.get("interactionId")?.stringValue
    }

    /** 会话协作模式投影（state.config.mode；null = 桌面尚未投影——订阅快照未到或旧桌面无该键）。 */
    override suspend fun sessionCollaborationMode(conversationId: String): String? =
        mutex.withLock { sessionCollaborationModes[conversationId] }

    /**
     * 会话级模型选择（state.modelSelection：{providerId, modelId, options:{reasoningLevel}}）。
     * providerId 是 getView 失败时同模型/思考档切换的唯一权威 provider 源
     * （provider 必填【实证·上游仓 command.ts:211】）。（iOS :1502-1510）
     */
    override suspend fun sessionModelSelection(conversationId: String): SessionModelSelection? =
        sessionModelSelectionImpl(conversationId)

    /** state.workflowRuns 表直读（G-008 投影源；面板读面挂后续轮）。 */
    suspend fun workflowRunsTable(conversationId: String): WorkflowRunTable? =
        mutex.withLock { workflowRunTables[conversationId] }

    /** workflowRun 单数键缓存直读（旧实现兼容投影）。 */
    suspend fun workflowRunState(conversationId: String): JSONValue? =
        mutex.withLock { workflowRunStates[conversationId] }

    /**
     * `state.subagents` → 会话级子代理投影（v4.0.0 `subagentProjectionStateSchema`）。
     * 携带 running（运行态）、ended（本批结束摘要）、endedTotal（历史目录总数）——
     * 活动摘要行据此算「已完成 N 项」。旧桌面（< v4.0.0）不发该键：返回 null（调用方
     * 按「无该投影」处理，不伪造 ended/总数）。
     */
    override suspend fun subagentProjection(conversationId: String): SubagentProjectionState? =
        subagentProjectionImpl(conversationId)

    /** G24：`state.workspaceMcpAdmission` → 工作区 MCP 待审核快照（pendingCount>0 = 指示条在场） */
    override suspend fun workspaceMcpAdmission(conversationId: String): WorkspaceMcpAdmissionState? =
        workspaceMcpAdmissionImpl(conversationId)

    /** G27：后台 bash 输出快照（{sessionId, workId} 无 offset 全量有界；null = 失败） */
    override suspend fun backgroundBashOutput(
        conversationId: String,
        workId: String,
    ): BackgroundBashOutputInfo? =
        backgroundBashOutputImpl(conversationId, workId)

    /** G25：这次 run 对应的已保存工作流（null = 未保存/未连接/查询失败——失败不挡保存） */
    override suspend fun savedWorkflowForRun(
        conversationId: String,
        runId: String,
    ): WorkflowRunSavedRef? =
        savedWorkflowForRunImpl(conversationId, runId)

    /** P-10：拉取已保存工作流清单（zcode-agent.listSavedWorkflows 只读）。 */
    override suspend fun savedWorkflows(conversationId: String?): List<SavedWorkflowSummary> =
        savedWorkflowsImpl(conversationId)

    /** G25：从 run 保存工作流（targetExists 返回后由 UI 确认覆盖再重发 overwrite=true） */
    override suspend fun saveWorkflowRun(
        conversationId: String,
        runId: String,
        name: String,
        description: String,
        scope: String,
        overwrite: Boolean,
    ): WorkflowRunSaveOutcome =
        saveWorkflowRunImpl(conversationId, runId, name, description, scope, overwrite)

    internal val SETTING_CHANNEL_CANDIDATES = listOf("setting", "settingService")

    internal val SETTING_WRAPPER_KEYS = listOf("settings", "values", "data", "config", "items", "entries")

    override suspend fun autoArchiveSettings(): AutoArchiveSettings? =
        autoArchiveSettingsImpl()

    /** G43：批量删除已归档任务（web archivedTaskDeletion.ts:58-100 同构——同一 workspace
     * 一次 RPC；归档行 directory 分块，identity 查 allWorkspaces；一项失败不回滚其它） */
    override suspend fun deleteArchivedTasks(taskIds: List<String>): ArchivedTaskDeletionResult? =
        deleteArchivedTasksImpl(taskIds)

    override suspend fun workspaceConfig(): WorkspaceConfigInfo? {
        val info = _workspaceConfigState.value
        return if (info.options.isEmpty() && info.slashCommands.isEmpty()) null else info
    }

    /** workspace-config 帧处理（快照整体替换；delta 唯一 op=config.updated 整体替换） */
    fun handleWorkspaceConfigFrame(frame: V4TopicFrame) =
        handleWorkspaceConfigFrameImpl(frame)

    /**
     * `$` 技能候选：skills 频道 list {workspacePath}（手机 allowlist 实证
     * windowHostAttachmentRpcPolicy.ts:61；上游 ISkillsService.list【skills.ts:16-22】）。
     * 回执 SkillsListResult {skills, capability, diagnostics}（skills-types.ts:55-59）。
     */
    override suspend fun skills(): List<SkillInfo> =
        skillsImpl()

    /**
     * `@` 插件候选：zcode-agent 频道 getPluginReferenceCatalog（web composer 唯一插件
     * 引用源【zcodeAgentService.ts:5384-5391】；session-owned 冻结 catalog 属桌面进程内
     * 语义，移动端按 workspace 当前 catalog 读——草稿/会话候选一致，登记差异）。
     */
    override suspend fun pluginCatalog(): List<PluginCatalogEntry> =
        pluginCatalogImpl()

    /**
     * 会话全文检索（`#` 会话提及候选 + CommandCenter 会话 scope 数据源）：listTaskList
     * timeline + search（键名 = search【协议文档 §11.1#7：searchQuery 被服务端忽略】；
     * RemoteTaskStore.searchTasks :389-414 同构）。命中映射 Conversation 轻量行
     * （id/title/directory/updatedAt；列表渲染其余字段由 sessions-index 权威源兜底）。
     */
    override suspend fun searchSessions(query: String): List<Conversation> =
        searchSessionsImpl(query)

    /** G41：桌面行为设置读（setting.get 全键；宽容包裹键——settings/values/data/config 兜底） */
    override suspend fun behaviorSettings(): Map<String, JSONValue>? =
        behaviorSettingsImpl()

    /** G41：桌面行为设置写（setting.update 单键补丁直接写不确认；写永不重试防双写） */
    override suspend fun setBehaviorSetting(key: String, value: JSONValue): String? =
        setBehaviorSettingImpl(key, value)

    override suspend fun setAutoArchiveSetting(enabled: Boolean?, olderThanDays: Int?): String? =
        setAutoArchiveSettingImpl(enabled, olderThanDays)

    /** `state.backgroundWorks` → 后台工作清单（含 v4.0.0 `resultSummary`）。 */
    override suspend fun backgroundWorks(conversationId: String): List<BackgroundWorkSummary> =
        backgroundWorksImpl(conversationId)

    /**
     * 会话子代理历史目录（`session/subagents` 只读查询）。
     *
     * 【实证·上游仓】wire 名 `session/subagents`（zcode-protocol/index.ts:4436；
     * **不是** v4/ 前缀）；参数 `{sessionId, endedCursor?, endedLimit?=20 (≤100)}`
     * （:2088-2095）；回执 `{revision, childSessionIds[], running[], ended:{total, items[], nextCursor?}}`
     * （:2013-2027），ended 词表 `success|failed|cancelled|lost`（:2008-2010）。
     * 服务端实现走 `getReadOnlyClient(params)` + `zcodeSessionSubagentsResultSchema`
     * （zcodeAgentService.ts:4982-4994）——与会话域同源寻址。
     *
     * 供活动摘要的「子代理目录」入口使用（web `useSessionSubagents` 同源）。
     * 失败返回 null（UI 不显示目录入口，不伪造空目录）。
     */
    /** 最近一次目录查询失败原文（供 UI 如实上屏；成功即清）。 */
    @Volatile
    var lastSubagentDirectoryError: String = ""

    /**
     * `session/subagents` 是否被当前桌面暴露（**能力探测缓存**）。
     *
     * 【否定性结论·2026-11-24 真机取证】桌面 4.0.0 的远程桥**不暴露**该方法：
     * 调用返 `Method not found: session/subagents`。web 侧的子代理目录页能工作是因为
     * 它跑在桌面进程内（`services.zcodeAgentService.listSessionSubagents`），
     * 不经移动端用的这条 channel。→ 移动端**不得**显示目录入口（否则是坏 affordance）。
     * 值语义：null = 未探测；true = 可用（未来桌面暴露后自动恢复）；false = 不可用。
     */
    @Volatile
    var subagentDirectorySupported: Boolean? = null

        private set

    override suspend fun subagentDirectory(
        conversationId: String,
        cursor: String?,
        limit: Int,
    ): SessionSubagentDirectory? {
        // 【实证·上游仓 zcodeAgent.ts:299-304, 729-731 + zcodeAgentService.ts:5011-5021】
        // zcode-agent 频道的服务方法名是 `listSessionSubagents`（非内部 CLI JSON-RPC 名 `session/subagents`），
        // 参数继承 ZCodeAgentSessionTarget（需携 workspacePath / workspaceIdentity? + sessionId）。
        val fields = LinkedHashMap<String, JSONValue>()
        applySessionTarget(fields, conversationId)
        fields["sessionId"] = JSONValue.Str(conversationId)
        cursor?.takeIf { it.isNotEmpty() }?.let { fields["endedCursor"] = JSONValue.Str(it) }
        fields["endedLimit"] = JSONValue.Int(limit.coerceIn(1, 100))
        val ack = try {
            transport.call("zcode-agent", "listSessionSubagents", RPCValue.json(JSONValue.Obj(fields)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            lastSubagentDirectoryError = message
            // 「方法不存在」= 旧桌面不暴露该能力 → 记死，入口隐藏
            if (message.contains("Method not found", ignoreCase = true)) {
                subagentDirectorySupported = false
            }
            return null
        }
        val dict = ack.jsonValue?.objectValue
        if (dict == null) {
            lastSubagentDirectoryError = "回执为空：" + (ack.jsonValue?.toString()?.take(200) ?: "null")
            return null
        }
        val body = dict["result"]?.objectValue ?: dict
        lastSubagentDirectoryError = ""
        subagentDirectorySupported = true
        val ended = body["ended"]?.objectValue
        val items = ended?.get("items")?.arrayValue.orEmpty().mapNotNull { item ->
            val d = item.objectValue ?: return@mapNotNull null
            val childId = d["childSessionId"]?.stringValue ?: return@mapNotNull null
            SubagentDirectoryItem(
                childSessionId = childId,
                agentId = d["agentId"]?.stringValue,
                toolCallId = d["toolCallId"]?.stringValue,
                subagentType = d["subagentType"]?.stringValue ?: "",
                title = d["title"]?.stringValue ?: "",
                summary = d["summary"]?.stringValue,
                status = d["status"]?.stringValue ?: "",
                startedAt = d["startedAt"]?.longValue(),
                endedAt = d["endedAt"]?.longValue(),
            )
        }
        return SessionSubagentDirectory(
            revision = body["revision"]?.longValue()?.toInt() ?: 0,
            childSessionIds = body["childSessionIds"]?.arrayValue.orEmpty()
                .mapNotNull { it.stringValue },
            total = ended?.get("total")?.longValue()?.toInt() ?: items.size,
            items = items,
            nextCursor = ended?.get("nextCursor")?.stringValue,
        )
    }

    /** `state.activitySummaryDismissed` → 活动摘要忽略集（v4.0.0 新增四键之一）。 */
    override suspend fun activitySummaryDismissed(conversationId: String): ActivitySummaryDismissed? =
        parseActivityDismissed(mutex.withLock {
            snapshotState[conversationId]?.objectValue?.get("activitySummaryDismissed")
        })

    /** `state.activityAvatarDismissed` → 活动计数与头像组边界（v4.2.0 新增）。 */
    override suspend fun activityAvatarDismissed(conversationId: String): ActivitySummaryDismissed? =
        parseActivityDismissed(mutex.withLock {
            snapshotState[conversationId]?.objectValue?.get("activityAvatarDismissed")
        })

    /**
     * `state.completedActivityCount` → 完整历史里成功的独立 child 与 Workflow 数
     * （不含 Bash）。null = 字段缺席（旧桌面）或完整历史读取失败——两种都不显示计数。
     */
    override suspend fun completedActivityCount(conversationId: String): Int? =
        mutex.withLock {
            snapshotState[conversationId]?.objectValue?.get("completedActivityCount")?.longValue()?.toInt()
        }

    /** `state.latestFileChanges` → 最近一轮文件变更摘要（v4.2.0；null = 无变更/旧桌面）。 */
    override suspend fun latestFileChanges(conversationId: String): TurnFileChanges? =
        mutex.withLock {
            val row = snapshotState[conversationId]?.objectValue?.get("latestFileChanges")?.objectValue
                ?: return@withLock null
            parseTurnFileChanges(row, rowId = row["rowId"]?.longValue()?.toInt())
        }

    /**
     * `state.goal` → 目标卡投影（iOS :3890-3906 直译 + v4.0.0 schema 校正）。
     *
     * 权威形状 = `goalStateSchema`【实证·上游仓 snapshot.ts:471-502】：
     * `{objective, status(active|paused|verifying|verified|notSatisfied|failed),
     *   summaryTitle, timeUsedSeconds, activeRunStartedAtMs, iteration,
     *   summaryHidden?, verifications[], iterations[]}`。
     * 旧桌面宽容键族（text/description/content/prompt/goal）保留——v4 前的移动端已按此读。
     */
    override suspend fun goalSummary(conversationId: String): RemoteGoalSummary? =
        goalSummaryImpl(conversationId)

    /**
     * `state.plan` → 计划卡投影（iOS :3908-3941 直译 + v4.0.0 schema 校正）。
     *
     * 权威形状 = `planStateSchema`【实证·上游仓 snapshot.ts:504-507】：
     * `{items:[{id, content, status: pending|inProgress|completed}], updatedAt}`。
     * 正文直取键（content/text/markdown/body）为旧桌面宽容形态；items 数组按 v4 三态
     * 逐行拼（✓ 完成 / ▸ 进行中 / · 待办）。
     */
    override suspend fun planPanel(conversationId: String): PlanPanelSummary? =
        planPanelImpl(conversationId)

    /**
     * `state.subagents.running` → 子代理清单（side 面板数据源；iOS :3962-3979 直译）。
     * v4.0.0 权威形状见 [subagentProjection]（`{running:[...], ended, endedTotal}`）；
     * 本方法只取运行态，裸数组/`all` 键为旧桌面宽容形态。
     */
    override suspend fun sessionContextUsage(conversationId: String): ContextUsageInfo? =
        sessionContextUsageImpl(conversationId)

    override suspend fun forkConversation(conversationId: String): String? =
        forkConversationImpl(conversationId)

    override suspend fun forkConversation(
        conversationId: String,
        explicitRowId: Int?,
        explicitEntityId: String?,
    ): String? = forkConversationImpl(conversationId, explicitRowId, explicitEntityId)

    override suspend fun moveConversationToGroup(conversationId: String, groupName: String): String? {
        val title = groupName.trim()
        if (title.isEmpty() || title.length > 200) {
            return "分组名称需为 1–200 个字符"
        }
        val (wsPath, wsIdentity) = workspaceTarget(conversationId, null)
        val envFields = LinkedHashMap<String, JSONValue>()
        if (wsPath.isNotEmpty()) envFields["workspacePath"] = JSONValue.Str(wsPath)
        if (!wsIdentity.isNullOrEmpty()) envFields["workspaceIdentity"] = JSONValue.Str(wsIdentity)
        val structureJson = try {
            transport.call("task-groups", "read", RPCValue.json(JSONValue.Obj(envFields))).jsonValue
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return "获取桌面分组结构失败（${e.message ?: e.javaClass.simpleName}）"
        } ?: return "桌面分组结构不可读，未移动（$groupName）"
        val groupsArray = structureJson["groups"]?.arrayValue ?: emptyList()
        val membersArray = structureJson["members"]?.arrayValue ?: emptyList()
        var targetGroupId: String? = null
        for (g in groupsArray) {
            val obj = g.objectValue ?: continue
            val gTitle = obj["title"]?.stringValue ?: obj["name"]?.stringValue
            if (gTitle == title) {
                targetGroupId = obj["id"]?.stringValue
                break
            }
        }
        if (targetGroupId.isNullOrEmpty()) {
            // 【实证·上游仓 task-groups/index.ts:49-56】save 为 .strict()，仅接受 {id?, title?, color?}，
            // 不得混入 workspacePath/workspaceIdentity。
            val saveFields = LinkedHashMap<String, JSONValue>()
            saveFields["title"] = JSONValue.Str(title)
            val saved = try {
                transport.call("task-groups", "save", RPCValue.json(JSONValue.Obj(saveFields))).jsonValue
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return "创建分组失败（${e.message ?: e.javaClass.simpleName}）"
            }
            targetGroupId = saved?.get("id")?.stringValue
                ?: saved?.get("result")?.objectValue?.get("id")?.stringValue
            if (targetGroupId.isNullOrEmpty()) return "创建分组回执缺 id"
        }
        var sourceGroupId: String? = null
        for (m in membersArray) {
            val obj = m.objectValue ?: continue
            if (obj["taskId"]?.stringValue == conversationId) {
                sourceGroupId = obj["groupId"]?.stringValue
                break
            }
        }
        val taskEntry = LinkedHashMap<String, JSONValue>()
        taskEntry["hostId"] = JSONValue.Str(taskGroupHostId(wsIdentity))
        taskEntry["workspacePath"] = JSONValue.Str(wsPath)
        taskEntry["taskId"] = JSONValue.Str(conversationId)
        if (!wsIdentity.isNullOrEmpty()) taskEntry["workspaceIdentity"] = JSONValue.Str(wsIdentity)
        val moveFields = LinkedHashMap<String, JSONValue>()
        moveFields["node"] = JSONValue.Obj(
            mapOf(
                "type" to JSONValue.Str("task"),
                "task" to JSONValue.Obj(taskEntry),
            ),
        )
        moveFields["sourceGroupId"] = if (sourceGroupId != null) JSONValue.Str(sourceGroupId) else JSONValue.Null
        moveFields["groupId"] = JSONValue.Str(targetGroupId)
        return try {
            transport.call("task-groups", "move", RPCValue.json(JSONValue.Obj(moveFields)))
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "移入分组失败（${e.message ?: e.javaClass.simpleName}）"
        }
    }

    internal fun taskGroupHostId(rawIdentity: String?): String {
        // 【实证·上游仓 remote-workspace-identity.ts:166】远程 identity 形如 "remote:ssh:host:port:user:/path"；
        // 先剥离 "remote:" 前缀再按 scheme 解析（与 iOS RemoteConversationStore+Actions.swift:922-949 同构）。
        if (rawIdentity.isNullOrEmpty() || !rawIdentity.startsWith("remote:")) return "local"
        val identity = rawIdentity.removePrefix("remote:")
        val colonIdx = identity.indexOf(':')
        if (colonIdx <= 0) return "local"
        val scheme = identity.substring(0, colonIdx)
        val segments = when (scheme) {
            "ssh" -> 3
            "wsl", "docker", "server" -> 1
            else -> return "local"
        }
        var cursor = colonIdx + 1
        for (i in 0 until segments) {
            val sep = if (scheme == "ssh" && i == segments - 1) ":/" else ":"
            val found = identity.indexOf(sep, startIndex = cursor)
            if (found <= cursor) return "local"
            cursor = found + 1
        }
        if (identity.startsWith("wsl:") && cursor < identity.length && identity[cursor] != '/') {
            val userEnd = identity.indexOf(':', startIndex = cursor)
            if (userEnd <= cursor) return "local"
            cursor = userEnd + 1
        }
        if (cursor >= identity.length || identity[cursor] != '/') return "local"
        val auth = identity.substring(0, cursor).removeSuffix(":")
        return "remote:$auth"
    }

    override suspend fun subagentSessions(conversationId: String): List<SubagentSessionSummary> =
        subagentSessionsImpl(conversationId)

    override suspend fun workflowRuns(conversationId: String): List<WorkflowRunSummary> =
        workflowRunsImpl(conversationId)

    /**
     * 会话主 workflow run（单 run 面板数据源；iOS workflowRun(in:) :3208-3280 直译）：
     * ① 多源列表命中 → 首个（活优先）即主 run；
     * ② 单数键旧兼容；
     * ②.5 触发表缺失全量 resync（一次性；快照 state.workflowRuns 间歇缺席自愈）+
     *     2.5s 后 nudge 一次面板事件让 observe 重查——置于 ③ 之前：RPC 抛错/空表/
     *     解析失败等一切后续路径都能被兜住；
     * ③ conversationWorkflowRunsV4 只读 RPC 兜底（一次，失败不重复）；回执宽容：
     *    顶层 {runs:[…]} / {result:{runs|workflowRun}} / 单 run 对象；G-019 历史 run
     *    （无实时 nodes/actors）→ 走 RunEvents 分页重建（通路 C）。
     */
    override suspend fun workflowRun(conversationId: String): WorkflowRunSummary? =
        workflowRunImpl(conversationId)

    /**
     * 工作流产物内容分块读（conversationWorkflowRunArtifactReadV4【实证·上游仓
     * workflow-artifacts.ts:221-268 + zcodeAgentService.ts:5369-5389】：≤512KiB 一块、
     * 授权在 CLI 侧 journal 行、sessionId 必须是 run 的 parentSessionId——寻址沿用
     * applySessionTarget 会话归属 workspace 同族）。拼装至 nextOffset==null，总量随
     * 上游 ARTIFACT_CAPS.maxFileBytes=20MB 钳制（40 × 512KiB）；任一块失败回 null
     * （UI 层如实上屏）。（iOS workflowArtifactContent :1550-1592 直译）
     */
    override suspend fun workflowArtifactContent(
        sessionId: String,
        runId: String,
        artifactId: String,
        version: Int,
    ): ArtifactContent? =
        workflowArtifactContentImpl(sessionId, runId, artifactId, version)

    /**
     * tasks-index membership（pin/archive 组织态权威源）逐 scope **并发**拉取
     * 【实证·上游仓 taskListMembershipSets.ts：`e.scopes.map(...)` 并发 + 单区失败跳过】；
     * 完成后写 sessionsIndex.pinnedTaskIds/archivedTaskIds 供三级合成 join（A15：
     * sessions-index 行不含 pinned/archived 字段——schema 冻结，组织态只此一源）。
     * scope 清单与归档拉取同源（连接层采集 ∪ bootstrap 派生 ∪ 当前工作区保底）。
     * （iOS refreshTaskMembership :322-360 直译）
     */
    suspend fun refreshTaskMembership() =
        refreshTaskMembershipImpl()

    /**
     * host-scope 单查（workspaceScopes:"host" 直传字符串；无 limit=全量，
     * web useProjectTree.ts:364 limit:0 同款——normalizeLimit(0)=null=无 LIMIT）。
     * @return 三态（2026-11-26 置顶链修正）：**EMPTY=桌面接受 host 语义但无该 kind 行，
     * 属成功**（此前「主清单空」被当成链路不可用 → pinned/archived 专查整轮跳过、
     * 置顶/归档 id 集停在旧值——现代桌面时间线清空时置顶区会整体失明；旧桌面 ≤3.16
     * 对 host 语义是**抛错**（normalizeWorkspaceKeys 对 string .map）→ FAILED，两态可辨）。
     */
    internal enum class HostFetch { ROWS, EMPTY, FAILED }

    override suspend fun conversations(): List<Conversation> =
        conversationsImpl()

    /**
     * 幂等建立逐工作区（非连接区）sessions-index 订阅：
     * ① scope 枚举三源：[projectScopes]（allWorkspaces ∪ bootstrapWorkspaces ∪ current）
     *    **∪ 会话表已回填行的归属工作区**——host-scope 回填行自带 workspacePath，桌面
     *    tabs 之外正在跑会话的项目不在 workspace-list（web 侧栏 scope 含 directory
     *    roots，移动端 workspace-list 只有 tabs——行归属是该项目的移动端唯一线索，
     *    web useProjectTree scopes 三源合流的等效承载）；identity 反查 all/bootstrap，
     *    查不到按 path 键订阅（path 型工作区 emitter 键 = path）；
     * ② 跳过 topicKey 与连接区相同的 scope（连接区建行面由 RemoteSessionsIndexStore
     *    自有订阅承载——快照/增量整行替换；跨区只做字段级刷新）；
     * ③ 帧 handler 先于 subscribe 注册（§5-3：setFrameHandler → ensureForeign…Stream
     *    内部 listen 先写出 → subscribeSessionsIndexV4）；
     * ④ 订阅失败/回执缺 subscriptionId：撤 handler 落空，diag 记账，不设
     *    listLoadFailure（增强通道失败不劫持列表失败态；跨区行退回 task-index 回填）；
     * ⑤ runtimePolicy=existing-only（被动订阅禁为其它项目拉起 Agent，连接区同口径）。
     * internal = 单测直调面（iOS mergeMembershipIndexRows 先例）。
     */
    suspend fun ensureForeignSessionsIndexSubscriptions() =
        ensureForeignSessionsIndexSubscriptionsImpl()

    /**
     * 归档区读面（019）：先刷新 membership 权威组织态（listArchivedTasks 逐 scope 并发），
     * 再从合并表取归档行。此前接口只有默认空实现 → 归档页恒空（2026-11-09 实测发现）。
     */
    override suspend fun archivedConversations(): List<Conversation> {
        val index = sessionsIndex ?: return emptyList()
        runCatching { refreshTaskMembership() }
        return index.archivedConversations()
    }

    override fun observeConversations(): Flow<ConversationEvent> = events.asSharedFlow()

    override suspend fun cachedMessages(conversationId: String): List<ChatMessage> =
        mutex.withLock { messages[conversationId] ?: emptyList() }

    /** P0 缓存先行：纯内存会话摘要（无 RPC——首屏标题等元数据即时投影）。 */
    override suspend fun cachedConversation(conversationId: String): Conversation? =
        sessionsIndex?.currentConversations()?.firstOrNull { it.id == conversationId }

    /**
     * sendConversationCommandV4 信封构造：**全仓唯一合法构造点**——委托
     * ConversationCommandFactory（官方 commandFactory.ts:51-70 镜像，M1 组件）：
     * 构造即校验（payload strip 规范化 + 可信字段黑名单 + CAS 词表门 + 信封 schema
     * 复核）。workspace 信封按目标会话归属寻址（v1.16 实证：恒带连接 workspace 时
     * 跨工作区写全被桌面拒）；identity 缺席不携键（web scope 转换器同构）。
     * 本地拒发（client.casRevisionUnavailable / client.schemaViolation）返回合成拒收
     * 回执走调用方既有失败呈现（写面禁假成功 §5-12），不空耗注定被拒的写。
     * 「平铺形态兜底」不存在（A12：兜底用新 commandId 重发违反幂等纪律）。
     */
    suspend fun sendCommand(
        type: String,
        sessionId: String?,
        payload: JSONValue,
        casRevision: Boolean = false,
        workspacePathOverride: String? = null,
        commandId: String? = null,
        timeout: kotlin.time.Duration = 30.seconds,
    ): JSONValue? =
        sendCommandImpl(type, sessionId, payload, casRevision, workspacePathOverride, commandId, timeout)

    /**
     * 发送消息：sendText 信封真实下发（桌面端 agent 开跑）+ 本地乐观回显。
     * 服务端 userInput 行抵达（sourceCommandId 精确匹配）后经 rebuildMessages 去重；
     * 下发失败撤销回显 + sendRejectionText 在案，如实反馈未送达。（iOS send :2121-2125）
     */
    override suspend fun send(text: String, conversationId: String): Boolean =
        sendWithAttachments(
            text = text,
            attachments = emptyList(),
            requestedDelivery = null,
            modelSelection = null,
            conversationId = conversationId,
        )

    /** sendText 回执判定（iOS :2143-2151 直译）：nil = 送达；非 nil = 拒因文案。 */
    fun sendTextRejectionText(ack: JSONValue?): String? {
        if (ack?.objectValue == null) {
            // §11.2：回执缺席 = 连接断开**或超时**——超时时桌面可能已受理（移动端无
            // pendingCommandRegistry 对账机制，如实提示歧义，防止假阴性下重发双开 turn）
            return "消息未送达 · 连接中断或超时（超时时桌面可能仍在处理，重发前建议先确认会话列表，避免重复发送）"
        }
        return CommandAck(ack).failureText
    }

    /**
     * 携附件发送（P1-1）：attachments 非空时 sendText payload 附加 `attachments` 对象
     * 数组，元素键 `{ref, fileName, mime, bytes}`（B-1 web wire 同形）。requestedDelivery
     * 非空随 payload 下发（web delivery 枚举 startNow|queue|guide【实证】），null/空串
     * 不携键。modelSelection（P0 修复 2026-10-07）：draft 路径的会话前选择随首条
     * sendText 下发【实证·上游仓 command.ts sendText schema】。（iOS :2165-2174）
     */
    override suspend fun sendWithAttachments(
        text: String,
        attachments: List<OutgoingAttachment>,
        requestedDelivery: String?,
        modelSelection: NewSessionModelSelection?,
        conversationId: String,
    ): Boolean =
        sendWithAttachmentsImpl(text, attachments, requestedDelivery, modelSelection, conversationId)

    /**
     * held 态确认重发（§11.2）：disposition ∈ clearQueueAndSend|keepQueueAndSend +
     * expectedHeldQueueItemIds（CLI 执行 clear/keep 前校验集合一致——
     * command.ts:78-95；stale 拒绝 guard.heldQueueConfirmationStale 同链再确认）。
     * （iOS :2180-2191）
     */
    override suspend fun sendHeldConfirmed(
        text: String,
        attachments: List<OutgoingAttachment>,
        disposition: String,
        expectedHeldQueueItemIds: List<String>,
        requestedDelivery: String?,
        modelSelection: NewSessionModelSelection?,
        conversationId: String,
    ): Boolean =
        sendHeldConfirmedImpl(text, attachments, disposition, expectedHeldQueueItemIds, requestedDelivery, modelSelection, conversationId)

    /** 最近一次发送是否卡在 held 确认（确认弹层数据源；成功重发/新发送即清）（iOS :2194-2196）。 */
    override suspend fun heldQueueConfirmationPending(conversationId: String): Boolean =
        mutex.withLock { heldQueuePending[conversationId] == true }

    /** 当前挂起队列条目 id 集（快照 state.queue.items[].queueItemId 宽容链）（iOS :2199-2206）。 */
    override suspend fun queueHeldItemIds(conversationId: String): List<String> =
        queueHeldItemIdsImpl(conversationId)

    /** 最近一次 sendText 的桌面拒因（null = 无在案拒因；写失败时写入、成功时清除）。 */
    override suspend fun sendRejectionText(conversationId: String): String? =
        mutex.withLock { sendRejections[conversationId] }

    /** 最近一次 createConversation 失败原文（空串 = 无）。 */
    override suspend fun lastCreateFailureText(): String = lastCreateFailure

    /** 最近一次 sendCommand 传输层失败原文（把「未送达」换成真实拒因；§5-12）。 */
    suspend fun lastCommandErrorText(): String = lastCommandError

    /** 任务元数据写（标记未读）最近一次失败原文（空串 = 无；§5-12 写面禁静默）。 */
    override suspend fun lastTaskWriteFailureText(): String = lastTaskWriteFailure

    /**
     * 停止当前 turn（任务页「停止」入口；RemoteTaskStore 委托至此，统一信封纪律）。
     * expectedForegroundExecutionId 竞态保护（2026-10-08 §11.3，
     * command.ts:144-147【实证·上游仓】）：来自 state.control.activeWorks——CLI 用它
     * 拒绝「会误杀后续无关执行的迟到 Stop」。best-effort：投影缺席则不带。
     */
    override suspend fun stopTurn(sessionId: String): JSONValue? =
        stopTurnImpl(sessionId)

    /**
     * 提问应答：解析最新 userInput/elicitation 类挂起交互 → resolveInteraction
     * （interactionId + answer 对象）。A-3 修正：answer 恒为对象——提问族 `{freeText}`
     * （web 实证 bundle：answer schema，裸字符串被 zod expected object 拒）；
     * 无挂起交互则静默（无对象可应答）。（iOS :2424-2433）
     */
    override suspend fun answerQuestion(reply: String, conversationId: String, questionId: String) =
        answerQuestionImpl(reply, conversationId, questionId)

    /**
     * 交互应答信封下发：resolveInteraction（interactionId + answer）。
     * A-3 修正：answer 恒为对象按交互族分形（权限 {optionId} / 计划 {action,…} /
     * 提问 {freeText}|{optionId}）由调用方构造；payload 恒 {interactionId, answer}
     * 两键（无顶层平铺——approved/scope/text 是 wire 不存在的键）。（iOS :3026-3033）
     */
    override suspend fun resolveInteractionRaw(
        conversationId: String,
        interactionId: String,
        answer: JSONValue,
    ): JSONValue? =
        resolveInteractionRawImpl(conversationId, interactionId, answer)

    /**
     * 挂起交互「稍后处理」（审批卡第三动作；D13a 2026-11-25 与 iOS 对齐）。payload
     * {interactionId}【宽容：键名照 resolveInteraction 实证先例，命令本体/回执/桌面
     * 重提醒行为未取证——iOS RemoteConversationStore.swift:4779 同形】。非 CAS
     * （不在 commandsRequiringBaseRevision 词表）普通信封直发；调用方按 CommandAck
     * 三态呈现（写面禁假成功 §5-12）。
     */
    override suspend fun snoozeInteractionAutoResolution(
        conversationId: String,
        interactionId: String,
    ): JSONValue? =
        snoozeInteractionAutoResolutionImpl(conversationId, interactionId)

    /**
     * 新建会话（去重入口）：同 (标题, 目录, 执行端, 模型选择) 的并发创建合并为一次
     * createSession 下发、共享同一结果（A12 防双写——超时等待窗内重复点按曾产生
     * 多份桌面会话）。真实流程在 [performCreateConversation]；请求完成后即出去重窗
     * （完成后再次提交 = 用户有意的重试，不拦）。
     */
    override suspend fun createConversation(
        title: String,
        directory: String,
        executor: ExecutorKind,
        modelSelection: NewSessionModelSelection?,
    ): Conversation =
        createConversationImpl(title, directory, executor, modelSelection)

    /**
     * 标记未读（P1-5）：本地置位 + setTaskUnread unread:true。写失败**回滚本地置位**
     * + 拒因上屏（写面禁静默 §5-12；回滚=可见失败，下次快照真置位会再同步）。
     * 寻址：zcode-task 行级写按行归属 workspace（workspaceTarget；iOS taskWriteTarget
     * 的 archivedTaskWorkspaces/bootstrapWorkspaces 反查段挂归档批次——非归档行同语义）。
     */
    override suspend fun markUnread(conversationId: String) =
        markUnreadImpl(conversationId)

    /**
     * 删除任务（桌面失败任务「清理」同口径；iOS :3250-3268 直译——此前协议只有
     * 默认空实现恒 false，「清理」在连接态是假失败）。wire = zcode-task deleteTask
     * {taskId, workspacePath, workspaceIdentity?}（行归属统一寻址同 setTaskUnread）。
     */
    override suspend fun deleteTask(conversationId: String): Boolean =
        deleteTaskImpl(conversationId)

    /**
     * 已读清零：本地清零 + setTaskUnread（compare-and-clear 防并发覆盖；失败不回滚
     * ——未读态会在下一次快照/增量恢复，本地清零无破坏性）。（iOS :2768-2782）
     * 【偏差】iOS 同时清零 summary 的 pending 计数（badge 数据源）——计数在
     * RemoteSessionsIndexStore 合并表内由帧面投影，本批不动表（挂列表批次）。
     */
    override suspend fun markRead(conversationId: String) =
        markReadImpl(conversationId)

    /**
     * 排队队列只读投影（state.queue：{items:[{queueItemId, text, delivery{admitted}}],
     * autoDrain}；nil = 无排队）（iOS :3851-3869 直译；条目 id/text 宽容键组同序）。
     */
    override suspend fun queueInfo(conversationId: String): ConversationQueueInfo? =
        queueInfoImpl(conversationId)

    /** 队列条目立即发送（CAS 类，携 state revision）（iOS :3927-3932 直译）。 */
    override suspend fun sendQueuedNow(conversationId: String, queueItemId: String): JSONValue? =
        sendCASWithRetry(
            "sendQueuedNow",
            sessionId = conversationId,
            payload = JSONValue.Obj(mapOf("queueItemId" to JSONValue.Str(queueItemId))),
        )

    /** 队列条目文本编辑（CAS 类——桌面四件队列命令全部携 revision，缺一被拒）（iOS :3936-3941）。 */
    override suspend fun editQueueItem(
        conversationId: String,
        queueItemId: String,
        newText: String,
    ): JSONValue? =
        editQueueItemImpl(conversationId, queueItemId, newText)

    override suspend fun editQueueItem(
        conversationId: String,
        queueItemId: String,
        newText: String,
        editorId: String?,
    ): JSONValue? =
        editQueueItemImpl(conversationId, queueItemId, newText, editorId)

    override suspend fun lockQueueItemEdit(
        conversationId: String,
        queueItemId: String,
        editorId: String,
    ): JSONValue? = lockQueueItemEditImpl(conversationId, queueItemId, editorId)

    override suspend fun releaseQueueItemEdit(
        conversationId: String,
        queueItemId: String,
    ): JSONValue? = releaseQueueItemEditImpl(conversationId, queueItemId)

    override suspend fun createSelectionSideSession(
        conversationId: String,
        firstInputText: String,
    ): String? = createSelectionSideSessionImpl(conversationId, firstInputText)

    override suspend fun compact(conversationId: String): JSONValue? =
        compactImpl(conversationId)

    override suspend fun compact(
        conversationId: String,
        modelSelection: NewSessionModelSelection?,
    ): JSONValue? = compactImpl(conversationId, modelSelection)

    override suspend fun sendGoalCommand(conversationId: String, text: String): JSONValue? =
        sendGoalCommandImpl(conversationId, text)

    override suspend fun cancelWork(conversationId: String, workId: String): JSONValue? =
        cancelWorkImpl(conversationId, workId)

    override suspend fun stopSubagent(
        conversationId: String,
        taskId: String,
        executionId: String,
    ): JSONValue? = stopSubagentImpl(conversationId, taskId, executionId)

    override suspend fun resumeWorkflowRun(
        conversationId: String,
        workId: String,
        name: String?,
    ): JSONValue? = resumeWorkflowRunImpl(conversationId, workId, name)

    override suspend fun amendWorkflowRunSettings(
        conversationId: String,
        workId: String,
        subagentModel: OptionalArg<String>?,
        maxConcurrency: OptionalArg<Int>?,
    ): JSONValue? = amendWorkflowRunSettingsImpl(conversationId, workId, subagentModel, maxConcurrency)

    override suspend fun startSavedWorkflow(
        conversationId: String?,
        name: String,
        scope: String?,
        args: Map<String, JSONValue>?,
    ): JSONValue? = startSavedWorkflowImpl(conversationId, name, scope, args)

    override suspend fun respondWorkspaceHookReview(
        conversationId: String,
        reviewItemIds: List<String>,
    ): JSONValue? = respondWorkspaceHookReviewImpl(conversationId, reviewItemIds)

    override suspend fun requestWorkspaceHookReview(conversationId: String): JSONValue? =
        requestWorkspaceHookReviewImpl(conversationId)

    override suspend fun toggleWorkspaceHookReviewItem(
        conversationId: String,
        reviewItemId: String,
        enabled: Boolean,
    ): JSONValue? = toggleWorkspaceHookReviewItemImpl(conversationId, reviewItemId, enabled)

    override suspend fun revokeWorkspaceHookTrust(
        conversationId: String,
        reviewItemIds: List<String>,
    ): JSONValue? = revokeWorkspaceHookTrustImpl(conversationId, reviewItemIds)

    /** 队列条目删除（CAS 类）（iOS :3945-3950）。 */
    override suspend fun deleteQueueItem(conversationId: String, queueItemId: String): JSONValue? =
        sendCASWithRetry(
            "deleteQueueItem",
            sessionId = conversationId,
            payload = JSONValue.Obj(mapOf("queueItemId" to JSONValue.Str(queueItemId))),
        )

    /**
     * 队列条目重排（beforeQueueItemId=null = 移到队尾；CAS 类——置顶报
     * "CAS commands require baseRevision" 的根因就是漏携）（iOS :3955-3963；
     * null 恒以 JSON null 键在场——上游 strip 语义下两形态等价，与 iOS wire 同形）。
     */
    override suspend fun reorderQueueItem(
        conversationId: String,
        queueItemId: String,
        beforeQueueItemId: String?,
    ): JSONValue? =
        reorderQueueItemImpl(conversationId, queueItemId, beforeQueueItemId)

    /** 自动排空开关（CAS 类）（iOS :3967-3972）。 */
    override suspend fun setAutoDrain(conversationId: String, enabled: Boolean): JSONValue? =
        sendCASWithRetry(
            "setAutoDrain",
            sessionId = conversationId,
            payload = JSONValue.Obj(mapOf("autoDrain" to JSONValue.Bool(enabled))),
        )

    /** 目标暂停/继续（pauseGoal/resumeGoal；CAS 类，payload {}）（iOS :3811-3815 直译）。 */
    override suspend fun setGoalPaused(paused: Boolean, conversationId: String): JSONValue? =
        sendCASWithRetry(
            if (paused) "pauseGoal" else "resumeGoal",
            sessionId = conversationId,
            payload = JSONValue.Obj(emptyMap()),
        )

    /**
     * G-015：失败 turn 重试——携行元数据精确游标 {rowId, entityId} 下发 retryTurn
     * （CAS + row-target 双类成员）。entityId 缺失不下发：合成 rejected 回执走调用方
     * 失败呈现链（iOS 原文返回 nil 静默——Android 按 §5-12 写面禁静默改为合成拒收，
     * 不虚构「已重试」也不无声丢弃）。
     */
    override suspend fun retryTurn(conversationId: String, rowId: Int, entityId: String?): JSONValue? =
        retryTurnImpl(conversationId, rowId, entityId)

    /**
     * 助手消息轻反馈（点赞/点踩反馈行）。row-target + CAS 双类成员（§7.2:414）。
     * 游标照 retryTurn 先例 {target:{rowId, entityId}}；value 三态：true=赞 / false=踩 /
     * null=取消（置 null）。A-1 修正（web 实证 bundle）：feedback 值域 `like|dislike`
     * （可 null）——原 positive/negative 是「未取证」候选被当事实实现，zod
     * invalid_enum_value 全拒。entityId 缺失合成拒收（retryTurn 同纪律）。
     */
    override suspend fun setAssistantFeedback(
        conversationId: String,
        rowId: Int,
        entityId: String?,
        value: Boolean?,
    ): JSONValue? =
        setAssistantFeedbackImpl(conversationId, rowId, entityId, value)

    /**
     * 编辑用户消息并重发（「编辑重发」sheet；§7.2:404「rewind 后以新文本
     * 重发，与 retryTurn 同族」——CAS + row-target 双类）。新文本键名取同族实证先例
     * editQueueItem 的 newText。C-2 修正：显式携 workspaceMode:"preserve"（web 实证
     * bundle——preserve|rewind 枚举、默认 preserve，web 调用点恒带该键）。
     * entityId 缺失合成拒收（retryTurn 同纪律）。
     */
    override suspend fun editUserQuery(
        conversationId: String,
        rowId: Int,
        entityId: String?,
        newText: String,
    ): JSONValue? =
        editUserQueryImpl(conversationId, rowId, entityId, newText)

    /**
     * 主模型/思考强度切换（switchModelConfig {provider, model, thought}；web 端模型
     * 选择器同构造，CAS 类命令携当前 state revision）。thought 缺席传空串（schema 必填
     * 字符串）。**provider 空/空白本地拦截**（上游 provider 必填【实证·上游仓
     * command.ts:211】——空串裸发必被桌面拒，换回 3s 闪过的拒因、用户观感「选了没反应」，
     * 真机报障 2026-10-09）：合成 rejected 回执走调用方失败呈现链，不空耗注定被拒的写。
     * model 恒携纯模型名（复合键解析由 [switchModelForRowKey] 承担后传入）。
     */
    override suspend fun switchModelConfig(
        conversationId: String,
        provider: String,
        model: String,
        thought: String?,
    ): JSONValue? =
        switchModelConfigImpl(conversationId, provider, model, thought)

    /**
     * 模型面板行键切换门（v1.36 全纪律组合；iOS ChatViewModel.switchModel 的 :store 承载）：
     * ① 行键「套餐|模型」复合解析（[ModelSelectionInfo.providerForRowKey]——复合表权威、
     *    裸名回退 activeProviderId/modelProviders）；
     * ② getView 失败/空表时同模型切换以会话级 state.modelSelection.providerId 兜底
     *    （v1.36①：provider 解析空串裸发必被桌面拒；state.providerId 是权威源）；
     * ③ 仍解析不出 → 本地拦截（合成 rejected client.providerUnavailable，禁空串裸发）；
     * ④ 下发 model 恒纯名（[ModelSelectionInfo.modelLabelForRowKey]，套餐前缀只用于本地解析）。
     */
    suspend fun switchModelForRowKey(
        conversationId: String,
        rowKey: String,
        thoughtLevel: String? = null,
    ): JSONValue? =
        switchModelForRowKeyImpl(conversationId, rowKey, thoughtLevel)

    /**
     * 桌面端模型选择只读视图（model-selection.getView {selection:null}；iOS :5396-5437
     * 直译）。内存缓存命中即短路；**空清单不入缓存**（缓存命中即短路重拉，空清单锁死
     * 会让重试面永远命中空缓存——模型/思考可选性修复的兜底面）；失败返回 null。
     */
    override suspend fun modelSelectionView(): ModelSelectionInfo? =
        modelSelectionViewImpl()

    /** 模型选择变化流（getView 成功非空发布；onDidChange 失效重拉后发布新值）。 */
    override fun observeModelSelection(): Flow<ModelSelectionInfo?> = modelSelectionState.asStateFlow()

    /** 模型可用思考档：getView per-model 词表优先（thoughtByModel），未就绪时现拉一次（iOS :5267-5273 同构）。 */
    override suspend fun thoughtLevels(model: String): List<String> {
        modelSelectionCache?.thoughtByModel?.get(model)?.takeIf { it.isNotEmpty() }?.let { return it }
        modelSelectionView()
        return modelSelectionCache?.thoughtByModel?.get(model) ?: emptyList()
    }

    /**
     * getView 回执 → ModelSelectionInfo（iOS :5480-5578 纯函数直译；单测锁定）。
     * - 思考档词表权威 = per-model `config.optionSpecs.reasoningLevel.values`
     *   【实证·上游仓 provider/facades.ts ModelSelectionModelView + web v4 工具栏 yB】；
     *   `modelThoughtLevels` 键兜底；provider 级 optionSpecs 是旧猜测形态，仅并入并集兜底；
     * - 套餐分组（providerId 含 individual-coding-plan→个人/start-plan→体验/
     *   team-coding-plan→团队）；同名模型跨套餐各组各计；
     * - modelProviders 裸名表（后到覆盖）+ modelProvidersByPlan「套餐|模型」复合表
     *   （同名跨套餐消歧权威，v1.27）；
     * - 当前绑定 preferredSelection → effectiveSelection → effective.selection 宽容链。
     */
    fun parseModelSelectionView(view: Map<String, JSONValue>): ModelSelectionInfo =
        parseModelSelectionViewImpl(view)

    /**
     * 协作模式切换（Plan/Build 胶囊；switchCollaborationMode CAS【实证 web bundle：
     * mode 枚举 build|edit|plan|yolo】）。ACK 三态（v1.33）：
     * - 失败态（rejected/stale 终局/failed）：chip 不动，failureText 原文落常驻错误行
     *   （[collaborationModeFailureText]）；
     * - 未知态（status 缺席/词表外，含未送达 null）：**不落盘**——落盘即与桌面真态脱钩
     *   且无读面时永不自愈（2026-10-09「计划模式丢失」根因之一）；登记待定值交
     *   state.config.mode 投影首帧定案（refreshPendingInteractionsLocked）；
     * - 权威成功（accepted/duplicate/noop）：乐观落投影 + 3s 收敛护栏（旧投影不回闪）。
     */
    override suspend fun switchCollaborationMode(conversationId: String, mode: String): JSONValue? =
        switchCollaborationModeImpl(conversationId, mode)

    /** 协作模式切换失败/未知态常驻错误行（null = 无在案；权威成功/投影定案即清）。 */
    suspend fun collaborationModeFailureText(conversationId: String): String? =
        mutex.withLock { collaborationModeFailures[conversationId] }

    /**
     * 投递/跟随模式（CAS 类）。A-2 词表门：mode 枚举仅 `queue|guide`——「立即」不是
     * followupMode 值（web 默认 queue，立即语义由 sendText 逐消息
     * requestedDelivery:"startNow" 承载）：now 档调用方拦截不下发，本方法再兜一层
     * 词表外值本地拒发（合成 rejected，不上线缆）。
     */
    override suspend fun setFollowupMode(conversationId: String, mode: String): JSONValue? =
        setFollowupModeImpl(conversationId, mode)

    /**
     * 交互应答三族（answer 对象形状的唯一合法构造点；web 实证 bundle answer schema：
     * 裸字符串被 zod expected object 拒——2026-10-06 甲-3「审批卡点击确认全部没反应」根因）。
     */
    sealed class InteractionAnswer {
        /** 权限族 `{optionId}`（allowOnce/allowAlways/rejectOnce/rejectAlways 由 UI 按服务端 options 传入）。 */
        data class Permission(val optionId: String) : InteractionAnswer()

        /** 计划族 `{action}`——词表 accept|decline|cancel。 */
        data class Plan(val action: String) : InteractionAnswer()

        /** 提问族 `{freeText}`。 */
        data class Question(val freeText: String) : InteractionAnswer()
    }

    /**
     * 交互应答（三族形状门）：payload 恒 `{interactionId, answer}` 两键、answer 恒对象
     * （无顶层平铺——approved/scope/text 是 wire 不存在的键）。词表外/空值本地拒发
     * （合成 rejected，不上线缆）。（iOS :3026-3033 resolveInteractionRaw + VM decide/
     * decidePlan/answerQuestion 三调用点形状的 :store 收口）
     */
    suspend fun resolveInteraction(
        conversationId: String,
        interactionId: String,
        answer: InteractionAnswer,
    ): JSONValue? =
        resolveInteractionImpl(conversationId, interactionId, answer)

    /**
     * 置顶：本地 override 即时反馈 + setTaskPinned 远端写（修复重启后置顶丢失）。
     * 远端失败回滚本地态；membership 集（pinnedTaskIds/archivedTaskIds）写成功即同步
     * 维护（sessions-index 行不含 pinned 字段——schema 冻结【实证·上游仓
     * sessionSummarySchema】，写后不等全量刷新；桌面 tasks-index.sqlite 为权威，
     * 下次 membership 刷新对账）。
     */
    override suspend fun setPinned(pinned: Boolean, conversationId: String) =
        setPinnedImpl(pinned, conversationId)

    /**
     * 归档/取消归档：archiveTask / unarchiveTask（取消归档此前误发 archiveTask，
     * named gap P1-6 修复）。本地 override 即时反馈 + membership 维护，失败**完整回滚**
     * （override + membership——此前缓存不回滚：归档区本会话仍显示该行、重启后随缓存
     * 蒸发，用户报障「归档的会话又丢了」第三次）。写目标修正（⑥）：workspacePath/
     * workspaceIdentity 取**任务自带归属工作区**（web 同款——跨区任务此前误发当前连接
     * workspace，归档落错工作区）。归属反查：sessions-index 行 workspacePath → 连接
     * workspace 兜底（【偏差】iOS 另有 listArchivedTasks 行缓存反查环，该缓存随归档区
     * 读面挂后续轮，见 deviations）。
     */
    override suspend fun setArchived(archived: Boolean, conversationId: String) =
        setArchivedImpl(archived, conversationId)

    /** 归档/取消归档最近一次写失败原文（空串 = 无；列表页归档动作如实反馈）。 */
    override suspend fun lastArchiveFailureText(): String = lastArchiveFailure

    /**
     * 重命名（P1-5）：renameTask 双写 + 本地标题 override 即时反馈，失败回滚 + 拒因
     * 上屏（§5-12 写面禁静默——iOS 曾只回滚不提示，「点了没反应」无从分诊）。
     */
    override suspend fun renameConversation(title: String, conversationId: String) =
        renameConversationImpl(title, conversationId)

    /**
     * 开启（或幂等续接）上传事务（iOS :5034-5106 直译）。同 uploadId 重发 Begin 时桌面按
     * 已收块数回报 staging.nextChunkIndex——调用方以此为续传起点（web PCe 循环同款起点语义）。
     */
    /**
     * 会话 userInput 附件预览读（`attachmentReadV4` 分块聚合）。
     *
     * **缺陷背景（2026-11-24 任务 2 走查发现）**：本方法此前**只有接口默认实现返回 null**，
     * `RemoteConversationStore` 从未 override → 连接态下每个 `userInput` 附件都落到
     * `AttachmentViews` 的 `failed` 分支，真机上**所有历史图片/视频一律显示「⚠ 附件加载失败」**。
     * 这是「会话详情页渲染与 web 不一致」最直观的一处。iOS 早有完整实现
     * （`RemoteConversationStore.swift:5163-5242`），Android 未移植。
     *
     * 桌面 schema（`zcode-protocol-v4/transport.ts` v4/attachment/read）：
     * params `{sessionId, workspacePath?, workspaceIdentity?, ref, target?, attachmentIndex?,
     * offset, limit≤512KiB}`；result `{dataBase64, mediaType, totalBytes, nextOffset?}`。
     *
     * 纪律（逐条对齐 iOS）：
     * - 上限 **60 块 ≈ 30MB**（`attachmentPreviewMaxChunks`，core.ts:92-93）——旧 8 块口径会把
     *   20MB 通道放宽后的大图静默截成花图；
     * - 循环耗尽仍有 `nextOffset` = **截断** → 按 `fault.attachment.previewTruncated` 同语义
     *   **作失败处理**，禁止拿前缀冒充完整预览；
     * - 分块 base64 **各自带 padding**：整串解码失败时按块独立解码拼接（AGENTS §5-8）；
     * - 中继瞬断（分块读首败）1.2s 退避重试一次（AGENTS §5-9）。
     */
    override suspend fun attachmentPreview(sessionId: String, ref: String): AttachmentPreview? =
        attachmentPreviewOnce(sessionId, ref)
            ?: run {
                delay(PAGE_RETRY_BACKOFF_MS)
                attachmentPreviewOnce(sessionId, ref)
            }

    override suspend fun attachmentBeginV4(
        sessionId: String,
        uploadId: String,
        fileName: String,
        mime: String,
        totalBytes: Int,
        totalChunks: Int,
        checksum: String,
    ): Result<AttachmentBeginOutcome> =
        attachmentBeginV4Impl(sessionId, uploadId, fileName, mime, totalBytes, totalChunks, checksum)

    /** 分块下发（iOS :5139-5182 直译）。成功值 = 回执 nextChunkIndex（调用方校验 == chunkIndex+1）。 */
    override suspend fun attachmentChunkV4(
        sessionId: String,
        uploadId: String,
        chunkIndex: Int,
        dataBase64: String,
    ): Result<Int> =
        attachmentChunkV4Impl(sessionId, uploadId, chunkIndex, dataBase64)

    /** 事务收口（iOS :5184-5236 直译）。成功值 = 回执 ref（strict `{ref}`——sendText attachments 携带值）。 */
    override suspend fun attachmentCommitV4(sessionId: String, uploadId: String): Result<String> =
        attachmentCommitV4Impl(sessionId, uploadId)

    /**
     * 失败路径中止（iOS :5238-5262 直译；web PCe catch 分支同款：Begin 成功后的事务失败
     * 尽力收口）。Abort 失败不掩盖原始错误——调用方将「中止未送达」并入失败提示，孤儿
     * 事务由桌面端超时回收（attachmentUploadTtlMs=5min，core.ts:98）。**不重试**（iOS
     * 同口径：abort 是尽力收口非关键写，重试会给繁忙桌面再压一次 30s 超时）。
     */
    override suspend fun attachmentAbortV4(sessionId: String, uploadId: String): Result<Unit> =
        attachmentAbortV4Impl(sessionId, uploadId)

    companion object {
        /** keep-warm 租约窗缺省（上游 sessionDataLayer.ts:30 SESSION_DATA_LAYER_KEEP_WARM_MS）。 */
        const val DEFAULT_KEEP_WARM_MS = 30_000L

        /**
         * `$` 技能候选过滤（纯函数，单测锁定）：enabled 且 glm 源（scope=plugin ‖
         * id `glm:` 前缀 ‖ path 落 .zcode/skills/ 或 CLI 插件缓存），同名按 scope 折叠
         * workspace>plugin>user——web composer 候选同规【实证·上游仓
         * skillsMentionProvider.ts:22-38 + skillSourceFilter.ts:9-33】。
         */
        fun filterSkillsForMentionPanel(skills: List<SkillInfo>): List<SkillInfo> {
            fun isZcodeSkill(skill: SkillInfo): Boolean {
                if (skill.scope == "plugin") return true
                if (skill.id.startsWith("glm:")) return true
                val normalized = skill.path.replace("\\", "/").lowercase()
                return normalized.contains("/.zcode/skills/") ||
                    normalized.contains("/.zcode/cli/plugins/cache/")
            }

            val scopePriority = mapOf("workspace" to 0, "plugin" to 1, "user" to 2)
            val byName = LinkedHashMap<String, SkillInfo>()
            for (skill in skills) {
                if (!skill.enabled) continue
                if (!isZcodeSkill(skill)) continue
                val key = skill.name.lowercase()
                val current = byName[key]
                if (current == null ||
                    (scopePriority[skill.scope] ?: 3) < (scopePriority[current.scope] ?: 3)
                ) {
                    byName[key] = skill
                }
            }
            return byName.values.toList()
        }

        /** 输入预测草稿上限（contract.ts INPUT_PREDICTION_MAX_DRAFT_CHARS；超长手机侧截断）。 */
        internal const val INPUT_PREDICTION_MAX_DRAFT_CHARS = 4000

        /** 输入预测请求号上限（contract.ts INPUT_PREDICTION_MAX_REQUEST_ID_CHARS）。 */
        internal const val INPUT_PREDICTION_MAX_REQUEST_ID_CHARS = 128

        /** 上游 E2E 档（sessionDataLayer.ts:31 E2E_SESSION_DATA_LAYER_KEEP_WARM_MS）。 */
        const val E2E_KEEP_WARM_MS = 1_000L

        /** 快照落表等待：单次 100ms × 6（iOS messages(in:) :869-872）。 */
        internal const val SNAPSHOT_WAIT_MS = 100L

        /** 翻页/超时退避重试间隔（AGENTS §5-9 中继瞬断 1.2s 退避同口径）。 */
        internal const val PAGE_RETRY_BACKOFF_MS = 1_200L
        /** 附件预览分块上限（core.ts:92-93 attachmentPreviewMaxChunks = 30MB/512KiB） */
        internal const val ATTACHMENT_PREVIEW_MAX_CHUNKS = 60
        internal const val ATTACHMENT_CHUNK_MAX_BYTES = 512 * 1024

        /** 投影 watchdog 窗（官方 conversationProjectionStore.ts:1247-1274 同值 2s）。 */
        internal const val WATCHDOG_DELAY_MS = 2_000L

        /** 占位标题（iOS String(localized: "新会话")；键 = 串本身）。 */
        internal const val PLACEHOLDER_TITLE = "新会话"

        /** 标题兜底刷新窗（10min，iOS :2335）。 */
        internal const val META_REFRESH_WINDOW_MS = 600_000L

        /** 标题兜底首试延时（15s，iOS :2336——桌面自动命名在首条 turn 后很快落定）。 */
        internal const val META_REFRESH_FIRST_TRY_MS = 15_000L

        /** 标题兜底重试间隔（30s，iOS :2354）。 */
        internal const val META_REFRESH_RETRY_MS = 30_000L

        /** createSession 专项预算（iOS :2516-2520：创建为重命令，30s 缺省在繁忙桌面易超时 → 60s）。 */
        internal val CREATE_SESSION_TIMEOUT = 60.seconds

        /** 协作模式本地切换收敛护栏窗（v1.33：ack 与 state.config.mode 增量到达间隙内旧投影不回闪）。 */
        const val MODE_SWITCH_GUARD_MS = 3_000L

        /** CAS 前置 revision 轮询间隔（iOS ensureStateRevision 300ms × 10 直译）。 */
        internal const val STATE_REVISION_POLL_MS = 300L

        /** 计划决议 action 词表（iOS ChatViewModel.decidePlan accept|decline + v1.35 cancel 语义）。 */
        val PLAN_ACTIONS = setOf("accept", "decline", "cancel")

        /** 工作流镜像截尾上界（iOS persistWorkflowMirror `runs.suffix(4)` 同值）。 */
        internal const val WORKFLOW_MIRROR_CAP = 4

        /** 触发表缺失 resync 后的 UI nudge 延时（iOS :3232 `2_500_000_000` ns 同值）。 */
        internal const val NUDGE_DELAY_MS = 2_500L

        /** membership 节流刷新窗（iOS :302 `>= 30` 秒同值）。 */
        internal const val MEMBERSHIP_REFRESH_INTERVAL_MS = 30_000L

        /** 项目归属元数据（逐工作区 listTaskList）节流刷新窗——列表分组数据源，较 membership 低频。 */
        internal const val PROJECT_METADATA_REFRESH_INTERVAL_MS = 120_000L

        /** 归属回填失败短退避（2026-11-23 真机实证：首战撞连接期全空时 15s 重试，不烧满长窗）。 */
        internal const val PROJECT_METADATA_RETRY_INTERVAL_MS = 15_000L

        /**
         * workspace 事件（workspace_task_list_changed）驱动的立即刷新合并窗：
         * running 会话的 task_status_changed 事件高频到达，逐条全量重拉会打爆
         * transport——窗内事件丢弃（下一事件到达自然续期）。
         */
        const val WORKSPACE_EVENT_REFRESH_MIN_INTERVAL_MS = 10_000L

        /** workspace 事件 listen 事件名（zcode-task.onDynamicWorkspaceEvent；RemoteTaskStore 同字面）。 */
        const val EVENT_WORKSPACE_TASK_LIST_CHANGED = "onDynamicWorkspaceEvent"

        /** 产物分块读单块上限（上游 workflow-artifacts.ts ≤512KiB 一块）。 */
        internal const val ARTIFACT_CHUNK_BYTES = 512 * 1024

        /** 产物分块读轮次上界（40 × 512KiB = 上游 ARTIFACT_CAPS.maxFileBytes=20MB）。 */
        internal const val ARTIFACT_MAX_CHUNKS = 40

        /**
         * G-007 通路 A：workflowActivity → 会话行迷你轨道投影（sessionWorkflowActivitySchema：
         * {runs[≤4]}，run 摘要 {runId, name?, status 五态, phases[{name,status 四态,alongside?}],
         * currentPhase?, agentsWorking}；宽容解析，无有效 run 返回 nil）。
         * （iOS parseWorkflowActivity :3453-3478 直译）
         */
        fun parseWorkflowActivity(json: JSONValue?): WorkflowActivitySummary? {
            val runs = json?.objectValue?.get("runs")?.arrayValue ?: return null
            if (runs.isEmpty()) return null
            val parsed = runs.mapNotNull { run ->
                val dict = run.objectValue ?: return@mapNotNull null
                val runId = dict["runId"]?.stringValue ?: dict["id"]?.stringValue ?: return@mapNotNull null
                val phases = (dict["phases"]?.arrayValue ?: emptyList()).mapNotNull { phase ->
                    val d = phase.objectValue ?: return@mapNotNull null
                    val name = d["name"]?.stringValue?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    cn.zhupi.android.protocol.SessionWorkflowPhase(
                        name = name,
                        status = WorkflowStepStatus.map(d["status"]?.stringValue),
                        alongside = d["alongside"]?.arrayValue?.mapNotNull { it.intValue } ?: emptyList(),
                    )
                }
                SessionWorkflowRunSummary(
                    id = runId,
                    name = dict["name"]?.stringValue,
                    rawStatus = dict["status"]?.stringValue ?: "pending",
                    phases = phases,
                    currentPhase = dict["currentPhase"]?.stringValue,
                    agentsWorking = dict["agentsWorking"]?.intValue ?: 0,
                )
            }
            return if (parsed.isEmpty()) null else WorkflowActivitySummary(runs = parsed)
        }

        /**
         * 通路 A 摘要投影（阶段链 only；列表内 activity-only run 用）。
         * （iOS projectActivityRun :3194-3206 直译）
         */
        fun projectActivityRun(run: SessionWorkflowRunSummary): WorkflowRunSummary = WorkflowRunSummary(
            id = run.id,
            // 不在这里编名字：桌面无 name 时每张卡都会叫「工作流」，与面板头重复
            // （真机 8 run 的面板就是一串同名卡）。UI 按序号补「运行 N」。
            name = run.name?.takeIf { it.isNotBlank() } ?: "",
            rawStatus = run.rawStatus,
            stopReason = null,
            resumable = false,
            truncated = false,
            nodes = run.phases.map { phase ->
                WorkflowNodeSummary(id = phase.id, label = phase.name, status = phase.status)
            },
            actors = emptyList(),
        )

        /**
         * run 时间字段双形态宽容解析（lastActivityAt 同口径：毫秒数优先，ISO 字符串兜底；
         * startedAt/updatedAt 未在桌面 §10 词表取证——缺席返回 null，排序回退表序）。
         * epoch 毫秒。（iOS workflowRunTimestamp :3480-3495 直译）
         */
        fun workflowRunTimestamp(dict: Map<String, JSONValue>, key: String): Long? {
            // 数值时间戳：>1e11 视为毫秒（含带小数的毫秒），>1e8 视为秒；更小值不认（防脏数据）。
            // 返回恒 epoch 毫秒（Swift Date → Long 毫秒映射约定）
            val value = dict[key] ?: return null
            val numeric = value.doubleValue
            if (numeric != null && numeric > 0) {
                if (numeric > 100_000_000_000) return numeric.toLong()
                if (numeric > 100_000_000) return (numeric * 1000).toLong()
            }
            value.stringValue?.let { iso ->
                try {
                    return java.time.Instant.parse(iso).toEpochMilli()
                } catch (e: Exception) {
                    // fallthrough
                }
                try {
                    return java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
                } catch (e: Exception) {
                    // fallthrough
                }
            }
            return null
        }

        /**
         * run 负载 → 只读投影（G-008 增强：五态原词/actors 子代理实例/阶段链按声明表推导/
         * 容量计数/concurrency/truncated/resumable 透传；宽容解析，无阶段且无节点返回 nil）。
         * （iOS parseWorkflowRun :3497-3700 直译；阶段行展开 = 上游 instance-phases.ts
         * phasesOf 同构——「未分组」承接站与隐式「工作流」单站兜底 2026-10-08 取证）
         */
        fun parseWorkflowRun(json: JSONValue): WorkflowRunSummary? {
            val dict = json.objectValue ?: return null
            val id = dict["runId"]?.stringValue
                ?: dict["workflowRunId"]?.stringValue
                ?: dict["id"]?.stringValue
                ?: "workflow-run"
            val name = dict["name"]?.stringValue
                ?: dict["workflowName"]?.stringValue
                ?: dict["title"]?.stringValue
                ?: dict["displayName"]?.stringValue
                ?: "工作流"
            val rawStatus = dict["status"]?.stringValue ?: "pending"
            val currentPhase = dict["currentPhase"]?.stringValue

            // 阶段链（M9 对齐上游 workflow-runs.ts:518-534）：优先声明全表 phaseNames[]（保留未进入的
            // 前方站点），再补并已进入表 phases[{name,rounds}] 中额外动态阶段；均缺席时退化为节点首现序 + currentPhase
            val stationNames = ArrayList<String>()
            for (nameValue in dict["phaseNames"]?.arrayValue ?: emptyList()) {
                val n = nameValue.stringValue
                if (!n.isNullOrEmpty() && !stationNames.contains(n)) {
                    stationNames.add(n)
                }
            }
            for (phaseValue in dict["phases"]?.arrayValue ?: emptyList()) {
                val n = phaseValue.objectValue?.get("name")?.stringValue
                if (!n.isNullOrEmpty() && !stationNames.contains(n)) {
                    stationNames.add(n)
                }
            }
            val rawNodes = dict["nodes"]?.arrayValue ?: emptyList()
            if (stationNames.isEmpty()) {
                val seen = ArrayList<String>()
                for (node in rawNodes) {
                    val phaseName = node.objectValue?.get("phaseName")?.stringValue
                    if (!phaseName.isNullOrEmpty() && !seen.contains(phaseName)) {
                        seen.add(phaseName)
                    }
                }
                if (currentPhase != null && !seen.contains(currentPhase)) {
                    seen.add(currentPhase)
                }
                stationNames.addAll(seen)
            }

            // 每站状态：节点证据优先（outcome failed/cancelled → failed；七相位中
            // dispatched/executing/waiting/repairing/nudged → running；全部 settled ok → done），
            // 无节点时控制流已进入（currentPhase）→ running，否则 pending
            val nodes = ArrayList<WorkflowNodeSummary>()
            for ((index, station) in stationNames.withIndex()) {
                val stationNodes = rawNodes.filter { it.objectValue?.get("phaseName")?.stringValue == station }
                var status = WorkflowStepStatus.pending
                if (stationNodes.isNotEmpty()) {
                    val failed = stationNodes.any {
                        val outcome = it.objectValue?.get("outcome")?.stringValue
                        outcome == "failed" || outcome == "cancelled"
                    }
                    when {
                        failed -> status = WorkflowStepStatus.failed
                        stationNodes.any {
                            val phase = it.objectValue?.get("phase")?.stringValue
                            phase == "dispatched" || phase == "executing" || phase == "waiting" ||
                                phase == "repairing" || phase == "nudged"
                        } -> status = WorkflowStepStatus.running
                        stationNodes.all {
                            it.objectValue?.get("phase")?.stringValue == "settled" &&
                                it.objectValue?.get("outcome")?.stringValue == "ok"
                        } -> status = WorkflowStepStatus.done
                    }
                } else if (currentPhase == station) {
                    status = WorkflowStepStatus.running
                }
                nodes.add(
                    WorkflowNodeSummary(
                        id = "station-$index-$station",
                        label = station,
                        status = status,
                        isSubagent = false,
                        summary = null,
                    ),
                )
            }

            // 子代理实例（actors[]：waiting|running|completed + phaseName）
            val actors = (dict["actors"]?.arrayValue ?: emptyList()).mapNotNull { actor ->
                val d = actor.objectValue ?: return@mapNotNull null
                val siteId = d["siteId"]?.stringValue ?: return@mapNotNull null
                val ordinal = d["ordinal"]?.intValue ?: return@mapNotNull null
                val tasksTotal = d["tasksTotal"]?.intValue
                    ?: d["nodesTotal"]?.intValue
                    ?: d["stations"]?.intValue
                val tasksSettled = d["tasksSettled"]?.intValue
                    ?: d["nodesSettled"]?.intValue
                WorkflowActorSummary(
                    id = "$siteId#$ordinal",
                    name = d["name"]?.stringValue,
                    rawStatus = d["status"]?.stringValue ?: "waiting",
                    phaseName = d["phaseName"]?.stringValue,
                    sessionId = d["sessionId"]?.stringValue ?: d["childSessionId"]?.stringValue,
                    tasksTotal = tasksTotal,
                    tasksSettled = tasksSettled,
                )
            }

            if (nodes.isEmpty() && actors.isEmpty()) return null

            // 无站/无戳兜底【实证·上游仓 instance-phases.ts phasesOf + workflow-graph
            // withImplicitPhase 同构，2026-10-08 取证】：
            // ① 全程无站（旧 CLI 无 phase() 标记）但有实例 → 合成隐式「工作流」单站承接，
            //    否则实例无处渲染、面板只剩头部；
            // ② 有站且有词汇（任一节点/实例带 phaseName 出生戳）、存在无戳实例（首个标记
            //    前出生，或旧 CLI 不带戳）→ 表头合成「未分组」站承接——无戳 ↔ 无名站是
            //    同一事实的两面。
            val hasVocabulary = actors.any { it.phaseName != null } ||
                rawNodes.any { it.objectValue?.get("phaseName")?.stringValue != null }
            val finalNodes = ArrayList(nodes)
            if (finalNodes.isEmpty() && actors.isNotEmpty()) {
                finalNodes.add(
                    WorkflowNodeSummary(
                        id = "station-implicit",
                        label = "工作流",
                        status = WorkflowStepStatus.mapRunStatus(rawStatus),
                    ),
                )
            } else if (hasVocabulary && finalNodes.isNotEmpty() && actors.any { it.phaseName == null }) {
                val unphased = actors.filter { it.phaseName == null }
                val unphasedStatus = when {
                    unphased.any { it.status == WorkflowStepStatus.running } -> WorkflowStepStatus.running
                    unphased.any { it.status == WorkflowStepStatus.failed } -> WorkflowStepStatus.failed
                    unphased.all { it.status == WorkflowStepStatus.done } -> WorkflowStepStatus.done
                    else -> WorkflowStepStatus.pending
                }
                finalNodes.add(
                    0,
                    WorkflowNodeSummary(
                        id = WorkflowRunSummary.unphasedStationID,
                        label = "未分组",
                        status = unphasedStatus,
                    ),
                )
            }

            // 子代理模型宽容解析（字符串直传；对象形态取 modelId|name|id）
            val subagentModel: String? = when (val raw = dict["subagentModel"]) {
                is JSONValue.Str -> raw.value
                is JSONValue.Obj ->
                    raw.fields["modelId"]?.stringValue
                        ?: raw.fields["name"]?.stringValue
                        ?: raw.fields["id"]?.stringValue
                else -> null
            }
            // workId：取消/恢复/设置命令的定位键（web 端 resumeWorkflowRun 以 runId 充当
            // workId；run 对象自带 workId 字段时优先）
            val workId = dict["workId"]?.stringValue ?: id
            // 完成卡 join 面三源（2026-10-09 工作流完成卡轮）：
            // tokens = usage.spentTokens；阶段数 = phases 表 → phaseNames → nodes 去重
            // phaseName（与 finalNodes 同序口径，取首源计数）；产物 brief = artifacts 元素的
            // id+bytes+itemCount（workflowRunArtifactSummarySchema 子集宽容读）
            val spentTokens = dict["usage"]?.objectValue?.get("spentTokens")?.intValue
            val phasesArray = dict["phases"]?.arrayValue
            val phaseNamesArray = dict["phaseNames"]?.arrayValue
            val phaseCount: Int? = if (!phaseNamesArray.isNullOrEmpty()) {
                val seen = HashSet<String>()
                for (nameValue in phaseNamesArray) {
                    nameValue.stringValue?.takeIf { it.isNotEmpty() }?.let { seen.add(it) }
                }
                for (phaseValue in phasesArray ?: emptyList()) {
                    phaseValue.objectValue?.get("name")?.stringValue?.takeIf { it.isNotEmpty() }?.let { seen.add(it) }
                }
                if (seen.isEmpty()) null else seen.size
            } else if (!phasesArray.isNullOrEmpty()) {
                phasesArray.size
            } else {
                // 节点即阶段站（label=display 阶段名）——去重计数
                val distinct = finalNodes.map { it.label }.toSet()
                if (distinct.isEmpty()) null else distinct.size
            }
            val artifactBriefs = (dict["artifacts"]?.arrayValue ?: emptyList()).mapNotNull { item ->
                val d = item.objectValue ?: return@mapNotNull null
                val aid = d["id"]?.stringValue?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                WorkflowArtifactBrief(
                    id = aid,
                    bytes = d["bytes"]?.intValue,
                    itemCount = d["itemCount"]?.intValue,
                )
            }
            // G25（2026-11-25 与 iOS 同步）：血缘/终态/用量/并发对象形态（上游
            // workflowRunSchema workflow-runs.ts:419-583【实证·上游仓】）
            val concurrencyObj = dict["concurrency"]?.objectValue
            return WorkflowRunSummary(
                id = id,
                name = name,
                rawStatus = rawStatus,
                stopReason = dict["stopReason"]?.stringValue,
                resumable = dict["resumable"]?.boolValue ?: false,
                truncated = dict["truncated"]?.boolValue ?: false,
                nodes = finalNodes,
                actors = actors,
                artifactsCount = dict["artifacts"]?.arrayValue?.size ?: 0,
                spentTokens = spentTokens,
                phaseCount = phaseCount,
                artifactBriefs = artifactBriefs,
                pendingQuestionsCount = dict["pendingQuestions"]?.arrayValue?.size ?: 0,
                concurrency = dict["concurrency"]?.intValue
                    ?: concurrencyObj?.get("active")?.intValue,
                concurrencyCeiling = dict["concurrencyCeiling"]?.intValue
                    ?: concurrencyObj?.get("ceiling")?.intValue
                    ?: dict["maxConcurrency"]?.intValue,
                subagentModel = subagentModel,
                cancellable = dict["cancellable"]?.boolValue ?: true,
                workId = workId,
                hasPhaseVocabulary = hasVocabulary,
                startedAt = workflowRunTimestamp(dict, "startedAt"),
                updatedAt = workflowRunTimestamp(dict, "updatedAt"),
                error = dict["error"]?.stringValue,
                resultPreview = dict["resultPreview"]?.stringValue,
                resumedFrom = dict["resumedFrom"]?.stringValue,
                supersededBy = dict["supersededBy"]?.stringValue,
                usageNodesUsed = dict["usage"]?.objectValue?.get("nodesUsed")?.intValue,
                concurrencyLimit = concurrencyObj?.get("limit")?.intValue
                    ?: dict["maxConcurrency"]?.intValue,
                concurrencyCap = concurrencyObj?.get("cap")?.intValue,
                concurrencyCooldownMs = concurrencyObj?.get("cooldownMs")?.intValue?.toLong(),
                failureCode = dict["failureCode"]?.stringValue,
            )
        }

        /**
         * membership/归档拉取的 scope 清单（去重；pin 与 archive 各半——web 两集合同 scope 面）。
         * 返回 (path, identity?, pinned) 三元组列表。（iOS membershipScopes :362-386 直译）
         */
        fun membershipScopes(
            all: List<StoreWorkspaceInfo>,
            bootstrap: List<StoreWorkspaceInfo>,
            current: StoreWorkspaceInfo,
        ): List<Triple<String, String?, Boolean>> {
            val paths = ArrayList<String>()
            val seen = HashSet<String>()
            for (ws in all) {
                if (seen.add(ws.path)) paths.add(ws.path)
            }
            for (ws in bootstrap) {
                if (seen.add(ws.path)) paths.add(ws.path)
            }
            if (!seen.contains(current.path)) paths.add(current.path)
            // 每个路径两问：listPinnedTasks + listArchivedTasks（pin 在前）
            return paths.flatMap { path ->
                var identity = all.firstOrNull { it.path == path }?.workspaceIdentity
                    ?: bootstrap.firstOrNull { it.path == path }?.workspaceIdentity
                if (identity == null && path == current.path) {
                    identity = current.workspaceIdentity
                }
                listOf(Triple(path, identity, true), Triple(path, identity, false))
            }
        }

        /**
         * 项目归属元数据拉取的 scope 清单（去重；与 membershipScopes 同一路径源，
         * 只取 (path, identity?) 二元组——每个工作区一次 listTaskList）。
         */
        fun projectScopes(
            all: List<StoreWorkspaceInfo>,
            bootstrap: List<StoreWorkspaceInfo>,
            current: StoreWorkspaceInfo,
        ): List<Pair<String, String?>> {
            val paths = ArrayList<String>()
            val seen = HashSet<String>()
            for (ws in all) {
                if (seen.add(ws.path)) paths.add(ws.path)
            }
            for (ws in bootstrap) {
                if (seen.add(ws.path)) paths.add(ws.path)
            }
            if (!seen.contains(current.path)) paths.add(current.path)
            return paths.map { path ->
                var identity = all.firstOrNull { it.path == path }?.workspaceIdentity
                    ?: bootstrap.firstOrNull { it.path == path }?.workspaceIdentity
                if (identity == null && path == current.path) {
                    identity = current.workspaceIdentity
                }
                path to identity
            }
        }
    }

}
