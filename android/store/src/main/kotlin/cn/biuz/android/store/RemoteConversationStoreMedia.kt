package cn.biuz.android.store

import cn.biuz.android.protocol.AckActivationBarrier
import cn.biuz.android.protocol.SubagentProjectionState
import cn.biuz.android.protocol.WorkspaceMcpAdmissionState
import cn.biuz.android.protocol.AutoArchiveSettings
import cn.biuz.android.protocol.ArchivedTaskDeletionResult
import cn.biuz.android.protocol.BackgroundBashOutputInfo
import cn.biuz.android.protocol.WorkflowRunSavedRef
import cn.biuz.android.protocol.WorkflowRunSaveOutcome
import cn.biuz.android.protocol.SubagentRuntimeSummary
import cn.biuz.android.protocol.ActivitySummaryDismissed
import cn.biuz.android.protocol.BackgroundWorkSummary
import cn.biuz.android.protocol.ArtifactRowInfo
import cn.biuz.android.protocol.CasRevision
import cn.biuz.android.protocol.ChatMessage
import cn.biuz.android.protocol.CommandAck
import cn.biuz.android.protocol.CommandSchemas
import cn.biuz.android.protocol.ConversationCommandFactory
import cn.biuz.android.protocol.ConversationCommandRequest
import cn.biuz.android.protocol.Conversation
import cn.biuz.android.protocol.EventSubscription
import cn.biuz.android.protocol.ExecutorKind
import cn.biuz.android.protocol.JSONValue
import cn.biuz.android.protocol.MessageRole
import cn.biuz.android.protocol.MessageStatus
import cn.biuz.android.protocol.PlanItem
import cn.biuz.android.protocol.PlanPanelSummary
import cn.biuz.android.protocol.RemoteGoalSummary
import cn.biuz.android.protocol.SubagentSessionSummary
import cn.biuz.android.protocol.PSchema
import cn.biuz.android.protocol.PValidator
import cn.biuz.android.protocol.RemoteInteractionOption
import cn.biuz.android.protocol.SessionErrorInfo
import cn.biuz.android.protocol.ApiRetryState
import cn.biuz.android.protocol.RemotePendingInteraction
import cn.biuz.android.protocol.RemoteInteractionQuestion
import cn.biuz.android.protocol.RPCChannelTransport
import cn.biuz.android.protocol.RPCError
import cn.biuz.android.protocol.RPCValue
import cn.biuz.android.protocol.SubagentSummary
import cn.biuz.android.protocol.SessionSubagentDirectory
import cn.biuz.android.protocol.SubagentDirectoryItem
import cn.biuz.android.protocol.HookExecutionInfo
import cn.biuz.android.protocol.HookInvocationInfo
import cn.biuz.android.protocol.TimelineMarkerInfo
import cn.biuz.android.protocol.ThinkingContent
import cn.biuz.android.protocol.ThinkingState
import cn.biuz.android.protocol.TodoItem
import cn.biuz.android.protocol.TodoState
import cn.biuz.android.protocol.TurnFileChangeItem
import cn.biuz.android.protocol.ToolCall
import cn.biuz.android.protocol.ToolCallImage
import cn.biuz.android.protocol.ToolCallStatus
import cn.biuz.android.protocol.ToolKind
import cn.biuz.android.protocol.SessionWorkflowRunSummary
import cn.biuz.android.protocol.V4TopicFrame
import cn.biuz.android.protocol.WorkflowActivitySummary
import cn.biuz.android.protocol.WorkflowActorSummary
import cn.biuz.android.protocol.WorkflowArtifactBrief
import cn.biuz.android.protocol.WorkflowCompletionCard
import cn.biuz.android.protocol.WorkflowCompletionArtifact
import cn.biuz.android.protocol.WorkflowNodeSummary
import cn.biuz.android.protocol.WorkflowRunSummary
import cn.biuz.android.protocol.WorkflowStepStatus
import cn.biuz.android.protocol.WorkspaceHookReviewItem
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


