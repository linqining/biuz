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

/**
 * 该会话当前某类挂起交互的**解析投影**（kinds 例 ["permission"]；null = 无）。
 * RemoteConversationBridge 面（RemoteTaskStore 审批链以 interaction.id 应答）。
 */
internal suspend fun RemoteConversationStore.currentPendingInteractionImpl(
    conversationId: String,
    kinds: List<String>,
): RemotePendingInteraction? {
    val array = mutex.withLock { pendingInteractions[conversationId] }?.arrayValue ?: return null
    val raw = array.firstOrNull { item ->
        val kind = item.objectValue?.get("kind")?.stringValue ?: return@firstOrNull false
        kinds.contains(kind)
    } ?: return null
    return parseInteraction(raw)
}

/** 锁内版（帧处理路径用；同 currentPendingInteraction 语义）。 */
internal fun RemoteConversationStore.currentPendingInteractionLocked(conversationId: String, kinds: List<String>): JSONValue? {
    val array = pendingInteractions[conversationId]?.arrayValue ?: return null
    return array.firstOrNull { item ->
        val kind = item.objectValue?.get("kind")?.stringValue ?: return@firstOrNull false
        kinds.contains(kind)
    }
}

/**
 * 交互投影解析（宽容：id/interactionId 二选一；命令/路径/影响/title/options 就近取）
 * （iOS :2904-2975 直译，含 2026-10-08 plan_approval schema 归位与 G-017 planText 宽容链）。
 */
internal fun RemoteConversationStore.parseInteractionImpl(json: JSONValue): RemotePendingInteraction? {
    val dict = json.objectValue ?: return null
    val payload = dict["payload"]?.objectValue ?: emptyMap()
    val id = interactionIdOf(json) ?: return null
    val kind = dict["kind"]?.stringValue ?: payload["kind"]?.stringValue ?: return null
    var resolvedKind = kind
    var title = dict["title"]?.stringValue
        ?: dict["toolName"]?.stringValue
        ?: payload["title"]?.stringValue
        ?: payload["toolName"]?.stringValue
    // 2026-10-08 报障「plan 模式审核没出来」根因：上游 ExitPlanMode 挂起交互
    // kind="userInput"，plan_approval 只在 payload.schema.interaction
    // 【实证·上游仓 product-projection.ts:3117-3134】——按 schema 归位 kind，审批卡才出得来。
    val schemaInteraction = payload["schema"]?.objectValue?.get("interaction")?.stringValue
        ?: dict["schema"]?.objectValue?.get("interaction")?.stringValue
    if (resolvedKind == "userInput" && schemaInteraction == "plan_approval") {
        resolvedKind = "plan_approval"
        // 审批卡标题用审核原因（payload.prompt），工具名退居兜底
        val prompt = payload["prompt"]?.stringValue
        if (!prompt.isNullOrEmpty()) title = prompt
    }
    // AskUserQuestion 题面（2026-11-26 实机报障「提问卡只有工具名没上下文」）：
    // userInputRequestPayloadSchema.prompt 为必带提问上下文（snapshot.ts:312
    // 【实证·上游仓】）——非 plan_approval 的 userInput 也让 prompt 进标题，
    // toolName（"AskUserQuestion"）只作缺席兜底（iOS :3820 同构）。
    if (resolvedKind == "userInput") {
        val prompt = payload["prompt"]?.stringValue ?: dict["prompt"]?.stringValue
        if (!prompt.isNullOrBlank()) title = prompt
    }
    val detailObj = payload["detail"]?.objectValue
    val command = dict["command"]?.stringValue
        ?: dict["inputText"]?.stringValue
        ?: payload["command"]?.stringValue
        ?: payload["inputText"]?.stringValue
        ?: detailObj?.get("command")?.stringValue
        ?: payload["text"]?.stringValue
    val path = dict["path"]?.stringValue
        ?: dict["workspacePath"]?.stringValue
        ?: payload["path"]?.stringValue
        ?: payload["workspacePath"]?.stringValue
        ?: detailObj?.get("file_path")?.stringValue
        ?: detailObj?.get("path")?.stringValue
    val impact = dict["impact"]?.stringValue
        ?: dict["description"]?.stringValue
        ?: payload["impact"]?.stringValue
        ?: payload["summary"]?.stringValue
        ?: payload["description"]?.stringValue
    val options = (dict["options"]?.arrayValue ?: payload["options"]?.arrayValue ?: emptyList())
        .mapNotNull { element ->
            val text = element.stringValue
            if (!text.isNullOrEmpty()) {
                return@mapNotNull RemoteInteractionOption(id = text, label = text)
            }
            val obj = element.objectValue ?: return@mapNotNull null
            val optionId = obj["id"]?.stringValue ?: obj["optionId"]?.stringValue
            if (optionId.isNullOrEmpty()) return@mapNotNull null
            RemoteInteractionOption(
                id = optionId,
                label = obj["label"]?.stringValue ?: obj["title"]?.stringValue ?: optionId,
                description = obj["description"]?.stringValue,
                kind = obj["kind"]?.stringValue,
            )
        }
    // G-017：plan_approval 计划文本。宽容链：renderContext.plan / 顶层 plan /
    // payload.input.plan（上游实证：直接取 schema ?? input 会丢 input.plan）
    val renderContext = payload["renderContext"]?.objectValue
        ?: dict["renderContext"]?.objectValue
    var planText: String? = null
    if (renderContext?.get("kind")?.stringValue == "plan_approval") {
        val plan = renderContext?.get("plan")?.stringValue
        if (!plan.isNullOrEmpty()) planText = plan
    }
    if (planText == null) {
        val plan = payload["plan"]?.stringValue ?: dict["plan"]?.stringValue
        if (!plan.isNullOrEmpty()) planText = plan
    }
    if (planText == null) {
        val plan = payload["input"]?.objectValue?.get("plan")?.stringValue
        if (!plan.isNullOrEmpty()) planText = plan
    }
    // workspace hook 信任审核：payload 宽容解析审核项（列表键/元素键均未取证）
    var hookReviewItems: List<WorkspaceHookReviewItem> = emptyList()
    if (kind == "workspaceHookReview") {
        hookReviewItems = parseHookReviewItems(payload, dict)
    }
    // G21 权限卡反馈文本框开关（snapshot.ts:277 permissionRequestPayloadSchema.freeText
    // 【实证·上游仓】——permission 之外不读）
    val permissionFreeText =
        if (resolvedKind == "permission") {
            payload["freeText"]?.boolValue ?: dict["freeText"]?.boolValue ?: false
        } else {
            false
        }
    // G23 插件安装卡字段族（pluginInstall.ts pluginInstallRequestPayloadSchema
    // 【实证·上游仓】）
    var pluginName: String? = null
    var pluginDescription: String? = null
    var pluginReason: String? = null
    var pluginScope: String? = null
    var pluginAction: String? = null
    if (kind == "pluginInstall") {
        pluginName = payload["displayName"]?.stringValue
            ?: payload["name"]?.stringValue
            ?: dict["displayName"]?.stringValue
            ?: dict["name"]?.stringValue
            ?: title
        pluginDescription = payload["description"]?.stringValue
            ?: dict["description"]?.stringValue
        pluginReason = payload["reason"]?.stringValue ?: dict["reason"]?.stringValue
        pluginScope = payload["scope"]?.stringValue ?: dict["scope"]?.stringValue
        pluginAction = payload["action"]?.stringValue ?: dict["action"]?.stringValue
    }
    // G33 行内自动决议倒计时（interactionAutoResolutionSchema snapshot.ts:329-341
    // 两态【实证·上游仓】；时间字段毫秒/ISO 双形态宽容）
    // G22 多题向导 questions 解析（userInputRequestPayloadSchema.questions[]——
    // {question, options[{value,label}], multiSelect?}【实证·上游仓 snapshot.ts】）
    val questions = ((payload["questions"]?.arrayValue
        ?: dict["questions"]?.arrayValue
        ?: payload["input"]?.objectValue?.get("questions")?.arrayValue
        ?: emptyList()).mapNotNull { q ->
        val qd = q.objectValue ?: return@mapNotNull null
        val text = qd["question"]?.stringValue ?: return@mapNotNull null
        RemoteInteractionQuestion(
            question = text,
            header = qd["header"]?.stringValue,
            options = (qd["options"]?.arrayValue ?: emptyList()).mapNotNull { o ->
                // 裸字符串宽容：id=label=该串（上游 v4 schema 为 {value,label,
                // description?,preview?} 对象 snapshot.ts:287-292【实证·上游仓】；
                // 裸串属未知变体——iOS parseQuestions / 小程序 chat-model.js
                // 同构容忍，此前直接丢弃导致题目无可点选项）
                o.stringValue?.takeIf { it.isNotEmpty() }?.let {
                    return@mapNotNull RemoteInteractionOption(id = it, label = it)
                }
                val od = o.objectValue ?: return@mapNotNull null
                val value = od["value"]?.stringValue ?: od["optionId"]?.stringValue
                ?: od["id"]?.stringValue ?: return@mapNotNull null
                RemoteInteractionOption(
                    id = value,
                    label = od["label"]?.stringValue ?: value,
                    description = od["description"]?.stringValue,
                )
            },
            multiSelect = qd["multiSelect"]?.boolValue ?: false,
        )
    })
    // G22 提问自由输入开关（iOS RemoteConversationStore.swift:3358-3366 同构）：
    // payload.freeText 显式值优先；缺省 = 存在无选项题；纯自由输入强制 true
    var freeTextEnabled = payload["freeText"]?.boolValue
        ?: dict["freeText"]?.boolValue
        ?: questions.any { it.options.isEmpty() }
    if (questions.isEmpty() && options.isEmpty()) freeTextEnabled = true
    val sensitive = payload["sensitive"]?.boolValue ?: dict["sensitive"]?.boolValue ?: false
    var autoState: String? = null
    var autoDeadline: Long? = null
    var autoVisibleAt: Long? = null
    var autoSnoozedAt: Long? = null
    val autoObj = payload["autoResolution"]?.objectValue ?: dict["autoResolution"]?.objectValue
    if (autoObj != null) {
        autoState = autoObj["state"]?.stringValue
        autoDeadline = interactionTimestamp(autoObj, "deadlineAt")
        autoVisibleAt = interactionTimestamp(autoObj, "visibleAt")
        autoSnoozedAt = interactionTimestamp(autoObj, "snoozedAt")
    }
    return RemotePendingInteraction(
        id = id,
        kind = resolvedKind,
        title = title,
        command = command,
        path = path,
        impact = impact,
        options = options,
        planText = planText,
        hookReviewItems = hookReviewItems,
        permissionFreeText = permissionFreeText,
        questions = questions,
        freeTextEnabled = freeTextEnabled,
        sensitive = sensitive,
        pluginName = pluginName,
        pluginDescription = pluginDescription,
        pluginReason = pluginReason,
        pluginScope = pluginScope,
        pluginAction = pluginAction,
        autoResolutionState = autoState,
        autoResolutionDeadline = autoDeadline,
        autoResolutionVisibleAt = autoVisibleAt,
        autoResolutionSnoozedAt = autoSnoozedAt,
    )
}

