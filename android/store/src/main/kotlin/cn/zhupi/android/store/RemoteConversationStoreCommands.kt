package cn.zhupi.android.store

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


import cn.zhupi.android.store.RemoteConversationStore.FrameRoute
import cn.zhupi.android.store.RemoteConversationStore.HostFetch
import cn.zhupi.android.store.RemoteConversationStore.InteractionAnswer
import cn.zhupi.android.store.RemoteConversationStore.PendingSend
import cn.zhupi.android.store.RemoteConversationStore.RowRecord
import cn.zhupi.android.store.RemoteConversationStore.Watermark
import cn.zhupi.android.store.RemoteConversationStore.WorkflowRunTable

internal suspend fun RemoteConversationStore.conversationsImpl(): List<Conversation> {
    // 发送后元数据兜底刷新前置（iOS refreshDueSessionMeta :2339-2341 同挂点）
    refreshDueSessionMeta()
    // membership 30s 节流后台刷新（iOS sortedConversations :302-308 同挂点：
    // RPC 突发与刚打开会话的订阅/帧处理抢同一 actor，进详情审批卡晚到——后台化不阻塞首屏）
    maybeRefreshMembership()
    // 项目归属元数据 120s 节流后台刷新（列表按项目分组的数据源；iOS mergeGlobalTaskIndex 同挂点）
    maybeRefreshProjectMetadata()
    // workspace 事件订阅与跨工作区 sessions-index 逐区订阅后台异步建立（M10：防首屏串行阻塞多区 RPC）
    scope.launch { ensureWorkspaceEventSubscriptions() }
    scope.launch { ensureForeignSessionsIndexSubscriptions() }
    return sessionsIndex?.conversations() ?: emptyList()
}

/**
 * workspace 事件订阅（幂等）：对 membership scope 枚举的每个工作区路径订一聆
 * （`zcode-task.onDynamicWorkspaceEvent`，入参 `{workspacePath, workspaceIdentity?}`
 * ——RemoteTaskStore.ensureWorkspaceEventsSubscribed 同 wire 形状；桌面按
 * workspacePath 分 emitter，**连接区单订阅收不到其它项目的置顶变更**，逐区订阅
 * 是 web useProjectTree 的同款形态）。帧 handler 先于 listen 帧写出（§5-3，
 * transport.listen 内部保证）；新工作区随下次 conversations() 读补订。
 */
internal suspend fun RemoteConversationStore.ensureWorkspaceEventSubscriptions() {
    if (sessionsIndex == null) return
    workspaceEventMutex.withLock {
        for ((path, identity) in RemoteConversationStore.projectScopes(allWorkspaces, bootstrapWorkspaces, workspace)) {
            if (workspaceEventHandles.containsKey(path)) continue
            val fields = LinkedHashMap<String, JSONValue>()
            fields["workspacePath"] = JSONValue.Str(path)
            if (!identity.isNullOrEmpty()) {
                fields["workspaceIdentity"] = JSONValue.Str(identity)
            }
            val handle = transport.listen(
                "zcode-task", RemoteConversationStore.EVENT_WORKSPACE_TASK_LIST_CHANGED,
                RPCValue.json(JSONValue.Obj(fields)),
                handler = { payload ->
                    scope.launch { handleWorkspaceTaskListChanged(payload.jsonValue) }
                },
            )
            workspaceEventHandles[path] = handle
        }
    }
}

/**
 * `workspace_task_list_changed` 处理：10s 合并窗内**绕过 30s/120s 节流**立即刷
 * membership（组织态 id 集）+ 项目元数据（跨区行集，含 pinned/archived 专查行），
 * 完成后回推 ConversationsReplaced——桌面置顶/归档在移动端的推送级到达路径
 * （web useProjectTree.ts:385-386 同款即时刷新；30s/120s 轮询只是兜底口径）。
 */