import cn.biuz.android.store.RemoteConversationStore.FrameRoute
import cn.biuz.android.store.RemoteConversationStore.HostFetch
import cn.biuz.android.store.RemoteConversationStore.InteractionAnswer
import cn.biuz.android.store.RemoteConversationStore.PendingSend
import cn.biuz.android.store.RemoteConversationStore.RowRecord
import cn.biuz.android.store.RemoteConversationStore.Watermark
import cn.biuz.android.store.RemoteConversationStore.WorkflowRunTable

/** channel 错误 → UI 可读文本（name+message 保留服务端原词，供失败行如实展示）（iOS :5021-5025）。 */
internal fun RemoteConversationStore.attachmentWireError(error: Throwable): String =
    (error as? RPCError)?.let { "${it.name}: ${it.message}" } ?: error.toString()

/**
 * diag.attach.last：附件事务最近一次往返取证（方法 + 回执/错误原文前缀；iOS :5027-5032
 * UserDefaults diag.attach.last 的 diagListener 承载；验收后随 diag 清理波次移除）。
 */
internal fun RemoteConversationStore.attachmentDiag(method: String, detail: String) {
    diag("diag.attach.last", "$method ${detail.take(400)}")
}

internal suspend fun RemoteConversationStore.attachmentPreviewOnce(sessionId: String, ref: String): AttachmentPreview? {
    val chunks = ArrayList<String>()
    var mediaType: String? = null
    var totalBytes = 0
    var offset = 0
    var expectMore = true
    for (chunk in 0 until RemoteConversationStore.ATTACHMENT_PREVIEW_MAX_CHUNKS) {
        val fields = LinkedHashMap<String, JSONValue>()
        applySessionTarget(fields, sessionId)
        fields["ref"] = JSONValue.Str(ref)
        fields["offset"] = JSONValue.Int(offset)
        fields["limit"] = JSONValue.Int(RemoteConversationStore.ATTACHMENT_CHUNK_MAX_BYTES)
        val ack = try {
            transport.call("zcode-agent", "attachmentReadV4", RPCValue.json(JSONValue.Obj(fields)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            attachmentDiag("preview-err", attachmentWireError(e))
            return null
        }
        val dict = ack.jsonValue?.objectValue
        val base64 = dict?.get("dataBase64")?.stringValue
        if (base64 == null) {
            attachmentDiag("preview-nodata", ack.jsonValue?.toString()?.take(300) ?: "null")
            return null
        }
        chunks.add(base64)
        if (mediaType == null) mediaType = dict["mediaType"]?.stringValue
        dict["totalBytes"]?.longValue()?.let { totalBytes = it.toInt() }
        val next = dict["nextOffset"]?.longValue()?.toInt()
        if (next == null) {
            expectMore = false
            break
        }
        offset = next
    }
    // 块数耗尽仍要下一页 = 截断（禁止部分预览冒充完整）
    if (expectMore) {
        attachmentDiag("preview-truncated", "bytes=$totalBytes chunks=${chunks.size}")
        return null
    }
    val resolvedMediaType = mediaType ?: return null
    val data = decodeChunks(chunks) ?: run {
        attachmentDiag("preview-decode-fail", "chunks=${chunks.size}")
        return null
    }
    return AttachmentPreview(
        ref = ref,
        data = data,
        mediaType = resolvedMediaType,
        totalBytes = totalBytes,
    )
}

/** 分块 base64 解码：先整串，失败按块独立解码拼接（§5-8 各块自带 padding）。 */
internal fun RemoteConversationStore.decodeChunks(chunks: List<String>): ByteArray? {
    val joined = chunks.joinToString("")
    val decoder = java.util.Base64.getMimeDecoder()
    runCatching { decoder.decode(joined) }.getOrNull()
        ?.takeIf { it.isNotEmpty() }
        ?.let { return it }
    val out = java.io.ByteArrayOutputStream()
    for (chunk in chunks) {
        val part = runCatching { java.util.Base64.getMimeDecoder().decode(chunk) }.getOrNull()
            ?: return null
        out.write(part)
    }
    return out.toByteArray().takeIf { it.isNotEmpty() }
}

internal suspend fun RemoteConversationStore.attachmentBeginV4Impl(
    sessionId: String,
    uploadId: String,
    fileName: String,
    mime: String,
    totalBytes: Int,
    totalChunks: Int,
    checksum: String,
): Result<AttachmentBeginOutcome> {
    val fields = LinkedHashMap<String, JSONValue>()
    // 会话域 workspace 信封（实机实证 2026-10-06：缺 workspacePath 被 "Invalid params"
    // 拒——web 由 channel 层注入同款信封；上游 facade getClient(params) 按
    // params.workspacePath 选 CLI 进程，键被 scope 层消费，不入 CLI wire）
    applySessionTarget(fields, sessionId)
    fields["uploadId"] = JSONValue.Str(uploadId)
    fields["sessionId"] = JSONValue.Str(sessionId)
    fields["fileName"] = JSONValue.Str(fileName)
    fields["mime"] = JSONValue.Str(mime)
    fields["totalBytes"] = JSONValue.Int(totalBytes)
    fields["totalChunks"] = JSONValue.Int(totalChunks)
    fields["checksum"] = JSONValue.Str(checksum)
    // 参数层 strict 校验（构造与校验同源：transport.ts:832-952 附件四方法全 .strict()
    // ——正则/限额在本地构造期即爆，替代「发出后服务端 zod 拒」）
    val paramCheck = PValidator.validate(
        JSONValue.Obj(fields),
        schema = PSchema.Obj(CommandSchemas.attachmentBeginParamsShape()),
        path = "attachmentBeginV4",
    )
    if (!paramCheck.isValid) {
        return Result.failure(AttachmentRPCError("参数校验失败：" + paramCheck.errors.joinToString("; ")))
    }
    try {
        val ack = transport.call(
            "zcode-agent", "attachmentBeginV4", RPCValue.json(JSONValue.Obj(fields)),
        )
        attachmentDiag("begin", ack.jsonValue.toString())
        return parseBeginReply(ack.jsonValue)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        attachmentDiag("begin-err", attachmentWireError(e))
        delay(RemoteConversationStore.PAGE_RETRY_BACKOFF_MS)
        return try {
            val ack = transport.call(
                "zcode-agent", "attachmentBeginV4", RPCValue.json(JSONValue.Obj(fields)),
            )
            parseBeginReply(ack.jsonValue)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(AttachmentRPCError(attachmentWireError(e)))
        }
    }
}

/**
 * Begin 回执解析（iOS :5108-5137 直译）：state 判别联合——committed 短路给 ref；
 * staging 给续传起点；形状不识别如实报错（本方法形状【移植·bundle 逆向】+【实证·上游仓
 * transport.ts:855-883 v4AttachmentBeginResultSchema】）。
 */
internal fun RemoteConversationStore.parseBeginReply(json: JSONValue?): Result<AttachmentBeginOutcome> {
    val dict = json?.objectValue
        ?: return Result.failure(AttachmentRPCError("回执形状未识别：${json.toString().take(160)}"))
    return when (dict["state"]?.stringValue) {
        "committed" -> {
            val ref = dict["ref"]?.stringValue
            if (ref.isNullOrEmpty()) {
                Result.failure(AttachmentRPCError("committed 回执缺 ref：${dict.toString().take(160)}"))
            } else {
                Result.success(AttachmentBeginOutcome.Committed(ref = ref))
            }
        }
        "staging" -> {
            val next = dict["nextChunkIndex"]?.intValue
            if (next == null) {
                Result.failure(AttachmentRPCError("staging 回执缺 nextChunkIndex：${dict.toString().take(160)}"))
            } else {
                Result.success(AttachmentBeginOutcome.Staging(nextChunkIndex = next))
            }
        }
        else -> Result.failure(AttachmentRPCError("回执 state 未识别：${dict.toString().take(160)}"))
    }
}

/** 分块下发（iOS :5139-5182 直译）。成功值 = 回执 nextChunkIndex（调用方校验 == chunkIndex+1）。 */
internal suspend fun RemoteConversationStore.attachmentChunkV4Impl(
    sessionId: String,
    uploadId: String,
    chunkIndex: Int,
    dataBase64: String,
): Result<Int> {
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, sessionId)
    fields["uploadId"] = JSONValue.Str(uploadId)
    fields["sessionId"] = JSONValue.Str(sessionId)
    fields["chunkIndex"] = JSONValue.Int(chunkIndex)
    fields["dataBase64"] = JSONValue.Str(dataBase64)
    // 参数层 strict 校验（含 chunk base64 自带 padding + ≤512KiB 解码上限——
    // A11 不变量本地前移，CommandSchemas.attachmentChunkParamsShape StrictBase64）
    val paramCheck = PValidator.validate(
        JSONValue.Obj(fields),
        schema = PSchema.Obj(CommandSchemas.attachmentChunkParamsShape()),
        path = "attachmentChunkV4",
    )
    if (!paramCheck.isValid) {
        return Result.failure(AttachmentRPCError("参数校验失败：" + paramCheck.errors.joinToString("; ")))
    }
    try {
        val ack = transport.call(
            "zcode-agent", "attachmentChunkV4", RPCValue.json(JSONValue.Obj(fields)),
        )
        return parseNextChunkIndex(ack.jsonValue)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        delay(RemoteConversationStore.PAGE_RETRY_BACKOFF_MS)
        return try {
            val ack = transport.call(
                "zcode-agent", "attachmentChunkV4", RPCValue.json(JSONValue.Obj(fields)),
            )
            parseNextChunkIndex(ack.jsonValue)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(AttachmentRPCError(attachmentWireError(e)))
        }
    }
}

/** Chunk 回执解析（iOS :5169-5176 直译）：`{uploadId, nextChunkIndex}`（strict）——仅取进度游标。 */
internal fun RemoteConversationStore.parseNextChunkIndex(json: JSONValue?): Result<Int> {
    val next = json?.objectValue?.get("nextChunkIndex")?.intValue
        ?: return Result.failure(AttachmentRPCError("回执缺 nextChunkIndex：${json.toString().take(160)}"))
    return Result.success(next)
}

/** 事务收口（iOS :5184-5236 直译）。成功值 = 回执 ref（strict `{ref}`——sendText attachments 携带值）。 */
internal suspend fun RemoteConversationStore.attachmentCommitV4Impl(sessionId: String, uploadId: String): Result<String> {
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, sessionId)
    fields["uploadId"] = JSONValue.Str(uploadId)
    fields["sessionId"] = JSONValue.Str(sessionId)
    val paramCheck = PValidator.validate(
        JSONValue.Obj(fields),
        schema = PSchema.Obj(CommandSchemas.attachmentFinishParamsShape()),
        path = "attachmentCommitV4",
    )
    if (!paramCheck.isValid) {
        return Result.failure(AttachmentRPCError("参数校验失败：" + paramCheck.errors.joinToString("; ")))
    }
    fun refOf(json: JSONValue?): Result<String> {
        val ref = json?.objectValue?.get("ref")?.stringValue
        if (ref.isNullOrEmpty()) {
            return Result.failure(AttachmentRPCError("回执缺 ref：${json.toString().take(160)}"))
        }
        return Result.success(ref)
    }
    try {
        val ack = transport.call(
            "zcode-agent", "attachmentCommitV4", RPCValue.json(JSONValue.Obj(fields)),
        )
        attachmentDiag("commit", ack.jsonValue.toString())
        return refOf(ack.jsonValue)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        delay(RemoteConversationStore.PAGE_RETRY_BACKOFF_MS)
        return try {
            val ack = transport.call(
                "zcode-agent", "attachmentCommitV4", RPCValue.json(JSONValue.Obj(fields)),
            )
            refOf(ack.jsonValue)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(AttachmentRPCError(attachmentWireError(e)))
        }
    }
}