/** G33：交互时间字段双形态宽容解析（毫秒数/ISO；RemoteConversationStore.workflowRunTimestamp 同口径） */
internal fun RemoteConversationStore.interactionTimestamp(dict: Map<String, JSONValue>, key: String): Long? {
    dict[key]?.longValue()?.let { if (it > 0) return it }
    val iso = dict[key]?.stringValue ?: return null
    return SessionSummaryParser.parseIsoMillis(iso)
}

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
internal suspend fun RemoteConversationStore.inputPredictionImpl(conversationId: String, draft: String, requestId: String): InputPredictionResult? {
    if (!inputPredictionEnabled) return null
    val revision = mutex.withLock { conversationStateRevisions[conversationId] ?: 0L }
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, conversationId)
    // revision 32 位值域口径（RPCSerialization.kt:30-32：域外整数落 integral double）
    fields["revision"] = if (revision in Int.MIN_VALUE..Int.MAX_VALUE) {
        JSONValue.Int(revision.toInt())
    } else {
        JSONValue.Double(revision.toDouble())
    }
    val clampedDraft = draft.take(RemoteConversationStore.INPUT_PREDICTION_MAX_DRAFT_CHARS)
    if (clampedDraft.isNotEmpty()) {
        fields["draft"] = JSONValue.Str(clampedDraft)
    }
    fields["requestId"] = JSONValue.Str(requestId.take(RemoteConversationStore.INPUT_PREDICTION_MAX_REQUEST_ID_CHARS))
    return try {
        val result = transport.call(
            "zcode-agent", "conversationInputPredictionV4",
            RPCValue.json(JSONValue.Obj(fields)),
            timeout = 25.seconds,
        )
        parseInputPrediction(result.jsonValue, revision)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}

/**
 * 输入预测回执解析（contract.ts 回执宽容读面）：decision 必填（缺席/形状不识别
 * → null 无 hint）；candidates {text, confidence} 逐元素宽容；requestId 原样回声
 * ——过期丢弃（requestId 非最新 / 草稿已变）由 VM 承担（spec「手机端建议③」）。
 */
internal fun RemoteConversationStore.parseInputPredictionImpl(json: JSONValue?, revision: Long): InputPredictionResult? {
    val dict = json?.objectValue ?: return null
    val decision = dict["decision"]?.stringValue ?: return null
    val candidates = (dict["candidates"]?.arrayValue ?: emptyList()).mapNotNull { item ->
        val obj = item.objectValue ?: return@mapNotNull null
        val text = obj["text"]?.stringValue ?: return@mapNotNull null
        val confidence = obj["confidence"]?.doubleValue ?: return@mapNotNull null
        InputPredictionCandidate(text = text, confidence = confidence)
    }
    return InputPredictionResult(
        decision = decision,
        candidates = candidates,
        requestId = dict["requestId"]?.stringValue,
        revision = revision,
    )
}

/**
 * workspaceHookReview 审核项宽容解析（iOS :2982-3008）：列表键链
 * reviewItems|items|hooks|reviewFlowItems（payload 优先、顶层次之）；元素 id 链
 * reviewItemId|id|hookId（reviewItemId 为 web 应答键实证，排首位）。
 * 解析不出任何项 → 空数组（卡片呈「审核项未同步」+ 重发请求入口，不虚构条目）。
 */
internal fun RemoteConversationStore.parseHookReviewItemsImpl(
    payload: Map<String, JSONValue>,
    dict: Map<String, JSONValue>,
): List<WorkspaceHookReviewItem> {
    val rawItems = payload["reviewItems"]?.arrayValue
        ?: payload["items"]?.arrayValue
        ?: payload["hooks"]?.arrayValue
        ?: payload["reviewFlowItems"]?.arrayValue
        ?: dict["reviewItems"]?.arrayValue
        ?: dict["items"]?.arrayValue
        ?: return emptyList()
    return rawItems.mapNotNull { element ->
        val obj = element.objectValue ?: return@mapNotNull null
        val id = obj["reviewItemId"]?.stringValue
            ?: obj["id"]?.stringValue
            ?: obj["hookId"]?.stringValue
        if (id.isNullOrEmpty()) return@mapNotNull null
        WorkspaceHookReviewItem(
            id = id,
            title = obj["displayName"]?.stringValue
                ?: obj["title"]?.stringValue
                ?: obj["name"]?.stringValue
                ?: obj["hookName"]?.stringValue,
            detail = obj["displayCommand"]?.stringValue
                ?: obj["summary"]?.stringValue
                ?: obj["description"]?.stringValue
                ?: obj["command"]?.stringValue,
            trustState = obj["trustState"]?.stringValue,
        )
    }
}

/**
 * 会话级模型选择（state.modelSelection：{providerId, modelId, options:{reasoningLevel}}）。
 * providerId 是 getView 失败时同模型/思考档切换的唯一权威 provider 源
 * （provider 必填【实证·上游仓 command.ts:211】）。（iOS :1502-1510）
 */
internal suspend fun RemoteConversationStore.sessionModelSelectionImpl(conversationId: String): SessionModelSelection? {
    val ms = mutex.withLock { sessionModelSelections[conversationId] }?.objectValue ?: return null
    val model = ms["modelId"]?.stringValue ?: ms["model"]?.stringValue ?: return null
    val thought = ms["options"]?.objectValue?.get("reasoningLevel")?.stringValue
        ?: ms["thought"]?.stringValue
    val provider = (ms["providerId"]?.stringValue ?: ms["provider"]?.stringValue)
        ?.takeIf { it.isNotEmpty() }
    return SessionModelSelection(model = model, thought = thought, provider = provider)
}

/**
 * `state.subagents` → 会话级子代理投影（v4.0.0 `subagentProjectionStateSchema`）。
 * 携带 running（运行态）、ended（本批结束摘要）、endedTotal（历史目录总数）——
 * 活动摘要行据此算「已完成 N 项」。旧桌面（< v4.0.0）不发该键：返回 null（调用方
 * 按「无该投影」处理，不伪造 ended/总数）。
 */
internal suspend fun RemoteConversationStore.subagentProjectionImpl(conversationId: String): SubagentProjectionState? {
    val raw = mutex.withLock { snapshotState[conversationId]?.objectValue?.get("subagents") }
    val dict = raw?.objectValue ?: return null
    fun parseList(key: String) = dict[key]?.arrayValue.orEmpty().mapNotNull { item ->
        val d = item.objectValue ?: return@mapNotNull null
        val childId = d["childSessionId"]?.stringValue ?: return@mapNotNull null
        SubagentRuntimeSummary(
            childSessionId = childId,
            subagentType = d["subagentType"]?.stringValue ?: "",
            title = d["title"]?.stringValue ?: "",
            summary = d["summary"]?.stringValue,
            status = d["status"]?.stringValue ?: "",
            agentId = d["agentId"]?.stringValue,
            toolCallId = d["toolCallId"]?.stringValue,
            startedAt = d["startedAt"]?.let { SessionSummaryParser.parseIsoMillis(it.stringValue ?: "") }
                ?: d["startedAt"]?.longValue(),
            endedAt = d["endedAt"]?.let { SessionSummaryParser.parseIsoMillis(it.stringValue ?: "") }
                ?: d["endedAt"]?.longValue(),
            parked = d["parked"]?.boolValue ?: false,
        )
    }
    return SubagentProjectionState(
        revision = dict["revision"]?.longValue()?.toInt() ?: 0,
        childSessionIds = dict["childSessionIds"]?.arrayValue.orEmpty()
            .mapNotNull { it.stringValue },
        running = parseList("running"),
        endedTotal = dict["endedTotal"]?.longValue()?.toInt() ?: 0,
        ended = parseList("ended"),
    )
}