internal suspend fun RemoteConversationStore.handleWorkspaceTaskListChanged(payload: JSONValue?) {
    val dict = payload?.objectValue ?: return
    if (dict["type"]?.stringValue != "workspace_task_list_changed") return
    val now = nowMs()
    if (now - workspaceEventRefreshedAt < RemoteConversationStore.WORKSPACE_EVENT_REFRESH_MIN_INTERVAL_MS) return
    workspaceEventRefreshedAt = now
    diag(
        "diag.conv.wsEvent",
        "workspace_task_list_changed reason=${dict["reason"]?.stringValue ?: "?"}",
    )
    if (refreshTaskMembershipIfConnected()) {
        // 新出现的 workspace scope 立即补订跨区 sessions-index（该区运行中会话的
        // phase 推送级到达；幂等——已订面零 RPC）
        ensureForeignSessionsIndexSubscriptions()
        runProjectMetadataRefresh()
        yieldConversationsReplaced()
    }
}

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
internal suspend fun RemoteConversationStore.ensureForeignSessionsIndexSubscriptionsImpl() {
    val index = sessionsIndex ?: return
    val currentKey = index.sessionsIndexTopicKey
    val scopes = LinkedHashMap<String, String?>() // path → identity（保序去重）
    for ((path, identity) in RemoteConversationStore.projectScopes(allWorkspaces, bootstrapWorkspaces, workspace)) {
        scopes.putIfAbsent(path, identity)
    }
    // 第三源：回填行归属（桌面 tabs 之外正在跑会话的项目；web roots 源等效）
    for (summary in index.sessionSummaries().values) {
        val path = summary.workspacePath?.takeIf { it.isNotEmpty() } ?: continue
        if (scopes.containsKey(path)) continue
        scopes[path] = allWorkspaces.firstOrNull { it.path == path }?.workspaceIdentity
            ?: bootstrapWorkspaces.firstOrNull { it.path == path }?.workspaceIdentity
    }
    foreignSessionsMutex.withLock {
        for ((path, identity) in scopes) {
            val topicKey = identity?.trim()?.takeIf { it.isNotEmpty() } ?: path
            if (topicKey == currentKey) continue
            if (foreignSessionsIndexTopics.containsKey(topicKey)) continue
            val topic = "sessions-index/$topicKey"
            // §5-3：帧 handler 先于订阅注册（M7：经 FIFO 队列保序进入）
            frameSurface.setFrameHandler(topic) { frame ->
                foreignFrameRoutes.trySend(topicKey to frame)
            }
            frameSurface.setFrameDropHandler(key = "sessions/$topicKey") {
                scope.launch { resyncForeignSessionsIndex(topicKey) }
            }
            try {
                frameSurface.ensureForeignSessionsIndexStream(
                    workspacePath = path,
                    workspaceIdentity = identity,
                    topic = topic,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                frameSurface.removeFrameHandler(topic)
                diag("diag.conv.foreignIndex", "stream-failed ws=$topicKey err=${e.message}")
                continue
            }
            val fields = LinkedHashMap<String, JSONValue>()
            fields["topic"] = JSONValue.Str(topic)
            fields["workspacePath"] = JSONValue.Str(path)
            identity?.trim()?.takeIf { it.isNotEmpty() }?.let {
                fields["workspaceIdentity"] = JSONValue.Str(it)
            }
            fields["runtimePolicy"] = JSONValue.Str("existing-only")
            try {
                val reply = transport.call(
                    "zcode-agent", "subscribeSessionsIndexV4",
                    RPCValue.json(JSONValue.Obj(fields)),
                )
                // 回执形态 {ack:{subscriptionId,…}}（连接区订阅同款宽容）；取不到
                // subId = 丢帧自愈链不可用——撤面重试，不当成功记账（§5-7 同判）
                val json = reply.jsonValue
                val ack = json?.get("ack")?.objectValue ?: json?.objectValue
                val subId = ack?.get("subscriptionId")?.stringValue
                    ?: json?.get("subscriptionId")?.stringValue
                if (subId == null) {
                    frameSurface.removeFrameHandler(topic)
                    diag("diag.conv.foreignIndex", "subscribe-no-subId ws=$topicKey")
                    continue
                }
                mutex.withLock {
                    foreignSessionsSubscriptionIds[topicKey] = subId
                    foreignSessionsIndexTopics[topicKey] = topic
                }
                diag("diag.conv.foreignIndex", "subscribed ws=$topicKey")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                frameSurface.removeFrameHandler(topic)
                diag("diag.conv.foreignIndex", "subscribe-failed ws=$topicKey err=${e.message}")
            }
        }
    }
}

/**
 * 跨区 sessions-index 帧应用：水位记账 + 快照/增量进合并表（字段级刷新，不建行）
 * + 列表替换事件。帧 topic 已由注册时分流保证归属（handlerKey = 跨区 topic）。
 */
internal suspend fun RemoteConversationStore.handleForeignSessionsIndexFrame(topicKey: String, frame: V4TopicFrame) {
    val index = sessionsIndex ?: return
    var needResync = false
    val accepted = mutex.withLock {
        val knownSubId = foreignSessionsSubscriptionIds[topicKey]
        if (knownSubId != null && frame.subscriptionId.isNotEmpty() && frame.subscriptionId != knownSubId) {
            return@withLock false
        }
        val prev = foreignSessionsWatermarks[topicKey]
        if (frame.snapshot == null && prev?.logEpoch != null) {
            if (frame.toSeq <= prev.seq) return@withLock false
            if (frame.fromSeq != prev.seq && frame.fromSeq != 0) {
                needResync = true
                return@withLock false
            }
        }
        val nextEpoch = frame.snapshot?.objectValue?.get("logEpoch")?.stringValue ?: prev?.logEpoch
        val nextSeq = if (nextEpoch != null && prev?.logEpoch != null && nextEpoch == prev.logEpoch) {
            maxOf(frame.toSeq, prev.seq)
        } else {
            frame.toSeq
        }
        foreignSessionsWatermarks[topicKey] = Watermark(nextEpoch, nextSeq)
        true
    }
    if (needResync) {
        scope.launch { resyncForeignSessionsIndex(topicKey) }
        return
    }
    if (!accepted) return
    frame.snapshot?.let { index.applyForeignSnapshot(it) }
    for (delta in frame.deltas) {
        index.applyForeignDelta(delta)
    }
    yieldConversationsReplaced()
}

/**
 * 跨区流丢帧自愈：resyncSessionsIndexV4 按**该流自己的** subscriptionId + 水位
 * （连接区 resync 不覆盖跨区流——订阅 id 各自独立）。失败静默（下一次事件/
 * conversations() 兜底，同连接区口径）。
 */
internal suspend fun RemoteConversationStore.resyncForeignSessionsIndex(topicKey: String) {
    val subId = mutex.withLock { foreignSessionsSubscriptionIds[topicKey] } ?: return
    val watermark = mutex.withLock { foreignSessionsWatermarks[topicKey] }
    val fields = LinkedHashMap<String, JSONValue>()
    fields["subscriptionId"] = JSONValue.Str(subId)
    fields["base"] = watermark?.logEpoch?.let {
        JSONValue.Obj(
            mapOf(
                "logEpoch" to JSONValue.Str(it),
                "seq" to JSONValue.Int(watermark.seq),
            ),
        )
    } ?: JSONValue.Null
    fields["runtimePolicy"] = JSONValue.Str("existing-only")
    try {
        transport.call("zcode-agent", "resyncSessionsIndexV4", RPCValue.json(JSONValue.Obj(fields)))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // iOS `_ = try?` 同口径：resync 失败静默（丢帧自愈链的下一次触发兜底）
    }
}

/** 连接态守卫的 membership 刷新（事件路径用；store 未装配/异常不致命）。 */
internal suspend fun RemoteConversationStore.refreshTaskMembershipIfConnected(): Boolean {
    if (sessionsIndex == null) return false
    return try {
        refreshTaskMembership()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
}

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
internal suspend fun RemoteConversationStore.sendCommandImpl(
    type: String,
    sessionId: String?,
    payload: JSONValue,
    casRevision: Boolean = false,
    workspacePathOverride: String? = null,
    commandId: String? = null,
    timeout: kotlin.time.Duration = 30.seconds,
): JSONValue? {
    // CAS 类命令携当前 state 定位：baseRevision（state.revision）+ baseLogEpoch
    // （订阅水位——桌面校验两者必须同时在场，缺一必拒）。任一缺席 = cas null →
    // Factory 构造期拒发（client.casRevisionUnavailable 合成拒收回执，不空耗注定被拒的写）
    var cas: CasRevision? = null
    if (casRevision) {
        cas = mutex.withLock {
            val revision = conversationStateRevisions[sessionId ?: ""]
            val epoch = conversationWatermarks[sessionId ?: ""]?.logEpoch
            if (revision != null && epoch != null) CasRevision(revision, epoch) else null
        }
    }
    val target = workspaceTarget(sessionId, workspacePathOverride)
    val request = ConversationCommandRequest(
        type = type,
        sessionId = sessionId,
        payload = payload,
        casRevision = cas,
        workspacePath = target.first,
        workspaceIdentity = target.second,
        commandId = commandId ?: java.util.UUID.randomUUID().toString(),
    )
    val built: ConversationCommandFactory.Built = ConversationCommandFactory.build(
        request,
        clientId = clientId,
        issuedAt = System.currentTimeMillis(),
    ).fold(
        onSuccess = { it },
        onFailure = { error ->
            // 本地拒发：合成拒收回执走调用方既有失败呈现；schemaViolation 落 diag 供取证
            val rejection = error as? ConversationCommandFactory.Rejection
            if (rejection != null) {
                if (rejection.reasonCode == "client.schemaViolation") {
                    diag("diag.cmd.shape", "$type: ${rejection.message}")
                }
                return rejection.syntheticAck
            }
            return null
        },
    )
    return try {
        val ack = transport.call(
            "zcode-agent", "sendConversationCommandV4", RPCValue.json(built.outer),
            timeout = timeout,
        )
        ack.jsonValue?.let { json ->
            // 回执 revisionAtDecision 回填为最新 state revision（CAS 后续命令用）
            val sessionId0 = sessionId
            if (sessionId0 != null) {
                json["revisionAtDecision"]?.longValue()?.takeIf { it > 0 }?.let {
                    mutex.withLock { conversationStateRevisions[sessionId0] = it }
                }
            }
        }
        lastCommandError = ""
        ack.jsonValue
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // 写失败错误原文落地（§5-12：RPCError.message 服务端 fault 原文，禁静默吞成 nil）
        lastCommandError = (e as? RPCError)?.message ?: e.toString().take(300)
        diag("diag.cmd.err", "type=$type envErr=${e.toString().take(300)}")
        null
    }
}

/**
 * 携附件发送（P1-1）：attachments 非空时 sendText payload 附加 `attachments` 对象
 * 数组，元素键 `{ref, fileName, mime, bytes}`（B-1 web wire 同形）。requestedDelivery
 * 非空随 payload 下发（web delivery 枚举 startNow|queue|guide【实证】），null/空串
 * 不携键。modelSelection（P0 修复 2026-10-07）：draft 路径的会话前选择随首条
 * sendText 下发【实证·上游仓 command.ts sendText schema】。（iOS :2165-2174）
 */
internal suspend fun RemoteConversationStore.sendWithAttachmentsImpl(
    text: String,
    attachments: List<OutgoingAttachment>,
    requestedDelivery: String?,
    modelSelection: NewSessionModelSelection?,
    conversationId: String,
): Boolean = performSend(
    text = text,
    attachments = attachments,
    requestedDelivery = requestedDelivery,
    modelSelection = modelSelection,
    heldQueueDisposition = null,
    expectedHeldQueueItemIds = null,
    conversationId = conversationId,
)

/**
 * held 态确认重发（§11.2）：disposition ∈ clearQueueAndSend|keepQueueAndSend +
 * expectedHeldQueueItemIds（CLI 执行 clear/keep 前校验集合一致——
 * command.ts:78-95；stale 拒绝 guard.heldQueueConfirmationStale 同链再确认）。
 * （iOS :2180-2191）
 */
internal suspend fun RemoteConversationStore.sendHeldConfirmedImpl(
    text: String,
    attachments: List<OutgoingAttachment>,
    disposition: String,
    expectedHeldQueueItemIds: List<String>,
    requestedDelivery: String?,
    modelSelection: NewSessionModelSelection?,
    conversationId: String,
): Boolean = performSend(
    text = text,
    attachments = attachments,
    requestedDelivery = requestedDelivery,
    modelSelection = modelSelection,
    heldQueueDisposition = disposition,
    expectedHeldQueueItemIds = expectedHeldQueueItemIds,
    conversationId = conversationId,
)

/** 当前挂起队列条目 id 集（快照 state.queue.items[].queueItemId 宽容链）（iOS :2199-2206）。 */
internal suspend fun RemoteConversationStore.queueHeldItemIdsImpl(conversationId: String): List<String> {
    val items = mutex.withLock {
        snapshotState[conversationId]?.objectValue?.get("queue")
            ?.objectValue?.get("items")?.arrayValue
    } ?: return emptyList()
    return items.mapNotNull {
        it.objectValue?.get("queueItemId")?.stringValue
            ?: it.objectValue?.get("itemId")?.stringValue
            ?: it.objectValue?.get("id")?.stringValue
    }
}

/**
 * 乐观回显 + sendText 下发主体（iOS performSend :2208-2297 直译）。
 * 回显链：信封 commandId 前置生成并登记在途表（A12 幂等：重发不变——服务端
 * userInput 行 sourceCommandId 即它，精确消费依据）→ 本地回显 append →
 * **lastYieldedMessages 基线同步**（v1.32 教训：直发 append 不更新基线，后续
 * rebuild 差分以不含回显的陈旧 previous 比对成「纯尾部新增」只发 append，
 * ViewModel 里的回显永不撤除 → 双气泡；凡绕过 yieldMessageEvents 直发事件，
 * 基线必须同步）→ MessageAppended 事件。
 */
internal suspend fun RemoteConversationStore.performSend(
    text: String,
    attachments: List<OutgoingAttachment>,
    requestedDelivery: String?,
    modelSelection: NewSessionModelSelection?,
    heldQueueDisposition: String?,
    expectedHeldQueueItemIds: List<String>?,
    conversationId: String,
): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty() && attachments.isEmpty()) return false
    val echoId = "local-send-${java.util.UUID.randomUUID()}"
    // 信封 commandId 前置生成并登记到回显条目（A12 幂等：重发不变）
    val commandId = java.util.UUID.randomUUID().toString()
    val anchor = mutex.withLock { rows[conversationId]?.size ?: 0 }
    val echo = ChatMessage(
        id = echoId, role = MessageRole.user, text = trimmed,
        timestamp = System.currentTimeMillis(),
    )
    mutex.withLock {
        pendingLocalSends.getOrPut(conversationId) { LinkedHashMap() }[echoId] =
            PendingSend(text = trimmed, anchor = anchor, commandId = commandId)
        messages[conversationId] = (messages[conversationId] ?: emptyList()) + echo
        // 订阅方实收基线同步记账（2026-10-09 报障「刚发消息两条、重进一条」根因）
        lastYieldedMessages[conversationId] =
            (lastYieldedMessages[conversationId] ?: emptyList()) + echo
    }
    yieldToAll(ConversationEvent.MessageAppended(conversationId, echo))
    val payload = LinkedHashMap<String, JSONValue>()
    payload["text"] = JSONValue.Str(trimmed)
    if (!requestedDelivery.isNullOrEmpty()) {
        payload["requestedDelivery"] = JSONValue.Str(requestedDelivery)
    }
    if (modelSelection != null) {
        // 形同 firstInput.modelSelection（web U7e）：档位缺席时整个 options 略去
        val selectionPayload = LinkedHashMap<String, JSONValue>()
        selectionPayload["providerId"] = JSONValue.Str(modelSelection.providerId)
        selectionPayload["modelId"] = JSONValue.Str(modelSelection.modelId)
        if (modelSelection.reasoningLevel.isNotEmpty()) {
            selectionPayload["options"] = JSONValue.Obj(
                mapOf("reasoningLevel" to JSONValue.Str(modelSelection.reasoningLevel)),
            )
        }
        payload["modelSelection"] = JSONValue.Obj(selectionPayload)
    }
    if (attachments.isNotEmpty()) {
        // B-1：元素键 {ref, fileName, mime, bytes}（web wire 同形）
        payload["attachments"] = JSONValue.Arr(
            attachments.map { att ->
                JSONValue.Obj(
                    mapOf(
                        "ref" to JSONValue.Str(att.ref),
                        "fileName" to JSONValue.Str(att.fileName),
                        "mime" to JSONValue.Str(att.mime),
                        "bytes" to JSONValue.Int(att.bytes),
                    ),
                )
            },
        )
    }
    // held 确认重发载荷（§11.2：仅确认路径携带——常规发送不携）
    if (!heldQueueDisposition.isNullOrEmpty()) {
        payload["heldQueueDisposition"] = JSONValue.Str(heldQueueDisposition)
    }
    if (!expectedHeldQueueItemIds.isNullOrEmpty()) {
        payload["expectedHeldQueueItemIds"] = JSONValue.Arr(
            expectedHeldQueueItemIds.map { JSONValue.Str(it) },
        )
    }
    val ack = sendCommand(
        type = "sendText",
        sessionId = conversationId,
        payload = JSONValue.Obj(payload),
        commandId = commandId,
    )
    val rejection = sendTextRejectionText(ack)
    if (rejection != null) {
        // 未送达（连接断开/桌面拒收）：撤销乐观回显（在途表同步清除），下次重试
        // 不产生重影；拒因在案供 UI 错误行据实呈现（写面禁假成功 §5-12）
        mutex.withLock {
            pendingLocalSends[conversationId]?.remove(echoId)
            messages[conversationId] =
                (messages[conversationId] ?: emptyList()).filter { it.id != echoId }
            sendRejections[conversationId] = rejection
            // held 态识别（§11.2，session-flow.ts:41-45 + web SessionPane 同构）：
            // 缺 disposition / 确认过期 → 标记待确认，UI 弹「清空/保留并发送」
            val reason = CommandAck(ack).reasonCode
            heldQueuePending[conversationId] =
                reason == "heldQueueDispositionRequired" ||
                reason == "guard.heldQueueConfirmationStale"
        }
        yieldReplacedSyncingBaseline(conversationId)
        return false
    }
    mutex.withLock {
        sendRejections.remove(conversationId)
        heldQueuePending.remove(conversationId)
    }
    // 首条消息发出后桌面端会生成标题——登记兜底刷新窗口
    registerMetaRefreshIfNeeded(conversationId)
    // 投影 watchdog（P0-2，官方 expectAcceptedInputProjection 同构：
    // conversationProjectionStore.ts:1247-1274 sendText ACK 后 2s 投影静默 →
    // requestRecovery）：主动 same-sub 全量 resync 拉一次。幂等：行已增长即放弃。
    scheduleProjectionWatchdog(
        conversationId = conversationId,
        anchorRows = anchor + 1,
        commandId = commandId,
    )
    return true
}