/**
 * 失败路径中止（iOS :5238-5262 直译；web PCe catch 分支同款：Begin 成功后的事务失败
 * 尽力收口）。Abort 失败不掩盖原始错误——调用方将「中止未送达」并入失败提示，孤儿
 * 事务由桌面端超时回收（attachmentUploadTtlMs=5min，core.ts:98）。**不重试**（iOS
 * 同口径：abort 是尽力收口非关键写，重试会给繁忙桌面再压一次 30s 超时）。
 */
internal suspend fun RemoteConversationStore.attachmentAbortV4Impl(sessionId: String, uploadId: String): Result<Unit> {
    val fields = LinkedHashMap<String, JSONValue>()
    applySessionTarget(fields, sessionId)
    fields["uploadId"] = JSONValue.Str(uploadId)
    fields["sessionId"] = JSONValue.Str(sessionId)
    val paramCheck = PValidator.validate(
        JSONValue.Obj(fields),
        schema = PSchema.Obj(CommandSchemas.attachmentFinishParamsShape()),
        path = "attachmentAbortV4",
    )
    if (!paramCheck.isValid) {
        return Result.failure(AttachmentRPCError("参数校验失败：" + paramCheck.errors.joinToString("; ")))
    }
    return try {
        transport.call("zcode-agent", "attachmentAbortV4", RPCValue.json(JSONValue.Obj(fields)))
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(AttachmentRPCError(attachmentWireError(e)))
    }
}