/** G24：`state.workspaceMcpAdmission` → 工作区 MCP 待审核快照（pendingCount>0 = 指示条在场） */
internal suspend fun RemoteConversationStore.workspaceMcpAdmissionImpl(conversationId: String): WorkspaceMcpAdmissionState? {
    val d = mutex.withLock {
        snapshotState[conversationId]?.objectValue?.get("workspaceMcpAdmission")?.objectValue
    } ?: return null
    return WorkspaceMcpAdmissionState(
        pendingCount = d["pendingCount"]?.intValue ?: 0,
        bundleDigest = d["bundleDigest"]?.stringValue,
        workspaceIdentity = d["workspaceIdentity"]?.stringValue,
    )
}

/** G27：后台 bash 输出快照（{sessionId, workId} 无 offset 全量有界；null = 失败） */
internal suspend fun RemoteConversationStore.backgroundBashOutputImpl(
    conversationId: String,
    workId: String,
): BackgroundBashOutputInfo? {
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, conversationId)
    fields["workId"] = JSONValue.Str(workId)
    val json: JSONValue = try {
        transport.call(
            "zcode-agent", "backgroundBashOutputV4",
            RPCValue.json(JSONValue.Obj(fields)),
        ).jsonValue
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return null
    } ?: return null
    val d = json.objectValue ?: return null
    val kind = d["kind"]?.stringValue ?: return null
    if (kind == "output") {
        return BackgroundBashOutputInfo(
            kind = kind,
            status = d["status"]?.stringValue,
            output = d["output"]?.stringValue,
            truncated = d["truncated"]?.boolValue ?: false,
            outputPath = d["outputPath"]?.stringValue,
            code = null,
        )
    }
    return BackgroundBashOutputInfo(
        kind = kind, status = null, output = null, truncated = false,
        outputPath = null, code = d["code"]?.stringValue,
    )
}

/** G25：这次 run 对应的已保存工作流（null = 未保存/未连接/查询失败——失败不挡保存） */
internal suspend fun RemoteConversationStore.savedWorkflowForRunImpl(
    conversationId: String,
    runId: String,
): WorkflowRunSavedRef? {
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, conversationId)
    fields["runId"] = JSONValue.Str(runId)
    val json: JSONValue = try {
        transport.call(
            "zcode-agent", "findSavedWorkflowForRun",
            RPCValue.json(JSONValue.Obj(fields)),
        ).jsonValue
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return null
    } ?: return null
    val entry = json.objectValue?.get("entry")?.objectValue ?: return null
    val name = entry["name"]?.stringValue?.takeIf { it.isNotEmpty() } ?: return null
    return WorkflowRunSavedRef(
        name = name,
        scope = entry["scope"]?.stringValue ?: "project",
    )
}

/**
 * P-10：已保存工作流清单（`zcode-agent.listSavedWorkflows` 只读查询）。
 * 兼容顶层数组或 `{entries|workflows|savedWorkflows|items: [...]}` 包裹形状。
 */
internal suspend fun RemoteConversationStore.savedWorkflowsImpl(
    conversationId: String?,
): List<SavedWorkflowSummary> {
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, conversationId)
    val json: JSONValue = try {
        transport.call(
            "zcode-agent", "listSavedWorkflows",
            RPCValue.json(JSONValue.Obj(fields)),
        ).jsonValue
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return emptyList()
    } ?: return emptyList()
    return parseSavedWorkflowsResponse(json)
}

fun parseSavedWorkflowsResponse(json: JSONValue): List<SavedWorkflowSummary> {
    val obj = json.objectValue
    val body = obj?.get("result")?.objectValue ?: obj
    val array = json.arrayValue
        ?: body?.get("entries")?.arrayValue
        ?: body?.get("workflows")?.arrayValue
        ?: body?.get("savedWorkflows")?.arrayValue
        ?: body?.get("items")?.arrayValue
        ?: emptyList()
    val byKey = LinkedHashMap<String, SavedWorkflowSummary>()
    for (item in array) {
        val d = item.objectValue ?: continue
        val name = d["name"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val scope = d["scope"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() } ?: "project"
        val description = d["meta"]?.objectValue?.get("description")?.stringValue?.trim()
            ?: d["description"]?.stringValue?.trim()
            ?: ""
        val key = "$scope:$name"
        if (key !in byKey) {
            byKey[key] = SavedWorkflowSummary(
                name = name,
                scope = scope,
                description = description,
            )
        }
    }
    return byKey.values.toList()
}

/** G25：从 run 保存工作流（targetExists 返回后由 UI 确认覆盖再重发 overwrite=true） */
internal suspend fun RemoteConversationStore.saveWorkflowRunImpl(
    conversationId: String,
    runId: String,
    name: String,
    description: String,
    scope: String,
    overwrite: Boolean,
): WorkflowRunSaveOutcome {
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, conversationId)
    fields["runId"] = JSONValue.Str(runId)
    fields["name"] = JSONValue.Str(name)
    fields["meta"] = JSONValue.Obj(
        linkedMapOf("description" to JSONValue.Str(description)),
    )
    fields["scope"] = JSONValue.Str(scope)
    if (overwrite) fields["overwrite"] = JSONValue.Bool(true)
    val json: JSONValue = try {
        transport.call(
            "zcode-agent", "saveSavedWorkflowFromRun",
            RPCValue.json(JSONValue.Obj(fields)),
        ).jsonValue
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return WorkflowRunSaveOutcome.Failed("连接中断或超时，请检查桌面端状态")
    } ?: return WorkflowRunSaveOutcome.Failed("unknown")
    val d = json.objectValue ?: return WorkflowRunSaveOutcome.Failed("unknown")
    if (d["ok"]?.boolValue == true) {
        return WorkflowRunSaveOutcome.Saved(
            name = d["name"]?.stringValue ?: name,
            scope = d["scope"]?.stringValue ?: scope,
            overwritten = d["overwritten"]?.boolValue ?: false,
        )
    }
    val reason = d["reason"]?.stringValue ?: "unknown"
    if (reason == "target_exists") return WorkflowRunSaveOutcome.TargetExists
    return WorkflowRunSaveOutcome.Failed(d["detail"]?.stringValue ?: reason)
}

internal suspend fun RemoteConversationStore.settingCallCandidates(command: String, fields: Map<String, JSONValue>): JSONValue {
    var lastError: Exception? = null
    for (channel in SETTING_CHANNEL_CANDIDATES) {
        try {
            val reply = transport.call(channel, command, RPCValue.json(JSONValue.Obj(fields)))
            // 【实证·上游仓 setting.ts:14-22】setting.update 返回 Promise<void>（线缆为 RPCValue.Undefined），
            // 不可因 jsonValue == null 误判失败并跌落不存在的 "settingService" 频道。
            return reply.jsonValue
                ?: if (command == "update") JSONValue.Obj(emptyMap()) else continue
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = e
        }
    }
    throw lastError ?: IllegalStateException("setting channel unavailable")
}

internal suspend fun RemoteConversationStore.autoArchiveSettingsImpl(): AutoArchiveSettings? {
    val json: JSONValue = try {
        settingCallCandidates("get", emptyMap())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return null
    }
    var d = json.objectValue ?: return null
    for (key in SETTING_WRAPPER_KEYS) {
        d = d[key]?.objectValue ?: d
    }
    return AutoArchiveSettings(
        enabled = d["taskAutoArchiveEnabled"]?.boolValue ?: false,
        olderThanDays = d["taskAutoArchiveOlderThanDays"]?.intValue ?: 30,
    )
}

/** G43 / F5：批量删除已归档任务（web archivedTaskDeletion.ts:58-100 同构——按各任务归属工作区
 * 分块下发 zcode-task.deleteArchivedTasks，identity 查 allWorkspaces；一块失败不回滚其它）。 */
internal suspend fun RemoteConversationStore.deleteArchivedTasksImpl(taskIds: List<String>): ArchivedTaskDeletionResult? {
    if (taskIds.isEmpty()) {
        return ArchivedTaskDeletionResult(emptyList(), emptyList(), emptyList())
    }
    val summaries = sessionsIndex?.sessionSummaries().orEmpty()
    val groups = LinkedHashMap<String, Pair<String?, MutableList<String>>>()
    for (taskId in taskIds) {
        val ownPath = summaries[taskId]?.workspacePath?.takeIf { it.isNotEmpty() } ?: workspace.path
        val identity = if (ownPath == workspace.path) {
            workspace.workspaceIdentity
        } else {
            allWorkspaces.firstOrNull { it.path == ownPath }?.workspaceIdentity
        }
        groups.getOrPut(ownPath) { identity to mutableListOf() }.second.add(taskId)
    }
    val deletedAll = mutableListOf<String>()
    val skippedAll = mutableListOf<String>()
    val failedAll = mutableListOf<String>()
    var anySuccessCall = false
    for ((path, pair) in groups) {
        val (identity, ids) = pair
        val fields = LinkedHashMap<String, JSONValue>()
        fields["workspacePath"] = JSONValue.Str(path)
        if (!identity.isNullOrEmpty()) fields["workspaceIdentity"] = JSONValue.Str(identity)
        fields["taskIds"] = JSONValue.Arr(ids.map { JSONValue.Str(it) })
        val json: JSONValue? = try {
            transport.call("zcode-task", "deleteArchivedTasks", RPCValue.json(JSONValue.Obj(fields))).jsonValue
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastTaskWriteFailure = (e as? RPCError)?.message ?: e.message ?: ""
            null
        }
        val d = json?.objectValue
        if (d == null) {
            failedAll.addAll(ids)
            continue
        }
        anySuccessCall = true
        val ok = d["deletedTaskIds"]?.arrayValue.orEmpty().mapNotNull { it.stringValue }.toSet()
        val skip = d["skippedTaskIds"]?.arrayValue.orEmpty().mapNotNull { it.stringValue }.toSet()
        for (id in ids) {
            when {
                id in ok -> deletedAll.add(id)
                id in skip -> skippedAll.add(id)
                else -> failedAll.add(id)
            }
        }
    }
    if (!anySuccessCall && deletedAll.isEmpty() && skippedAll.isEmpty()) {
        return null
    }
    if (deletedAll.isNotEmpty()) {
        sessionsIndex?.let { index ->
            index.archivedTaskIds = index.archivedTaskIds - deletedAll.toSet()
            index.pinnedTaskIds = index.pinnedTaskIds - deletedAll.toSet()
        }
    }
    return ArchivedTaskDeletionResult(
        deletedTaskIds = deletedAll,
        skippedTaskIds = skippedAll,
        failedTaskIds = failedAll,
    )
}

