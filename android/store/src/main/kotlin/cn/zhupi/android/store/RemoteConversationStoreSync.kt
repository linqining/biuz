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

internal fun RemoteConversationStore.diag(key: String, value: String) {
    diagListener?.invoke(key, value)
}

/**
 * 会话域 RPC 参数的 workspace 信封（对齐 Web 客户端 wire 形状：扁平 workspacePath +
 * workspaceIdentity?；嵌套 workspace:{...} 会被参数规范化丢弃）。**按会话归属 workspace
 * 寻址**【实证·上游仓 zcodeAgentService.subscribeConversationV4：getReadOnlyClient(params)
 * 以 params.workspacePath 选 CLI 进程承接订阅】——恒用连接 workspace 时运行中 turn 的
 * 行增量永不抵达（真机报障「手机端没有回复」根因）。归属未知回退连接 workspace = 旧口径。
 */
internal suspend fun RemoteConversationStore.applySessionTarget(fields: LinkedHashMap<String, JSONValue>, sessionId: String?) {
    if (sessionId != null) {
        fields["sessionId"] = JSONValue.Str(sessionId)
    }
    val target = workspaceTarget(sessionId, null)
    fields["workspacePath"] = JSONValue.Str(target.first)
    val identity = target.second
    if (!identity.isNullOrEmpty()) {
        fields["workspaceIdentity"] = JSONValue.Str(identity)
    }
}

/**
 * 会话归属 workspace 解析：目标会话自带 workspacePath（sessions-index 行）优先；
 * override 次之（本批无调用方，保留 iOS 参数位）；归属未知回退连接 workspace。
 * identity：归属=连接 workspace 用连接身份，否则查 allWorkspaces 清单；解析不出不携键。
 */
internal suspend fun RemoteConversationStore.workspaceTargetImpl(sessionId: String?, overridePath: String?): Pair<String, String?> {
    val rowPath = sessionId
        ?.let { sessionsIndex?.sessionSummaries()?.get(it)?.workspacePath }
        ?.takeIf { it.isNotEmpty() }
    val path = overridePath ?: rowPath ?: workspace.path
    val identity: String? = if (path == workspace.path) {
        workspace.workspaceIdentity
    } else {
        allWorkspaces.firstOrNull { it.path == path }?.workspaceIdentity
    }
    return path to identity
}

internal suspend fun RemoteConversationStore.messagesImpl(conversationId: String): List<ChatMessage> {
    // keep-warm 租约期内重入 = 热获取：撤销到期退订，订阅与行缓存原样续用
    //（上游 sessionDataLayer.acquire 的 keepWarmTimer 清除同构）
    keepWarmJobs.remove(conversationId)?.cancel()
    ensureConversationSubscribed(conversationId)
    // 拉历史分页（rowsRange 向前，limit ≤200）
    if (mutex.withLock { rows[conversationId].isNullOrEmpty() }) {
        // P0：订阅快照通常自带尾部行窗口（web 同构——首屏=快照，rowsRange 只管向旧翻页）。
        // 快照帧与 ack 有竞态，短暂等快照落表再决定回退拉取，避免「快照 + rowsRange(200)」双份行载荷
        var waits = 0
        while (waits < 6 && mutex.withLock { rows[conversationId].isNullOrEmpty() }) {
            delay(RemoteConversationStore.SNAPSHOT_WAIT_MS)
            waits += 1
        }
        if (mutex.withLock { rows[conversationId].isNullOrEmpty() }) {
            loadHistory(conversationId = conversationId, beforeRowId = null)
        }
    }
    return mutex.withLock { messages[conversationId] ?: emptyList() }
}

/**
 * 向上分页（M8 单飞 + 游标校验 + 仅 RPC 失败退避重试）：
 * 取 rows 最小 rowId 为游标拉更早一页，仅合并 rowId < oldest 的行；
 * 正常到顶返回 0 行不再误等 1.2s 重试，仅 RPC/传输错误时退避重试一次。
 */
internal suspend fun RemoteConversationStore.loadOlderImpl(conversationId: String): Boolean {
    val existing = inFlightLoadOlder[conversationId]
    if (existing != null) return existing.await()
    val gate = CompletableDeferred<Boolean>()
    val prev = inFlightLoadOlder.putIfAbsent(conversationId, gate)
    if (prev != null) return prev.await()
    return try {
        val result = performLoadOlder(conversationId)
        gate.complete(result)
        result
    } catch (e: Throwable) {
        gate.completeExceptionally(e)
        throw e
    } finally {
        inFlightLoadOlder.remove(conversationId, gate)
    }
}

private suspend fun RemoteConversationStore.performLoadOlder(conversationId: String): Boolean {
    val oldest = mutex.withLock { rows[conversationId]?.keys?.minOrNull() } ?: return false
    var outcome = loadHistoryResult(
        conversationId = conversationId,
        beforeRowId = oldest,
        timeout = PAGE_FETCH_TIMEOUT,
    )
    if (outcome.second) {
        delay(RemoteConversationStore.PAGE_RETRY_BACKOFF_MS)
        outcome = loadHistoryResult(
            conversationId = conversationId,
            beforeRowId = oldest,
            timeout = PAGE_FETCH_TIMEOUT,
        )
    }
    mutex.withLock { rebuildMessagesLocked(conversationId) }
    yieldReplacedSyncingBaseline(conversationId)
    return outcome.first
}

/**
 * 订阅序（陷阱④+工程纪律 3+A8 + M7 每会话单飞与世代守卫）：
 * ① barrier.begin（订阅发起前标记 in-flight）；
 * ② 帧 handler 注册（本地路由表，先注册无副作用）；
 * ③ 丢帧自愈 handler；
 * ④ ensureConversationFrameStream（帧面与订阅同 workspace，幂等多路挂载）；
 * ⑤ subscribeConversationV4（topic + sessionId + workspace 信封）；
 * ⑥ 世代校验：在途期间若被 dispose/新一轮取代则立即退订迟到 subId。
 */
internal suspend fun RemoteConversationStore.ensureConversationSubscribed(conversationId: String) {
    if (mutex.withLock { conversationSubscriptions[conversationId] != null }) return
    val existing = inFlightConversationSubscribes[conversationId]
    if (existing != null) {
        existing.await()
        return
    }
    val gate = CompletableDeferred<Unit>()
    val prev = inFlightConversationSubscribes.putIfAbsent(conversationId, gate)
    if (prev != null) {
        prev.await()
        return
    }
    val generation = mutex.withLock {
        val next = (conversationSubscriptionGeneration[conversationId] ?: 0) + 1
        conversationSubscriptionGeneration[conversationId] = next
        next
    }
    try {
        performConversationSubscribe(conversationId, generation)
        gate.complete(Unit)
    } catch (e: Throwable) {
        gate.completeExceptionally(e)
        throw e
    } finally {
        inFlightConversationSubscribes.remove(conversationId, gate)
    }
}

private suspend fun RemoteConversationStore.performConversationSubscribe(
    conversationId: String,
    generation: Int,
) {
    if (mutex.withLock { conversationSubscriptions[conversationId] != null }) return
    val topic = "conversation/$conversationId"
    try {
        frameBarrier.begin(conversationId)
        frameSurface.setFrameHandler(topic) { frame ->
            frameRoutes.trySend(FrameRoute(conversationId, frame))
        }
        // 丢帧自愈：conversation assembler 是单键（多会话共用），dropped 时对全部
        // 已保存 subscriptionId 的订阅逐个 resync（幂等；无水位传 null 走全量快照）
        frameSurface.setFrameDropHandler(key = "conversation") {
            scope.launch { resyncAllConversations() }
        }
        // 帧面与订阅同 workspace【P0-1，2026-10-08 真机实据 sess_e8677b05】
        val target = workspaceTarget(conversationId, null)
        frameSurface.ensureConversationFrameStream(
            workspacePath = target.first,
            workspaceIdentity = target.second,
        )
        val fields = LinkedHashMap<String, JSONValue>()
        fields["topic"] = JSONValue.Str(topic)
        applySessionTarget(fields, conversationId)
        diag("diag.wire.sub.${conversationId.take(14)}", JSONValue.Obj(fields).toString())
        val reply = transport.call(
            "zcode-agent", "subscribeConversationV4", RPCValue.json(JSONValue.Obj(fields)),
        )
        val json = reply.jsonValue
        val ack = json?.get("ack")?.objectValue
        val subscriptionId = ack?.get("subscriptionId")?.stringValue
            ?: json?.get("subscriptionId")?.stringValue
        if (subscriptionId == null) {
            frameBarrier.abort(conversationId)
            val detail = "订阅会话失败 · 回执缺 subscriptionId（丢帧自愈链不可用）"
            mutex.withLock { loadFailures[conversationId] = detail }
            diag(
                "diag.conv.${conversationId.take(14)}",
                "sub ERR $detail reply=${json?.toString()?.take(200)}",
            )
            reconcileViaReadSession(conversationId)
            return
        }
        // M7 世代校验：在途期间已被 dispose 或新一轮取代，退订迟到 subId 避免桌面订阅泄漏
        val isCurrentGeneration = mutex.withLock {
            conversationSubscriptionGeneration[conversationId] == generation
        }
        if (!isCurrentGeneration) {
            frameBarrier.abort(conversationId)
            val unsubFields = LinkedHashMap<String, JSONValue>()
            unsubFields["topic"] = JSONValue.Str(topic)
            unsubFields["subscriptionId"] = JSONValue.Str(subscriptionId)
            applySessionTarget(unsubFields, conversationId)
            runCatching {
                transport.call("zcode-agent", "unsubscribeConversationV4", RPCValue.json(JSONValue.Obj(unsubFields)))
            }
            return
        }
        mutex.withLock { conversationSubscriptionIds[conversationId] = subscriptionId }
        when (val outcome = frameBarrier.finish(conversationId)) {
            is AckActivationBarrier.FinishOutcome.Frames ->
                for (frame in outcome.frames) {
                    mutex.withLock { handleConversationFrameLocked(conversationId, frame) }
                }
            AckActivationBarrier.FinishOutcome.Overflow ->
                forceFullResync(conversationId, subscriptionId)
            AckActivationBarrier.FinishOutcome.Empty -> Unit
        }
        mutex.withLock {
            conversationSubscriptions[conversationId] = EventSubscription {
                scope.launch { disposeConversation(conversationId) }
            }
            loadFailures[conversationId] = null
        }
        diag(
            "diag.conv.${conversationId.take(14)}",
            "sub ok rows=${mutex.withLock { rows[conversationId]?.size ?: -1 }}",
        )
    } catch (e: CancellationException) {
        frameBarrier.abort(conversationId)
        throw e
    } catch (e: Exception) {
        frameBarrier.abort(conversationId)
        val detail = if (e is RPCError) {
            "name=${e.name} msg=${e.message} detail=${e.detail?.toString() ?: "nil"}"
        } else {
            e.toString()
        }
        diag("diag.conv.${conversationId.take(14)}", "sub ERR $detail")
        mutex.withLock { loadFailures[conversationId] = loadFailureText("订阅会话", e) }
        reconcileViaReadSession(conversationId)
    }
}