/**
 * sendText 投影 watchdog（iOS :2305-2324 直译）：2s 后行数未越过锚点（服务端
 * userInput 行未达/快照未重放）→ 强制全量 resync 一次。队列感知（官方
 * conversationProjectionStore.ts:78-88 同构）：命中锚定 commandId 的 queue 条目
 * （sourceCommandId）也算收口——queue/guide 投递不产生行，不误触发 resync。
 */
internal fun RemoteConversationStore.scheduleProjectionWatchdog(conversationId: String, anchorRows: Int, commandId: String) {
    scope.launch {
        delay(RemoteConversationStore.WATCHDOG_DELAY_MS)
        val rowCount = mutex.withLock { rows[conversationId]?.size ?: 0 }
        if (rowCount >= anchorRows) return@launch
        val queued = mutex.withLock {
            snapshotState[conversationId]?.objectValue?.get("queue")
                ?.objectValue?.get("items")?.arrayValue
        } ?: emptyList()
        if (queued.any { it.objectValue?.get("sourceCommandId")?.stringValue == commandId }) {
            return@launch
        }
        val subId = mutex.withLock { conversationSubscriptionIds[conversationId] } ?: return@launch
        diag(
            "diag.watchdog.${conversationId.take(14)}",
            "sendText accepted 后 2s 投影静默（anchor=$anchorRows rows=$rowCount）→ resync",
        )
        forceFullResync(conversationId, subId)
    }
}

/**
 * 仅占位标题（"新会话"/空串）登记——桌面自动命名只发生在这类会话上；
 * 用户命名/已回填标题的会话不值得周期拉取。窗口 10min，15s 首试。
 */
internal suspend fun RemoteConversationStore.registerMetaRefreshIfNeeded(conversationId: String) {
    val currentTitle = sessionsIndex?.sessionSummaries()?.get(conversationId)?.title ?: ""
    if (currentTitle.isNotEmpty() && currentTitle != RemoteConversationStore.PLACEHOLDER_TITLE) return
    val now = nowMs()
    mutex.withLock {
        metaRefreshDeadline[conversationId] = now + RemoteConversationStore.META_REFRESH_WINDOW_MS
        metaRefreshNextTry[conversationId] = now + RemoteConversationStore.META_REFRESH_FIRST_TRY_MS
    }
}

/**
 * conversations() 前置调用：到期会话单区 listSessions 拉一次，字段级回填
 * 标题/预览/活跃时间（只改既有行不新增行——新增行归 sessions-index/bootstrap
 * 通道）。目标会话标题落定即注销；30s 重试至窗口（10min）过期。
 */
internal suspend fun RemoteConversationStore.refreshDueSessionMeta() {
    val index = sessionsIndex ?: return
    val due: List<Pair<String, Long>> = mutex.withLock {
        if (metaRefreshNextTry.isEmpty()) return
        metaRefreshNextTry.map { it.key to it.value }
    }
    val now = nowMs()
    for ((conversationId, nextTry) in due) {
        if (now < nextTry) continue
        val deadline = mutex.withLock { metaRefreshDeadline[conversationId] }
        if (deadline == null || now > deadline) {
            mutex.withLock {
                metaRefreshNextTry.remove(conversationId)
                metaRefreshDeadline.remove(conversationId)
            }
            continue
        }
        mutex.withLock { metaRefreshNextTry[conversationId] = now + RemoteConversationStore.META_REFRESH_RETRY_MS }
        val path = index.sessionSummaries()[conversationId]?.workspacePath ?: workspace.path
        val items: List<JSONValue> = try {
            val fields = LinkedHashMap<String, JSONValue>()
            fields["workspacePath"] = JSONValue.Str(path)
            val result = transport.call(
                "zcode-agent", "listSessions", RPCValue.json(JSONValue.Obj(fields)),
            )
            result.jsonValue?.arrayValue
                ?: result.jsonValue?.get("sessions")?.arrayValue
                ?: emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            continue // 到期未拉到：30s 后本方法再试；窗口过期静默放弃
        }
        val titleChanged = index.backfillSessionFields(items)
        if (conversationId in titleChanged) {
            mutex.withLock {
                metaRefreshNextTry.remove(conversationId)
                metaRefreshDeadline.remove(conversationId)
            }
        }
    }
}

/**
 * 停止当前 turn（任务页「停止」入口；RemoteTaskStore 委托至此，统一信封纪律）。
 * expectedForegroundExecutionId 竞态保护（2026-10-08 §11.3，
 * command.ts:144-147【实证·上游仓】）：来自 state.control.activeWorks——CLI 用它
 * 拒绝「会误杀后续无关执行的迟到 Stop」。best-effort：投影缺席则不带。
 */
internal suspend fun RemoteConversationStore.stopTurnImpl(sessionId: String): JSONValue? {
    val payload = LinkedHashMap<String, JSONValue>()
    val activeWorks = mutex.withLock {
        snapshotState[sessionId]?.objectValue?.get("control")
            ?.objectValue?.get("activeWorks")?.arrayValue
    } ?: emptyList()
    val execId = activeWorks.firstNotNullOfOrNull { work ->
        work.objectValue?.get("foregroundExecutionId")?.stringValue?.takeIf { it.isNotEmpty() }
    }
    if (execId != null) {
        payload["expectedForegroundExecutionId"] = JSONValue.Str(execId)
    }
    return sendCommand("stop", sessionId, JSONValue.Obj(payload))
}

/**
 * 提问应答：解析最新 userInput/elicitation 类挂起交互 → resolveInteraction
 * （interactionId + answer 对象）。A-3 修正：answer 恒为对象——提问族 `{freeText}`
 * （web 实证 bundle：answer schema，裸字符串被 zod expected object 拒）；
 * 无挂起交互则静默（无对象可应答）。（iOS :2424-2433）
 */
internal suspend fun RemoteConversationStore.answerQuestionImpl(reply: String, conversationId: String, questionId: String) {
    val trimmed = reply.trim()
    if (trimmed.isEmpty()) return
    val interaction = currentPendingInteraction(
        conversationId, listOf("userInput", "elicitation", "question"),
    ) ?: return
    resolveInteractionRaw(
        conversationId,
        interaction.id,
        JSONValue.Obj(mapOf("freeText" to JSONValue.Str(trimmed))),
    )
}

/**
 * 交互应答信封下发：resolveInteraction（interactionId + answer）。
 * A-3 修正：answer 恒为对象按交互族分形（权限 {optionId} / 计划 {action,…} /
 * 提问 {freeText}|{optionId}）由调用方构造；payload 恒 {interactionId, answer}
 * 两键（无顶层平铺——approved/scope/text 是 wire 不存在的键）。（iOS :3026-3033）
 */
internal suspend fun RemoteConversationStore.resolveInteractionRawImpl(
    conversationId: String,
    interactionId: String,
    answer: JSONValue,
): JSONValue? = sendCommand(
    type = "resolveInteraction",
    sessionId = conversationId,
    payload = JSONValue.Obj(
        linkedMapOf(
            "interactionId" to JSONValue.Str(interactionId),
            "answer" to answer,
        ),
    ),
)

/**
 * 挂起交互「稍后处理」（审批卡第三动作；D13a 2026-11-25 与 iOS 对齐）。payload
 * {interactionId}【宽容：键名照 resolveInteraction 实证先例，命令本体/回执/桌面
 * 重提醒行为未取证——iOS RemoteConversationStore.swift:4779 同形】。非 CAS
 * （不在 commandsRequiringBaseRevision 词表）普通信封直发；调用方按 CommandAck
 * 三态呈现（写面禁假成功 §5-12）。
 */
internal suspend fun RemoteConversationStore.snoozeInteractionAutoResolutionImpl(
    conversationId: String,
    interactionId: String,
): JSONValue? = sendCommand(
    type = "snoozeInteractionAutoResolution",
    sessionId = conversationId,
    payload = JSONValue.Obj(
        linkedMapOf("interactionId" to JSONValue.Str(interactionId)),
    ),
)

/**
 * 新建会话（去重入口）：同 (标题, 目录, 执行端, 模型选择) 的并发创建合并为一次
 * createSession 下发、共享同一结果（A12 防双写——超时等待窗内重复点按曾产生
 * 多份桌面会话）。真实流程在 [performCreateConversation]；请求完成后即出去重窗
 * （完成后再次提交 = 用户有意的重试，不拦）。
 */
internal suspend fun RemoteConversationStore.createConversationImpl(
    title: String,
    directory: String,
    executor: ExecutorKind,
    modelSelection: NewSessionModelSelection?,
): Conversation {
    val trimmed = title.trim()
    val trimmedDirectory = directory.trim()
    val dedupKey = listOf(
        trimmed,
        trimmedDirectory,
        executor.name,
        modelSelection?.providerId ?: "",
        modelSelection?.modelId ?: "",
        modelSelection?.reasoningLevel ?: "",
    ).joinToString("\u001F")
    mutex.withLock { inFlightCreates[dedupKey] }?.let { existing -> return existing.await() }
    val deferred = CompletableDeferred<Conversation>()
    val registered = mutex.withLock {
        val existing = inFlightCreates[dedupKey]
        if (existing != null) {
            existing
        } else {
            inFlightCreates[dedupKey] = deferred
            null
        }
    }
    if (registered != null) return registered.await()
    try {
        val conversation = performCreateConversation(
            title = title,
            directory = directory,
            executor = executor,
            modelSelection = modelSelection,
        )
        deferred.complete(conversation)
        return conversation
    } catch (t: Throwable) {
        deferred.completeExceptionally(t)
        throw t
    } finally {
        mutex.withLock { inFlightCreates.remove(dedupKey) }
    }
}

/**
 * 新建会话实体流程：标题/首条指令非空时以 createSession+firstInput 一次下发
 * （桌面端立即开跑首条 turn，边界内允许）——**§7.6 否定性结论：本地凭空 sessionId
 * 的 draft 后发 sendText 收 proto.sessionNotFound，首发必须走本主路径**；
 * 标题为空时保持 draft 空会话 + promoteDeferredDraftSession 转正写。
 * modelSelection 非空随 firstInput.modelSelection 下发（形同 web U7e：
 * {providerId, modelId, options:{reasoningLevel}}，档位缺席略去 options）。
 * 失败如实上屏（空 id Conversation + lastCreateFailureText 原文——凭空 UUID()
 * 假成功已废除）。**不做超时自动重发**（写命令，回执丢失场景重发有双创建风险）。
 */