/** workspace-config 帧处理（快照整体替换；delta 唯一 op=config.updated 整体替换） */
internal fun RemoteConversationStore.handleWorkspaceConfigFrameImpl(frame: V4TopicFrame) {
    frame.snapshot?.objectValue?.get("config")?.let { applyWorkspaceConfig(it) }
    for (delta in frame.deltas) {
        val dict = delta.objectValue ?: continue
        if (dict["op"]?.stringValue == "config.updated") {
            dict["config"]?.let { applyWorkspaceConfig(it) }
        }
    }
}

internal fun RemoteConversationStore.applyWorkspaceConfig(config: JSONValue) {
    val options = mutableListOf<WorkspaceConfigInfo.Option>()
    val slashCommands = mutableListOf<WorkspaceConfigInfo.SlashCommand>()
    for (option in config["configOptions"]?.arrayValue ?: emptyList()) {
        val dict = option.objectValue ?: continue
        val id = dict["id"]?.stringValue ?: continue
        val current = when (val value = dict["currentValue"]) {
            is JSONValue.Str -> value.value
            is JSONValue.Bool -> if (value.value) "开" else "关"
            else -> "--"
        }
        options.add(
            WorkspaceConfigInfo.Option(
                id = id,
                name = dict["name"]?.stringValue ?: id,
                currentValue = current,
                values = (dict["options"]?.arrayValue ?: emptyList()).mapNotNull {
                    it.objectValue?.get("name")?.stringValue
                        ?: it.objectValue?.get("value")?.stringValue
                        ?: it.stringValue
                },
            ),
        )
    }
    for (command in config["slashCommands"]?.arrayValue ?: emptyList()) {
        val dict = command.objectValue ?: continue
        val rawName = dict["name"]?.stringValue ?: continue
        // 名字归一化【实证·上游仓 slashCommandHelpers.normalizeSlashCommandValue】：
        // CLI 可能直接下发 "/init" 形态（带前导斜杠），不剥离则前缀过滤永不命中
        val name = rawName.trim().replace(Regex("^/+"), "")
        if (name.isEmpty()) continue
        slashCommands.add(
            WorkspaceConfigInfo.SlashCommand(
                name = name,
                description = dict["description"]?.stringValue ?: "",
            ),
        )
    }
    _workspaceConfigState.value = WorkspaceConfigInfo(
        options = options,
        slashCommands = slashCommands,
    )
}

/**
 * `$` 技能候选：skills 频道 list {workspacePath}（手机 allowlist 实证
 * windowHostAttachmentRpcPolicy.ts:61；上游 ISkillsService.list【skills.ts:16-22】）。
 * 回执 SkillsListResult {skills, capability, diagnostics}（skills-types.ts:55-59）。
 */
internal suspend fun RemoteConversationStore.skillsImpl(): List<SkillInfo> {
    val fields = LinkedHashMap<String, JSONValue>()
    fields["workspacePath"] = JSONValue.Str(workspace.path)
    workspace.workspaceIdentity?.let { fields["workspaceIdentity"] = JSONValue.Str(it) }
    val json: JSONValue = try {
        transport.call("skills", "list", RPCValue.json(JSONValue.Obj(fields))).jsonValue
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return emptyList()
    } ?: return emptyList()
    val items = json.objectValue?.get("skills")?.arrayValue ?: return emptyList()
    val parsed = items.mapNotNull { item ->
        val dict = item.objectValue ?: return@mapNotNull null
        val name = dict["name"]?.stringValue?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        SkillInfo(
            id = dict["id"]?.stringValue ?: name,
            name = name.trim(),
            description = dict["description"]?.stringValue ?: "",
            path = dict["path"]?.stringValue ?: "",
            scope = dict["scope"]?.stringValue ?: "workspace",
            enabled = dict["enabled"]?.boolValue ?: true,
            pluginName = dict["pluginName"]?.stringValue,
        )
    }
    return RemoteConversationStore.filterSkillsForMentionPanel(parsed)
}

/**
 * `@` 插件候选：zcode-agent 频道 getPluginReferenceCatalog（web composer 唯一插件
 * 引用源【zcodeAgentService.ts:5384-5391】；session-owned 冻结 catalog 属桌面进程内
 * 语义，移动端按 workspace 当前 catalog 读——草稿/会话候选一致，登记差异）。
 */
internal suspend fun RemoteConversationStore.pluginCatalogImpl(): List<PluginCatalogEntry> {
    val fields = LinkedHashMap<String, JSONValue>()
    fields["workspacePath"] = JSONValue.Str(workspace.path)
    workspace.workspaceIdentity?.let { fields["workspaceIdentity"] = JSONValue.Str(it) }
    val json: JSONValue = try {
        transport.call("zcode-agent", "getPluginReferenceCatalog", RPCValue.json(JSONValue.Obj(fields))).jsonValue
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return emptyList()
    } ?: return emptyList()
    val items = json.objectValue?.get("plugins")?.arrayValue ?: return emptyList()
    return items.mapNotNull { item ->
        val dict = item.objectValue ?: return@mapNotNull null
        val pluginId = dict["pluginId"]?.stringValue?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        val conflicts = dict["conflictingPluginIds"]?.arrayValue.orEmpty()
            .mapNotNull { it.stringValue }
        PluginCatalogEntry(
            pluginId = pluginId,
            name = dict["name"]?.stringValue ?: pluginId,
            marketplace = dict["marketplace"]?.stringValue ?: "",
            description = dict["description"]?.stringValue ?: "",
            enabled = dict["enabled"]?.boolValue ?: true,
            conflicted = conflicts.isNotEmpty(),
        )
    }.filter { it.enabled && !it.conflicted }
}

/**
 * 会话全文检索（`#` 会话提及候选 + CommandCenter 会话 scope 数据源）：listTaskList
 * timeline + search（键名 = search【协议文档 §11.1#7：searchQuery 被服务端忽略】；
 * RemoteTaskStore.searchTasks :389-414 同构）。命中映射 Conversation 轻量行
 * （id/title/directory/updatedAt；列表渲染其余字段由 sessions-index 权威源兜底）。
 */
internal suspend fun RemoteConversationStore.searchSessionsImpl(query: String): List<Conversation> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return emptyList()
    val fields = LinkedHashMap<String, JSONValue>()
    fields["kind"] = JSONValue.Str("timeline")
    fields["workspaceScopes"] = JSONValue.Arr(
        listOf(JSONValue.Obj(mapOf("workspacePath" to JSONValue.Str(workspace.path)))),
    )
    fields["sortBy"] = JSONValue.Str("updated")
    fields["limit"] = JSONValue.Int(50)
    fields["search"] = JSONValue.Str(trimmed)
    val json: JSONValue = try {
        transport.call("zcode-task", "listTaskList", RPCValue.json(JSONValue.Obj(fields))).jsonValue
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return emptyList()
    } ?: return emptyList()
    val items = json.objectValue?.get("items")?.arrayValue
        ?: json.arrayValue
        ?: return emptyList()
    return items.mapNotNull { item ->
        val dict = item.objectValue ?: return@mapNotNull null
        val id = dict["taskId"]?.stringValue ?: dict["sessionId"]?.stringValue
            ?: return@mapNotNull null
        val updatedAtMs = dict["updatedAt"].longValue() ?: 0L
        Conversation(
            id = id,
            title = dict["title"]?.stringValue?.takeIf { it.isNotBlank() } ?: id,
            summary = "",
            directory = dict["workspacePath"]?.stringValue ?: workspace.path,
            updatedAt = updatedAtMs,
        )
    }
}

/** G41：桌面行为设置读（setting.get 全键；宽容包裹键——settings/values/data/config 兜底） */
internal suspend fun RemoteConversationStore.behaviorSettingsImpl(): Map<String, JSONValue>? {
    val json: JSONValue = try {
        settingCallCandidates("get", emptyMap())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return null
    }
    var d = json.objectValue ?: return null
    for (key in SETTING_WRAPPER_KEYS) {
        d = d[key]?.objectValue ?: d
    }
    return d
}

/** G41：桌面行为设置写（setting.update 单键补丁直接写不确认；写永不重试防双写） */
internal suspend fun RemoteConversationStore.setBehaviorSettingImpl(key: String, value: JSONValue): String? {
    return try {
        settingCallCandidates("update", mapOf(key to value))
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.message ?: e::class.simpleName ?: "写入失败"
    }
}