/**
 * readSession 对账（iOS :1017-1043 直译；runtimePolicy=existing-only：只读恢复，
 * 不拉起 Agent）。回执宽容：pendingInteractionSummary 顶层或 session 包裹内。
 */
internal suspend fun RemoteConversationStore.reconcileViaReadSession(conversationId: String) {
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, conversationId)
    fields["runtimePolicy"] = JSONValue.Str("existing-only")
    val result = try {
        transport.call(
            "zcode-agent", "readSession", RPCValue.json(JSONValue.Obj(fields)),
            timeout = HISTORY_FETCH_TIMEOUT,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return // 对账失败：维持现有展示态
    }
    val dict = result.jsonValue?.objectValue ?: return
    // 回执宽容：pendingInteractionSummary 可能在顶层或 session 包裹内（iOS 原序回退）
    val summary = dict["pendingInteractionSummary"]
        ?: dict["session"]?.objectValue?.get("pendingInteractionSummary")
        ?: return
    mutex.withLock {
        pendingInteractions[conversationId] = JSONValue.Arr(summary.arrayValue ?: emptyList())
    }
    // iOS 原文还会把 summary 计数回写 sessions 表并 yieldConversationsReplaced——
    // 该表在 :store 由 RemoteSessionsIndexStore 承载（summary 计数由其帧面自行投影），
    // 此处不再双写（读面投影归属单一，防两处漂移）。
}