internal suspend fun RemoteConversationStore.performCreateConversation(
    title: String,
    directory: String,
    executor: ExecutorKind,
    modelSelection: NewSessionModelSelection?,
): Conversation {
    val trimmed = title.trim()
    val trimmedDirectory = directory.trim()
    val displayTitle = trimmed.ifEmpty { RemoteConversationStore.PLACEHOLDER_TITLE }
    val payload = LinkedHashMap<String, JSONValue>()
    // 项 2：directory 参数承载项目层选择 → createSession workspaceId；空回退连接 workspace
    payload["workspaceId"] = JSONValue.Str(trimmedDirectory.ifEmpty { workspace.path })
    if (trimmed.isNotEmpty()) {
        var selectionPayload: LinkedHashMap<String, JSONValue>? = null
        if (modelSelection != null) {
            // providerId/modelId trim 非空（上游 providerId min(1)【实证·上游仓 command.ts:211
            // + createSession strict schema】——空串/空白必被桌面拒，本地拦截禁裸发 §5-12）
            val providerId = modelSelection.providerId.trim()
            val modelId = modelSelection.modelId.trim()
            if (providerId.isEmpty() || modelId.isEmpty()) {
                lastCreateFailure = "模型选择不完整（provider/model 为空）· 请重新选择模型后再创建"
                return Conversation(
                    id = "",
                    title = displayTitle,
                    summary = "",
                    directory = directory,
                    updatedAt = System.currentTimeMillis(),
                )
            }
            selectionPayload = LinkedHashMap<String, JSONValue>()
            selectionPayload["providerId"] = JSONValue.Str(providerId)
            selectionPayload["modelId"] = JSONValue.Str(modelId)
            val reasoningLevel = modelSelection.reasoningLevel.trim()
            if (reasoningLevel.isNotEmpty()) {
                selectionPayload["options"] = JSONValue.Obj(
                    mapOf("reasoningLevel" to JSONValue.Str(reasoningLevel)),
                )
            }
        }
        val firstInput = LinkedHashMap<String, JSONValue>()
        firstInput["text"] = JSONValue.Str(trimmed)
        if (selectionPayload != null) {
            // 形同 web U7e：{providerId, modelId, options:{reasoningLevel}}，档位缺席略去 options
            firstInput["modelSelection"] = JSONValue.Obj(selectionPayload)
        }
        payload["firstInput"] = JSONValue.Obj(firstInput)
    }
    val ack = sendCommand(
        type = "createSession",
        sessionId = null, // A1：createSession 信封 sessionId=null，键恒在场
        payload = JSONValue.Obj(payload),
        // 信封 workspacePath 与 workspaceId 同源（web 同构：create 在目标 workspace 里建）
        workspacePathOverride = trimmedDirectory.ifEmpty { null },
        // 创建为重命令（桌面携 firstInput 立即开跑首条 turn）：60s 专项预算
        timeout = RemoteConversationStore.CREATE_SESSION_TIMEOUT,
    )
    val sessionId = ack?.get("result")?.objectValue?.get("sessionId")?.stringValue
        ?: ack?.get("sessionId")?.stringValue
    if (sessionId.isNullOrEmpty()) {
        // createSession 被拒/未送达：如实失败（上游 schema strict——firstInput 载荷
        // 任一键不合形即整条拒收）。拒因原文上屏（§5-12）
        lastCreateFailure = if (ack != null) {
            CommandAck(ack).failureText
                ?: "桌面端回执缺少 sessionId（创建被拒，请检查模型选择后重试）"
        } else {
            val transportError = lastCommandError.trim()
            if (transportError.contains("超时")) {
                // 超时专属口径：请求可能已在桌面端落地（回执未归）——指引查列表不纵容重试
                "创建请求超时 · 桌面端可能仍在处理，可稍后在会话列表查看，请勿连续重试"
            } else if (transportError.isEmpty()) {
                "创建请求未送达 · 连接中断或桌面端拒收"
            } else {
                "创建请求未送达 · $transportError"
            }
        }
        return Conversation(
            id = "",
            title = displayTitle,
            summary = "",
            directory = directory,
            updatedAt = System.currentTimeMillis(),
        )
    }
    lastCreateFailure = ""
    lastCommandError = ""
    // 新会话即刻入 sessions 表——否则列表一重载新建行就消失，直到桌面
    // sessions-index 推送才回来（真机报障「新建会话后找不到」）
    sessionsIndex?.upsertLocalSession(
        SessionSummary(
            sessionId = sessionId,
            title = displayTitle,
            phase = if (trimmed.isEmpty()) "draft" else "running",
            lastActivityAt = System.currentTimeMillis(),
            workspacePath = trimmedDirectory.ifEmpty { workspace.path },
        ),
    )
    if (trimmed.isEmpty()) {
        // draft 空会话：promote 转正写 task index，重启后不丢（失败静默——draft 语义保留可重建）
        val fields = LinkedHashMap<String, JSONValue>()
        fields["sessionId"] = JSONValue.Str(sessionId)
        promoteDraftSession(fields)
    }
    val conversation = Conversation(
        id = sessionId,
        title = displayTitle,
        summary = if (trimmed.isEmpty()) "空会话 · 可在输入框发起首条任务" else "已发送首条指令 · 桌面端执行中",
        directory = directory,
        updatedAt = System.currentTimeMillis(),
        isRunning = trimmed.isNotEmpty(),
    )
    yieldToAll(ConversationEvent.ConversationUpdated(conversation))
    yieldConversationsReplaced()
    return conversation
}

internal suspend fun RemoteConversationStore.promoteDraftSession(fields: LinkedHashMap<String, JSONValue>) {
    try {
        transport.call("zcode-session", "promoteDeferredDraftSession", RPCValue.json(JSONValue.Obj(fields)))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // iOS `_ = try?` 同口径
    }
}

/** 列表全量替换事件（本 store 侧投影源 = sessionsIndex；iOS yieldConversationsReplaced 同名）。 */
internal suspend fun RemoteConversationStore.yieldConversationsReplaced() {
    val list = sessionsIndex?.currentConversations() ?: emptyList()
    yieldToAll(ConversationEvent.ConversationsReplaced(list))
}

/**
 * 标记未读（P1-5）：本地置位 + setTaskUnread unread:true。写失败**回滚本地置位**
 * + 拒因上屏（写面禁静默 §5-12；回滚=可见失败，下次快照真置位会再同步）。
 * 寻址：zcode-task 行级写按行归属 workspace（workspaceTarget；iOS taskWriteTarget
 * 的 archivedTaskWorkspaces/bootstrapWorkspaces 反查段挂归档批次——非归档行同语义）。
 */
internal suspend fun RemoteConversationStore.markUnreadImpl(conversationId: String) {
    sessionsIndex?.let { index ->
        index.unreadFlags = index.unreadFlags + (conversationId to true)
        yieldConversationsReplaced()
    }
    val target = workspaceTarget(conversationId, null)
    val fields = LinkedHashMap<String, JSONValue>()
    fields["taskId"] = JSONValue.Str(conversationId)
    fields["workspacePath"] = JSONValue.Str(target.first)
    val identity = target.second
    if (!identity.isNullOrEmpty()) {
        fields["workspaceIdentity"] = JSONValue.Str(identity)
    }
    fields["unread"] = JSONValue.Bool(true)
    try {
        transport.call("zcode-task", "setTaskUnread", RPCValue.json(JSONValue.Obj(fields)))
        lastTaskWriteFailure = ""
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        sessionsIndex?.let { index ->
            index.unreadFlags = index.unreadFlags - conversationId
            yieldConversationsReplaced()
        }
        lastTaskWriteFailure = RemoteSessionsIndexStore.loadFailureText("标记未读", e)
    }
}

/**
 * 删除任务（桌面失败任务「清理」同口径；iOS :3250-3268 直译——此前协议只有
 * 默认空实现恒 false，「清理」在连接态是假失败）。wire = zcode-task deleteTask
 * {taskId, workspacePath, workspaceIdentity?}（行归属统一寻址同 setTaskUnread）。
 */
internal suspend fun RemoteConversationStore.deleteTaskImpl(conversationId: String): Boolean {
    val target = workspaceTarget(conversationId, null)
    val fields = LinkedHashMap<String, JSONValue>()
    fields["taskId"] = JSONValue.Str(conversationId)
    fields["workspacePath"] = JSONValue.Str(target.first)
    val identity = target.second
    if (!identity.isNullOrEmpty()) {
        fields["workspaceIdentity"] = JSONValue.Str(identity)
    }
    return try {
        transport.call("zcode-task", "deleteTask", RPCValue.json(JSONValue.Obj(fields)))
        lastTaskWriteFailure = ""
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        lastTaskWriteFailure = RemoteSessionsIndexStore.loadFailureText("删除", e)
        false
    }
}

/**
 * 已读清零：本地清零 + setTaskUnread（compare-and-clear 防并发覆盖；失败不回滚
 * ——未读态会在下一次快照/增量恢复，本地清零无破坏性）。（iOS :2768-2782）
 * 【偏差】iOS 同时清零 summary 的 pending 计数（badge 数据源）——计数在
 * RemoteSessionsIndexStore 合并表内由帧面投影，本批不动表（挂列表批次）。
 */
internal suspend fun RemoteConversationStore.markReadImpl(conversationId: String) {
    sessionsIndex?.let { index ->
        index.unreadFlags = index.unreadFlags - conversationId
        yieldConversationsReplaced()
    }
    val target = workspaceTarget(conversationId, null)
    val fields = LinkedHashMap<String, JSONValue>()
    fields["taskId"] = JSONValue.Str(conversationId)
    fields["workspacePath"] = JSONValue.Str(target.first)
    target.second?.takeIf { it.isNotEmpty() }?.let { fields["workspaceIdentity"] = JSONValue.Str(it) }
    fields["unread"] = JSONValue.Bool(false)
    try {
        transport.call("zcode-task", "setTaskUnread", RPCValue.json(JSONValue.Obj(fields)))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // iOS `_ = try?` 同口径（compare-and-clear 无破坏性）
    }
}

/**
 * CAS 命令发送 + stale 三段收敛自愈（官方 sendHostCasCommandV4 探测-收敛循环镜像；
 * iOS :3879-3901 直译）。**前置公共步已内建**（2026-10-07 重构下沉）：revision 缺失
 * 先 resync+轮询——pauseGoal/retryTurn 曾漏接导致冷启动首击必撞本地拒发门（P1③）。
 * commandId 全程不变（A12 幂等：上游同 (sessionId, commandId) 重试回放 duplicate，
 * 不构成双写）。
 *
 * 三段（探针实证 + 用户报障「胶囊切换都不行」活跃会话兜底）：
 * ① 首发必撞 stale（活跃会话 revision 持续前进，diag.wf.control.ui 实证
 *    revisionAtDecision=12119）→ stale 回执自带最新 revisionAtDecision（sendCommand
 *    已回填）→ ② 原样重发一次即命中 → ③ 重发仍 stale（重发窗口内 revision 又前进）
 *    → 清 revision 缓存 + 全量 resync 取权威 revision + 轮询等待后末次重发。
 */
internal suspend fun RemoteConversationStore.sendCASWithRetry(
    type: String,
    sessionId: String,
    payload: JSONValue,
): JSONValue? {
    ensureStateRevision(sessionId)
    val commandId = java.util.UUID.randomUUID().toString()
    var ack = sendCommand(type, sessionId, payload, casRevision = true, commandId = commandId)
    if (CommandAck(ack).status != "stale") return ack
    // ② 原样重发（同 commandId，A12；第一段 stale 的 revisionAtDecision 已回填 baseRevision）
    ack = sendCommand(type, sessionId, payload, casRevision = true, commandId = commandId)
    if (CommandAck(ack).status != "stale") return ack
    // ③ 末段自愈：清缓存 → resync 取权威 revision → 轮询就绪 → 末次重发（同 commandId）。
    // 直发 forceFullResyncForPending（本 store triggerResync 无 iOS 5s 节流——节流会把
    // 连续 CAS 场景的 ensureStateRevision 吞成纯等待，revision 永远等不到；iOS 原文
    // ensureStateRevision 注释同口径，Android 版无节流、行为强于 iOS）
    mutex.withLock { conversationStateRevisions.remove(sessionId) }
    triggerResync(sessionId)
    ensureStateRevision(sessionId)
    return sendCommand(type, sessionId, payload, casRevision = true, commandId = commandId)
}