internal suspend fun RemoteConversationStore.setAutoArchiveSettingImpl(enabled: Boolean?, olderThanDays: Int?): String? {
    return try {
        if (enabled != null) {
            settingCallCandidates(
                "update",
                mapOf("taskAutoArchiveEnabled" to JSONValue.Bool(enabled)),
            )
        }
        if (olderThanDays != null) {
            settingCallCandidates(
                "update",
                mapOf("taskAutoArchiveOlderThanDays" to JSONValue.Int(olderThanDays)),
            )
        }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.message ?: e::class.simpleName ?: "写入失败"
    }
}

/** `state.backgroundWorks` → 后台工作清单（含 v4.0.0 `resultSummary`）。 */
internal suspend fun RemoteConversationStore.backgroundWorksImpl(conversationId: String): List<BackgroundWorkSummary> {
    val raw = mutex.withLock { snapshotState[conversationId]?.objectValue?.get("backgroundWorks") }
    return raw?.arrayValue.orEmpty().mapNotNull { item ->
        val d = item.objectValue ?: return@mapNotNull null
        val workId = d["workId"]?.stringValue ?: return@mapNotNull null
        BackgroundWorkSummary(
            workId = workId,
            title = d["title"]?.stringValue,
            kind = d["kind"]?.stringValue,
            rawStatus = d["status"]?.stringValue,
            cancellable = d["cancellable"]?.boolValue ?: false,
            runId = d["workflowRunId"]?.stringValue,
            sessionId = d["childSessionId"]?.stringValue,
            startedAt = d["startedAt"]?.stringValue?.let(SessionSummaryParser::parseIsoMillis)
                ?: d["startedAt"]?.longValue(),
            endedAt = d["endedAt"]?.stringValue?.let(SessionSummaryParser::parseIsoMillis)
                ?: d["endedAt"]?.longValue(),
            blocked = d["blocked"]?.boolValue ?: false,
            resultSummary = d["resultSummary"]?.stringValue,
            parked = d["parked"]?.boolValue ?: false,
        )
    }
}