/** 丢帧自愈全量对账（iOS resyncAllConversations :1045-1061 直译）。 */
internal suspend fun RemoteConversationStore.resyncAllConversationsImpl() {
    val entries = mutex.withLock { conversationSubscriptionIds.toList() }
    for ((conversationId, subscriptionId) in entries) {
        val fields = LinkedHashMap<String, JSONValue>()
        fields["subscriptionId"] = JSONValue.Str(subscriptionId)
        val watermark = mutex.withLock { conversationWatermarks[conversationId] }
        val epoch = watermark?.logEpoch
        fields["base"] = if (epoch != null) {
            JSONValue.Obj(
                mapOf(
                    "logEpoch" to JSONValue.Str(epoch),
                    "seq" to JSONValue.Int(watermark.seq),
                ),
            )
        } else {
            JSONValue.Null
        }
        // workspace 信封随订阅同源（ownership 匹配，forceFullResync 同注）
        applySessionTarget(fields, conversationId)
        try {
            transport.call("zcode-agent", "resyncConversationV4", RPCValue.json(JSONValue.Obj(fields)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // iOS `_ = try?` 同口径
        }
    }
}

/**
 * 真退订（iOS disposeConversation :1072-1096 直译）：订阅/帧 handler/水位/revision/
 * 快照投影一并回收 + 携 subscriptionId 精确退订（上游 unsubscribeV4Route 按
 * subscriptionId 精确匹配路由，缺省 = 空操作、桌面侧订阅单调增长）。
 */
internal suspend fun RemoteConversationStore.disposeConversation(conversationId: String) {
    val (handle, subscriptionId) = mutex.withLock {
        // M7：先递增世代号，截停在途 subscribeConversationV4
        conversationSubscriptionGeneration[conversationId] =
            (conversationSubscriptionGeneration[conversationId] ?: 0) + 1
        val h = conversationSubscriptions.remove(conversationId) ?: return
        val s = conversationSubscriptionIds.remove(conversationId)
        h to s
    }
    handle.cancel()
    frameBarrier.abort(conversationId)
    frameSurface.removeFrameHandler(topic = "conversation/$conversationId")
    mutex.withLock {
        conversationWatermarks.remove(conversationId)
        conversationStateRevisions.remove(conversationId)
        snapshotState.remove(conversationId)
        pendingInteractions.remove(conversationId)
        // M6：keep-warm 到期后若保留旧行缓存供下次快速首屏，记入 fullResyncSnapshotsPending，
        // 确保冷重订收到的首帧快照整表替换旧行，不残留断订期间已删除/rewind/跨纪元行
        if (!rows[conversationId].isNullOrEmpty()) {
            fullResyncSnapshotsPending.add(conversationId)
        }
    }
    val fields = LinkedHashMap<String, JSONValue>()
    fields["topic"] = JSONValue.Str("conversation/$conversationId")
    subscriptionId?.let { fields["subscriptionId"] = JSONValue.Str(it) }
    applySessionTarget(fields, conversationId)
    try {
        transport.call("zcode-agent", "unsubscribeConversationV4", RPCValue.json(JSONValue.Obj(fields)))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // iOS `_ = try?` 同口径
    }
}

/**
 * 拉一页历史行；返回是否还有更早数据（回执 hasMore 缺席时以「非空页」近似）。
 * A9 读面校验：在途回执 atLogEpoch 与订阅水位 epoch 不符（CLI 重启/换代窗口）→
 * 整批作废不并入——rowId 只在一个 epoch 内有意义，旧纪元行复活进新表 = 跨纪元混行。
 */
internal suspend fun RemoteConversationStore.loadHistory(
    conversationId: String,
    beforeRowId: Int?,
    retryOnTimeout: Boolean = true,
    timeout: kotlin.time.Duration = HISTORY_FETCH_TIMEOUT,
): Boolean = loadHistoryResult(conversationId, beforeRowId, retryOnTimeout, timeout).first

private suspend fun RemoteConversationStore.loadHistoryResult(
    conversationId: String,
    beforeRowId: Int?,
    retryOnTimeout: Boolean = true,
    timeout: kotlin.time.Duration = HISTORY_FETCH_TIMEOUT,
): Pair<Boolean, Boolean> {
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, conversationId)
    fields["limit"] = JSONValue.Int(200)
    if (beforeRowId != null) {
        fields["beforeRowId"] = JSONValue.Int(beforeRowId)
    }
    val result = try {
        transport.call(
            "zcode-agent", "conversationRowsRangeV4", RPCValue.json(JSONValue.Obj(fields)),
            timeout = timeout,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (retryOnTimeout && beforeRowId == null && isTimeoutError(e)) {
            diag("diag.rowsrange.${conversationId.take(14)}", "rowsRange TIMEOUT 首败，1.2s 后重试一次")
            delay(RemoteConversationStore.PAGE_RETRY_BACKOFF_MS)
            return loadHistoryResult(
                conversationId = conversationId,
                beforeRowId = null,
                retryOnTimeout = false,
            )
        }
        val detail = if (e is RPCError) {
            "name=${e.name} msg=${e.message} detail=${e.detail?.toString() ?: "nil"}"
        } else {
            e.toString()
        }
        diag("diag.rowsrange.${conversationId.take(14)}", "rowsRange ERR $detail")
        mutex.withLock { loadFailures[conversationId] = loadFailureText("拉取历史", e) }
        return false to true
    }
    val dict = result.jsonValue?.objectValue ?: return false to false
    val currentEpoch = mutex.withLock { conversationWatermarks[conversationId]?.logEpoch }
    val atEpoch = dict["atLogEpoch"]?.stringValue
    if (!atEpoch.isNullOrEmpty() && !currentEpoch.isNullOrEmpty() && atEpoch != currentEpoch) {
        diag(
            "diag.rowsrange.${conversationId.take(14)}",
            "rowsRange epoch 失配作废（at=$atEpoch current=$currentEpoch）",
        )
        return false to false
    }
    val pageRows = ArrayList<RowRecord>()
    for (row in dict["rows"]?.arrayValue ?: emptyList()) {
        val rowId = row.objectValue?.get("rowId")?.intValue ?: continue
        // M8：向上翻页游标守卫——只接收严格早于 beforeRowId 的行
        if (beforeRowId != null && rowId >= beforeRowId) continue
        pageRows.add(RowRecord(rowId = rowId, json = row))
    }
    var tableSize = 0
    mutex.withLock {
        val table = rows[conversationId] ?: HashMap()
        for (record in pageRows) {
            table[record.rowId] = record
        }
        rows[conversationId] = table
        tableSize = table.size
        rebuildMessagesLocked(conversationId)
        loadFailures[conversationId] = null
    }
    val pageIds = pageRows.map { it.rowId }.sorted()
    val rangeText = if (pageIds.isEmpty()) "" else " range=[${pageIds.first()}..${pageIds.last()}]"
    diag(
        "diag.rowsrange.ok",
        "cursor=${beforeRowId?.toString() ?: "nil"} page=${pageRows.size}$rangeText" +
            " table=$tableSize" +
            " hasMoreField=${dict["hasMore"]?.boolValue?.toString() ?: "absent"}" +
            " respKeys=${dict.keys.sorted().take(8)}",
    )
    return (dict["hasMore"]?.boolValue ?: pageRows.isNotEmpty()) to false
}

/**
 * 加载失败 → 用户可读文本（iOS :1195-1206；复用 RemoteSessionsIndexStore 同款组装——
 * RPCError 取 name+message 原文，超时注明桌面端可能繁忙）。
 */
internal fun RemoteConversationStore.loadFailureText(verb: String, error: Throwable): String =
    RemoteSessionsIndexStore.loadFailureText(verb, error)

/** 超时错误判定（ChannelClient/Relay 传输超时统一 name="TimeoutError"）（iOS :1110-1112）。 */
internal fun RemoteConversationStore.isTimeoutError(error: Throwable): Boolean =
    (error as? RPCError)?.name == "TimeoutError"

/** 屏障口：subId 未落库且屏障在飞 → 暂存；否则直通处理。 */
internal suspend fun RemoteConversationStore.routeConversationFrame(conversationId: String, frame: V4TopicFrame) {
    val inFlight = mutex.withLock { conversationSubscriptionIds[conversationId] == null } &&
        frameBarrier.isInFlight(conversationId)
    if (inFlight) {
        frameBarrier.stage(conversationId, frame)
        return
    }
    mutex.withLock { handleConversationFrameLocked(conversationId, frame) }
}

/** 须在 [mutex] 临界区内调用（iOS handleConversationFrame 主体直译）。 */
internal fun RemoteConversationStore.handleConversationFrameLocked(conversationId: String, frame: V4TopicFrame) {
    // 帧过滤（官方 conversationProjectionStore.ts:606-621 同构）：
    // ① subscriptionId 过滤——旧订阅迟到帧直接丢；帧缺 subId（旧桌面）不过滤。
    // ② fromSeq 连续性——已知水位且 delta 帧断档时不猜、不写投影、不推进水位，
    //    转全量 resync 恢复；迟到帧（toSeq ≤ 水位）静默丢。
    val knownSubId = conversationSubscriptionIds[conversationId]
    if (knownSubId != null && frame.subscriptionId.isNotEmpty() && frame.subscriptionId != knownSubId) {
        return
    }
    val watermark = conversationWatermarks[conversationId]
    // 旧快照整帧丢弃（2026-11-24 用户报障「消息被覆盖，新的消息不见只有旧的」）：
    // 快照路径此前**没有任何时序校验**——迟到的 resync/重放快照会把 rows 表按旧内容
    // 键级合并甚至整表替换，并把水位写回去，于是「新消息消失、只剩旧的」，且水位回退
    // 后新增量还会被当成重复帧丢掉（表现为「落后桌面端」）。
    // 判据只用**确凿的旧证据**：同纪元下 toSeq 不大于水位，或 revision 严格更小。
    // 纪元换代（CLI 重启/fork 重新编号 rowId）一律认新，不能按 seq 比。
    val snapshotFrame = frame.snapshot
    if (snapshotFrame != null && conversationId !in fullResyncSnapshotsPending) {
        val snapshotDict = snapshotFrame.objectValue
        val snapshotEpoch = snapshotDict?.get("logEpoch")?.stringValue
        val snapshotRevision = snapshotDict?.get("revision")?.longValue()
        if (shouldDropStaleSnapshot(
                frameToSeq = frame.toSeq,
                frameRevision = snapshotRevision,
                watermarkSeq = watermark?.seq,
                watermarkEpoch = watermark?.logEpoch,
                snapshotEpoch = snapshotEpoch,
                knownRevision = conversationStateRevisions[conversationId],
            )
        ) {
            return
        }
    }
    if (watermark != null && frame.snapshot == null) {
        if (frame.toSeq <= watermark.seq) return
        // 【实证·上游仓 conversationProjectionStore.ts:988 + transport.ts:184】
        // 增量区间为半开 (fromSeq, toSeq]，连续性充要条件是 fromSeq == watermark.seq。
        if (frame.fromSeq != watermark.seq) {
            conversationSubscriptionIds[conversationId]?.let { subId ->
                diag(
                    "diag.watchdog.${conversationId.take(14)}",
                    "帧断档（last=${watermark.seq} from=${frame.fromSeq}）→ 全量 resync",
                )
                scope.launch { forceFullResync(conversationId, subId) }
            }
            return
        }
    }
    // 水位记录（resync base）：logEpoch 仅快照携带，缺席沿用旧值
    val previousEpoch = watermark?.logEpoch
    val nextEpoch = frame.snapshot?.objectValue?.get("logEpoch")?.stringValue ?: previousEpoch
    // 水位只前进不后退：同纪元内取 max（换代时以新帧为准，新纪元 seq 从头编排）
    val nextSeq = if (nextEpoch != null && nextEpoch == previousEpoch) {
        maxOf(frame.toSeq, watermark?.seq ?: frame.toSeq)
    } else {
        frame.toSeq
    }
    conversationWatermarks[conversationId] = Watermark(logEpoch = nextEpoch, seq = nextSeq)
    val snapshot = frame.snapshot
    if (snapshot != null) {
        val dict = snapshot.objectValue
        if (dict != null) {
            // 快照顶层 revision（会话快照可能无 state 键但带顶层 revision——CAS 用）
            dict["revision"]?.longValue()?.let { conversationStateRevisions[conversationId] = it }
            // 全量 resync 语义标记回收：forceFullResync（base=null）后的第一帧快照按
            // 权威全集整表替换（桌面已移除的行不残留）；常规订阅快照仍按 rowId 键级
            // 合并（尾部窗口覆盖，旧行保留——web 冷/热判定同构）。
            // A9 补齐：logEpoch 换代（CLI 重启/重建/fork 会重新编号 rowId）时同样整表
            // 替换——rowId 只在一个 epoch 内有意义，跨纪元键级合并会把两个纪元的行拼
            // 进同表（官方 conversationProjectionStore.ts:660-671「snapshot → 整体替换」）
            val snapshotEpoch = dict["logEpoch"]?.stringValue
            val epochChanged = previousEpoch != null && snapshotEpoch != null &&
                snapshotEpoch != previousEpoch
            val replaceWholeTable =
                fullResyncSnapshotsPending.remove(conversationId) || epochChanged
            // 快照 rows 双形态（2026-11-26 长会话首帧根修）：上游 wire 真值 = 尾窗
            // 对象形 `{window:[…], totalCount, firstRowId}`【实证·上游仓
            // snapshot.ts:511-520 + materialization/index.ts conversationWireSnapshot
            // slice(-snapshotTailWindowRows=60)；web conversationProjectionStore.ts:257
            // 即按对象形读】——旧实现按数组读恒 nil → **快照行从未上表**，每次进会话
            // 白等快照窗口再兜底 rowsRange(200) 全量拉（长会话加载慢根因）。
            // 平数组形保留兼容（E2E 替身/未知旧桌面）。firstRowId = 全序首行 rowId
            // （window 首行等于它 ⇔ 已到顶）；快照缺席不动旧值。
            val rowsWindow = dict["rows"]?.objectValue
            val rowsArray = rowsWindow?.get("window")?.arrayValue ?: dict["rows"]?.arrayValue
            rowsWindow?.get("firstRowId")?.intValue?.let {
                conversationFirstRowIds[conversationId] = it
            }
            if (rowsArray != null) {
                val before = rows[conversationId]?.size ?: 0
                val table: HashMap<Int, RowRecord> =
                    if (replaceWholeTable) HashMap() else (rows[conversationId] ?: HashMap())
                for (row in rowsArray) {
                    val rowId = row.objectValue?.get("rowId")?.intValue ?: continue
                    table[rowId] = RowRecord(rowId = rowId, json = row)
                }
                rows[conversationId] = table
                // 取证键（行表被整体替换是最可疑的「历史消失」路径）：
                // replace=1 且行数下降时留痕，用户再报「消息不见」可直接读计数
                if (replaceWholeTable) {
                    diag(
                        "diag.rows.replace.${conversationId.take(14)}",
                        "replace=1 before=$before after=${table.size} seq=${frame.toSeq}",
                    )
                }
            } else if (replaceWholeTable) {
                rows[conversationId] = HashMap()
            }
            // 快照 state 双形态（iOS :1291-1319）：上游 main 扁平化（queue/
            // pendingInteractions/workflowRuns/goal/plan 全在快照顶层），旧桌面为嵌套
            // state 键。合并视图 = 嵌套 state ∪ 顶层扁平键——两种桌面形态下投影都成立。
            val merged = HashMap<String, JSONValue>(dict["state"]?.objectValue ?: emptyMap())
            var hasState = merged.isNotEmpty()
            for ((key, value) in dict) {
                if (key in snapshotStateKeys) {
                    merged[key] = value
                    hasState = true
                }
            }
            // 会话级模型选择的扁平位（上游 session-config.ts:7 为 config.modelSelection）：
            // 兼容投影到既有 state.modelSelection 读法
            val existingSelection = merged["modelSelection"]
            if (existingSelection == null || existingSelection.isNull) {
                val config = dict["config"]?.objectValue
                    ?: dict["state"]?.objectValue?.get("config")?.objectValue
                val selection = config?.get("modelSelection")
                if (selection != null && !selection.isNull) {
                    merged["modelSelection"] = selection
                    hasState = true
                }
            }
            if (hasState) {
                val state = JSONValue.Obj(merged)
                snapshotState[conversationId] = state
                merged["revision"]?.longValue()?.let {
                    conversationStateRevisions[conversationId] = it
                }
                refreshPendingInteractionsLocked(conversationId, state)
                // 重连兜底（iOS :1338-1348）：store 重连重建后 pendingInteractions 缓存
                // 为空；若快照带 state 但该键缺席（挂起交互在断线期间无变化→增量恢复
                // 不补发），全量 resync 一次补齐
                if (merged["pendingInteractions"] == null &&
                    pendingInteractions[conversationId] == null &&
                    conversationId !in pendingRecoveryRequested
                ) {
                    pendingRecoveryRequested.add(conversationId)
                    scope.launch { forceFullResyncForPending(conversationId) }
                }
                // workspace hook 审核补拉（web 对齐）：state 声明有 hook 准入而挂起
                // 交互缺席时主动补拉（web pending 补拉同路径）；写命令挂步骤 2，
                // 本批经 [onHookReviewRecoveryNeeded] 回调承载（null = 不补拉）。
                val admission = merged["workspaceHookAdmission"]?.objectValue
                if (admission != null &&
                    !admission["bundleDigest"]?.stringValue.isNullOrEmpty() &&
                    currentPendingInteractionLocked(conversationId, listOf("workspaceHookReview")) == null &&
                    conversationId !in hookReviewRecoveryRequested
                ) {
                    hookReviewRecoveryRequested.add(conversationId)
                    val callback = onHookReviewRecoveryNeeded
                    if (callback != null) {
                        val admissionValue = JSONValue.Obj(admission)
                        scope.launch { callback(conversationId, admissionValue) }
                    }
                }
                // G-008：冷快照必带 workflowRuns（snapshot.ts:497-499——漏这一处，
                // 刷新/重连后正在跑的 run 会静默消失）；键级整体替换
                merged["workflowRuns"]?.let { applyWorkflowRunsStateLocked(conversationId, it) }
                // 面板态（goal/plan/backgroundWorks/subagents）随快照到达
                yieldPanelStateLocked(conversationId)
            }
            // 要求 5：快照内 workflowRun 单数键（旧实现兼容；缺席保持既有缓存）
            extractWorkflowRun(dict)?.let { workflowRunStates[conversationId] = it }
        }
    }
    var stateChanged = false
    for (delta in frame.deltas) {
        if (applyDeltaLocked(conversationId, delta)) {
            stateChanged = true
        }
    }
    if (stateChanged) {
        yieldPanelStateLocked(conversationId)
    }
    rebuildMessagesLocked(conversationId)
}

/**
 * delta 应用（iOS applyDelta 直译；A10：键级整替，绝无字段级深合并）。
 * 返回 true 表示本条 delta 改变了会话状态/面板投影（state.updated / workflowRun.*），
 * 由 handleConversationFrameLocked 在帧末合并广播一次 yieldPanelStateLocked。
 */
internal fun RemoteConversationStore.applyDeltaLocked(conversationId: String, delta: JSONValue): Boolean {
    val dict = delta.objectValue ?: return false
    return when (dict["op"]?.stringValue) {
        "row.appended" -> {
            val row = dict["row"] ?: return false
            val rowId = row.objectValue?.get("rowId")?.intValue ?: return false
            rows.getOrPut(conversationId) { HashMap() }[rowId] = RowRecord(rowId, row)
            false
        }
        "row.upserted" -> {
            // 【实证·上游仓 apply.ts:87-98】：未加载窗口外 rowId 必须 no-op，禁止凭空插入造成分页空洞
            val row = dict["row"] ?: return false
            val rowId = row.objectValue?.get("rowId")?.intValue ?: return false
            val table = rows[conversationId] ?: return false
            if (!table.containsKey(rowId)) return false
            table[rowId] = RowRecord(rowId, row)
            false
        }
        "row.removed" -> {
            val fromRowId = dict["fromRowId"]?.intValue ?: return false
            val table = rows[conversationId] ?: return false
            table.keys.filter { it >= fromRowId }.forEach { table.remove(it) }
            val firstRowId = conversationFirstRowIds[conversationId]
            if (firstRowId != null && fromRowId <= firstRowId) {
                conversationFirstRowIds.remove(conversationId)
            }
            false
        }
        "row.delta" -> {
            // 流式逐字追加：仅允许作用于流式态行（服务端保证）；
            // path ∈ text|inputText|output.text|summaryText
            val rowId = dict["rowId"]?.intValue ?: return false
            val append = dict["append"]?.stringValue ?: return false
            val record = rows[conversationId]?.get(rowId) ?: return false
            // Swift `case .object(var rowDict)` 值拷贝语义 → toMutableMap 拷贝后回写
            val rowDict = record.json.objectValue?.toMutableMap() ?: return false
            val path = dict["path"]?.stringValue ?: "text"
            appendText(rowDict, path, append)
            rows[conversationId]?.put(rowId, RowRecord(rowId, JSONValue.Obj(rowDict)))
            false
        }
        "state.updated" -> {
            val patch = dict["patch"]?.objectValue ?: return false
            val current = snapshotState[conversationId]?.objectValue ?: emptyMap()
            val mergedState = HashMap(current)
            for ((key, value) in patch) {
                mergedState[key] = value // 键级整体替换，不深合并（A10）
            }
            val merged = JSONValue.Obj(mergedState)
            snapshotState[conversationId] = merged
            patch["revision"]?.longValue()?.let {
                conversationStateRevisions[conversationId] = it
            }
            refreshPendingInteractionsLocked(conversationId, merged)
            // G-008：state.updated 的 workflowRuns 键（delta.ts:50；键级整体替换）
            patch["workflowRuns"]?.let { applyWorkflowRunsStateLocked(conversationId, it) }
            // state.patch 内也可能携带 workflowRun 单数键（旧实现兼容）
            patch["workflowRun"]?.let { workflowRunStates[conversationId] = it }
            // 任意非空 state patch 均触发一次面板/状态投影刷新（涵盖 modelSelection/collaborationMode/
            // followupMode/workspaceHookAdmission/workflowRuns/phase 等此前未列举的键）
            patch.isNotEmpty()
        }
        "workflowRun.updated" -> {
            // G-008 专属增量 op（delta.ts:122）——header 键整键替换（run patch +
            // cleared 清除）+ actors/nodes 条目按 (siteId, ordinal) 整条替换/移除
            applyWorkflowRunUpdatedLocked(conversationId, dict)
            true
        }
        "workflowRun.removed" -> {
            // run 被生产者淘汰（delta.ts:140；只有生产者淘汰且必须说出来）
            val runId = dict["runId"]?.stringValue
            if (runId != null) {
                val table = workflowRunTables[conversationId]
                if (table != null) {
                    val remaining = table.runs.filter {
                        it.objectValue?.get("runId")?.stringValue != runId
                    }
                    val incomingRev = dict["revision"]?.longValue()
                    val revision = if (incomingRev != null) maxOf(table.revision, incomingRev) else table.revision
                    workflowRunTables[conversationId] = WorkflowRunTable(revision, remaining)
                }
            }
            workflowRunStates.remove(conversationId)
            true
        }
        else -> false
    }
}

/** streamablePath：text | inputText | output.text | summaryText（core.ts 口径；iOS :1455-1468）。 */
internal fun RemoteConversationStore.appendText(row: MutableMap<String, JSONValue>, path: String, append: String) {
    when (path) {
        "text", "inputText", "summaryText" -> {
            val existing = row[path]?.stringValue ?: ""
            row[path] = JSONValue.Str(existing + append)
        }
        "output.text" -> {
            val output = HashMap(row["output"]?.objectValue ?: emptyMap())
            val existing = output["text"]?.stringValue ?: ""
            output["text"] = JSONValue.Str(existing + append)
            row["output"] = JSONValue.Obj(output)
        }
        else -> Unit
    }
}

/** 挂起交互/模型选择/协作模式投影（iOS refreshPendingInteractions :1470-1489 直译）。 */
internal fun RemoteConversationStore.refreshPendingInteractionsLocked(conversationId: String, state: JSONValue) {
    val array = state.objectValue?.get("pendingInteractions")?.arrayValue
    if (array != null) {
        pendingInteractions[conversationId] = JSONValue.Arr(array)
    }
    // 会话级模型选择——**权威源是 `config.modelSelection`**（不是顶层同名字段）。
    //
    // 【实证·上游仓 session-config.ts:5-7】`sessionConfigStateSchema.modelSelection`
    // 的注释原文：「Session 接受并持久化的稀疏选择意图；provider/model/thought 仅为
    // UI effective 投影」——即 `switchModelConfig` 成功后写的是 **config 区**
    // （`record.app.setModel` → `onModelSelected` → config 投影），随后补发
    // ModelSelected 事件（commands/handlers/model-config.ts:76-130）。
    //
    // 【2026-11-24 真机取证】新建会话 → 选 ccgithub/deepseek-v4.1-flash → 发送：
    // `switchModelConfig` 回 `status=accepted`，投影里
    //   顶层 state.modelSelection  = GLM-5.4（**旧值，滞后**）
    //   state.config.modelSelection = deepseek/deepseek-v4.1-flash（**新值**）
    // 原实现优先读顶层 → chip 恒旧值、后续轮也读错。顶层只在 config 缺席时兜底
    // （旧桌面兼容；上游 schema 无顶层该键）。
    val config = state.objectValue?.get("config")?.objectValue
    val fromConfig = config?.get("modelSelection")?.takeIf { !it.isNull }
    val fromTopLevel = state.objectValue?.get("modelSelection")?.takeIf { !it.isNull }
    (fromConfig ?: fromTopLevel)?.let { sessionModelSelections[conversationId] = it }
    // 会话协作模式（state.config.mode 权威源；nil/空 = 桌面尚未投影，不落）。
    // v1.33 三态（上游 product-projection.ts:3785 投影 + ChatViewModel 护栏的 :store 承载）：
    // ① 本地切换护栏窗（3s）内旧投影不回闪（ack 已权威成功、config.mode 增量未达——
    //    忙 turn 期间增量可滞后分钟级，真机 14:08 实证）；
    // ② 未知态待定期（switchCollaborationMode 收到 status 缺席/词表外回执）首个投影
    //    即定案（桌面真态说话）并清失败行；
    // ③ 常规覆盖：投影值落表（桌面改回/工具路径 enterPlanMode/exitPlanMode 双路共用投影）。
    val mode = state.objectValue?.get("config")?.objectValue?.get("mode")?.stringValue
    if (!mode.isNullOrEmpty()) {
        val guard = lastLocalModeSwitches[conversationId]
        val inGuardWindow = guard != null && (nowMs() - guard.second) < RemoteConversationStore.MODE_SWITCH_GUARD_MS
        when {
            pendingUnknownModeValues.containsKey(conversationId) -> {
                // 未知态定案：不管与请求值是否一致——桌面实际已受理与否由投影说话
                pendingUnknownModeValues.remove(conversationId)
                sessionCollaborationModes[conversationId] = mode
                collaborationModeFailures.remove(conversationId)
            }
            inGuardWindow && guard!!.first != mode -> Unit // 护栏窗内旧投影：不回闪乐观值
            else -> sessionCollaborationModes[conversationId] = mode
        }
    }
}

/** workflowRuns 状态键 → 表（整键替换；无 runs 数组形态忽略）（iOS :3332-3358 直译）。 */
internal fun RemoteConversationStore.applyWorkflowRunsStateLocked(conversationId: String, value: JSONValue) {
    val dict = value.objectValue ?: return
    val runs = dict["runs"]?.arrayValue ?: return
    workflowRunTables[conversationId] = WorkflowRunTable(
        revision = dict["revision"]?.longValue() ?: 0L,
        runs = runs,
    )
    // 快照/增量一到即落盘镜像（iOS persistWorkflowMirror :3424 同挂点；截尾 4 条）
    workflowMirrorStore?.save(conversationId, runs.takeLast(RemoteConversationStore.WORKFLOW_MIRROR_CAP))
}

private fun isCompleteWorkflowRunHeader(header: Map<String, JSONValue>): Boolean {
    val runId = header["runId"]?.stringValue
    val status = header["status"]?.stringValue
    if (runId.isNullOrEmpty() || status.isNullOrEmpty()) return false
    if (header["usage"]?.objectValue == null) return false
    if (header["lastEventSequence"]?.longValue() == null) return false
    return true
}

/**
 * workflowRun.updated（delta.ts:122；workflow-runs-delta.ts:309-348）：
 * - revision 取 max；
 * - 未知 run 仅当必填 header 键齐全时诞生，残缺 patch 按 no-op（仅跟进 revision）；
 * - header 键整键替换（run patch + cleared 清除）+ actors/nodes 按 (siteId, ordinal) 整条 upsert/移除。
 */
internal fun RemoteConversationStore.applyWorkflowRunUpdatedLocked(conversationId: String, dict: Map<String, JSONValue>) {
    val runId = dict["runId"]?.stringValue ?: return
    val existing = workflowRunTables[conversationId]
    var revision = existing?.revision ?: 0L
    val runs = ArrayList(existing?.runs ?: emptyList())
    dict["revision"]?.longValue()?.let { revision = maxOf(revision, it) }
    var index = runs.indexOfFirst { it.objectValue?.get("runId")?.stringValue == runId }
    // ① 新建条目（仅完整 header 才允许诞生；残缺增量按 no-op 处理，只更新 revision 不造幽灵行）
    if (index < 0) {
        val fullRun = dict["run"]?.objectValue
        if (fullRun != null && isCompleteWorkflowRunHeader(fullRun)) {
            runs.add(JSONValue.Obj(fullRun))
            index = runs.size - 1
        } else {
            if (existing != null && revision != existing.revision) {
                workflowRunTables[conversationId] = WorkflowRunTable(revision, runs)
            }
            return
        }
    }
    val entry = HashMap(runs[index].objectValue ?: return)
    // ② header 键整键替换：run patch 逐键覆盖 + cleared 键删除（无深合并）
    dict["run"]?.objectValue?.let { patch -> entry.putAll(patch) }
    dict["cleared"]?.arrayValue?.forEach { cleared ->
        cleared.stringValue?.let { entry.remove(it) }
    }
    // ③ actors/nodes 条目按 (siteId, ordinal) 整条替换/移除（workflow-runs-delta.ts 规则）
    fun upsertEntries(key: String, incoming: List<JSONValue>?, removed: List<JSONValue>?) {
        val list = ArrayList(entry[key]?.arrayValue ?: emptyList())
        for (ref in removed ?: emptyList()) {
            val d = ref.objectValue ?: continue
            val siteId = d["siteId"]?.stringValue ?: continue
            val ordinal = d["ordinal"]?.intValue ?: continue
            list.removeAll {
                it.objectValue?.get("siteId")?.stringValue == siteId &&
                    it.objectValue?.get("ordinal")?.intValue == ordinal
            }
        }
        for (item in incoming ?: emptyList()) {
            val d = item.objectValue ?: continue
            val siteId = d["siteId"]?.stringValue ?: continue
            val ordinal = d["ordinal"]?.intValue ?: continue
            val at = list.indexOfFirst {
                it.objectValue?.get("siteId")?.stringValue == siteId &&
                    it.objectValue?.get("ordinal")?.intValue == ordinal
            }
            if (at >= 0) {
                list[at] = item // 条目整条替换
            } else {
                list.add(item)
            }
        }
        entry[key] = JSONValue.Arr(list)
    }
    upsertEntries("actors", incoming = dict["actors"]?.arrayValue, removed = dict["removedActors"]?.arrayValue)
    upsertEntries("nodes", incoming = dict["nodes"]?.arrayValue, removed = dict["removedNodes"]?.arrayValue)

    runs[index] = JSONValue.Obj(entry)
    workflowRunTables[conversationId] = WorkflowRunTable(revision, runs)
    // 增量应用后同落镜像（iOS applyWorkflowRunUpdated :3414 同挂点）
    workflowMirrorStore?.save(conversationId, runs.takeLast(RemoteConversationStore.WORKFLOW_MIRROR_CAP))
}

/** pending 兜底：订阅缺失时先走既有自愈链，再 base null 全量 resync。 */
internal suspend fun RemoteConversationStore.forceFullResyncForPending(conversationId: String) {
    if (mutex.withLock { conversationSubscriptionIds[conversationId] == null }) {
        ensureConversationSubscribed(conversationId)
    }
    val subId = mutex.withLock { conversationSubscriptionIds[conversationId] } ?: return
    forceFullResync(conversationId, subId)
}

/**
 * 无水位全量 resync（服务端重发全量快照，含 state.workflowRuns）。workspace 信封必须与
 * 订阅一致【实证·上游仓 zcodeAgentConnectionScope.resyncOwned：ownership 按
 * workspaceKey(params) 匹配订阅登记——缺 workspace/带错 workspace 都会
 * fault.subscription.notOwned】。
 */
internal suspend fun RemoteConversationStore.forceFullResyncImpl(conversationId: String, subscriptionId: String) {
    val fields = LinkedHashMap<String, JSONValue>()
    fields["subscriptionId"] = JSONValue.Str(subscriptionId)
    fields["base"] = JSONValue.Null
    applySessionTarget(fields, conversationId)
    // 全量语义标记：下一帧快照 rows 整表替换（handleConversationFrameLocked 回收）
    mutex.withLock { fullResyncSnapshotsPending.add(conversationId) }
    try {
        transport.call("zcode-agent", "resyncConversationV4", RPCValue.json(JSONValue.Obj(fields)))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // iOS `_ = try?` 同口径
    }
}

/** 绕过差分的直发全量替换：lastYieldedMessages 必须与订阅方实收保持一致（iOS :3325-3329）。 */
internal suspend fun RemoteConversationStore.yieldReplacedSyncingBaseline(conversationId: String) {
    val latest = mutex.withLock {
        val latest = messages[conversationId] ?: emptyList()
        lastYieldedMessages[conversationId] = latest
        latest
    }
    yieldToAll(ConversationEvent.MessagesReplaced(conversationId, latest))
}

/** 面板态变更广播（iOS yieldPanelState :3703 的投影面：观察方重读面板投影）。 */
internal fun RemoteConversationStore.yieldPanelStateLocked(conversationId: String) {
    yieldToAll(ConversationEvent.PanelStateUpdated(conversationId))
}

/**
 * 设置写入（iOS ChatView.swift:141 随设置变更写入 + 触发重载同口径）：置标记后对
 * 全部已装配会话整体重建——差分事件由 [yieldMessageEventsLocked] 的共享前缀/收缩
 * 判定自动表达为 replaced（订阅方幂等替换，开关即时生效，无需重进会话）。
 */
internal suspend fun RemoteConversationStore.setShowThinkingProcessImpl(enabled: Boolean) {
    if (showThinkingProcess == enabled) {
        showThinkingProcess = enabled
        return
    }
    showThinkingProcess = enabled
    mutex.withLock {
        for (conversationId in messages.keys) {
            rebuildMessagesLocked(conversationId)
        }
    }
}

/**
 * 行集合 → ChatMessage 序列。乐观回显去重：服务端同文本 userInput 行抵达后移除在途
 * 回显（防快照/重连双气泡）。须在 [mutex] 临界区内调用。
 */
internal fun RemoteConversationStore.rebuildMessagesLocked(conversationId: String) {
    val table = rows[conversationId] ?: emptyMap()
    val result = ArrayList<ChatMessage>()
    val serverUserTexts = HashSet<String>()
    val serverSourceCommandIds = HashSet<String>()
    // 工作流完成卡轮尾落卡（桌面 WorkflowCompletionCard 同位形）：通知行是轮的
    // turnHeader（轮首），卡在轮尾——缓存到下一个轮边界（任一 turnHeader 行）或行
    // 序列末尾再落，digest 文本在前、卡在后
    var pendingWorkflowCompletion: Pair<Int, WorkflowCompletionCard>? = null
    // 当前轮的 fileChanges（turnHeader 行投影，随该轮助手消息落到 UI）
    var currentTurnChanges: cn.zhupi.android.protocol.TurnFileChanges? = null
    // 回合分组（web conversationTurnRenderUnits 口径）：turnHeader = 轮边界；
    // 同轮消息 shared turnIndex（UI 按此聚合渲染 / 折叠工作摘要）。
    var turnIndex = 0
    var turnId: String? = null
    // 当前轮的权威工时（turnHeader 行 startedAt/endedAt/activeMs/state 投影）。
    // 2026-11-28 用户「web 底下有工作中和时间，这个要补上」——此前 turnHeader 只取
    // fileChanges，工时四键丢弃，于是「工作中/已工作」在 App 上没有数据来源。
    // 【实证·上游仓 conversationTurnWorkSegments.ts:11-22 + protocol-spec 4.4.2】
    var currentTurnWork: cn.zhupi.android.protocol.TurnWorkStatus? = null
    fun emit(message: ChatMessage) {
        result.add(
            message.copy(
                turnIndex = turnIndex,
                turnId = turnId,
                turnWork = currentTurnWork,
            ),
        )
    }
    for (rowId in table.keys.sorted()) {
        val record = table[rowId] ?: continue
        val row = record.json.objectValue ?: continue
        val kind = row["kind"]?.stringValue ?: continue
        val rowTime = rowTimestamp(row)
        if (kind == "turnHeader") {
            currentTurnChanges = row["fileChanges"]?.objectValue?.let { ch ->
                cn.zhupi.android.protocol.TurnFileChanges(
                    files = ch["files"].longValue()?.toInt() ?: 0,
                    additions = ch["additions"].longValue()?.toInt() ?: 0,
                    deletions = ch["deletions"].longValue()?.toInt() ?: 0,
                    reverted = ch["state"]?.stringValue == "reverted",
                    discontinuous = ch["discontinuous"]?.boolValue ?: false,
                    // turnHeader 行游标（web fileChangesTarget 同款：
                    // SessionPane.tsx:875-879 {rowId, entityId}）——
                    // 变更条点开拉明细的 RPC 游标；entityId 缺席 = 旧桌面行，
                    // 明细不可拉（UI 不出展开入口）
                    targetRowId = rowId,
                    targetEntityId = rowEntityId(row),
                )
            }
            // 本轮权威工时（与 fileChanges 同源行；iOS parseTurnWork 同构）
            currentTurnWork = parseTurnWork(row)
            pendingWorkflowCompletion?.let { pending ->
                emit(
                    ChatMessage(
                        id = "row-${pending.first}-wfdone", role = MessageRole.agent, text = "",
                        rowKind = "workflowCompletion",
                        workflowCompletion = pending.second,
                        timestamp = rowTime,
                    ),
                )
            }
            pendingWorkflowCompletion = null
            // 新回合开始（turnHeader 即轮首；行携带 turnId 时记下）
            turnIndex += 1
            turnId = row["turnId"]?.stringValue ?: turnId
        }
        when (kind) {
            "userInput" -> {
                val text = row["text"]?.stringValue ?: ""
                serverUserTexts.add(text)
                val sourceCommandId = row["sourceCommandId"]?.stringValue
                if (!sourceCommandId.isNullOrEmpty()) {
                    serverSourceCommandIds.add(sourceCommandId)
                }
                emit(
                    ChatMessage(
                        id = "row-$rowId", role = MessageRole.user,
                        text = text,
                        timestamp = rowTime,
                        // G-014：桌面随行下发的图片/文件附件（截图类用户消息常见）
                        attachments = extractAttachmentRefs(row),
                        // P1-3 编辑重发行游标（C-1 修正：entityId 缺失 → UI 不渲染入口、store 拒发）
                        entityId = rowEntityId(row),
                        rowKind = "userInput",
                    ),
                )
            }
            "assistantText" -> {
                val state = row["state"]?.stringValue ?: "complete"
                // P1-3 反馈态服务端回读（行上 feedback "like"|"dislike"|缺席三态）
                val feedback = when (row["feedback"]?.stringValue) {
                    "like" -> true
                    "dislike" -> false
                    else -> null
                }
                emit(
                    ChatMessage(
                        id = "row-$rowId", role = MessageRole.agent,
                        text = row["text"]?.stringValue ?: "",
                        status = if (state == "streaming") MessageStatus.streaming else MessageStatus.done,
                        timestamp = rowTime,
                        entityId = rowEntityId(row),
                        rowKind = "assistantText",
                        turnChanges = currentTurnChanges,
                        feedback = feedback,
                    ),
                )
            }
            "reasoning" -> {
                // 项 4：reasoning → ThinkingContent 折叠块（不再 💭 前缀平铺进正文流）
                val state = row["state"]?.stringValue ?: "complete"
                val text = row["text"]?.stringValue ?: ""
                if (text.isEmpty()) continue
                val messageId = "row-$rowId"
                val thinkingState: ThinkingState
                val now = System.currentTimeMillis()
                when (state) {
                    "streaming" -> {
                        thinkingState = ThinkingState.streaming
                        if (reasoningStartedAt[messageId] == null) {
                            reasoningStartedAt[messageId] = now
                        }
                    }
                    "error", "cancelled", "interrupted", "aborted" ->
                        thinkingState = ThinkingState.interrupted
                    else -> {
                        thinkingState = ThinkingState.done
                        reasoningStartedAt[messageId]?.let { startedAt ->
                            reasoningDuration[messageId] = (now - startedAt) / 1000.0
                        }
                    }
                }
                emit(
                    ChatMessage(
                        id = messageId, role = MessageRole.agent,
                        text = "",
                        status = if (thinkingState == ThinkingState.streaming) {
                            MessageStatus.streaming
                        } else {
                            MessageStatus.done
                        },
                        timestamp = rowTime,
                        thinking = ThinkingContent(
                            text = text,
                            state = thinkingState,
                            startedAt = reasoningStartedAt[messageId],
                            duration = reasoningDuration[messageId],
                        ),
                    ),
                )
            }
            "todo", "todos", "plan", "taskPlan", "todoList" -> {
                // 行级 plan/todo 兜底（当前桌面 v4 的 todos 挂在会话 state 而非行）
                val todos = parseTodoRow(row, rowId)
                if (!todos.isNullOrEmpty()) {
                    emit(
                        ChatMessage(
                            id = "row-$rowId", role = MessageRole.agent,
                            text = "",
                            status = MessageStatus.done,
                            timestamp = rowTime,
                            todos = todos,
                        ),
                    )
                }
            }
            "toolCall" -> {
                emit(toolCallRowMessage(row, rowId, "row-$rowId", includeRetryCursor = true, timestampMs = rowTime))
            }
            // v4 hookInvocation 行（rows.ts:329-351）：**不进消息流**（web 行渲染
            // 同样 return null，ConversationShareReadonlyTimeline.tsx:826-828），
            // 只按轮汇总成「本轮 Hook 详情」入口。此前本端连解析都没有（else 静默跳过）
            // → 完全不知道发生过 Hook。这里解析并保留在消息列表里，渲染层跳过。
            "hookInvocation" -> {
                parseHookInvocation(row, rowId)?.let { hook ->
                    emit(
                        ChatMessage(
                            id = "row-$rowId", role = MessageRole.agent,
                            text = "",
                            status = MessageStatus.done,
                            timestamp = rowTime,
                            rowKind = "hookInvocation",
                            turnId = turnId,
                            turnIndex = turnIndex,
                            hookInvocation = hook,
                        ),
                    )
                }
            }
            // v4 timelineMarker 行（rows.ts:441-449）：时间轴分隔标记。此前无此分支，
            // marker 行被**静默丢弃**——模型切换/上下文压缩/目标校验/fork 派生提示全不可见。
            "timelineMarker" -> {
                parseTimelineMarker(row)?.let { marker ->
                    emit(
                        ChatMessage(
                            id = "row-$rowId", role = MessageRole.agent,
                            text = "",
                            status = MessageStatus.done,
                            timestamp = rowTime,
                            rowKind = "timelineMarker",
                            timelineMarker = marker,
                        ),
                    )
                }
            }
            "subagent" -> {
                val subagentType = row["subagentType"]?.stringValue ?: ""
                val subagentStatus = row["status"]?.stringValue
                val subagentSummary = row["summaryText"]?.stringValue
                emit(
                    ChatMessage(
                        id = "row-$rowId", role = MessageRole.agent,
                        text = "🤖 子智能体 · $subagentType：" + (subagentSummary ?: ""),
                        timestamp = rowTime,
                        subagent = SubagentSummary(
                            type = subagentType,
                            status = subagentStatus,
                            summary = subagentSummary,
                        ),
                    ),
                )
            }
            "artifact" -> {
                val name = row["displayName"]?.stringValue
                    ?: row["name"]?.stringValue ?: "产物"
                val type = row["artifactType"]?.stringValue
                    ?: row["type"]?.stringValue ?: "file"
                val bytes = jsonLongValue(row["sizeBytes"])
                    ?: jsonLongValue(row["byteSize"])
                    ?: jsonLongValue(row["size"])
                    ?: jsonLongValue(row["bytes"])
                emit(
                    ChatMessage(
                        id = "row-$rowId", role = MessageRole.agent,
                        text = "📦 产物 · $name（$type）",
                        timestamp = rowTime,
                        attachments = extractAttachmentRefs(row),
                        artifact = ArtifactRowInfo(name = name, kind = type, bytes = bytes),
                    ),
                )
            }
            "turnHeader" -> {
                // 工作流完成通知轮 → 轮尾落完成卡；其余 turnHeader 维持不进消息流
                parseWorkflowCompletionRow(row)?.let { card ->
                    pendingWorkflowCompletion = rowId to card
                }
            }
            else -> {
                // hookInvocation 不进消息流（web 行渲染同样 return null，
                // ConversationShareReadonlyTimeline.tsx:826-828；它只汇总进「本轮 Hook
                // 详情」入口 ConversationHookDetailsAction——移动端无该面，遗留项）。
                // 其余未知 kind 一并静默跳过：v4 新增行类型必须显式加分支，否则不渲染
                // （timelineMarker 曾因此整类丢失，见本文件 timelineMarker 分支注释）。
            }
        }
    }
    pendingWorkflowCompletion?.let { pending ->
        result.add(
            ChatMessage(
                id = "row-${pending.first}-wfdone", role = MessageRole.agent, text = "",
                rowKind = "workflowCompletion",
                workflowCompletion = pending.second,
                timestamp = System.currentTimeMillis(),
            ),
        )
    }
    // 在途回显：服务端行 sourceCommandId 与发送 commandId 相等（精确）或同文本
    // （旧行兜底）任一命中即消费掉；未抵达的按锚点插入保持时间序
    // （服务端不回推用户行时，回显应位于其发送后的助手回复之前）
    val outstanding = pendingLocalSends[conversationId]
    if (!outstanding.isNullOrEmpty()) {
        val consumedIDs = outstanding.entries
            .filter { entry ->
                serverSourceCommandIds.contains(entry.value.commandId) ||
                    serverUserTexts.contains(entry.value.text)
            }
            .map { it.key }
        for (echoId in consumedIDs) {
            outstanding.remove(echoId)
        }
        var insertedCount = 0
        for ((echoId, entry) in outstanding.entries.sortedBy { it.value.anchor }) {
            val index = (entry.anchor + insertedCount).coerceIn(0, result.size)
            result.add(
                index,
                ChatMessage(
                    id = echoId, role = MessageRole.user, text = entry.text,
                    timestamp = System.currentTimeMillis(),
                ),
            )
            insertedCount += 1
        }
    }
    // 「显示思考过程」关闭（iOS :2049-2063 同构）：每轮（自上一条 user 行起计）
    // 只保留首条 reasoning，其余隐藏——不删投影行，仅收敛消息流呈现；设置随开关
    // 变更写入 showThinkingProcess 并整体重建（iOS ChatView.swift:154 onChange 同口径）
    if (!showThinkingProcess) {
        var inTurnReasoningSeen = false
        val iterator = result.listIterator()
        while (iterator.hasNext()) {
            val message = iterator.next()
            if (message.role == MessageRole.user) {
                inTurnReasoningSeen = false
                continue
            }
            if (message.thinking != null) {
                if (inTurnReasoningSeen) {
                    iterator.remove()
                } else {
                    inTurnReasoningSeen = true
                }
            }
        }
    }
    // 项 3：会话 state.todos（桌面 v4 口径）→ 流末尾常驻流程面板消息（随 state.updated 增量刷新）
    val stateTodos = parseStateTodos(snapshotState[conversationId])
    if (stateTodos != null) {
        result.removeAll { it.id == "state-todos" }
        result.add(
            ChatMessage(
                id = "state-todos", role = MessageRole.agent,
                text = "",
                status = MessageStatus.done,
                timestamp = System.currentTimeMillis(),
                todos = stateTodos,
            ),
        )
    }
    // 回显被服务端行消费 / row.removed 等导致列表收缩时，append/update 差分事件
    // 无法表达删除——补发 messagesReplaced 全量事件（订阅方幂等替换）
    val didShrink = result.size < (lastYieldedMessages[conversationId]?.size ?: 0)
    messages[conversationId] = result
    yieldMessageEventsLocked(conversationId, result)
    if (didShrink) {
        yieldToAll(ConversationEvent.MessagesReplaced(conversationId, result))
    }
}

/**
 * 差分事件（iOS yieldMessageEvents :1812-1832 直译）：回显消费即中段变更（尾部
 * 「删回显+加行」总数不变，append 语义表达不了）；共享前缀任一 id 错位即发全量
 * replaced，驱动订阅方整表重建。须在 [mutex] 临界区内调用。
 */
internal fun RemoteConversationStore.yieldMessageEventsLocked(conversationId: String, latest: List<ChatMessage>) {
    val previous = lastYieldedMessages[conversationId] ?: emptyList()
    val headDrifted = previous.size > 0 &&
        previous.zip(latest).any { (p, l) -> p.id != l.id }
    // 首帧 / 头部插入（loadOlder 前置历史）/ 收缩：尾部 append 语义表达不了，发全量 replaced
    if (previous.isEmpty() || previous.firstOrNull()?.id != latest.firstOrNull()?.id ||
        latest.size < previous.size || headDrifted
    ) {
        yieldToAll(ConversationEvent.MessagesReplaced(conversationId, latest))
    } else {
        for (index in previous.size until latest.size) {
            yieldToAll(ConversationEvent.MessageAppended(conversationId, latest[index]))
        }
        for (message in latest) {
            val old = previous.firstOrNull { it.id == message.id }
            if (old != null && old != message) {
                yieldToAll(ConversationEvent.MessageUpdated(conversationId, message))
            }
        }
    }
    lastYieldedMessages[conversationId] = latest
}

internal fun RemoteConversationStore.yieldToAll(event: ConversationEvent) {
    // tryEmit + DROP_OLDEST 缺省 SUSPEND 会把慢收集器反压进锁内（锁内禁挂起红线）；
    // UI 事件允许丢弃（订阅方以 messages() 全量重读兜底），iOS continuation.yield
    // 满载丢弃同口径
    events.tryEmit(event)
}

/** 行 → 附件引用列表（G-014 宽容解析：attachments 数组（字符串或 {ref} 对象）、顶层 ref）（iOS :1791-1801）。 */
internal fun RemoteConversationStore.extractAttachmentRefsImpl(row: Map<String, JSONValue>): List<String> {
    val refs = ArrayList<String>()
    fun push(value: JSONValue?) {
        when {
            value == null -> Unit
            !value.stringValue.isNullOrEmpty() -> value.stringValue?.let { refs.add(it) }
            !value.objectValue?.get("ref")?.stringValue.isNullOrEmpty() ->
                value.objectValue?.get("ref")?.stringValue?.let { refs.add(it) }
        }
    }
    row["attachments"]?.arrayValue?.forEach { push(it) }
    if (refs.isEmpty()) push(row["ref"])
    return refs
}

/**
 * 行时间戳宽容解析（timestamp/createdAt/at/ts；毫秒数或 ISO 双形态）。
 * 缺失/不可解析回落到达时刻（历史快照一次性到达时到达时刻≠真实时间，仅作兜底）。
 */
internal fun RemoteConversationStore.rowTimestampImpl(row: Map<String, JSONValue>): Long {
    for (key in listOf("timestamp", "createdAt", "at", "ts")) {
        val value = row[key] ?: continue
        jsonLongValue(value)?.takeIf { it > 0 }?.let { return it }
        value.stringValue?.let { iso ->
            SessionSummaryParser.parseIsoMillis(iso)?.let { return it }
        }
    }
    return System.currentTimeMillis()
}

/** toolName → ToolKind（M9 与 iOS mapToolKind 同序：todo 先于 read/write，补齐 mcp/webfetch/search）。 */
internal fun RemoteConversationStore.mapToolKind(toolName: String?): ToolKind {
    val name = (toolName ?: "").lowercase()
    return when {
        name.contains("todo") -> ToolKind.todo
        name.contains("bash") || name.contains("shell") || name.contains("terminal") -> ToolKind.bash
        name.contains("edit") || name.contains("write") || name.contains("patch") ||
            name.contains("apply") -> ToolKind.edit
        name.contains("read") || name.contains("grep") || name.contains("glob") ||
            name.contains("list") -> ToolKind.read
        name.contains("ask") || name.contains("question") -> ToolKind.ask
        name.contains("browser") || name.contains("navigate") -> ToolKind.browser
        name.contains("mcp") -> ToolKind.mcp
        name.contains("webfetch") || name.contains("web_fetch") || name.contains("fetch") -> ToolKind.webfetch
        name.contains("websearch") || name.contains("search") -> ToolKind.search
        else -> ToolKind.bash
    }
}

/** inputStreaming|pendingApproval|running → .running；success → .done；error|cancelled → .failed（iOS :1861-1867）。 */
internal fun RemoteConversationStore.mapToolStatus(status: String): ToolCallStatus = when (status) {
    "success" -> ToolCallStatus.done
    "error", "cancelled" -> ToolCallStatus.failed
    else -> ToolCallStatus.running
}

/**
 * `timelineMarker` 行 → 时间轴分隔（`timelineMarkerPayloadSchema` union）
 * 【实证·上游仓 rows.ts:355-424】。marker 在 `row.marker` 子对象内。
 *
 * 未识别的 type 也返回非 null 对象（[TimelineMarkerInfo.isVisible] 为 false）——
 * 让解析层如实**看见**新类型（长度/计数不错位），渲染层按 web 同口径 `default: null` 跳过。
 */
/** `hookInvocation` 行 → Hook 详情投影（`hookInvocationRowSchema` + `executions[]`）。 */
internal fun RemoteConversationStore.parseHookInvocation(
    row: Map<String, JSONValue>,
    rowId: Int,
): HookInvocationInfo? {
    val id = row["hookInvocationId"]?.stringValue ?: "row-$rowId"
    val executions = row["executions"]?.arrayValue.orEmpty().mapNotNull { item ->
        val d = item.objectValue ?: return@mapNotNull null
        val runId = d["hookRunId"]?.stringValue ?: return@mapNotNull null
        HookExecutionInfo(
            hookRunId = runId,
            hookIndex = d["hookIndex"]?.intValue ?: 0,
            didExecute = d["didExecute"]?.boolValue ?: false,
            state = d["state"]?.stringValue ?: "",
            outcome = d["outcome"]?.stringValue,
            blockReason = d["blockReason"]?.stringValue,
            startedAt = d["startedAt"]?.stringValue?.let(SessionSummaryParser::parseIsoMillis)
                ?: d["startedAt"]?.longValue(),
            endedAt = d["endedAt"]?.stringValue?.let(SessionSummaryParser::parseIsoMillis)
                ?: d["endedAt"]?.longValue(),
            durationMs = d["durationMs"]?.longValue(),
            displayName = d["displayName"]?.stringValue ?: "",
            sourceKind = d["sourceKind"]?.stringValue ?: "",
            pluginName = d["pluginName"]?.stringValue,
            toolName = d["toolName"]?.stringValue,
        )
    }
    return HookInvocationInfo(
        hookInvocationId = id,
        hookEventName = row["hookEventName"]?.stringValue ?: "",
        hookCount = row["hookCount"]?.intValue ?: 1,
        state = row["state"]?.stringValue ?: "",
        lane = row["lane"]?.stringValue,
        anchorToolCallId = row["anchorToolCallId"]?.stringValue,
        executions = executions,
    )
}

internal fun RemoteConversationStore.parseTimelineMarker(row: Map<String, JSONValue>): TimelineMarkerInfo? {
    val marker = row["marker"]?.objectValue ?: return null
    val type = marker["type"]?.stringValue ?: return null
    return TimelineMarkerInfo(
        type = type,
        origin = marker["origin"]?.stringValue,
        status = marker["status"]?.stringValue ?: marker["outcome"]?.stringValue,
        fromProvider = marker["fromProvider"]?.stringValue,
        fromModel = marker["fromModel"]?.stringValue,
        toProvider = marker["toProvider"]?.stringValue,
        toModel = marker["toModel"]?.stringValue,
        iteration = marker["iteration"]?.intValue,
        parentSessionId = marker["parentSessionId"]?.stringValue,
        parentRowId = marker["parentRowId"]?.intValue,
    )
}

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
internal fun RemoteConversationStore.extractToolResultImagesImpl(row: Map<String, JSONValue>): List<ToolCallImage> {
    val displayObjects = listOfNotNull(
        row["output"]?.objectValue?.get("display")?.objectValue,
        row["display"]?.objectValue,
        row["output"]?.objectValue?.get("result")?.objectValue?.get("display")?.objectValue,
    )
    val images = mutableListOf<ToolCallImage>()
    for (display in displayObjects) {
        val media = display["media"]?.arrayValue ?: display["images"]?.arrayValue ?: continue
        for (item in media) {
            val dict = item.objectValue ?: continue
            val mimeType = dict["mimeType"]?.stringValue ?: dict["mime_type"]?.stringValue
            if (mimeType == null || !mimeType.startsWith("image/")) continue
            // 【实证·上游仓 toolDisplay.ts:221】：node_repl_images 使用 base64 键，cua media 使用 data 键
            val base64 = (dict["base64"]?.stringValue ?: dict["data"]?.stringValue)?.takeIf { it.isNotEmpty() }
            val artifactUri = dict["artifactUri"]?.stringValue ?: dict["uri"]?.stringValue
            // data 与 artifactUri 都没有 = 无法展示的空条目，不入列
            if (base64 == null && artifactUri == null) continue
            val fingerprint = (base64 ?: artifactUri ?: "").take(24).hashCode().toString(16)
            val image = ToolCallImage(
                id = "img-$mimeType-$fingerprint-${images.size}",
                mimeType = mimeType,
                base64 = base64,
                artifactUri = artifactUri,
            )
            if (image.isRenderable) images += image
        }
    }
    return images
}

/**
 * toolCall 行 → 工具卡消息（主会话 rebuildMessages 与子代理转录 actorTranscript
 * 共用同一份行映射，防两处漂移；iOS :1874-1907）。includeRetryCursor=false
 * （子代理只读转录）不带 entityId。
 */
internal fun RemoteConversationStore.toolCallRowMessageImpl(
    row: Map<String, JSONValue>,
    rowId: Int,
    id: String,
    includeRetryCursor: Boolean,
    timestampMs: Long = System.currentTimeMillis(),
): ChatMessage {
    val status = row["status"]?.stringValue ?: "running"
    val outputText = row["output"]?.objectValue?.get("text")?.stringValue
        ?: row["outputPreview"]?.objectValue?.get("text")?.stringValue
        ?: row["progress"]?.objectValue?.get("previewLine")?.stringValue
        ?: row["progress"]?.objectValue?.get("message")?.stringValue
        ?: row["progress"]?.objectValue?.get("text")?.stringValue
    // G-020：workflow 启动类工具调用宽容取关联 runId（行 result/回执内 runId 键）
    val rawToolName = row["toolName"]?.stringValue ?: row["name"]?.stringValue
    val toolName = (rawToolName ?: "").lowercase()
    // 工具输入摘要/标题（web buildToolDisplayModel primary/secondary 数据源；
    // input 为对象时取 description/summary，工具卡副标题用）
    val inputObj = row["input"]?.objectValue
    val description = inputObj?.get("description")?.stringValue
        ?: inputObj?.get("summary")?.stringValue
    val title = row["title"]?.stringValue
    val workflowRunId = if (toolName.contains("workflow")) {
        row["result"]?.objectValue?.get("runId")?.stringValue
            ?: row["runId"]?.stringValue
            ?: row["output"]?.objectValue?.get("runId")?.stringValue
    } else {
        null
    }
    val outputDisplay = row["output"]?.objectValue?.get("display")?.objectValue
    val rowDisplay = row["display"]?.objectValue
    val toolCall = ToolCall(
        id = row["toolCallId"]?.stringValue ?: "tool-$rowId",
        kind = mapToolKind(row["toolName"]?.stringValue),
        target = row["inputText"]?.stringValue ?: row["toolName"]?.stringValue ?: "",
        status = mapToolStatus(status),
        duration = null,
        addedLines = outputDisplay?.get("additions")?.intValue
            ?: rowDisplay?.get("additions")?.intValue
            ?: rowDisplay?.get("addedLines")?.intValue,
        removedLines = outputDisplay?.get("deletions")?.intValue
            ?: rowDisplay?.get("deletions")?.intValue
            ?: rowDisplay?.get("removedLines")?.intValue,
        output = outputText,
        diff = null,
        entityId = if (includeRetryCursor) row["entityId"]?.stringValue else null,
        workflowRunId = workflowRunId,
        toolName = rawToolName,
        description = description,
        title = title,
        images = extractToolResultImages(row),
    )
    return ChatMessage(
        id = id, role = MessageRole.agent,
        text = "",
        status = if (status == "running" || status == "inputStreaming" || status == "pendingApproval") {
            MessageStatus.streaming
        } else {
            MessageStatus.done
        },
        timestamp = timestampMs,
        toolCall = toolCall,
        // 工具结果的 artifact 引用（2026-11-28，用户第三次报障「图片还是不能查看」）。
        //
        // 真机 diag 实证：Read 读图后桌面把字节落成
        // `zcode-artifact://sess_…/tool-result-…`（diag.attachment.last 显示
        // mediaType=image/png bytes=162781——**能读到**），而 toolCallRowMessage
        // 此前**不提取任何 ref**，AttachmentStrip 永远收不到图。直接复用 userInput/
        // artifact 行同一个 extractAttachmentRefs（宽容多键），命中即由现成附件条
        // （attachmentPreview 分块读 → 缩略图 → 全屏）渲染，不另起通道。
        attachments = extractAttachmentRefs(row),
    )
}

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
internal suspend fun RemoteConversationStore.turnFileChangesImpl(
    sessionId: String,
    targetRowId: Int,
    targetEntityId: String,
): List<TurnFileChangeItem> {
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, sessionId)
    fields["target"] = JSONValue.Obj(
        mapOf(
            "rowId" to JSONValue.Int(targetRowId),
            "entityId" to JSONValue.Str(targetEntityId),
        ),
    )
    val (revision, epoch) = conversationBaseWatermark(sessionId)
    fields["baseRevision"] = JSONValue.Int(revision.toInt())
    fields["baseLogEpoch"] = JSONValue.Str(epoch)
    val result = try {
        transport.call(
            "zcode-agent", "conversationFileChangesV4", RPCValue.json(JSONValue.Obj(fields)),
            timeout = HISTORY_FETCH_TIMEOUT,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // 明细拉取失败：空列表（UI 侧把失败如实上屏由调用层捕获——这里不吞差异，
        // 失败信息经 UI 层 try/catch 透传 §5-12）
        throw e
    }
    val dict = result.jsonValue?.objectValue ?: return emptyList()
    return dict["items"]?.arrayValue.orEmpty().mapNotNull { item ->
        val d = item.objectValue ?: return@mapNotNull null
        val path = d["path"]?.stringValue?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val patches = parseTurnFilePatches(d["patches"]?.arrayValue.orEmpty(), path)
        TurnFileChangeItem(
            path = path,
            additions = d["additions"]?.longValue()?.toInt() ?: 0,
            deletions = d["deletions"]?.longValue()?.toInt() ?: 0,
            patches = patches,
        )
    }
}

private fun parseTurnFilePatches(patches: List<JSONValue>, path: String): List<cn.zhupi.android.protocol.DiffLine> {
    val result = ArrayList<cn.zhupi.android.protocol.DiffLine>()
    var idx = 0
    for (patchVal in patches) {
        val hunk = patchVal.objectValue ?: continue
        var oldNum = hunk["oldStart"]?.longValue()?.toInt() ?: 1
        val oldLines = hunk["oldLines"]?.longValue()?.toInt() ?: 0
        var newNum = hunk["newStart"]?.longValue()?.toInt() ?: 1
        val newLines = hunk["newLines"]?.longValue()?.toInt() ?: 0
        result.add(
            cn.zhupi.android.protocol.DiffLine(
                id = "$path-hunk-$idx",
                kind = cn.zhupi.android.protocol.DiffLineKind.hunk,
                text = "@@ -$oldNum,$oldLines +$newNum,$newLines @@",
            ),
        )
        idx += 1
        for (rawVal in hunk["lines"]?.arrayValue.orEmpty()) {
            val raw = rawVal.stringValue ?: continue
            when {
                raw.startsWith("+") -> {
                    result.add(
                        cn.zhupi.android.protocol.DiffLine(
                            id = "$path-$idx",
                            kind = cn.zhupi.android.protocol.DiffLineKind.add,
                            newNumber = newNum,
                            text = raw.drop(1),
                        ),
                    )
                    newNum += 1
                }
                raw.startsWith("-") -> {
                    result.add(
                        cn.zhupi.android.protocol.DiffLine(
                            id = "$path-$idx",
                            kind = cn.zhupi.android.protocol.DiffLineKind.del,
                            oldNumber = oldNum,
                            text = raw.drop(1),
                        ),
                    )
                    oldNum += 1
                }
                else -> {
                    val body = if (raw.startsWith(" ")) raw.drop(1) else raw
                    result.add(
                        cn.zhupi.android.protocol.DiffLine(
                            id = "$path-$idx",
                            kind = cn.zhupi.android.protocol.DiffLineKind.ctx,
                            oldNumber = oldNum,
                            newNumber = newNum,
                            text = body,
                        ),
                    )
                    oldNum += 1
                    newNum += 1
                }
            }
            idx += 1
        }
    }
    return result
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
internal fun RemoteConversationStore.parseSessionErrorImpl(control: Map<String, JSONValue>?): cn.zhupi.android.protocol.SessionErrorInfo? {
    val raw = control?.get("lastError")?.objectValue ?: return null
    val message = (raw["message"]?.stringValue ?: "").trim()
    if (message.isEmpty()) return null
    fun nonEmpty(key: String): String? =
        raw[key]?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
    return cn.zhupi.android.protocol.SessionErrorInfo(
        code = raw["code"]?.stringValue ?: "",
        message = message,
        detail = nonEmpty("detail"),
        traceId = nonEmpty("traceId"),
        recoverable = raw["recoverable"]?.boolValue == true,
        source = raw["source"]?.stringValue,
        at = raw["at"]?.longValue() ?: 0L,
    )
}

/** `state.control.apiRetry` → ApiRetryState（纯函数）。缺 attempt 视为无重试态。 */
internal fun RemoteConversationStore.parseApiRetryImpl(control: Map<String, JSONValue>?): cn.zhupi.android.protocol.ApiRetryState? {
    val raw = control?.get("apiRetry")?.objectValue ?: return null
    val attempt = raw["attempt"]?.intValue ?: return null
    return cn.zhupi.android.protocol.ApiRetryState(
        attempt = attempt,
        maxAttempts = raw["maxAttempts"]?.intValue ?: 0,
        nextRetryAt = raw["nextRetryAt"]?.longValue(),
        reasonCode = raw["reasonCode"]?.stringValue,
    )
}

/**
 * `turnHeaderRowSchema` / `state.latestFileChanges` → TurnFileChanges（纯函数，iOS `parseTurnFileChanges` 同构）。
 */
internal fun RemoteConversationStore.parseTurnFileChanges(
    row: Map<String, JSONValue>,
    rowId: Int? = null,
): cn.zhupi.android.protocol.TurnFileChanges? {
    val ch = row["fileChanges"]?.objectValue
        ?: row.takeIf { it.containsKey("files") || it.containsKey("additions") || it.containsKey("deletions") }
        ?: return null
    val files = ch["files"].longValue()?.toInt() ?: 0
    val additions = ch["additions"].longValue()?.toInt() ?: 0
    val deletions = ch["deletions"].longValue()?.toInt() ?: 0
    val reverted = ch["state"]?.stringValue == "reverted"
    val discontinuous = ch["discontinuous"]?.boolValue ?: false
    if (files == 0 && additions == 0 && deletions == 0 && !reverted && !discontinuous) return null
    return cn.zhupi.android.protocol.TurnFileChanges(
        files = files,
        additions = additions,
        deletions = deletions,
        reverted = reverted,
        discontinuous = discontinuous,
        targetRowId = rowId ?: row["rowId"]?.longValue()?.toInt(),
        targetEntityId = rowEntityId(row),
    )
}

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
internal fun RemoteConversationStore.parseTurnWorkImpl(row: Map<String, JSONValue>): cn.zhupi.android.protocol.TurnWorkStatus? {
    if (row["executionKind"]?.stringValue == "controlOnly") return null
    val rawState = row["state"]?.stringValue ?: ""
    val running = rawState == "running"
    val startedAt = row["startedAt"]?.doubleValue?.toLong()
    val durationMs: Long? = row["activeMs"]?.longValue() ?: run {
        val started = row["startedAt"]?.doubleValue
        val ended = row["endedAt"]?.doubleValue
        if (started != null && ended != null && ended >= started) {
            (ended - started).toLong()
        } else {
            null
        }
    }
    if (!running && durationMs == null) return null
    val state = when {
        running -> cn.zhupi.android.protocol.TurnWorkStatus.State.Running
        rawState == "completedInterrupted" || rawState == "failed" ->
            cn.zhupi.android.protocol.TurnWorkStatus.State.Interrupted
        else -> cn.zhupi.android.protocol.TurnWorkStatus.State.Completed
    }
    return cn.zhupi.android.protocol.TurnWorkStatus(
        state = state,
        durationMs = durationMs,
        startedAt = startedAt,
    )
}

/**
 * turnHeader 行 → 工作流完成卡（纯函数；只认四件齐备【实证·上游仓
 * workflowTurnCompletion.ts:35-49 同缝】：origin=="backgroundResult"、
 * originMeta.backgroundSource=="workflow"、载荷 kind=="terminal" 且 status=="completed"
 * （errored/stopped 不画卡——通知行已说错误））。name 取 originMeta.title（CLI
 * workflowTaskSubject 权威，不本地化）；artifacts 上界 8 由服务端保证，客户端不再裁。
 * （iOS :1518-1547）
 */
internal fun RemoteConversationStore.parseWorkflowCompletionRowImpl(row: Map<String, JSONValue>): WorkflowCompletionCard? {
    if (row["kind"]?.stringValue != "turnHeader" || row["origin"]?.stringValue != "backgroundResult") {
        return null
    }
    val meta = row["originMeta"]?.objectValue
    if (meta?.get("backgroundSource")?.stringValue != "workflow") return null
    val notification = meta?.get("workflowNotification")?.objectValue
    if (notification?.get("kind")?.stringValue != "terminal" ||
        notification?.get("status")?.stringValue != "completed"
    ) {
        return null
    }
    val name = (meta?.get("title")?.stringValue ?: "").trim()
    if (name.isEmpty()) return null
    val artifacts = (notification?.get("artifacts")?.arrayValue ?: emptyList()).mapNotNull { item ->
        val d = item.objectValue ?: return@mapNotNull null
        val id = d["id"]?.stringValue
        if (id.isNullOrEmpty()) return@mapNotNull null
        WorkflowCompletionArtifact(
            id = id,
            kind = d["kind"]?.stringValue ?: "file",
            title = d["title"]?.stringValue,
            version = d["version"]?.intValue ?: 1,
            primary = d["primary"]?.boolValue == true,
            description = d["description"]?.stringValue,
        )
    }
    return WorkflowCompletionCard(
        runId = meta?.get("workId")?.stringValue ?: "",
        name = name,
        durationMs = notification?.get("durationMs")?.intValue,
        artifacts = artifacts,
        truncated = notification?.get("artifactsTruncated")?.boolValue == true,
    )
}

/** 行级 todo/plan 兜底解析：行内 todos/items/steps/plan 数组，或行本身即单条 todo（iOS :1923-1941）。 */
internal fun RemoteConversationStore.parseTodoRowImpl(row: Map<String, JSONValue>, rowId: Int): List<TodoItem>? {
    val items = row["todos"]?.arrayValue
        ?: row["items"]?.arrayValue
        ?: row["steps"]?.arrayValue
        ?: row["plan"]?.arrayValue
    if (!items.isNullOrEmpty()) {
        return parseTodoItems(items, "row-todo-$rowId")
    }
    // 单条形态：行自身携带 content/title + status
    val title = row["content"]?.stringValue
        ?: row["title"]?.stringValue
        ?: row["label"]?.stringValue
    if (!title.isNullOrEmpty()) {
        val status = row["status"]?.stringValue ?: row["state"]?.stringValue ?: "pending"
        return listOf(
            TodoItem(
                id = row["id"]?.stringValue ?: "row-todo-$rowId",
                title = title,
                state = mapTodoStatus(status),
            ),
        )
    }
    return null
}

internal fun RemoteConversationStore.parseTodoItems(items: List<JSONValue>, idPrefix: String): List<TodoItem>? {
    val todos = ArrayList<TodoItem>()
    for ((index, item) in items.withIndex()) {
        val dict = item.objectValue ?: continue
        // 步骤标题：content（桌面 v4）为主，title/label/text 兼容
        val title = dict["content"]?.stringValue
            ?: dict["title"]?.stringValue
            ?: dict["label"]?.stringValue
            ?: dict["text"]?.stringValue
        if (title.isNullOrEmpty()) continue
        todos.add(
            TodoItem(
                id = dict["id"]?.stringValue ?: "$idPrefix-$index",
                title = title,
                state = mapTodoStatus(dict["status"]?.stringValue ?: dict["state"]?.stringValue ?: "pending"),
            ),
        )
    }
    return if (todos.isEmpty()) null else todos
}