/**
 * CAS 前置公共步（iOS :3910-3923 直译）：revision 缺失（冷启动刚进会话/快照未带
 * state）先 resync 拉带 state 的快照并轮询等待（帧异步，固定 0.9s 曾不够）。
 * 探针实证：队列命令缺此步时冷启动首击必被拒（"CAS commands require
 * baseRevision and baseLogEpoch"）。等待中段（第 5 轮）再补发一次 resync
 * （首包快照与 resync 帧竞态的双保险）。
 */
internal suspend fun RemoteConversationStore.ensureStateRevision(conversationId: String) {
    if (mutex.withLock { conversationStateRevisions[conversationId] != null }) return
    mutex.withLock { conversationSubscriptionIds[conversationId] }?.let { subId ->
        forceFullResync(conversationId, subId)
    }
    for (round in 0 until 10) {
        if (mutex.withLock { conversationStateRevisions[conversationId] != null }) break
        delay(RemoteConversationStore.STATE_REVISION_POLL_MS)
        if (round == 4 && mutex.withLock { conversationStateRevisions[conversationId] == null }) {
            mutex.withLock { conversationSubscriptionIds[conversationId] }?.let { subId ->
                forceFullResync(conversationId, subId)
            }
        }
    }
}

/**
 * 排队队列只读投影（state.queue：{items:[{queueItemId, text, delivery{admitted}}],
 * autoDrain}；nil = 无排队）（iOS :3851-3869 直译；条目 id/text 宽容键组同序）。
 */
internal suspend fun RemoteConversationStore.queueInfoImpl(conversationId: String): ConversationQueueInfo? {
    val queue = mutex.withLock { snapshotState[conversationId]?.objectValue?.get("queue") }
        ?: return null
    if (queue.isNull) return null
    val d = queue.objectValue ?: return null
    val items = (d["items"]?.arrayValue ?: emptyList()).mapNotNull { item ->
        val o = item.objectValue ?: return@mapNotNull null
        val id = o["queueItemId"]?.stringValue
            ?: o["itemId"]?.stringValue
            ?: o["id"]?.stringValue
            ?: return@mapNotNull null
        val text = o["text"]?.stringValue
            ?: o["inputText"]?.stringValue
            ?: o["newText"]?.stringValue
            ?: ""
        val admitted = o["delivery"]?.objectValue?.get("admitted")?.stringValue
        val kind = o["kind"]?.stringValue ?: o["type"]?.stringValue
        val isCompact = kind == "compact"
        val displayText = if (text.isEmpty() && isCompact) "/compact" else text
        val attachmentNames = (o["attachments"]?.arrayValue ?: emptyList()).mapNotNull { att ->
            val obj = att.objectValue
            obj?.get("fileName")?.stringValue
                ?: obj?.get("name")?.stringValue
                ?: obj?.get("filename")?.stringValue
                ?: obj?.get("path")?.stringValue?.substringAfterLast('/')
        }
        val lockObj = o["editLock"]?.objectValue
        val lockEditorId = lockObj?.get("editorId")?.stringValue
        val lockClientId = lockObj?.get("clientId")?.stringValue
        val editLock = if (!lockEditorId.isNullOrEmpty() && !lockClientId.isNullOrEmpty()) {
            QueueEditLock(
                editorId = lockEditorId,
                clientId = lockClientId,
                inputOrigin = lockObj["inputOrigin"]?.stringValue,
            )
        } else {
            null
        }
        RemoteQueueItem(
            id = id,
            text = displayText,
            admitted = admitted,
            isCompact = isCompact,
            attachmentNames = attachmentNames,
            editLock = editLock,
        )
    }
    if (items.isEmpty()) return null
    return ConversationQueueInfo(
        items = items,
        autoDrain = d["autoDrain"]?.boolValue ?: true,
        pauseReason = d["pauseReason"]?.stringValue,
    )
}

/** 队列条目文本编辑（command.ts:289-298, 418-419：已移出 CAS 词表，普通信封下发，支持 editorId 编辑锁）。 */
internal suspend fun RemoteConversationStore.editQueueItemImpl(
    conversationId: String,
    queueItemId: String,
    newText: String,
    editorId: String? = null,
): JSONValue? {
    val payload = LinkedHashMap<String, JSONValue>()
    payload["queueItemId"] = JSONValue.Str(queueItemId)
    payload["newText"] = JSONValue.Str(newText)
    if (!editorId.isNullOrEmpty()) {
        payload["editorId"] = JSONValue.Str(editorId)
    }
    return sendCommand(
        "editQueueItem",
        sessionId = conversationId,
        payload = JSONValue.Obj(payload),
    )
}

internal suspend fun RemoteConversationStore.lockQueueItemEditImpl(
    conversationId: String,
    queueItemId: String,
    editorId: String,
): JSONValue? = sendCommand(
    "lockQueueItemEdit",
    sessionId = conversationId,
    payload = JSONValue.Obj(
        mapOf(
            "queueItemId" to JSONValue.Str(queueItemId),
            "editorId" to JSONValue.Str(editorId),
        ),
    ),
)

internal suspend fun RemoteConversationStore.releaseQueueItemEditImpl(
    conversationId: String,
    queueItemId: String,
): JSONValue? = sendCommand(
    "releaseQueueItemEdit",
    sessionId = conversationId,
    payload = JSONValue.Obj(mapOf("queueItemId" to JSONValue.Str(queueItemId))),
)

internal suspend fun RemoteConversationStore.createSelectionSideSessionImpl(
    conversationId: String,
    firstInputText: String,
): String? {
    val ack = sendCommand(
        "createSelectionSideSession",
        sessionId = conversationId,
        payload = JSONValue.Obj(
            mapOf("firstInput" to JSONValue.Obj(mapOf("text" to JSONValue.Str(firstInputText)))),
        ),
    )
    val result = ack?.get("result")?.objectValue ?: return null
    if (result["type"]?.stringValue != "createSelectionSideSession") return null
    return result["sessionId"]?.stringValue
}

internal suspend fun RemoteConversationStore.compactImpl(
    conversationId: String,
    modelSelection: NewSessionModelSelection? = null,
): JSONValue? {
    val payload = LinkedHashMap<String, JSONValue>()
    if (modelSelection != null && modelSelection.providerId.trim().isNotEmpty() && modelSelection.modelId.trim().isNotEmpty()) {
        val sel = LinkedHashMap<String, JSONValue>()
        sel["providerId"] = JSONValue.Str(modelSelection.providerId.trim())
        sel["modelId"] = JSONValue.Str(modelSelection.modelId.trim())
        val reasoning = modelSelection.reasoningLevel.trim()
        if (reasoning.isNotEmpty()) {
            sel["options"] = JSONValue.Obj(mapOf("reasoningLevel" to JSONValue.Str(reasoning)))
        }
        payload["modelSelection"] = JSONValue.Obj(sel)
    }
    return sendCommand("compact", sessionId = conversationId, payload = JSONValue.Obj(payload))
}

internal suspend fun RemoteConversationStore.sendGoalCommandImpl(
    conversationId: String,
    text: String,
): JSONValue? = sendCommand(
    "sendGoalCommand",
    sessionId = conversationId,
    payload = JSONValue.Obj(mapOf("text" to JSONValue.Str(text))),
)

internal suspend fun RemoteConversationStore.cancelWorkImpl(
    conversationId: String,
    workId: String,
): JSONValue? = sendCommand(
    "cancelBackgroundWork",
    sessionId = conversationId,
    payload = JSONValue.Obj(mapOf("workId" to JSONValue.Str(workId))),
)

internal suspend fun RemoteConversationStore.stopSubagentImpl(
    conversationId: String,
    taskId: String,
    executionId: String,
): JSONValue? {
    if (taskId.isEmpty() || executionId.isEmpty()) return null
    return sendCommand(
        "stopSubagent",
        sessionId = conversationId,
        payload = JSONValue.Obj(
            mapOf(
                "taskId" to JSONValue.Str(taskId),
                "executionId" to JSONValue.Str(executionId),
            ),
        ),
    )
}

internal suspend fun RemoteConversationStore.resumeWorkflowRunImpl(
    conversationId: String,
    workId: String,
    name: String?,
): JSONValue? {
    val payload = LinkedHashMap<String, JSONValue>()
    payload["workId"] = JSONValue.Str(workId)
    if (!name.isNullOrEmpty()) payload["name"] = JSONValue.Str(name)
    return sendCommand("resumeWorkflowRun", sessionId = conversationId, payload = JSONValue.Obj(payload))
}

internal suspend fun RemoteConversationStore.amendWorkflowRunSettingsImpl(
    conversationId: String,
    workId: String,
    subagentModel: OptionalArg<String>?,
    maxConcurrency: OptionalArg<Int>?,
): JSONValue? {
    val payload = LinkedHashMap<String, JSONValue>()
    payload["workId"] = JSONValue.Str(workId)
    if (subagentModel != null) {
        payload["subagentModel"] = subagentModel.value?.let { JSONValue.Str(it) } ?: JSONValue.Null
    }
    if (maxConcurrency != null) {
        payload["maxConcurrency"] = maxConcurrency.value?.let { JSONValue.Int(it) } ?: JSONValue.Null
    }
    return sendCommand("amendWorkflowRunSettings", sessionId = conversationId, payload = JSONValue.Obj(payload))
}

internal suspend fun RemoteConversationStore.startSavedWorkflowImpl(
    conversationId: String?,
    name: String,
    scope: String?,
    args: Map<String, JSONValue>?,
): JSONValue? {
    val payload = LinkedHashMap<String, JSONValue>()
    payload["name"] = JSONValue.Str(name)
    if (!scope.isNullOrEmpty()) payload["scope"] = JSONValue.Str(scope)
    if (!args.isNullOrEmpty()) payload["args"] = JSONValue.Obj(args)
    if (!conversationId.isNullOrEmpty()) {
        return sendCommand("startSavedWorkflow", sessionId = conversationId, payload = JSONValue.Obj(payload))
    }
    // 【实证·上游仓 useSavedWorkflowLauncher.ts:159-214】先 createSession 建空会话，再向该
    // sessionId 发 startSavedWorkflow；启动被拒或未送达时尽力 deleteSession 回收空会话。
    val wsPath = workspace.path.trim()
    if (wsPath.isEmpty()) {
        return JSONValue.Obj(
            mapOf(
                "status" to JSONValue.Str("rejected"),
                "reasonCode" to JSONValue.Str("client.missingWorkspace"),
                "message" to JSONValue.Str("当前工作区路径为空，无法创建工作流会话"),
            ),
        )
    }
    val createAck = sendCommand(
        type = "createSession",
        sessionId = null,
        payload = JSONValue.Obj(mapOf("workspaceId" to JSONValue.Str(wsPath))),
        timeout = RemoteConversationStore.CREATE_SESSION_TIMEOUT,
    ) ?: return null
    if (CommandAck(createAck).isFailure) return createAck
    val createdSessionId = createAck["result"]?.objectValue?.get("sessionId")?.stringValue
        ?: createAck["result"]?.objectValue?.get("session")?.objectValue?.get("sessionId")?.stringValue
        ?: createAck["sessionId"]?.stringValue
    if (createdSessionId.isNullOrEmpty()) {
        return JSONValue.Obj(
            mapOf(
                "status" to JSONValue.Str("rejected"),
                "reasonCode" to JSONValue.Str("client.missingSessionId"),
                "message" to JSONValue.Str("createSession 回执缺少 sessionId"),
            ),
        )
    }
    val startAck = sendCommand(
        type = "startSavedWorkflow",
        sessionId = createdSessionId,
        payload = JSONValue.Obj(payload),
    )
    if (startAck == null || CommandAck(startAck).isFailure) {
        sendCommand(
            type = "deleteSession",
            sessionId = createdSessionId,
            payload = JSONValue.Obj(emptyMap()),
        )
        return startAck
    }
    sessionsIndex?.upsertLocalSession(
        SessionSummary(
            sessionId = createdSessionId,
            title = name,
            phase = "running",
            lastActivityAt = System.currentTimeMillis(),
            workspacePath = wsPath,
        ),
    )
    yieldConversationsReplaced()
    val ackObj = startAck.objectValue
    if (ackObj != null) {
        val enriched = LinkedHashMap(ackObj)
        enriched["sessionId"] = JSONValue.Str(createdSessionId)
        val resultObj = enriched["result"]?.objectValue
        if (resultObj != null && !resultObj.containsKey("sessionId")) {
            val enrichedResult = LinkedHashMap(resultObj)
            enrichedResult["sessionId"] = JSONValue.Str(createdSessionId)
            enriched["result"] = JSONValue.Obj(enrichedResult)
        }
        return JSONValue.Obj(enriched)
    }
    return startAck
}