internal fun RemoteConversationStore.parseActivityDismissed(raw: JSONValue?): ActivitySummaryDismissed? {
    val d = raw?.objectValue ?: return null
    fun ids(key: String) = d[key]?.arrayValue.orEmpty().mapNotNull { it.stringValue }
    return ActivitySummaryDismissed(
        at = d["at"]?.stringValue?.let(SessionSummaryParser::parseIsoMillis) ?: d["at"]?.longValue(),
        workIds = ids("workIds"),
        subagentIds = ids("subagentIds"),
        workflowRunIds = ids("workflowRunIds"),
    )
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
internal suspend fun RemoteConversationStore.goalSummaryImpl(conversationId: String): RemoteGoalSummary? {
    val raw = mutex.withLock { snapshotState[conversationId]?.objectValue?.get("goal") }
    if (raw == null || raw.isNull) return null
    val d = raw.objectValue ?: return null
    // objective 是 v4 权威键；其余为旧桌面宽容形态（顺序同 iOS :3898-3904）
    val text = d["objective"]?.stringValue
        ?: d["text"]?.stringValue
        ?: d["description"]?.stringValue
        ?: d["content"]?.stringValue
        ?: d["prompt"]?.stringValue
        ?: d["goal"]?.stringValue
    if (text.isNullOrEmpty()) return null
    val status = d["status"]?.stringValue
    // paused 双形态：显式 paused 键（旧桌面）或 status 词表 paused/pausing（v4 权威）
    val paused = d["paused"]?.boolValue ?: (status == "paused" || status == "pausing")
    return RemoteGoalSummary(text = text, rawStatus = status, isPaused = paused)
}

/**
 * `state.plan` → 计划卡投影（iOS :3908-3941 直译 + v4.0.0 schema 校正）。
 *
 * 权威形状 = `planStateSchema`【实证·上游仓 snapshot.ts:504-507】：
 * `{items:[{id, content, status: pending|inProgress|completed}], updatedAt}`。
 * 正文直取键（content/text/markdown/body）为旧桌面宽容形态；items 数组按 v4 三态
 * 逐行拼（✓ 完成 / ▸ 进行中 / · 待办）。
 */
internal suspend fun RemoteConversationStore.planPanelImpl(conversationId: String): PlanPanelSummary? {
    val raw = mutex.withLock { snapshotState[conversationId]?.objectValue?.get("plan") }
    if (raw == null || raw.isNull) return null
    val d = raw.objectValue ?: return null
    var content = d["content"]?.stringValue
        ?: d["text"]?.stringValue
        ?: d["markdown"]?.stringValue
        ?: d["body"]?.stringValue
    val entries = d["items"]?.arrayValue
        ?: d["entries"]?.arrayValue
        ?: d["steps"]?.arrayValue
        ?: emptyList()
    // 结构化条目（UI 逐条渲染，见 PlanItem 注释）；同时保留拼串作为整段回退
    val planItems = entries.mapNotNull { entry ->
        val o = entry.objectValue
        if (o == null) {
            entry.stringValue?.takeIf { it.isNotBlank() }?.let { PlanItem(title = it) }
        } else {
            val title = o["content"]?.stringValue
                ?: o["title"]?.stringValue
                ?: o["text"]?.stringValue
                ?: ""
            // 旧桌面用 completed 布尔表示完成：归一到 v4 三态词表
            val statusWord = o["status"]?.stringValue
                ?: if (o["completed"]?.boolValue == true) "completed" else null
            if (title.isBlank()) null else PlanItem(title = title, statusWord = statusWord)
        }
    }
    if (content.isNullOrEmpty() && planItems.isNotEmpty()) {
        content = planItems.joinToString("\n") { it.glyph + " " + it.title }
    }
    if (content.isNullOrEmpty()) return null
    // 进度计数（chip 徽标「N/M」；web `model.plan.completedCount/totalCount` 同义）
    val total = planItems.size
    val completed = planItems.count { it.isDone }
    return PlanPanelSummary(
        title = d["title"]?.stringValue ?: d["name"]?.stringValue,
        content = content,
        rawStatus = d["status"]?.stringValue,
        items = planItems,
        completedCount = completed,
        totalCount = total,
    )
}

/**
 * `state.subagents.running` → 子代理清单（side 面板数据源；iOS :3962-3979 直译）。
 * v4.0.0 权威形状见 [subagentProjection]（`{running:[...], ended, endedTotal}`）；
 * 本方法只取运行态，裸数组/`all` 键为旧桌面宽容形态。
 */
internal suspend fun RemoteConversationStore.subagentSessionsImpl(conversationId: String): List<SubagentSessionSummary> {
    val raw = mutex.withLock { snapshotState[conversationId]?.objectValue?.get("subagents") }
    val array = raw?.objectValue?.get("running")?.arrayValue
        ?: raw?.objectValue?.get("all")?.arrayValue
        ?: raw?.arrayValue
        ?: emptyList()
    return array.mapNotNull { item ->
        val d = item.objectValue ?: return@mapNotNull null
        val childSessionId = d["childSessionId"]?.stringValue
            ?: d["sessionId"]?.stringValue
            ?: return@mapNotNull null
        val stop = d["stopControl"]?.objectValue
        SubagentSessionSummary(
            childSessionId = childSessionId,
            agentId = d["agentId"]?.stringValue,
            agentType = d["subagentType"]?.stringValue ?: d["agentType"]?.stringValue
                ?: d["type"]?.stringValue,
            name = d["title"]?.stringValue ?: d["name"]?.stringValue
                ?: d["agentName"]?.stringValue,
            rawStatus = d["status"]?.stringValue ?: "running",
            parked = d["parked"]?.boolValue ?: false,
            stopTaskId = stop?.get("taskId")?.stringValue,
            stopExecutionId = stop?.get("executionId")?.stringValue,
        )
    }
}

/**
 * 会话上下文用量（v4 state.usage.contextWindow 优先，退化旧态 state.runtime.contextUsage）。
 */
internal suspend fun RemoteConversationStore.sessionContextUsageImpl(conversationId: String): ContextUsageInfo? {
    val dict = mutex.withLock { snapshotState[conversationId]?.objectValue } ?: return null
    val usageObj = dict["usage"]?.objectValue
    if (usageObj != null) {
        val cumulative = usageObj["cumulative"]?.objectValue?.let { c ->
            val input = c["inputTokens"]?.longValue
            val output = c["outputTokens"]?.longValue
            val cacheRead = c["cacheReadTokens"]?.longValue
            val cacheWrite = c["cacheWriteTokens"]?.longValue
            if (input != null && output != null && cacheRead != null && cacheWrite != null) {
                ContextCumulativeUsage(
                    inputTokens = input,
                    outputTokens = output,
                    cacheReadTokens = cacheRead,
                    cacheWriteTokens = cacheWrite,
                )
            } else {
                null
            }
        }
        val cw = usageObj["contextWindow"]?.objectValue
        if (cw != null) {
            val used = cw["usedTokens"]?.intValue
            val max = cw["maxTokens"]?.intValue
            if (used != null && max != null && max > 0) {
                val threshold = cw["autoCompactThresholdTokens"]?.intValue
                return ContextUsageInfo(
                    used = used,
                    size = max,
                    autoCompactThresholdTokens = threshold,
                    cumulative = cumulative,
                )
            }
        }
    }
    val legacy = dict["runtime"]?.objectValue?.get("contextUsage")?.objectValue
        ?: dict["contextUsage"]?.objectValue
    val used = legacy?.get("used")?.intValue ?: return null
    val size = legacy["size"]?.intValue ?: return null
    if (size <= 0) return null
    return ContextUsageInfo(used = used, size = size)
}

internal suspend fun RemoteConversationStore.workflowRunsImpl(conversationId: String): List<WorkflowRunSummary> {
    // ⓪ 镜像水合：快照尚未到/本次缺席时，用上次落盘的 run 状态先渲染（有真数据即被覆盖）
    mutex.withLock {
        if (workflowRunTables[conversationId]?.runs.isNullOrEmpty()) {
            workflowMirrorStore?.load(conversationId)?.takeIf { it.isNotEmpty() }?.let { mirror ->
                workflowRunTables[conversationId] = WorkflowRunTable(revision = 0L, runs = mirror)
            }
        }
    }
    val runs = mutex.withLock { workflowRunTables[conversationId]?.runs ?: emptyList() }
    val parsed = runs.mapNotNull { RemoteConversationStore.parseWorkflowRun(it) }
    var results: List<WorkflowRunSummary> = parsed
    val tableIds: Set<String> = parsed.map { it.id }.toSet()
    val tableSize: Int = runs.size
    val activity = RemoteConversationStore.parseWorkflowActivity(
        sessionsIndex?.sessionSummaries()?.get(conversationId)?.workflowActivity,
    )
    val activityIds = activity?.runs?.map { it.id }?.toSet() ?: emptySet()
    // 表外 run 补充：activity 有而表没有（新 run 尚未随 state 快照/增量到达）
    if (activity != null) {
        val firstLiveIndex = activity.runs.indexOfFirst { it.isLive }
        for ((index, run) in activity.runs.withIndex()) {
            if (tableIds.contains(run.id)) continue
            // 首个活 run 走事件重建（通路 C，完整节点/actors）；其余降级摘要投影
            if (index == firstLiveIndex && run.isLive && results.all { !it.isLive }) {
                val rebuilt = rebuildWorkflowRunFromEvents(conversationId, runId = run.id)
                if (rebuilt != null) {
                    results = results + rebuilt
                    continue
                }
            }
            results = results + RemoteConversationStore.projectActivityRun(run)
        }
    }
    // stale 仲裁（函数头注）：activity 在场且非空时，表内滞留「运行中」但 activity
    // 已不含该 id 的 run 降级 stopped（取消命令不再打到死 workId）
    if (activity != null && activityIds.isNotEmpty()) {
        results = results.map { run ->
            if (run.isLive && !activityIds.contains(run.id)) run.copy(rawStatus = "stopped") else run
        }
    }
    // 同一 workflow 取最新活 run（用户真机反馈 2026-10-06：桌面 supersede 换 run 后
    // 旧 run 的 running 状态可能滞留，移动端面板被旧 run 的计划/进度主导）——
    // 同名多活时仅最新活 run 保持活态，其余降级 stopped（不再主导显示，取消命令
    // 也不再打到滞留活态的旧 workId）。「同一 workflow」以 name 相同为宽容近似
    // （runId 不同、同名；改名 supersede 不识别，仅回落到下方排序兜底）。
    var demotedIds: Set<String> = emptySet()
    val liveRuns = results.filter { it.isLive }
    if (liveRuns.size > 1) {
        val demoted = HashSet<String>()
        for ((_, group) in liveRuns.groupBy { it.name }) {
            if (group.size < 2) continue
            // 最新活 run：时间戳新者优先；时间戳同/缺席按表序靠后者（桌面追加新 run 在尾，
            // workflowRun(in:) runs?.last 同先例）
            val newest = group.maxWithOrNull(
                compareBy({ recencyMs(it) }, { results.indexOf(it) }),
            ) ?: continue
            for (run in group) {
                if (run.id != newest.id) demoted.add(run.id)
            }
        }
        if (demoted.isNotEmpty()) {
            demotedIds = demoted
            results = results.map { run ->
                if (demotedIds.contains(run.id)) run.copy(rawStatus = "stopped") else run
            }
        }
    }
    // 活优先；分区内新 run 在前（startedAt/updatedAt 降序，缺席同分按表序倒序）——
    // 面板首卡即最新活 run，被替换旧 run 沉底为历史（UI 另有「历史」分界标注）
    return results
        .sortedWith(
            compareByDescending<WorkflowRunSummary> { it.isLive }
                .thenByDescending { recencyMs(it) }
                .thenByDescending { results.indexOf(it) },
        )
        .also { sorted ->
            diag(
                "diag.wf.multi",
                "multi 表=${tableIds.size}(raw$tableSize) activity=${activityIds.size} → " +
                    sorted.joinToString(", ") { "${it.id.take(14)}:${it.rawStatus}" },
            )
        }
}

/** run 排序新近度（updatedAt ?? startedAt ?? Long.MIN_VALUE；iOS recency :3157）。 */
internal fun RemoteConversationStore.recencyMs(run: WorkflowRunSummary): Long =
    run.updatedAt ?: run.startedAt ?: Long.MIN_VALUE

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
internal suspend fun RemoteConversationStore.workflowRunImpl(conversationId: String): WorkflowRunSummary? {
    // ① 多源列表命中 → 首个（活优先）即主 run
    workflowRuns(conversationId).firstOrNull()?.let { return it }
    // ② 单数键旧兼容
    mutex.withLock { workflowRunStates[conversationId] }?.let { cached ->
        return RemoteConversationStore.parseWorkflowRun(cached)
    }
    // ②.5 触发表缺失全量 resync（一次性；订阅在场才可 resync）
    val subId = mutex.withLock {
        val shouldTrigger = !workflowResyncTriggered.contains(conversationId) &&
            conversationSubscriptionIds[conversationId] != null
        if (shouldTrigger) workflowResyncTriggered.add(conversationId)
        conversationSubscriptionIds[conversationId]
    }
    if (subId != null) {
        diag("diag.wf.path", "触发表缺失全量 resync")
        scope.launch {
            forceFullResync(conversationId, subId)
            delay(RemoteConversationStore.NUDGE_DELAY_MS)
            // nudge：面板事件驱动 observe 侧重查（iOS nudgeWorkflowRefresh 的
            // AsyncStream yield 对应物——:store 无 UI 指针，以事件流承载）
            yieldToAll(ConversationEvent.PanelStateUpdated(conversationId))
        }
    }
    // ③ 只读 RPC 兜底（一次，失败不重复）
    val alreadyFetched = mutex.withLock {
        val hit = workflowRunFetched.contains(conversationId)
        if (!hit) workflowRunFetched.add(conversationId)
        hit
    }
    if (alreadyFetched) return null
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, conversationId)
    fields["workspacePath"] = JSONValue.Str(workspace.path)
    val json: JSONValue? = try {
        transport.call(
            "zcode-agent", "conversationWorkflowRunsV4", RPCValue.json(JSONValue.Obj(fields)),
            timeout = HISTORY_FETCH_TIMEOUT,
        ).jsonValue
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        diag("diag.wf.rpc", "RPC 兜底调用失败")
        null
    }
    // 回执宽容：顶层 {runs:[…]} / {result:{runs|workflowRun}} / 单 run 对象
    val runs = json?.get("runs")?.arrayValue
        ?: json?.get("result")?.objectValue?.get("runs")?.arrayValue
        ?: json?.get("result")?.objectValue?.get("workflowRuns")?.objectValue?.get("runs")?.arrayValue
    val run = runs?.lastOrNull()
        ?: json?.get("result")?.objectValue?.get("workflowRun")
        ?: json?.get("workflowRun")
    // G-019：历史 run（无实时 nodes/actors）→ 走 RunEvents 分页重建（通路 C）
    if (run != null) {
        RemoteConversationStore.parseWorkflowRun(run)?.let { parsed ->
            mutex.withLock { workflowRunStates[conversationId] = run }
            return parsed
        }
        val runId = run.objectValue?.get("runId")?.stringValue
            ?: run.objectValue?.get("id")?.stringValue
        if (runId != null) {
            return rebuildWorkflowRunFromEvents(conversationId, runId)
        }
    }
    return null
}

/**
 * 通路 C：RunEvents 分页重建（G-019 历史 run；iOS rebuildWorkflowRunFromEvents
 * :4772-4862 直译）。conversationWorkflowRunEventsV4 分页拉取（≤2 轮、每页 500；
 * 下一页游标 = 末条事件 sequence——上游无 nextCursor 键），事件流重建阶段链/子代理
 * 实例/终态；truncated=true（重建投影非全量）、cancellable=false（死 run 不再可取消）。
 */