/**
 * 旧快照判定（纯函数，可单测）：payload 层只信**确凿的旧证据**，宁放勿误杀。
 *
 * 背景（2026-11-24 用户报障「移动端落后桌面端，消息被覆盖，新的消息不见只有旧的」）：
 * 快照帧此前完全没有时序校验——迟到的 resync/重放快照会把 rows 按旧内容合并甚至整表
 * 替换、并把水位写回旧值；水位一回退，后续新增量又被 `toSeq <= 水位` 当重复帧丢掉，
 * 表现为「一直落后、只看到旧的」。
 *
 * 三条判据（任一成立即丢）：
 * 1. **纪元换代优先认新**：快照 logEpoch 与水位的不同 → 不丢（CLI 重启/fork 会重新
 *    编号 rowId，seq 从头编排，按 seq 比必误杀）。
 * 2. `toSeq > 0` 且不大于已知水位 → 旧帧（`toSeq == 0` 是部分桌面的快照哨兵，不据此判）。
 * 3. 快照 revision 严格小于已知会话 revision → 旧状态。
 */
fun shouldDropStaleSnapshot(
    frameToSeq: Int,
    frameRevision: Long?,
    watermarkSeq: Int?,
    watermarkEpoch: String?,
    snapshotEpoch: String?,
    knownRevision: Long?,
): Boolean {
    val epochChanged = snapshotEpoch != null && watermarkEpoch != null &&
        snapshotEpoch != watermarkEpoch
    if (epochChanged) return false
    // 判据**互斥**：seq 有值就只由 seq 决定。revision 曾作为独立判据叠加，但「快照顶层
    // revision」与「state.updated patch.revision」未必同源同域——一个 toSeq 更新的合法
    // 快照会被 revision 单独判死，连带丢掉它携带的 pendingInteractions（审批卡）。
    // revision 只在哨兵帧（toSeq == 0，seq 无法判定）时作兜底证据。
    if (frameToSeq > 0 && watermarkSeq != null) return frameToSeq <= watermarkSeq
    if (frameRevision != null && knownRevision != null && frameRevision < knownRevision) return true
    return false
}