internal suspend fun RemoteConversationStore.forkConversationImpl(
    conversationId: String,
    explicitRowId: Int? = null,
    explicitEntityId: String? = null,
): String? {
    val cursor: Pair<Int, String>? = if (explicitRowId != null && !explicitEntityId.isNullOrEmpty()) {
        explicitRowId to explicitEntityId
    } else {
        mutex.withLock {
            val table = rows[conversationId]
            table?.keys?.sorted()?.reversed()?.firstNotNullOfOrNull { rid ->
                val eid = table[rid]?.json?.objectValue?.get("entityId")?.stringValue
                if (!eid.isNullOrEmpty()) rid to eid else null
            }
        }
    }
    if (cursor != null) {
        val ack = sendCASWithRetry(
            "forkAssistant",
            sessionId = conversationId,
            payload = JSONValue.Obj(
                mapOf(
                    "target" to JSONValue.Obj(
                        mapOf(
                            "rowId" to JSONValue.Int(cursor.first),
                            "entityId" to JSONValue.Str(cursor.second),
                        ),
                    ),
                ),
            ),
        )
        val result = ack?.get("result")?.objectValue ?: return null
        if (result["type"]?.stringValue != "forkAssistant") return null
        return result["sessionId"]?.stringValue
    }
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, conversationId)
    return try {
        val res = transport.call("zcode-agent", "forkAssistant", RPCValue.json(JSONValue.Obj(fields)))
        val v = res.jsonValue
        v?.get("result")?.objectValue?.get("sessionId")?.stringValue
            ?: v?.get("sessionId")?.stringValue
            ?: v?.get("result")?.objectValue?.get("id")?.stringValue
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

private suspend fun RemoteConversationStore.workspaceHookReviewPayload(conversationId: String): Map<String, JSONValue>? {
    val interaction = mutex.withLock {
        currentPendingInteractionLocked(conversationId, listOf("workspaceHookReview"))
    } ?: return null
    return interaction.objectValue?.get("payload")?.objectValue ?: interaction.objectValue
}

private suspend fun RemoteConversationStore.hookReviewCommandPayload(
    conversationId: String,
    interactionId: String?,
    extra: Map<String, JSONValue>,
): JSONValue? {
    val cached = workspaceHookReviewPayload(conversationId) ?: return null
    val base = LinkedHashMap<String, JSONValue>()
    for (key in listOf(
        "sessionId", "taskId", "runId", "remoteSessionId", "workspaceIdentity",
        "bundleDigest", "reviewFlowId", "generation", "interactionId",
    )) {
        val value = cached[key]
        if (value != null && !value.isNull) {
            base[key] = value
        }
    }
    if (!base.containsKey("sessionId")) base["sessionId"] = JSONValue.Str(conversationId)
    if (!base.containsKey("interactionId") && !interactionId.isNullOrEmpty()) {
        base["interactionId"] = JSONValue.Str(interactionId)
    }
    base.putAll(extra)
    return JSONValue.Obj(base)
}

internal suspend fun RemoteConversationStore.respondWorkspaceHookReviewImpl(
    conversationId: String,
    reviewItemIds: List<String>,
): JSONValue? {
    if (reviewItemIds.isEmpty()) return null
    val interactionId = workspaceHookReviewPayload(conversationId)?.get("interactionId")?.stringValue
    val payload = hookReviewCommandPayload(
        conversationId,
        interactionId,
        mapOf(
            "decision" to JSONValue.Obj(
                mapOf(
                    "action" to JSONValue.Str("trust_selected"),
                    "reviewItemIds" to JSONValue.Arr(reviewItemIds.map { JSONValue.Str(it) }),
                ),
            ),
        ),
    ) ?: return null
    return sendCommand("respondWorkspaceHookReview", sessionId = conversationId, payload = payload)
}

internal suspend fun RemoteConversationStore.requestWorkspaceHookReviewImpl(conversationId: String): JSONValue? {
    val base = workspaceHookReviewPayload(conversationId) ?: return null
    val payload = LinkedHashMap<String, JSONValue>()
    payload["sessionId"] = JSONValue.Str(conversationId)
    base["remoteSessionId"]?.stringValue?.takeIf { it.isNotEmpty() }?.let { payload["remoteSessionId"] = JSONValue.Str(it) }
    base["workspaceIdentity"]?.stringValue?.takeIf { it.isNotEmpty() }?.let { payload["workspaceIdentity"] = JSONValue.Str(it) }
    val digest = base["bundleDigest"]?.stringValue?.takeIf { it.isNotEmpty() } ?: return null
    payload["bundleDigest"] = JSONValue.Str(digest)
    return sendCommand("requestWorkspaceHookReview", sessionId = conversationId, payload = JSONValue.Obj(payload))
}

internal suspend fun RemoteConversationStore.toggleWorkspaceHookReviewItemImpl(
    conversationId: String,
    reviewItemId: String,
    enabled: Boolean,
): JSONValue? {
    if (reviewItemId.isEmpty()) return null
    val payload = hookReviewCommandPayload(
        conversationId,
        null,
        mapOf("reviewItemId" to JSONValue.Str(reviewItemId), "enabled" to JSONValue.Bool(enabled)),
    ) ?: return null
    return sendCommand("toggleWorkspaceHookReviewItem", sessionId = conversationId, payload = payload)
}

internal suspend fun RemoteConversationStore.revokeWorkspaceHookTrustImpl(
    conversationId: String,
    reviewItemIds: List<String>,
): JSONValue? {
    if (reviewItemIds.isEmpty()) return null
    val payload = hookReviewCommandPayload(
        conversationId,
        null,
        mapOf("reviewItemIds" to JSONValue.Arr(reviewItemIds.map { JSONValue.Str(it) })),
    ) ?: return null
    return sendCommand("revokeWorkspaceHookTrust", sessionId = conversationId, payload = payload)
}

/**
 * 队列条目重排（beforeQueueItemId=null = 移到队尾；CAS 类——置顶报
 * "CAS commands require baseRevision" 的根因就是漏携）（iOS :3955-3963；
 * null 恒以 JSON null 键在场——上游 strip 语义下两形态等价，与 iOS wire 同形）。
 */
internal suspend fun RemoteConversationStore.reorderQueueItemImpl(
    conversationId: String,
    queueItemId: String,
    beforeQueueItemId: String?,
): JSONValue? = sendCASWithRetry(
    "reorderQueueItem",
    sessionId = conversationId,
    payload = JSONValue.Obj(
        mapOf(
            "queueItemId" to JSONValue.Str(queueItemId),
            "beforeQueueItemId" to (beforeQueueItemId?.let { JSONValue.Str(it) } ?: JSONValue.Null),
        ),
    ),
)

/**
 * G-015：失败 turn 重试——携行元数据精确游标 {rowId, entityId} 下发 retryTurn
 * （CAS + row-target 双类成员）。entityId 缺失不下发：合成 rejected 回执走调用方
 * 失败呈现链（iOS 原文返回 nil 静默——Android 按 §5-12 写面禁静默改为合成拒收，
 * 不虚构「已重试」也不无声丢弃）。
 */
internal suspend fun RemoteConversationStore.retryTurnImpl(conversationId: String, rowId: Int, entityId: String?): JSONValue? {
    val cursor = entityId?.trim()?.takeIf { it.isNotEmpty() }
        ?: return ConversationCommandFactory.Rejection(
            reasonCode = "client.rowCursorUnavailable",
            message = "该消息缺少重试游标（entityId），无法精确重试",
        ).syntheticAck
    return sendCASWithRetry(
        "retryTurn",
        sessionId = conversationId,
        payload = JSONValue.Obj(
            mapOf(
                "target" to JSONValue.Obj(
                    mapOf(
                        "rowId" to JSONValue.Int(rowId),
                        "entityId" to JSONValue.Str(cursor),
                    ),
                ),
            ),
        ),
    )
}

/**
 * 助手消息轻反馈（点赞/点踩反馈行）。row-target + CAS 双类成员（§7.2:414）。
 * 游标照 retryTurn 先例 {target:{rowId, entityId}}；value 三态：true=赞 / false=踩 /
 * null=取消（置 null）。A-1 修正（web 实证 bundle）：feedback 值域 `like|dislike`
 * （可 null）——原 positive/negative 是「未取证」候选被当事实实现，zod
 * invalid_enum_value 全拒。entityId 缺失合成拒收（retryTurn 同纪律）。
 */
internal suspend fun RemoteConversationStore.setAssistantFeedbackImpl(
    conversationId: String,
    rowId: Int,
    entityId: String?,
    value: Boolean?,
): JSONValue? {
    val cursor = entityId?.trim()?.takeIf { it.isNotEmpty() }
        ?: return ConversationCommandFactory.Rejection(
            reasonCode = "client.rowCursorUnavailable",
            message = "该消息缺少反馈游标（entityId），无法下发反馈",
        ).syntheticAck
    val payload = LinkedHashMap<String, JSONValue>()
    payload["target"] = JSONValue.Obj(
        mapOf(
            "rowId" to JSONValue.Int(rowId),
            "entityId" to JSONValue.Str(cursor),
        ),
    )
    payload["feedback"] = value?.let { JSONValue.Str(if (it) "like" else "dislike") } ?: JSONValue.Null
    return sendCASWithRetry("setAssistantFeedback", sessionId = conversationId, payload = JSONValue.Obj(payload))
}

/**
 * 编辑用户消息并重发（「编辑重发」sheet；§7.2:404「rewind 后以新文本
 * 重发，与 retryTurn 同族」——CAS + row-target 双类）。新文本键名取同族实证先例
 * editQueueItem 的 newText。C-2 修正：显式携 workspaceMode:"preserve"（web 实证
 * bundle——preserve|rewind 枚举、默认 preserve，web 调用点恒带该键）。
 * entityId 缺失合成拒收（retryTurn 同纪律）。
 */
internal suspend fun RemoteConversationStore.editUserQueryImpl(
    conversationId: String,
    rowId: Int,
    entityId: String?,
    newText: String,
): JSONValue? {
    val cursor = entityId?.trim()?.takeIf { it.isNotEmpty() }
        ?: return ConversationCommandFactory.Rejection(
            reasonCode = "client.rowCursorUnavailable",
            message = "该消息缺少编辑游标（entityId），无法编辑重发",
        ).syntheticAck
    return sendCASWithRetry(
        "editUserQuery",
        sessionId = conversationId,
        payload = JSONValue.Obj(
            mapOf(
                "target" to JSONValue.Obj(
                    mapOf(
                        "rowId" to JSONValue.Int(rowId),
                        "entityId" to JSONValue.Str(cursor),
                    ),
                ),
                "newText" to JSONValue.Str(newText),
                "workspaceMode" to JSONValue.Str("preserve"),
            ),
        ),
    )
}

/**
 * 主模型/思考强度切换（switchModelConfig {provider, model, thought}；web 端模型
 * 选择器同构造，CAS 类命令携当前 state revision）。thought 缺席传空串（schema 必填
 * 字符串）。**provider 空/空白本地拦截**（上游 provider 必填【实证·上游仓
 * command.ts:211】——空串裸发必被桌面拒，换回 3s 闪过的拒因、用户观感「选了没反应」，
 * 真机报障 2026-10-09）：合成 rejected 回执走调用方失败呈现链，不空耗注定被拒的写。
 * model 恒携纯模型名（复合键解析由 [switchModelForRowKey] 承担后传入）。
 */
internal suspend fun RemoteConversationStore.switchModelConfigImpl(
    conversationId: String,
    provider: String,
    model: String,
    thought: String?,
): JSONValue? {
    val trimmedProvider = provider.trim()
    if (trimmedProvider.isEmpty()) {
        return ConversationCommandFactory.Rejection(
            reasonCode = "client.providerUnavailable",
            message = "模型提供商信息未就绪 · 重新获取模型列表后再切换",
        ).syntheticAck
    }
    return sendCASWithRetry(
        "switchModelConfig",
        sessionId = conversationId,
        payload = JSONValue.Obj(
            mapOf(
                "provider" to JSONValue.Str(trimmedProvider),
                "model" to JSONValue.Str(model),
                "thought" to JSONValue.Str(thought ?: ""),
            ),
        ),
    )
}

/**
 * 模型面板行键切换门（v1.36 全纪律组合；iOS ChatViewModel.switchModel 的 :store 承载）：
 * ① 行键「套餐|模型」复合解析（[ModelSelectionInfo.providerForRowKey]——复合表权威、
 *    裸名回退 activeProviderId/modelProviders）；
 * ② getView 失败/空表时同模型切换以会话级 state.modelSelection.providerId 兜底
 *    （v1.36①：provider 解析空串裸发必被桌面拒；state.providerId 是权威源）；
 * ③ 仍解析不出 → 本地拦截（合成 rejected client.providerUnavailable，禁空串裸发）；
 * ④ 下发 model 恒纯名（[ModelSelectionInfo.modelLabelForRowKey]，套餐前缀只用于本地解析）。
 */
internal suspend fun RemoteConversationStore.switchModelForRowKeyImpl(
    conversationId: String,
    rowKey: String,
    thoughtLevel: String? = null,
): JSONValue? {
    val selection = modelSelectionView()
    val label = selection?.modelLabelForRowKey(rowKey)?.takeIf { it.isNotEmpty() } ?: rowKey
    var provider = selection?.providerForRowKey(rowKey, label)
    if (provider.isNullOrEmpty()) {
        // getView 失败/空表兜底：会话级 state.modelSelection.providerId（同模型场景）
        val sessionSelection = sessionModelSelection(conversationId)
        if (sessionSelection?.model == label && !sessionSelection.provider.isNullOrEmpty()) {
            provider = sessionSelection.provider
        }
    }
    if (provider.isNullOrEmpty()) {
        return ConversationCommandFactory.Rejection(
            reasonCode = "client.providerUnavailable",
            message = "模型提供商信息未就绪 · 点模型胶囊重新获取列表后再切换",
        ).syntheticAck
    }
    val thought = thoughtLevel ?: selection?.activeThoughtLevel ?: ""
    return switchModelConfig(
        conversationId = conversationId,
        provider = provider,
        model = label,
        thought = thought,
    )
}

/**
 * 桌面端模型选择只读视图（model-selection.getView {selection:null}；iOS :5396-5437
 * 直译）。内存缓存命中即短路；**空清单不入缓存**（缓存命中即短路重拉，空清单锁死
 * 会让重试面永远命中空缓存——模型/思考可选性修复的兜底面）；失败返回 null。
 */
internal suspend fun RemoteConversationStore.modelSelectionViewImpl(): ModelSelectionInfo? {
    modelSelectionCache?.let { return it }
    // getView 入参 {selection: null}（不带当前选择 → 返回缺省视图 + preferredSelection）
    val fields = LinkedHashMap<String, JSONValue>()
    fields["selection"] = JSONValue.Null
    val result = try {
        transport.call("model-selection", "getView", RPCValue.json(JSONValue.Obj(fields)))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return null
    }
    val view = result.jsonValue?.objectValue ?: return null
    val info = parseModelSelectionView(view)
    if (info.hasSelectableModels) {
        modelSelectionCache = info
        modelSelectionState.value = info
    }
    ensureModelSelectionSubscribed()
    return info
}

/**
 * onDidChange 订阅（固定事件无参；收到即失效缓存重拉——桌面套餐/模型清单变更回流）。
 * handler 注册先于事件帧（ChannelClient.listen 先落表后发帧，§5-3 同源）。
 * 并发去重：subscription 落表前并发进入只发一次 eventListen 帧（ RemoteTaskStore
 * ensureTaskEventsSubscribed 同款双重检查）。
 */
internal suspend fun RemoteConversationStore.ensureModelSelectionSubscribed() {
    if (modelSelectionSubscription != null) return
    val subscription = transport.listen(
        "model-selection", "onDidChange", RPCValue.Undefined,
        handler = { _ ->
            scope.launch {
                modelSelectionCache = null
                modelSelectionView()
            }
        },
    )
    // 双重检查（并发订阅竞态：后来者让位并立即释放重复句柄）
    if (modelSelectionSubscription != null) {
        subscription.cancel()
    } else {
        modelSelectionSubscription = subscription
    }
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
internal fun RemoteConversationStore.parseModelSelectionViewImpl(view: Map<String, JSONValue>): ModelSelectionInfo {
    val models = ArrayList<String>()
    val thoughtLevels = ArrayList<String>()
    val thoughtByModel = HashMap<String, List<String>>()
    val modelProviders = LinkedHashMap<String, String>()
    val modelProvidersByPlan = LinkedHashMap<String, String>()
    val groupsByPlan = LinkedHashMap<String, MutableList<String>>()

    // 套餐名判定。**非套餐 provider（自定义供应商 / ccgithub / API key 等）必须回退成
    // 自己的分组名**，不能返 null——返 null 时该 provider 的模型只进裸表 `models` 而不进
    // 任何 planGroups，而 UI 在 planGroups 非空时只渲染分组行 → **模型在面板里彻底消失**
    // （用户报障「新建会话选不到 ccgithub 的 deepseek」根因；2026-11-24 本轮修复）。
    // web 权威：`composerPlanGroups.ts:74-120` 把「非 individual/team 套餐」的一切都推进
    // `others`（照样渲染），只有套餐才进 `plans`；分组标签取 `providerName || providerId`
    // （`modelSelectionGroups.ts:59`）。
    fun planNameFor(providerId: String, providerName: String?): String = when {
        providerId.contains("individual-coding-plan") -> "个人套餐"
        providerId.contains("start-plan") -> "体验套餐"
        providerId.contains("team-coding-plan") -> "团队套餐"
        else -> providerName?.trim()?.takeIf { it.isNotEmpty() } ?: providerId
    }

    for (provider in view["providers"]?.arrayValue ?: emptyList()) {
        val providerDict = provider.objectValue ?: continue
        val providerId = providerDict["providerId"]?.stringValue ?: ""
        val providerName = providerDict["providerName"]?.stringValue
            ?: providerDict["name"]?.stringValue
            ?: providerDict["label"]?.stringValue
        val plan = planNameFor(providerId, providerName)
        // 每个 provider 恒有一个分组（套餐或它自己的名字）——无分组 = UI 里消失。
        // **零模型 provider 也成组**（真机反馈 2026-11-26「模型供应商没列全」：
        // 桌面 new-provider-4 等空组在移动端整组消失；【实证·上游仓
        // modelSelectionGroups.ts:43-77】flatMap 每 provider 一组，零模型 = 空 items
        // 照常成组）。组注册提前到模型循环外，空组也落表。
        val groupName = plan.takeIf { it.isNotEmpty() } ?: providerId
        if (groupName.isNotEmpty() && !groupsByPlan.containsKey(groupName)) {
            groupsByPlan[groupName] = ArrayList()
        }
        // 思考档兜底源：provider config.optionSpecs.reasoningLevel.values
        val config = providerDict["config"]?.objectValue
            ?: providerDict["effectiveConfig"]?.objectValue
        for (level in config?.get("optionSpecs")?.objectValue?.get("reasoningLevel")
            ?.objectValue?.get("values")?.arrayValue ?: emptyList()) {
            val levelName = level.stringValue
            if (!levelName.isNullOrEmpty() && !thoughtLevels.contains(levelName)) {
                thoughtLevels.add(levelName)
            }
        }
        for (model in providerDict["models"]?.arrayValue ?: emptyList()) {
            var label: String? = null
            val stringModel = model.stringValue
            if (!stringModel.isNullOrEmpty()) {
                label = stringModel
            } else {
                val modelDict = model.objectValue
                if (modelDict != null) {
                    label = modelDict["label"]?.stringValue
                        ?: modelDict["name"]?.stringValue
                        ?: modelDict["modelId"]?.stringValue
                        ?: modelDict["id"]?.stringValue
                    // per-model 思考档词表（权威 modelId 键；label 相异时双键）
                    val modelId = modelDict["modelId"]?.stringValue
                    if (!modelId.isNullOrEmpty()) {
                        var perModel = (modelDict["config"]?.objectValue?.get("optionSpecs")
                            ?.objectValue?.get("reasoningLevel")?.objectValue?.get("values")
                            ?.arrayValue ?: emptyList()).mapNotNull { it.stringValue }
                        if (perModel.isEmpty()) {
                            perModel = (modelDict["modelThoughtLevels"]?.arrayValue ?: emptyList())
                                .mapNotNull { it.stringValue }
                        }
                        if (perModel.isNotEmpty()) {
                            thoughtByModel[modelId] = perModel
                            if (!label.isNullOrEmpty() && label != modelId) {
                                thoughtByModel[label] = perModel
                            }
                        }
                    }
                    for (level in modelDict["modelThoughtLevels"]?.arrayValue ?: emptyList()) {
                        val levelName = level.stringValue
                        if (!levelName.isNullOrEmpty() && !thoughtLevels.contains(levelName)) {
                            thoughtLevels.add(levelName)
                        }
                    }
                }
            }
            if (label.isNullOrEmpty()) continue
            if (!models.contains(label)) models.add(label)
            if (providerId.isNotEmpty()) modelProviders[label] = providerId
            if (groupName.isNotEmpty()) {
                val group = groupsByPlan.getOrPut(groupName) { ArrayList() }
                if (!group.contains(label)) group.add(label)
                // 复合键表：同名模型跨套餐各组各计（裸名表后到覆盖先到——
                // 点个人套餐行发出体验套餐 providerId，2026-10-08 报障根因）
                if (providerId.isNotEmpty()) {
                    modelProvidersByPlan["$groupName|$label"] = providerId
                }
            }
        }
    }
    // 当前绑定优先 preferredSelection；退化 effectiveSelection → effective.selection
    val selection = view["preferredSelection"]?.objectValue
        ?: view["effectiveSelection"]?.objectValue
        ?: view["effective"]?.objectValue?.get("selection")?.objectValue
    return ModelSelectionInfo(
        models = models,
        activeModel = selection?.get("modelId")?.stringValue,
        thoughtLevels = thoughtLevels,
        activeThoughtLevel = selection?.get("options")?.objectValue?.get("reasoningLevel")?.stringValue,
        thoughtByModel = thoughtByModel,
        planGroups = groupsByPlan.map { (plan, list) -> ModelPlanGroup(plan = plan, models = list) },
        modelProviders = modelProviders,
        modelProvidersByPlan = modelProvidersByPlan,
        activeProviderId = selection?.get("providerId")?.stringValue,
    )
}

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
internal suspend fun RemoteConversationStore.switchCollaborationModeImpl(conversationId: String, mode: String): JSONValue? {
    val ack = sendCASWithRetry(
        "switchCollaborationMode",
        sessionId = conversationId,
        payload = JSONValue.Obj(mapOf("mode" to JSONValue.Str(mode))),
    )
    val commandAck = CommandAck(ack)
    val failure = commandAck.failureText
    mutex.withLock {
        when {
            failure != null -> collaborationModeFailures[conversationId] = failure
            !commandAck.isAuthoritativeSuccess -> {
                pendingUnknownModeValues[conversationId] = mode
                collaborationModeFailures[conversationId] =
                    "桌面回执状态未知（status 缺席）· 本机不落盘，以桌面实际模式为准"
            }
            else -> {
                // 权威成功：乐观落投影 + 护栏（不等桌面投影回流——忙 turn 期间增量可滞后分钟级）；
                // 更新的权威 ack 同时作废此前登记的未知态待定标记
                sessionCollaborationModes[conversationId] = mode
                lastLocalModeSwitches[conversationId] = mode to nowMs()
                pendingUnknownModeValues.remove(conversationId)
                collaborationModeFailures.remove(conversationId)
            }
        }
    }
    return ack
}

/**
 * 投递/跟随模式（CAS 类）。A-2 词表门：mode 枚举仅 `queue|guide`——「立即」不是
 * followupMode 值（web 默认 queue，立即语义由 sendText 逐消息
 * requestedDelivery:"startNow" 承载）：now 档调用方拦截不下发，本方法再兜一层
 * 词表外值本地拒发（合成 rejected，不上线缆）。
 */
internal suspend fun RemoteConversationStore.setFollowupModeImpl(conversationId: String, mode: String): JSONValue? {
    if (mode != "queue" && mode != "guide") {
        return ConversationCommandFactory.Rejection(
            reasonCode = "client.invalidFollowupMode",
            message = "投递模式 $mode 不在词表（queue|guide）；「立即」为本机档，发送时以 requestedDelivery:startNow 承载",
        ).syntheticAck
    }
    return sendCASWithRetry(
        "setFollowupMode",
        sessionId = conversationId,
        payload = JSONValue.Obj(mapOf("mode" to JSONValue.Str(mode))),
    )
}

/**
 * 交互应答（三族形状门）：payload 恒 `{interactionId, answer}` 两键、answer 恒对象
 * （无顶层平铺——approved/scope/text 是 wire 不存在的键）。词表外/空值本地拒发
 * （合成 rejected，不上线缆）。（iOS :3026-3033 resolveInteractionRaw + VM decide/
 * decidePlan/answerQuestion 三调用点形状的 :store 收口）
 */
internal suspend fun RemoteConversationStore.resolveInteractionImpl(
    conversationId: String,
    interactionId: String,
    answer: InteractionAnswer,
): JSONValue? {
    val answerObj: JSONValue = when (answer) {
        is InteractionAnswer.Permission -> {
            val optionId = answer.optionId.trim()
            if (optionId.isEmpty()) {
                return ConversationCommandFactory.Rejection(
                    reasonCode = "client.invalidInteractionAnswer",
                    message = "权限应答缺少 optionId，未下发",
                ).syntheticAck
            }
            JSONValue.Obj(mapOf("optionId" to JSONValue.Str(optionId)))
        }
        is InteractionAnswer.Plan -> {
            if (answer.action !in RemoteConversationStore.PLAN_ACTIONS) {
                return ConversationCommandFactory.Rejection(
                    reasonCode = "client.invalidInteractionAnswer",
                    message = "计划决议 action=${answer.action} 不在词表（accept|decline|cancel），未下发",
                ).syntheticAck
            }
            JSONValue.Obj(mapOf("action" to JSONValue.Str(answer.action)))
        }
        is InteractionAnswer.Question -> {
            val freeText = answer.freeText.trim()
            if (freeText.isEmpty()) {
                return ConversationCommandFactory.Rejection(
                    reasonCode = "client.invalidInteractionAnswer",
                    message = "提问应答内容为空，未下发",
                ).syntheticAck
            }
            JSONValue.Obj(mapOf("freeText" to JSONValue.Str(freeText)))
        }
    }
    return resolveInteractionRaw(conversationId, interactionId, answerObj)
}

/**
 * 置顶：本地 override 即时反馈 + setTaskPinned 远端写（修复重启后置顶丢失）。
 * 远端失败回滚本地态；membership 集（pinnedTaskIds/archivedTaskIds）写成功即同步
 * 维护（sessions-index 行不含 pinned 字段——schema 冻结【实证·上游仓
 * sessionSummarySchema】，写后不等全量刷新；桌面 tasks-index.sqlite 为权威，
 * 下次 membership 刷新对账）。
 */
internal suspend fun RemoteConversationStore.setPinnedImpl(pinned: Boolean, conversationId: String) {
    val index = sessionsIndex
    val previous = index?.pinnedOverrides?.get(conversationId)
    if (index != null) {
        index.pinnedOverrides = index.pinnedOverrides + (conversationId to pinned)
        yieldConversationsReplaced()
    }
    val target = workspaceTarget(conversationId, null)
    val fields = LinkedHashMap<String, JSONValue>()
    fields["taskId"] = JSONValue.Str(conversationId)
    fields["workspacePath"] = JSONValue.Str(target.first)
    val identity = target.second
    if (!identity.isNullOrEmpty()) {
        fields["workspaceIdentity"] = JSONValue.Str(identity)
    }
    fields["pinned"] = JSONValue.Bool(pinned)
    try {
        transport.call("zcode-task", "setTaskPinned", RPCValue.json(JSONValue.Obj(fields)))
        if (index != null) {
            index.pinnedTaskIds =
                if (pinned) index.pinnedTaskIds + conversationId else index.pinnedTaskIds - conversationId
            if (pinned) {
                index.archivedTaskIds = index.archivedTaskIds - conversationId
            }
        }
        lastTaskWriteFailure = ""
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (index != null) {
            index.pinnedOverrides = if (previous != null) {
                index.pinnedOverrides + (conversationId to previous)
            } else {
                index.pinnedOverrides - conversationId
            }
            yieldConversationsReplaced()
        }
        lastTaskWriteFailure = loadFailureText("置顶", e)
    }
}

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
internal suspend fun RemoteConversationStore.setArchivedImpl(archived: Boolean, conversationId: String) {
    val index = sessionsIndex
    val ownPath = index?.sessionSummaries()?.get(conversationId)?.workspacePath
    val resolvedPath = ownPath?.takeIf { it.isNotEmpty() } ?: workspace.path
    val targetIdentity = if (resolvedPath == workspace.path) {
        workspace.workspaceIdentity
    } else {
        allWorkspaces.firstOrNull { it.path == resolvedPath }?.workspaceIdentity
    }
    val previous = index?.archivedOverrides?.get(conversationId)
    if (index != null) {
        index.archivedOverrides = index.archivedOverrides + (conversationId to archived)
        yieldConversationsReplaced()
    }
    val fields = LinkedHashMap<String, JSONValue>()
    fields["taskId"] = JSONValue.Str(conversationId)
    fields["workspacePath"] = JSONValue.Str(resolvedPath)
    if (!targetIdentity.isNullOrEmpty()) {
        fields["workspaceIdentity"] = JSONValue.Str(targetIdentity)
    }
    try {
        transport.call(
            "zcode-task",
            if (archived) "archiveTask" else "unarchiveTask",
            RPCValue.json(JSONValue.Obj(fields)),
        )
        if (index != null) {
            if (archived) {
                index.archivedTaskIds = index.archivedTaskIds + conversationId
                index.pinnedTaskIds = index.pinnedTaskIds - conversationId
            } else {
                index.archivedTaskIds = index.archivedTaskIds - conversationId
            }
        }
        lastArchiveFailure = ""
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // 写失败按原值精确回滚（原本无键时移除键而非写 false 永久遮蔽权威态）+ 原文上屏 §5-12
        if (index != null) {
            index.archivedOverrides = if (previous != null) {
                index.archivedOverrides + (conversationId to previous)
            } else {
                index.archivedOverrides - conversationId
            }
        }
        lastArchiveFailure = if (e is RPCError) {
            "${e.name}: ${e.message}"
        } else {
            e.toString().take(240)
        }
        yieldConversationsReplaced()
    }
}

/**
 * 重命名（P1-5）：renameTask 双写 + 本地标题 override 即时反馈，失败回滚 + 拒因
 * 上屏（§5-12 写面禁静默——iOS 曾只回滚不提示，「点了没反应」无从分诊）。
 */
internal suspend fun RemoteConversationStore.renameConversationImpl(title: String, conversationId: String) {
    val trimmed = title.trim()
    if (trimmed.isEmpty()) return
    val index = sessionsIndex
    val previous = index?.titleOverrides?.get(conversationId)
    if (index != null) {
        index.titleOverrides = index.titleOverrides + (conversationId to trimmed)
        yieldConversationsReplaced()
    }
    val target = workspaceTarget(conversationId, null)
    val fields = LinkedHashMap<String, JSONValue>()
    fields["taskId"] = JSONValue.Str(conversationId)
    fields["workspacePath"] = JSONValue.Str(target.first)
    val identity = target.second
    if (!identity.isNullOrEmpty()) {
        fields["workspaceIdentity"] = JSONValue.Str(identity)
    }
    fields["title"] = JSONValue.Str(trimmed)
    try {
        transport.call("zcode-task", "renameTask", RPCValue.json(JSONValue.Obj(fields)))
        lastTaskWriteFailure = ""
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (index != null) {
            index.titleOverrides = if (previous != null) {
                index.titleOverrides + (conversationId to previous)
            } else {
                index.titleOverrides - conversationId
            }
            yieldConversationsReplaced()
        }
        lastTaskWriteFailure = loadFailureText("改名", e)
    }
}