internal suspend fun RemoteConversationStore.rebuildWorkflowRunFromEvents(
    conversationId: String,
    runId: String,
): WorkflowRunSummary? {
    val events = ArrayList<JSONValue>()
    var afterSequence: Int? = null
    for (page_ in 0 until 2) {
        val fields = LinkedHashMap<String, JSONValue>()
        applySessionTarget(fields, conversationId)
        fields["runId"] = JSONValue.Str(runId)
        fields["limit"] = JSONValue.Int(500)
        afterSequence?.let { fields["afterSequence"] = JSONValue.Int(it) }
        val json: JSONValue? = try {
            transport.call(
                "zcode-agent", "conversationWorkflowRunEventsV4",
                RPCValue.json(JSONValue.Obj(fields)),
            ).jsonValue
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: break
        val page = json?.get("events")?.arrayValue
            ?: json?.get("result")?.objectValue?.get("events")?.arrayValue
            ?: emptyList()
        events.addAll(page)
        // 下一页游标 = 末条事件 sequence（上游无 nextCursor 键）
        val hasMore = json?.get("hasMore")?.boolValue
            ?: json?.get("result")?.objectValue?.get("hasMore")?.boolValue
            ?: false
        if (!hasMore || page.isEmpty()) break
        val next = page.lastOrNull()?.objectValue?.get("sequence")?.intValue
        if (next == null) break
        afterSequence = next
    }
    if (events.isEmpty()) return null

    val stationNames = ArrayList<String>()
    val actors = ArrayList<WorkflowActorSummary>()
    var rawStatus: String? = null
    var stopReason: String? = null
    for (event in events) {
        val d = event.objectValue ?: continue
        val type = d["type"]?.stringValue ?: d["kind"]?.stringValue ?: continue
        val payload = d["payload"]?.objectValue ?: d["data"]?.objectValue ?: emptyMap()
        when {
            type.contains("phase") -> {
                val name = payload["phase"]?.stringValue ?: payload["phaseName"]?.stringValue
                if (!name.isNullOrEmpty() && !stationNames.contains(name)) {
                    stationNames.add(name)
                }
            }
            type.contains("actor") -> {
                val siteId = payload["siteId"]?.stringValue ?: continue
                val ordinal = payload["ordinal"]?.intValue ?: continue
                val actorId = "$siteId#$ordinal"
                if (actors.none { it.id == actorId }) {
                    actors.add(
                        WorkflowActorSummary(
                            id = actorId,
                            name = payload["name"]?.stringValue,
                            rawStatus = payload["status"]?.stringValue ?: "waiting",
                            phaseName = payload["phaseName"]?.stringValue
                                ?: payload["phase"]?.stringValue,
                            sessionId = payload["sessionId"]?.stringValue
                                ?: payload["childSessionId"]?.stringValue,
                            tasksTotal = null,
                            tasksSettled = null,
                        ),
                    )
                }
            }
            type.contains("run-settled") || type.contains("settled") -> {
                payload["status"]?.stringValue?.let { rawStatus = it }
                payload["stopReason"]?.stringValue?.let { stopReason = it }
            }
        }
    }
    if (stationNames.isEmpty() && actors.isEmpty()) return null
    val nodes = stationNames.mapIndexed { index, name ->
        WorkflowNodeSummary(id = "event-station-$index-$name", label = name, status = WorkflowStepStatus.done)
    }
    return WorkflowRunSummary(
        id = runId,
        name = "工作流",
        rawStatus = rawStatus ?: "completed",
        stopReason = stopReason,
        resumable = false,
        truncated = true,
        nodes = nodes,
        actors = actors,
        artifactsCount = 0,
        pendingQuestionsCount = 0,
        concurrency = null,
        concurrencyCeiling = null,
        subagentModel = null,
        cancellable = false,
    )
}

/**
 * 工作流产物内容分块读（conversationWorkflowRunArtifactReadV4【实证·上游仓
 * workflow-artifacts.ts:221-268 + zcodeAgentService.ts:5369-5389】：≤512KiB 一块、
 * 授权在 CLI 侧 journal 行、sessionId 必须是 run 的 parentSessionId——寻址沿用
 * applySessionTarget 会话归属 workspace 同族）。拼装至 nextOffset==null，总量随
 * 上游 ARTIFACT_CAPS.maxFileBytes=20MB 钳制（40 × 512KiB）；任一块失败回 null
 * （UI 层如实上屏）。（iOS workflowArtifactContent :1550-1592 直译）
 */
internal suspend fun RemoteConversationStore.workflowArtifactContentImpl(
    sessionId: String,
    runId: String,
    artifactId: String,
    version: Int,
): ArtifactContent? {
    var offset = 0
    val data = ByteArrayOutputStream()
    var mediaType = "application/octet-stream"
    for (chunk_ in 0 until RemoteConversationStore.ARTIFACT_MAX_CHUNKS) {
        val fields = LinkedHashMap<String, JSONValue>()
        applySessionTarget(fields, sessionId)
        fields["runId"] = JSONValue.Str(runId)
        fields["artifactId"] = JSONValue.Str(artifactId)
        fields["version"] = JSONValue.Int(version)
        fields["offset"] = JSONValue.Int(offset)
        fields["limit"] = JSONValue.Int(RemoteConversationStore.ARTIFACT_CHUNK_BYTES)
        val json: JSONValue? = try {
            transport.call(
                "zcode-agent", "conversationWorkflowRunArtifactReadV4",
                RPCValue.json(JSONValue.Obj(fields)),
            ).jsonValue
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        // 回执宽容：顶层 / {result:{…}} 双形态（store 既有读面同口径）
        val dict = if (json?.objectValue?.containsKey("dataBase64") == true) {
            json.objectValue
        } else {
            json?.get("result")?.objectValue
        }
        val b64 = dict?.get("dataBase64")?.stringValue ?: return null
        val chunk: ByteArray = try {
            java.util.Base64.getMimeDecoder().decode(b64)
        } catch (e: Exception) {
            return null
        }
        dict["mediaType"]?.stringValue?.takeIf { it.isNotEmpty() }?.let { mediaType = it }
        data.write(chunk)
        val next = dict["nextOffset"]?.intValue ?: break
        offset = next
    }
    return if (data.size() == 0) null else ArtifactContent(data.toByteArray(), mediaType)
}

/**
 * tasks-index membership（pin/archive 组织态权威源）逐 scope **并发**拉取
 * 【实证·上游仓 taskListMembershipSets.ts：`e.scopes.map(...)` 并发 + 单区失败跳过】；
 * 完成后写 sessionsIndex.pinnedTaskIds/archivedTaskIds 供三级合成 join（A15：
 * sessions-index 行不含 pinned/archived 字段——schema 冻结，组织态只此一源）。
 * scope 清单与归档拉取同源（连接层采集 ∪ bootstrap 派生 ∪ 当前工作区保底）。
 * （iOS refreshTaskMembership :322-360 直译）
 */
internal suspend fun RemoteConversationStore.refreshTaskMembershipImpl() {
    val index = sessionsIndex ?: return
    val scopes = RemoteConversationStore.membershipScopes(allWorkspaces, bootstrapWorkspaces, workspace)
    val pinned = HashSet<String>()
    val archived = HashSet<String>()
    var pinnedSucceeded = 0
    var archivedSucceeded = 0
    coroutineScope {
        val deferred = scopes.map { scope ->
            async {
                val method = if (scope.third) "listPinnedTasks" else "listArchivedTasks"
                val fields = LinkedHashMap<String, JSONValue>()
                fields["workspacePath"] = JSONValue.Str(scope.first)
                val identity = scope.second
                if (!identity.isNullOrEmpty()) {
                    fields["workspaceIdentity"] = JSONValue.Str(identity)
                }
                try {
                    val result = transport.call(
                        "zcode-task", method, RPCValue.json(JSONValue.Obj(fields)),
                    )
                    val json = result.jsonValue
                    val items = json?.get("items")?.arrayValue
                        ?: json?.get("tasks")?.arrayValue
                        ?: json?.arrayValue
                        ?: emptyList()
                    val ids = items.mapNotNull {
                        it.objectValue?.get("taskId")?.stringValue
                            ?: it.objectValue?.get("sessionId")?.stringValue
                    }
                    Triple(scope.third, true, ids)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Triple(scope.third, false, emptyList<String>()) // 单区失败跳过（web 同构）
                }
            }
        }
        for ((isPinned, ok, ids) in deferred.awaitAll()) {
            if (!ok) continue
            if (isPinned) {
                pinnedSucceeded += 1
                pinned.addAll(ids)
            } else {
                archivedSucceeded += 1
                archived.addAll(ids)
            }
        }
    }
    // M10：仅当至少有一次对应 RPC 成功时才覆写，全区瞬断保留上次成功集合不清空
    if (pinnedSucceeded > 0) index.pinnedTaskIds = pinned
    if (archivedSucceeded > 0) index.archivedTaskIds = archived
}

/**
 * membership 30s 节流后台刷新（iOS sortedConversations :302-308 同挂点）：列表读面
 * 触发、不阻塞首屏（Task 派发同构——scope.launch），完成后回推 ConversationsReplaced。
 *
 * **组织态变更 → 立即拉行（2026-11-26「web 已置顶 App 看不到」根修之一）**：
 * membership 刷新若检出 pinned/archived 集相对上轮**发生变化**（典型 = 用户刚在
 * 桌面置顶了一个会话），立即绕过 120s 节流跑一轮 [runProjectMetadataRefresh]——
 * membership 只产出 id 集，跨项目会话的**行**只在 listTaskList 专查回执里；
 * 不强拉则新置顶要等下一个 120s 长窗才可见（web 是 `workspace_task_list_changed`
 * 推送即拉，移动端至少要让 30s membership 轮询口径可达）。
 */
internal suspend fun RemoteConversationStore.maybeRefreshMembership() {
    if (sessionsIndex == null) return
    val now = nowMs()
    val last = membershipRefreshedAt
    if (last != null && now - last < RemoteConversationStore.MEMBERSHIP_REFRESH_INTERVAL_MS) return
    membershipRefreshedAt = now
    scope.launch {
        val index = sessionsIndex ?: return@launch
        // 变更检测只比 membership 自写集（pinnedTaskIds/archivedTaskIds）：
        // effective* 是与 hostPinned* 的并集——同一次 conversations() 里并发跑的
        // 项目元数据回填（hostPinnedTaskIds 写者）会让并集在 membership 前后之间
        // 变化，误判「置顶变更」导致每轮都强拉一遍（首跑实证）。
        val pinnedBefore = index.pinnedTaskIds
        val archivedBefore = index.archivedTaskIds
        try {
            refreshTaskMembership()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@launch // 单区失败/瞬断：membership 保持上次值，下个节流窗再对账
        }
        val membershipChanged = index.pinnedTaskIds != pinnedBefore ||
            index.archivedTaskIds != archivedBefore
        if (membershipChanged) {
            try {
                runProjectMetadataRefresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 强拉失败不致命：下个 120s 节流窗兜底
            }
        }
        yieldConversationsReplaced()
    }
}

/**
 * 项目归属元数据刷新（120s 节流后台 / 失败 15s 短退避）：`zcode-task.listTaskList`
 * 合并 task-index 行，回填 sessions-index 行缺失的 workspacePath 与标题
 * （iOS mergeGlobalTaskIndex :501-599 同构；列表「项目」分组的真实数据源——
 * sessions-index 行 schema 只有 workspaceId）。后台执行不阻塞首屏；合并后回推
 * 列表替换事件。
 *
 * **范围两路（2026-11-23 真机「项目只有一个命名空间」根修，对照上游仓取证）**：
 * ① **host-scope 单调用优先**（web 现行全局清单源）：`workspaceScopes: "host"`
 *    （`zcodeTaskListTypes.ts:15` "host 由存储 owner 确定全部范围"；
 *    `useGlobalTaskList.ts:88-90` / `windowControllerTaskListRegistry.ts:268` 同值直通；
 *    `taskIndexRepo.queryTaskList:1337` 按 host_id 一把查全库）。桌面 3.17.1 起支持
 *    （git show a60ba6a7 已含 "host"；3.16.2 同位代码无 →
 *    `normalizeWorkspaceKeys(string)` 对字符串 .map 抛错 → 调用失败走回退）。
 *    **kind 三查（2026-11-24「置顶没有处理」根修）**：主清单 kind="timeline"
 *    （SQL 排除 pinned/archived——web ProjectTaskRows kind 同源）；置顶/归档各有
 *    host 专查 kind="pinned"/"archived"（SQL 列过滤，web ProjectTaskRows kind=pinned
 *    同构）→ id 集落 [RemoteSessionsIndexStore.hostPinnedTaskIds/hostArchivedTaskIds]
 *    （投影与 membership 并集）。**为什么必须专查**：上游 zcodeTaskMetaSchema
 *    无 pinned/archived 字段（validation.ts:2056；sqlite 列也不投影进 wire item），
 *    task-index 行无法自带组织态，membership（listPinnedTasks）枚举源又只有当前
 *    tabs——跨项目置顶只有 host 专查能到。
 * ② **逐工作区聚合回退**（旧桌面）：为什么不能只靠 ①？因为回退的枚举源各自塌缩——
 *    workspace-list-response 只含桌面窗口当前打开的 tabs
 *    （`rootPlatformWorkspaceSync.ts:75-95` → `syncAvailableWorkspaces`，
 *    desktop main index.ts:2584 直通；**不是全部项目目录**），bootstrap-response 的
 *    `tasks` 字段在 3.15.1+ 已不存在（`buildBootstrapResult` webRemoteControlManager.ts:1040
 *    全字段无 tasks；git -S 全历史无此字段）——枚举源只剩当前工作区 = 真机只见
 *    单一项目节点的根因。老桌面（≤3.16，无 host-scope）依赖此路 + bootstrap.tasks
 *    （3.14- 时代实证存在）双源兜底；置顶/归档仍走既有 membership 逐区拉取
 *    （窄枚举，与本轮前一致，不倒退）。单区失败跳过（web taskListMembershipSets 同口径）。
 *
 * 两路的行合并为**同一批**（批内去重见 [SessionMergeTable.mergeTaskIndexRows]）。
 */
internal suspend fun RemoteConversationStore.maybeRefreshProjectMetadata() {
    val index = sessionsIndex ?: return
    val now = nowMs()
    val last = projectMetadataRefreshedAt
    val interval =
        if (projectMetadataLastAttemptFailed) RemoteConversationStore.PROJECT_METADATA_RETRY_INTERVAL_MS
        else RemoteConversationStore.PROJECT_METADATA_REFRESH_INTERVAL_MS
    if (last != null && now - last < interval) return
    projectMetadataRefreshedAt = now
    scope.launch {
        runProjectMetadataRefresh()
    }
}

/**
 * 项目归属元数据刷新执行体（节流判定在 [maybeRefreshProjectMetadata]；本函数可被
 * 两条「置顶/归档组织态刚变化」的路径**绕过 120s 节流直接调用**：
 * ① [maybeRefreshMembership] 检出 membership 集变化（用户刚在桌面置顶——
 *    membership 只给 id，跨项目置顶的**行**只在 listTaskList 专查里，等 120s 长窗
 *    会让新置顶在移动端长时间不可见，2026-11-26「web 已置顶 App 看不到」根因之一）；
 * ② workspace 事件推送 `workspace_task_list_changed`（web useProjectTree.ts:385-386
 *    同款即时刷新——桌面置顶/归档/增删任务都发本事件）。
 */
internal suspend fun RemoteConversationStore.runProjectMetadataRefresh() {
    val index = sessionsIndex ?: return
    val items = ArrayList<JSONValue>()
    val hostPinnedIds = ArrayList<String>()
    val hostArchivedIds = ArrayList<String>()
    var hostScopeUsable = false
    // ① host-scope 主清单（kind="timeline"：排除 pinned/archived，归专查——
    //    归档行若混进主批且行无组织态字段，主列表会漏过滤；EMPTY 也是成功——
    //    桌面接受了 host 语义，置顶/归档专查照常跑）
    if (fetchHostScopeRows("timeline", items) != HostFetch.FAILED) {
        hostScopeUsable = true
        // ② 置顶专查：行合并（归属/状态）+ id 集落 hostPinnedTaskIds
        val pinnedRows = ArrayList<JSONValue>()
        if (fetchHostScopeRows("pinned", pinnedRows) != HostFetch.FAILED) {
            items.addAll(pinnedRows)
            for (row in pinnedRows) {
                row.objectValue?.get("taskId")?.stringValue?.let { hostPinnedIds.add(it) }
            }
        }
        // ③ 归档专查：id 集落 hostArchivedTaskIds（主列表过滤 + 归档区读面）
        val archivedRows = ArrayList<JSONValue>()
        if (fetchHostScopeRows("archived", archivedRows) != HostFetch.FAILED) {
            items.addAll(archivedRows)
            for (row in archivedRows) {
                row.objectValue?.get("taskId")?.stringValue?.let { hostArchivedIds.add(it) }
            }
        }
    }
    if (!hostScopeUsable) {
        // ② 逐工作区聚合回退（每区一次单 scope 查询；老桌面无 host-scope）
        val scopes = RemoteConversationStore.projectScopes(allWorkspaces, bootstrapWorkspaces, workspace)
        for ((path, identity) in scopes) {
            val scopeObj = LinkedHashMap<String, JSONValue>()
            scopeObj["workspacePath"] = JSONValue.Str(path)
            if (!identity.isNullOrEmpty()) {
                scopeObj["workspaceIdentity"] = JSONValue.Str(identity)
            }
            val fields = LinkedHashMap<String, JSONValue>()
            fields["kind"] = JSONValue.Str("timeline")
            fields["workspaceScopes"] = JSONValue.Arr(listOf(JSONValue.Obj(scopeObj)))
            fields["sortBy"] = JSONValue.Str("updated")
            fields["limit"] = JSONValue.Int(200)
            try {
                val result = transport.call(
                    "zcode-task", "listTaskList", RPCValue.json(JSONValue.Obj(fields)),
                )
                result.jsonValue?.get("items")?.arrayValue?.let { items.addAll(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 单区失败跳过（web taskListMembershipSets 同口径）
            }
        }
    }
    // host 组织态专查结果落位（并集源；membership 各自替换互不清除）
    if (hostScopeUsable) {
        index.hostPinnedTaskIds = hostPinnedIds.toSet()
        index.hostArchivedTaskIds = hostArchivedIds.toSet()
    }
    // 失败短退避记账（连接建立期/stale 重连期首战全空 → 15s 后重试，
    // 成功合批或拿到任意行才算成功进 120s 长窗；KDoc 详述）
    projectMetadataLastAttemptFailed = items.isEmpty()
    if (items.isEmpty()) return
    try {
        val (merged, backfilled) = index.mergeTaskIndexRows(items)
        diag(
            "diag.tasks.merge",
            "host=${if (hostScopeUsable) "ok" else "fallback"} " +
                "rows=${items.size} merged=$merged backfilled=$backfilled " +
                "pinned=${hostPinnedIds.size} archived=${hostArchivedIds.size}",
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return
    }
    yieldConversationsReplaced()
}

internal suspend fun RemoteConversationStore.fetchHostScopeRows(kind: String, out: ArrayList<JSONValue>): HostFetch {
    val fields = LinkedHashMap<String, JSONValue>()
    fields["kind"] = JSONValue.Str(kind)
    fields["workspaceScopes"] = JSONValue.Str("host")
    fields["sortBy"] = JSONValue.Str("updated")
    return try {
        val result = transport.call(
            "zcode-task", "listTaskList", RPCValue.json(JSONValue.Obj(fields)),
        )
        val rows = result.jsonValue?.get("items")?.arrayValue
        if (!rows.isNullOrEmpty()) {
            out.addAll(rows)
            HostFetch.ROWS
        } else {
            // 空回执 = 桌面接受 host 语义但无该 kind 行（pinned/archived 专查常态）
            HostFetch.EMPTY
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        HostFetch.FAILED
    }
}
