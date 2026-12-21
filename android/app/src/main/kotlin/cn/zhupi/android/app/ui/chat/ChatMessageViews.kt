package cn.zhupi.android.app.ui.chat

// 消息行渲染（iOS MessageViews.swift 直译；行模型权威 = 协议文档 §10.1）：
// - 用户气泡（6000 字截断+展开收起）+ userselect 引用卡（解析钉死渲染层，复制/编辑重发用原文）；
// - 助手正文（6000 字截断；流式不截断+光标）+ 思考折叠块 + 工具卡（ExitPlanMode 计划卡整卡替换）；
// - 交互卡四分支（permission / plan_approval / userInput 提问 / workspaceHookReview）——
//   宿主统一放进「常驻 composer 上方 · 限高 240dp + 内部滚动」容器（ChatScreen），三卡统一口径。
// 应答形状（A-3）：answer 恒为对象按交互族分形——权限 {optionId} / 计划 {action} / 提问
// {freeText}|{optionId}；决议失败如实上屏不撤卡。

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.TrackChanges
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.theme.ZhupiColors
import cn.zhupi.android.app.ui.theme.ZhupiFont
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiAccentDim
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiTabbarBg
import cn.zhupi.android.app.ui.common.horizontalEdgeFade
import cn.zhupi.android.app.ui.theme.ctaPress
import cn.zhupi.android.app.ui.theme.ZhupiBgCode
import cn.zhupi.android.app.ui.theme.ZhupiBgElevated
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBlue
import cn.zhupi.android.app.ui.theme.ZhupiBlueDim
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiBorderStrong
import cn.zhupi.android.app.ui.theme.ZhupiGreen
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiOnSeal
import cn.zhupi.android.app.ui.theme.ZhupiSeal
import cn.zhupi.android.app.ui.theme.ZhupiOrange
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.protocol.ChatMessage
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.protocol.MessageRole
import cn.zhupi.android.protocol.MessageStatus
import cn.zhupi.android.protocol.RemoteInteractionOption
import cn.zhupi.android.protocol.RemoteInteractionQuestion
import cn.zhupi.android.protocol.RemotePendingInteraction
import cn.zhupi.android.protocol.ThinkingState
import cn.zhupi.android.protocol.TodoState
import cn.zhupi.android.protocol.ToolCall
import cn.zhupi.android.protocol.ToolCallImage
import cn.zhupi.android.protocol.ToolCallStatus
import cn.zhupi.android.protocol.ToolKind
import cn.zhupi.android.protocol.WorkflowCompletionArtifact
import cn.zhupi.android.protocol.WorkflowCompletionCard
import cn.zhupi.android.protocol.WorkflowRunSummary
import cn.zhupi.android.store.ConversationStore
import cn.zhupi.android.store.FileStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 权限族 optionId 词表（web 实证四族 allowOnce/allowAlways/rejectOnce/rejectAlways，降级口径）。 */
private val FOUR_FAMILY_IDS = setOf(
    "allowOnce", "allowAlways", "allowSession", "allow_once", "allow_always", "allow_project",
    "rejectOnce", "rejectAlways", "deny",
)

// MARK: - 消息行路由（iOS MessageView :44-133 同构）

/**
 * 附件渲染上下文（消息行附件条数据源；null = 不挂附件条——演示态/未接线调用方）。
 * G-014：refs 经 attachmentReadV4 分块读（store 面），缩略图/全屏由 AttachmentViews 承载。
 */
data class AttachmentStripContext(
    val store: ConversationStore,
    val sessionId: String,
    val fullscreen: AttachmentFullscreenState,
)

@Composable
fun MessageRow(
    message: ChatMessage,
    modifier: Modifier = Modifier,
    /** G-015 失败工具卡重试：携行合成消息（rowId 游标来源 = message.id "row-<n>"）+ 工具卡。 */
    onRetryToolCall: (ChatMessage, ToolCall) -> Unit = { _, _ -> },
    /** P1-3 编辑重发下发（editUserQuery；返回失败面，null = 成功）。null 回调 = 长按菜单无该项。 */
    onEditResend: (suspend (ChatMessage, String) -> ChatViewModel.InteractionFailure?)? = null,
    /** 附件条上下文（null = 不渲染附件位；refs 空的行不渲染占位死块）。 */
    attachmentContext: AttachmentStripContext? = null,
    /**
     * 工作流完成卡四格 join（活投影按 runId 对位；null = tokens/子代理/阶段三格「—」
     * ——冷恢复 run 被淘汰的桌面同口径）。iOS ChatView :351-355 同位注入。
     */
    workflowCompletionRun: WorkflowRunSummary? = null,
    /** 完成卡 ⤢ 展开工作流面板（宿主门控接线；null = 不渲染入口）。 */
    onOpenWorkflowRun: (() -> Unit)? = null,
    /** 完成卡产物点按 → 产物详情 sheet（宿主接 store.workflowArtifactContent）。 */
    onOpenWorkflowArtifact: ((WorkflowCompletionCard, WorkflowCompletionArtifact) -> Unit)? = null,
    /** P-020 行级反馈（赞/踩/取消）：null = 不渲染入口（游标缺失或宿主未接）。 */
    onFeedback: ((ChatMessage, Boolean?) -> Unit)? = null,
    /**
     * 是否回合内最后一条 assistantText（web `item.latest` 同义；轮中段不渲染赞/踩/Fork）。
     * 2026-11-28 用户「多出几个点赞的行」——此前逐条都渲染。
     */
    isLatestAssistantInTurn: Boolean = true,
    /** 消息动作「Fork」（web 同入口）：null = 不渲染；宿主负责成功提示/导航。 */
    onFork: (() -> Unit)? = null,
    /** 文件 Store（Read 类工具卡按路径拉图；null = 无通道，图片区不渲染） */
    fileStore: FileStore? = null,
    /**
     * 轮维度文件变更明细拉取（conversationFileChangesV4；变更条点开时调）。
     * null = 无通道（演示态/游标缺失），变更条不出展开入口。
     */
    onLoadTurnFileChanges: (suspend () -> List<cn.zhupi.android.protocol.TurnFileChangeItem>)? = null,
    /** 动作行 defer（web deferAssistantActions 同款；轮宿主回合末尾统一渲染）。 */
    deferActions: Boolean = false,
    /** G3 会话内搜索关键词高亮。 */
    highlightQuery: String = "",
    /** forkNotice 时间轴分隔点按跳父会话（null = 不可点）。 */
    onOpenParentSession: ((String) -> Unit)? = null,
    /** 划词动作：引用到输入框 / 在新会话询问（长按正文触发；null = 不渲染入口）。 */
    onQuoteToComposer: ((ChatMessage) -> Unit)? = null,
    onAskInNewSession: ((ChatMessage) -> Unit)? = null,
    /** U4 / G7：消息流内待办工具卡开关（web messageStreamShowTodos 默认关）。 */
    showTodosInStream: Boolean = false,
) {
    // v4 timelineMarker 行：时间轴分隔（不做气泡/头像；web ConversationTimelineMarkerDivider 同构）。
    // 不可见类型（web default: return null 同口径）整行不渲染。
    message.timelineMarker?.let { marker ->
        if (marker.isVisible) {
            TimelineMarkerRow(
                marker = marker,
                onOpenParentSession = onOpenParentSession,
                modifier = modifier,
            )
        }
        return
    }
    // hookInvocation 行不进消息流（web 行渲染同样 return null，
    // ConversationShareReadonlyTimeline.tsx:826-828）；由宿主按轮汇总成「Hook 详情」入口。
    if (message.hookInvocation != null) return
    when (message.role) {
        MessageRole.user -> UserMessageRow(message, modifier, onEditResend, attachmentContext, highlightQuery)
        MessageRole.agent -> AgentMessageRow(
            message = message,
            modifier = modifier,
            onRetryToolCall = onRetryToolCall,
            attachmentContext = attachmentContext,
            workflowCompletionRun = workflowCompletionRun,
            onOpenWorkflowRun = onOpenWorkflowRun,
            onOpenWorkflowArtifact = onOpenWorkflowArtifact,
            onFeedback = onFeedback,
            onFork = onFork,
            fileStore = fileStore,
            isLatestAssistantInTurn = isLatestAssistantInTurn,
            onLoadTurnFileChanges = onLoadTurnFileChanges,
            deferActions = deferActions,
            highlightQuery = highlightQuery,
            onQuoteToComposer = onQuoteToComposer,
            onAskInNewSession = onAskInNewSession,
            showTodosInStream = showTodosInStream,
        )
    }
}

// MARK: - 时间轴分隔标记（v4 timelineMarker）

/**
 * 时间轴分隔行（web `ConversationTimelineMarkerDivider`
 * ConversationShareReadonlyTimeline.tsx:255-390 的移动端同构）：
 * 左右细横线 + 中间图标与文案，运行中显示小转圈。
 *
 * 文案映射（zh 逐字取自 web locale）：
 * - compact：started / completed / completedAuto / skipped / failed / interrupted
 * - modelChange：`模型已切换 A → B`；source-less（首次使用）→ `正在使用 B`
 * - goalVerify：`第 N 次迭代 · 目标校验中/已完成/未完成`
 * - forkNotice：`从对话中派生`（web 可点跳父会话——移动端无该导航面，只展示）
 */
@Composable
private fun TimelineMarkerRow(
    marker: cn.zhupi.android.protocol.TimelineMarkerInfo,
    onOpenParentSession: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val clickableParentId = if (marker.type == "forkNotice") {
        marker.parentSessionId?.takeIf { it.isNotBlank() }
    } else null
    val canJumpParent = clickableParentId != null && onOpenParentSession != null
    val (markerIcon, label, running) = when (marker.type) {
        "compact" -> {
            val running = marker.status == "running"
            val auto = marker.origin == "auto"
            val text = when (marker.status) {
                "running" -> stringResource(R.string.marker_compact_started)
                "noop" -> stringResource(R.string.marker_compact_skipped)
                "cancelled" -> stringResource(R.string.marker_compact_interrupted)
                "failed" -> stringResource(R.string.marker_compact_failed)
                else -> stringResource(
                    if (auto) R.string.marker_compact_completed_auto
                    else R.string.marker_compact_completed,
                )
            }
            Triple(Icons.Outlined.Compress, text, running)
        }

        "modelChange" -> {
            val to = marker.toModel ?: marker.toProvider ?: ""
            // source-less = 首次使用的模型事实，不是切换（web :318-327 注释逐字）
            val text = if (marker.fromProvider == null || marker.fromModel == null) {
                stringResource(R.string.marker_model_using, to)
            } else {
                stringResource(
                    R.string.marker_model_switched,
                    marker.fromModel ?: "",
                    to,
                )
            }
            Triple(Icons.Outlined.SwapHoriz, text, false)
        }

        "goalVerify" -> {
            val statusText = when (marker.status) {
                "running" -> stringResource(R.string.marker_goal_checking)
                "pass" -> stringResource(R.string.marker_goal_complete)
                else -> stringResource(R.string.marker_goal_incomplete)
            }
            val iteration = marker.iteration
            val text = if (iteration != null) {
                stringResource(R.string.marker_goal_iteration, iteration) + " · " + statusText
            } else {
                statusText
            }
            Triple(Icons.Outlined.TrackChanges, text, marker.status == "running")
        }

        "forkNotice" -> Triple(Icons.Outlined.CallSplit, stringResource(R.string.marker_fork_derived), false)

        // 未知 marker.type 静默跳过，不误显「从对话中派生」
        else -> return
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (canJumpParent && clickableParentId != null) {
                    Modifier.clickable { onOpenParentSession?.invoke(clickableParentId) }
                } else Modifier,
            )
            .padding(vertical = ZhupiSpacing.xs)
            .testTag("05-timeline-marker-${marker.type}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(ZhupiBorder),
        )
        Icon(
            imageVector = markerIcon,
            contentDescription = null,
            tint = if (canJumpParent) cn.zhupi.android.app.ui.theme.ZhupiAccent else ZhupiText3,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = if (canJumpParent) "$label ↗" else label,
            style = TextStyle(fontSize = 11.sp),
            color = if (canJumpParent) cn.zhupi.android.app.ui.theme.ZhupiAccent else ZhupiText3,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(3f, fill = false),
        )
        if (running) {
            CircularProgressIndicator(
                modifier = Modifier.size(9.dp),
                strokeWidth = 1.2.dp,
                color = ZhupiText3,
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(ZhupiBorder),
        )
    }
}

// MARK: - 用户行：附件位（气泡上方右对齐）+ userselect 剥离 + 气泡

private val userBubbleShape = RoundedCornerShape(
    topStart = 16.dp,
    topEnd = 4.dp,
    bottomEnd = 16.dp,
    bottomStart = 16.dp,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UserMessageRow(
    message: ChatMessage,
    modifier: Modifier = Modifier,
    onEditResend: (suspend (ChatMessage, String) -> ChatViewModel.InteractionFailure?)?,
    attachmentContext: AttachmentStripContext?,
    highlightQuery: String = "",
) {
    var copied by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var showEditResend by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val copiedLabel = stringResource(R.string.chat_msg_copied)
    // 编辑重发门槛（retryTurn「游标缺失不渲染入口」同纪律）：回调接线（连接态）
    // + 行合成消息（rowId 可解析）+ 行元数据游标在场（iOS canEditResend 同口径）
    val canEditResend = onEditResend != null &&
        message.rowKind == "userInput" &&
        message.entityId != null &&
        message.id.startsWith("row-")
    // userselect 尾部块渲染层剥离 + 引用卡（官方 web 同口径：正文渲染前剥块、气泡外呈现
    // 引用胶囊）。解析必须在渲染层——store 乐观回显去重按原始文本匹配，改写 text 破坏去重
    // （协议文档 §10.1 v1.34 逐字）；「复制」恒复制 message.text 原文（含尾块）。
    val selection = remember(message.text) { UserSelectionSupport.parse(message.text) }
    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        // 附件位：气泡上方、右对齐（iOS 桌面口径 MessageViews.swift:51-55 同构；
        // 无 refs 不渲染占位死块）
        if (attachmentContext != null && message.attachments.isNotEmpty()) {
            AttachmentStripView(
                store = attachmentContext.store,
                sessionId = attachmentContext.sessionId,
                refs = message.attachments,
                fullscreen = attachmentContext.fullscreen,
                rowAlignment = Alignment.End,
            )
        }
        val displayText = selection?.visibleText ?: message.text
        if (displayText.isNotEmpty()) {
            Box {
                Box(
                    modifier = Modifier
                        .widthIn(max = 320.dp)
                        .clip(ZhupiRadius.large)
                        // V-07：用户气泡浅色档熟宣暖米底（ZhupiBgInput）、暗色档提亮墨阶（ZhupiBgElevated），与宣纸底清晰分层
                        .background(if (ZhupiColors.current.isDark) ZhupiBgElevated else ZhupiBgInput)
                        .border(1.dp, ZhupiBorder, ZhupiRadius.large)
                        .combinedClickable(
                            onClick = {},
                            onLongClick = { menuOpen = true },
                        )
                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md),
                ) {
                    CollapsiblePlainText(text = displayText, highlightQuery = highlightQuery)
                    if (copied) {
                        Text(
                            text = copiedLabel,
                            style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium),
                            color = ZhupiAccent,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(start = ZhupiSpacing.xs),
                        )
                    }
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (canEditResend) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_edit_resend_title)) },
                            onClick = {
                                menuOpen = false
                                showEditResend = true
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_msg_copy)) },
                        onClick = {
                            menuOpen = false
                            clipboard.setText(AnnotatedString(message.text)) // 原文（§10.1 v1.34）
                            copied = true
                        },
                    )
                }
            }
        }
        if (selection != null) {
            Spacer(Modifier.height(ZhupiSpacing.xs))
            UserSelectionCard(selections = selection.selections)
        }
        LaunchedEffect(copied) {
            if (copied) {
                delay(2_000)
                copied = false
            }
        }
    }
    // 编辑重发 sheet（呈现期捕获 message.text 原文——§5-15；预填全文不截断）
    if (showEditResend && onEditResend != null) {
        EditResendSheet(
            originalText = message.text,
            onResend = { newText -> onEditResend(message, newText) },
            onClose = { showEditResend = false },
        )
    }
}

/**
 * 用户气泡正文（web `ConversationUserInputBody.tsx:7-25,104-145` 同构）：
 * **纯文本**（不渲染 markdown，保留空白与换行）+ 超高折叠（≈120dp / 5 行）+ 底部渐隐 +
 * 圆形展开箭头；展开后全量。
 */
@Composable
private fun CollapsiblePlainText(text: String, highlightQuery: String = "") {
    var expanded by remember(text) { mutableStateOf(false) }
    var overflowing by remember(text) { mutableStateOf(false) }
    val annotated = remember(text, highlightQuery) {
        plainHighlightedAnnotated(text, highlightQuery)
    }
    Box {
        Text(
            text = annotated,
            style = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
            color = ZhupiText,
            maxLines = if (expanded) Int.MAX_VALUE else 5,
            overflow = TextOverflow.Clip,
            onTextLayout = { layout ->
                if (!expanded) overflowing = layout.didOverflowHeight
            },
        )
        if (!expanded && overflowing) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(26.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, ZhupiAccentDim),
                        ),
                    ),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .clickable { expanded = true }
                    .testTag("05-user-expand"),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(ZhupiAccent),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("⌄", fontSize = 12.sp, color = ZhupiOnAccent)
                }
            }
        }
        if (expanded) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .clickable { expanded = false }
                    .testTag("05-user-collapse"),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(ZhupiBgInput),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("⌃", fontSize = 12.sp, color = ZhupiText2)
                }
            }
        }
    }
}

/**
 * 编辑重发 sheet（iOS EditResendSheet :226-364 直译）：预填原文全文 + rewind 橙色说明行 +
 * destructive 确认弹层双重确认（rewind 不可撤销）；失败 sheet 内错误行不 dismiss 可改后重试；
 * 成功关闭（关闭由 handler 单路径置否——§5-15）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditResendSheet(
    originalText: String,
    onResend: suspend (String) -> ChatViewModel.InteractionFailure?,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(originalText) }
    var sending by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<ChatViewModel.InteractionFailure?>(null) }
    ModalBottomSheet(
        onDismissRequest = { if (!sending) onClose() },
        containerColor = cn.zhupi.android.app.ui.theme.ZhupiBgElevated,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.lg)
                .padding(bottom = ZhupiSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.chat_edit_resend_title),
                    style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                    color = ZhupiText,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.action_close),
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    color = ZhupiText2,
                    modifier = Modifier
                        .combinedClickableSafe(enabled = !sending) { onClose() }
                        .padding(ZhupiSpacing.sm),
                )
            }
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                textStyle = TextStyle(fontSize = 15.sp, color = ZhupiText, lineHeight = 20.sp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 88.dp, max = 200.dp)
                    .verticalScroll(rememberScrollState())
                    .clip(ZhupiRadius.medium)
                    .background(ZhupiBgInput)
                    .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                    .padding(ZhupiSpacing.md),
            )
            // rewind 语义说明行（不可撤销 → 与确认弹层构成双重确认）
            Text(
                text = stringResource(R.string.chat_edit_resend_warning),
                style = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
                color = ZhupiOrange,
            )
            failure?.let { DecisionFailureRow(it) }
            // U-12：弹窗内已有醒目黄字回退提示，点按钮直接单步发送，废除弹窗套弹窗二次确认
            DecisionButton(
                label = if (sending) {
                    stringResource(R.string.chat_edit_resend_sending)
                } else {
                    stringResource(R.string.chat_edit_resend_title)
                },
                container = ZhupiAccent,
                content = ZhupiOnAccent,
                enabled = !sending && text.trim().isNotEmpty(),
                onClick = {
                    if (sending) return@DecisionButton
                    sending = true
                    scope.launch {
                        failure = onResend(text.trim())
                        sending = false
                        if (failure == null) onClose()
                    }
                },
            )
        }
    }
}

// MARK: - 助手行：正文 + 思考折叠块 + 工具卡（计划卡优先）+ todo

/**
 * 消息动作行（P-020）：复制正文 + 发送时间。
 *
 * web 权威源：会话页消息动作行（复制 / 赞 / 踩 / 展开 / 锚点 / 时间）。
 *
 * **整行轮尾裁决（2026-11-29 用户「复制赞踩这个没修干净，Web 没显示」）**：
 * 【实证·上游仓 ConversationRowView.tsx:1676-1697】`row.state === "complete" &&
 * !hideActions && !deferActions` —— `hideActions` 由 TurnGroup 传
 * `hideAssistantActions={!item.latest}`，**复制也在动作行里**（copyText 同注释
 * 「复制内容 = 整轮全部 text 段合并」）。即 web 的中间段**整行不渲染**——既没有
 * 赞踩，也没有复制、时间。此前 Android 只把赞/踩/Fork 挂了 isLatestInTurn 门，
 * 「复制 + 时间」漏在外面 → 中间段多出一行「复制 13:00」（真机截图实证）。
 */
@Composable
internal fun MessageActionRow(
    message: ChatMessage,
    onFeedback: ((ChatMessage, Boolean?) -> Unit)? = null,
    onFork: (() -> Unit)? = null,
    /** 是否回合内最后一条 assistantText（轮中段**整行不渲染**——复制/时间同 web） */
    isLatestInTurn: Boolean = true,
) {
    // 轮中段整行隐藏（web hideActions 同口径——见上 KDoc）
    if (!isLatestInTurn) return
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var copied by remember(message.id) { mutableStateOf(false) }
    // 本地乐观态（服务端行回声到达后以 message.feedback 为准）
    var feedback by remember(message.id, message.feedback) { mutableStateOf(message.feedback) }
    val canFeedback = onFeedback != null && message.rowKind == "assistantText" &&
        message.entityId != null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = ZhupiSpacing.lg)
            .testTag("05-msg-actions-" + message.id),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xxs),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                .clip(ZhupiRadius.small)
                .clickable {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(message.text))
                    copied = true
                }
                .testTag("05-msg-copy-" + message.id),
        ) {
            Icon(
                imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                contentDescription = stringResource(if (copied) R.string.chat_error_copied else R.string.chat_error_copy),
                tint = if (copied) ZhupiAccent else ZhupiText3,
                modifier = Modifier.size(14.dp),
            )
        }
        if (canFeedback) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(ZhupiRadius.small)
                    .clickable {
                        val next = if (feedback == true) null else true
                        feedback = next
                        onFeedback?.invoke(message, next)
                    }
                    .testTag("05-msg-like-" + message.id),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ThumbUp,
                    contentDescription = stringResource(R.string.feedback_thumb_up),
                    tint = if (feedback == true) ZhupiAccent else ZhupiText3,
                    modifier = Modifier.size(14.dp),
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(ZhupiRadius.small)
                    .clickable {
                        val next = if (feedback == false) null else false
                        feedback = next
                        onFeedback?.invoke(message, next)
                    }
                    .testTag("05-msg-dislike-" + message.id),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ThumbDown,
                    contentDescription = stringResource(R.string.feedback_thumb_down),
                    tint = if (feedback == false) ZhupiRed else ZhupiText3,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        // Fork 胶囊（web 同位置；assistantText + 游标 + 非流式才出现；U-07 热区补足 ≥44×44dp）
        if (onFork != null && canFeedback && message.status != MessageStatus.streaming) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onFork() }
                    .testTag("05-msg-fork-" + message.id),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xxs),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(ZhupiBgInput)
                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xxs),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AccountTree,
                        contentDescription = null,
                        tint = ZhupiText3,
                        modifier = Modifier.size(11.dp),
                    )
                    Text(
                        text = stringResource(R.string.chat_fork_action),
                        fontSize = 11.sp,
                        color = ZhupiText2,
                    )
                }
            }
        }
        Spacer(Modifier.width(ZhupiSpacing.xs))
        Text(
            text = remember(message.timestamp) { formatMessageTime(message.timestamp) },
            fontSize = 11.sp,
            color = ZhupiText3,
        )
    }
}

/** 时间口径：今天 HH:mm；否则 M月d日 HH:mm（会话页动作行同 web）。 */
private fun formatMessageTime(timestampMs: Long): String {
    if (timestampMs <= 0) return ""
    val now = java.util.Calendar.getInstance()
    val then = java.util.Calendar.getInstance().apply { timeInMillis = timestampMs }
    val sameDay = now.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR) &&
        now.get(java.util.Calendar.DAY_OF_YEAR) == then.get(java.util.Calendar.DAY_OF_YEAR)
    val hh = String.format(java.util.Locale.US, "%02d:%02d",
        then.get(java.util.Calendar.HOUR_OF_DAY), then.get(java.util.Calendar.MINUTE))
    // 日期段跟随系统语言：中文保留「M月d日」，其余语言走本地化短日期（en「Dec 19」）——
    // 写死中文拼接在英文 locale 直出「12月19日」（iOS 2026-12-20 走查第 3 轮英文轮同缺陷）
    val locale = java.util.Locale.getDefault()
    val dayPart = if (locale.language == "zh") {
        "${then.get(java.util.Calendar.MONTH) + 1}月${then.get(java.util.Calendar.DAY_OF_MONTH)}日"
    } else {
        java.text.SimpleDateFormat("MMM d", locale).format(java.util.Date(timestampMs))
    }
    return if (sameDay) hh else "$dayPart $hh"
}

@Composable
private fun AgentMessageRow(
    message: ChatMessage,
    modifier: Modifier = Modifier,
    onRetryToolCall: (ChatMessage, ToolCall) -> Unit,
    attachmentContext: AttachmentStripContext?,
    workflowCompletionRun: WorkflowRunSummary? = null,
    onOpenWorkflowRun: (() -> Unit)? = null,
    onOpenWorkflowArtifact: ((WorkflowCompletionCard, WorkflowCompletionArtifact) -> Unit)? = null,
    onFeedback: ((ChatMessage, Boolean?) -> Unit)? = null,
    onFork: (() -> Unit)? = null,
    /** 文件 Store（Read 类工具卡按路径拉图用；null = 无通道，图片区不渲染） */
    fileStore: FileStore? = null,
    /**
     * 是否回合内最后一条 assistantText（web `item.latest` 同义，
     * ConversationTurnGroup.tsx:781 `hideAssistantActions={!item.latest}`）：
     * **一轮对用户是一个回复**，赞/踩/Fork 只挂轮尾段。2026-11-28 用户
     * 「多出几个点赞的行」——此前逐条都渲染。
     */
    isLatestAssistantInTurn: Boolean = true,
    /**
     * 轮维度文件变更明细拉取（`conversationFileChangesV4`；变更条点开时调）。
     * null = 无通道（演示态/游标缺失），变更条不出展开入口。
     */
    onLoadTurnFileChanges: (suspend () -> List<cn.zhupi.android.protocol.TurnFileChangeItem>)? = null,
    /**
     * 动作行 defer（web `deferAssistantActions` 同款，ConversationTurnGroup.tsx:782 +
     * 注释「轮尾工具栏如果跟着 assistant text 内联渲染，会插到 summary 前面，读起来
     * 像 summary 不是本轮收尾」）：轮宿主（TurnSection）把动作行渲染在**回合最末尾**
     * （文件变更条之后），行内不渲染。2026-11-29 用户「复制赞踩这行又出来了」——
     * 运行中轮的正文下夹着赞踩，与 web 轮尾位置不符。
     */
    deferActions: Boolean = false,
    highlightQuery: String = "",
    onQuoteToComposer: ((ChatMessage) -> Unit)? = null,
    onAskInNewSession: ((ChatMessage) -> Unit)? = null,
    showTodosInStream: Boolean = false,
) {
    val clipboard = LocalClipboardManager.current
    var agentMenuOpen by remember { mutableStateOf(false) }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        val structuredRow = message.subagent != null || message.artifact != null
        if (message.text.isNotEmpty() && !structuredRow) {
            Box {
                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.combinedClickable(
                        onClick = {},
                        onLongClick = { agentMenuOpen = true },
                    ),
                ) {
                    AgentAvatar()
                    Spacer(Modifier.size(ZhupiSpacing.sm))
                    Column(modifier = Modifier.weight(1f)) {
                        CollapsibleBodyText(
                            text = message.text,
                            streaming = message.status == MessageStatus.streaming,
                            highlightQuery = highlightQuery,
                        )
                    }
                }
                DropdownMenu(
                    expanded = agentMenuOpen,
                    onDismissRequest = { agentMenuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_msg_copy)) },
                        onClick = {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(message.text))
                            agentMenuOpen = false
                        },
                        modifier = Modifier.testTag("05-msg-act-copy"),
                    )
                    onQuoteToComposer?.let { onQuote ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_msg_quote_composer)) },
                            onClick = {
                                agentMenuOpen = false
                                onQuote(message)
                            },
                            modifier = Modifier.testTag("05-msg-act-quote"),
                        )
                    }
                    onAskInNewSession?.let { onAskNew ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_msg_ask_new_chat)) },
                            onClick = {
                                agentMenuOpen = false
                                onAskNew(message)
                            },
                            modifier = Modifier.testTag("05-msg-act-ask-new"),
                        )
                    }
                }
            }
        }
        // 子代理行（web SubagentRowView 同文案：`type · status — summary`，单行弱化）
        message.subagent?.let { subagent ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = ZhupiSpacing.xxl)
                    .testTag("05-subagent-row"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.SmartToy,
                    contentDescription = null,
                    tint = ZhupiText3,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.size(ZhupiSpacing.xs))
                Text(
                    text = buildString {
                        append(subagent.type.ifBlank { "subagent" })
                        subagent.status?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                        subagent.summary?.takeIf { it.isNotBlank() }?.let { append(" — ").append(it) }
                    },
                    style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
                    color = ZhupiText3,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // 产物行卡（web ArtifactRowView 同构：文件图标 + 名称 + `TYPE · N bytes`）
        message.artifact?.let { artifact ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ZhupiRadius.medium)
                    .background(ZhupiBgCard)
                    .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                    .testTag("05-artifact-row"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Inventory2,
                    contentDescription = null,
                    tint = ZhupiText3,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.size(ZhupiSpacing.sm))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = artifact.name,
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                        color = ZhupiText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = buildString {
                            append(artifact.kind.uppercase())
                            artifact.bytes?.let { append(" · ").append(byteText(it.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())) }
                        },
                        style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                        color = ZhupiText3,
                    )
                }
            }
        }
        // 消息动作行（web 行内只在**非 defer**时渲染——轮尾段由 TurnSection 在回合
        // 末尾统一渲染；中间段 isLatestInTurn=false 本就不渲染）
        if (!deferActions && message.text.isNotEmpty() && message.status != MessageStatus.streaming) {
            MessageActionRow(message = message, onFeedback = onFeedback, onFork = onFork, isLatestInTurn = isLatestAssistantInTurn)
        }
        // P-019 per-turn 变更条（web 位置：该轮助手消息下方；数据 = turnHeader.fileChanges）
        // 2026-11-29 用户「一个文件已更改不能点开」：web 点开走 conversationFileChangesV4
        // 拉每文件明细（SessionPane fetchFileChanges），Android 此前是纯静态条。
        message.turnChanges?.takeIf { it.files > 0 }?.let { changes ->
            MessageChangeSummaryBar(turnChanges = changes, onLoad = onLoadTurnFileChanges)
        }
        message.thinking?.let { ThinkingBlock(it.text, it.state, it.duration) }
        // G-014 附件缩略图行（无附件数据不渲染任何占位块；iOS MessageViews.swift:91 同构）
        if (attachmentContext != null && message.attachments.isNotEmpty()) {
            AttachmentStripView(
                store = attachmentContext.store,
                sessionId = attachmentContext.sessionId,
                refs = message.attachments,
                fullscreen = attachmentContext.fullscreen,
            )
        }
        message.toolCall?.let { call ->
            // ExitPlanMode 计划预览卡优先——载荷形状门命中即整卡替换（官方 renderer 同为整块替换）
            val plan = remember(call.target) { PlanToolCallSupport.parse(call.target) }
            val hasParsedTodos = !message.todos.isNullOrEmpty()
            if (plan != null) {
                PlanToolCallCard(plan = plan)
            } else if (call.kind == ToolKind.todo && (hasParsedTodos || !showTodosInStream)) {
                // U4 / G7：与 iOS MessageViews & web ToolPresentation.tsx:74-75 同口径：
                // 1) showTodosInStream 关闭时 todo 工具行整块不渲染；
                // 2) 开启且已解析出 message.todos 时仅渲染下方结构化待办卡，避免工具卡与待办卡双重渲染。
            } else {
                ToolCallCard(
                    call = call,
                    onRetry = { onRetryToolCall(message, call) },
                    fileStore = fileStore,
                    // 行附件 refs（toolCallRowMessage 提取的 tool-result artifact ref）+
                    // 附件链上下文：展开体缩略图走 attachmentReadV4 活链路（iOS diag
                    // 实证 bytes 可读）；mediaPreview 路径通道降为 refs 空时的第三序
                    attachmentRefs = message.attachments,
                    attachmentContext = attachmentContext,
                )
            }
        }
        if (showTodosInStream) {
        message.todos?.takeIf { it.isNotEmpty() }?.let { todos ->
            var todoExpanded by remember(message.id) { mutableStateOf(true) }
            val doneCount = todos.count { it.state == TodoState.done }
            val ratio = (doneCount.toFloat() / todos.size.coerceAtLeast(1)).coerceIn(0f, 1f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ZhupiRadius.medium)
                    .background(ZhupiBgCard)
                    .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                    .padding(ZhupiSpacing.md),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { todoExpanded = !todoExpanded },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Checklist,
                        contentDescription = null,
                        tint = ZhupiText2,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = stringResource(R.string.chat_todo_sheet_title),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ZhupiText,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "$doneCount/${todos.size}",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = ZhupiText3,
                    )
                    Icon(
                        imageVector = if (todoExpanded) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = ZhupiText3,
                        modifier = Modifier.size(15.dp),
                    )
                }
                LinearProgressIndicator(
                    progress = { ratio },
                    color = ZhupiAccent,
                    trackColor = ZhupiBorder,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(999.dp)),
                )
                if (todoExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
                        todos.forEach { todo ->
                            val isNow = todo.state == TodoState.now
                            val color = when (todo.state) {
                                TodoState.done -> ZhupiAccent
                                TodoState.now -> ZhupiBlue
                                TodoState.failed -> ZhupiRed
                                TodoState.todo -> ZhupiText3
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (isNow) {
                                            Modifier
                                                .clip(ZhupiRadius.small)
                                                .background(ZhupiBlueDim)
                                                .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                                        } else {
                                            Modifier.padding(vertical = ZhupiSpacing.xxs)
                                        },
                                    ),
                            ) {
                                Icon(
                                    imageVector = when (todo.state) {
                                        TodoState.done -> Icons.Outlined.Check
                                        TodoState.now -> Icons.Outlined.PlayArrow
                                        TodoState.failed -> Icons.Outlined.Close
                                        TodoState.todo -> Icons.Outlined.RadioButtonUnchecked
                                    },
                                    contentDescription = null,
                                    tint = color,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = todo.title,
                                    style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
                                    color = if (todo.state == TodoState.done) ZhupiText2 else ZhupiText,
                                )
                            }
                        }
                    }
                }
            }
        }
        }
        // 工作流完成卡（桌面 ConversationWorkflowCompletion 同款，2026-10-09 点单；
        // iOS MessageViews.swift:113-121 同位挂点——整卡替换在 todos 之后、流式光标之前）
        message.workflowCompletion?.let { card ->
            WorkflowCompletionCardView(
                card = card,
                run = workflowCompletionRun,
                onOpenRun = onOpenWorkflowRun,
                onOpenArtifact = onOpenWorkflowArtifact?.let { callback ->
                    { artifact -> callback(card, artifact) }
                },
            )
        }
        // 流式光标：**只有真的在流正文时才出**（2026-11-24 用户报「排版混乱」）——
        // 工具卡轮/工作流轮正文为空时，光标会孤立成一个黑方块浮在卡片下方，看着像脏点。
        // 且必须与正文左对齐（头像 22 + 间距 8 = 30dp），不能贴屏幕左缘。
        if (message.status == MessageStatus.streaming && message.text.isNotEmpty() && !structuredRow) {
            StreamingCursor(modifier = Modifier.padding(start = ZhupiSpacing.xxl - ZhupiSpacing.xs))
        }
    }
}

/** 助手头像（22dp 圆角方形，iOS squircle AgentAvatar 对位）。 */
@Composable
private fun AgentAvatar() {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(ZhupiBgInput),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.SmartToy,
            contentDescription = null,
            tint = ZhupiAccent,
            modifier = Modifier.size(14.dp),
        )
    }
}

/** 流式闪烁光标（V-08：2x15dp 朱磦竖向游标，清退终端荧光绿块）。 */
@Composable
private fun StreamingCursor(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "streamCursor")
    val cursorAlpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "cursorAlpha",
    )
    Box(
        modifier = modifier
            .size(width = 2.dp, height = 15.dp)
            .graphicsLayer { alpha = cursorAlpha }
            .clip(RoundedCornerShape(1.dp))
            .background(ZhupiSeal),
    )
}

// MARK: - 正文（6000 字截断 + 展开收起；流式不截断——iOS UserBubble:370 / MarkdownMessageBody:843）

@Composable
private fun CollapsibleBodyText(text: String, streaming: Boolean, highlightQuery: String = "") {
    var expanded by remember(text) { mutableStateOf(false) }
    val truncated = LongTextDisplay.shouldTruncate(text)
    Column {
        // P-001 markdown 渲染（标题/列表/代码块/表格 + 行内粗体与行内代码）；
        // 长文折叠仍取 LongTextDisplay 的可见文本，折叠/展开语义不变
        MarkdownText(
            text = LongTextDisplay.displayText(text, expanded, streaming),
            highlightQuery = highlightQuery,
        )
        if (truncated && !streaming) {
            androidx.compose.material3.TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.padding(top = ZhupiSpacing.xxs),
            ) {
                Text(
                    text = if (expanded) {
                        stringResource(R.string.chat_msg_collapse)
                    } else {
                        stringResource(R.string.chat_msg_expand, LongTextDisplay.totalCount(text))
                    },
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                    color = ZhupiAccent,
                )
            }
        }
    }
}

// MARK: - 思考折叠块（折叠态只留摘要头；中断态显式标出）

@Composable
private fun ThinkingBlock(
    text: String,
    state: ThinkingState,
    durationSeconds: Double? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickableSafe { expanded = !expanded }
                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
        ) {
            Icon(
                imageVector = Icons.Outlined.Psychology,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = when (state) {
                    ThinkingState.streaming -> stringResource(R.string.chat_thinking_header)
                    ThinkingState.done -> if (durationSeconds != null && durationSeconds >= 1.0) {
                        stringResource(R.string.chat_thinking_seconds, durationSeconds.toInt())
                    } else {
                        stringResource(
                            R.string.chat_thinking_chars,
                            LongTextDisplay.totalCount(text),
                        )
                    }
                    ThinkingState.interrupted -> stringResource(R.string.chat_thinking_interrupted)
                },
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                color = ZhupiText3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(15.dp),
            )
        }
        if (!expanded && state == ThinkingState.streaming) {
            val preview = remember(text) {
                text.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }.orEmpty()
            }
            if (preview.isNotEmpty()) {
                Text(
                    text = preview,
                    style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
                    color = ZhupiText3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = ZhupiSpacing.md, end = ZhupiSpacing.md, bottom = ZhupiSpacing.sm),
                )
            }
        }
        if (expanded) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(horizontal = ZhupiSpacing.md)
                    .padding(bottom = ZhupiSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(ZhupiBorderStrong, RoundedCornerShape(1.dp)),
                )
                Text(
                    text = text,
                    style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                    color = ZhupiText2,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(max = 200.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

/** combinedClickable 的非 OptIn 包装（折叠块/气泡之外的第三处使用点）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.combinedClickableSafe(onClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick)

// MARK: - 工具调用卡（头 44 最小热区，展开体 mono 弱底；iOS ToolCallCardView 直译）

@Composable
private fun ToolCallCard(
    call: ToolCall,
    onRetry: () -> Unit,
    fileStore: FileStore? = null,
    /** 行附件 refs（tool-result artifact ref；空 = 桌面未随行下发） */
    attachmentRefs: List<String> = emptyList(),
    /** 附件链上下文（null = 演示态，缩略图不渲染） */
    attachmentContext: AttachmentStripContext? = null,
) {
    // web ToolCallBlocks 移动端同构（2026-11-23）：工具族身份 + 动作词 + 主/副文案 +
    // 展开体（描述 / 文件路径 / 命令块 / 参数 / 输出 / 错误）。**不再裸显示 inputText JSON**；
    // 不渲染 per-tool 重试（web 无此入口；失败以错误块如实展示）。
    @Suppress("UNUSED_PARAMETER")
    val unusedRetry = onRetry
    var expanded by remember { mutableStateOf(false) }
    val model = remember(call) { ToolDisplay.build(call) }
    // Read 类工具卡的图片（2026-11-27）：行里只有占位文本 `[Attached image/...]`，
    // 图片本体要按 **路径** 走 file.readMediaPreview 拉（iOS ToolCallCardView 同构）。
    // 展开时才拉——折叠态零额外 RPC；失败静默（图片不是卡片主体）。
    val isImagePath = remember(model.filePath, call.target) {
        ToolDisplay.isImagePreviewPath(model.filePath ?: call.target)
    }
    var pathImages by remember(call.id) { mutableStateOf<List<ToolCallImage>>(emptyList()) }
    /** 路径通道失败态（§5-12：读面失败至少给占位行，禁纯静默——2026-11-30 二次报障） */
    var pathLoadFailed by remember(call.id) { mutableStateOf(false) }
    LaunchedEffect(expanded, isImagePath, fileStore) {
        if (!expanded || !isImagePath || pathImages.isNotEmpty()) return@LaunchedEffect
        val store = fileStore ?: return@LaunchedEffect
        val path = model.filePath ?: call.target
        val preview = try {
            store.mediaPreview(path)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            pathLoadFailed = true
            null
        }
        if (preview == null) {
            if (pathLoadFailed) return@LaunchedEffect
            // null 但未抛（通道回 null）：同样给占位（mediaType/字节缺失也算失败）
            pathLoadFailed = true
            return@LaunchedEffect
        }
        if (!preview.isImage) return@LaunchedEffect
        val fp = preview.dataBase64.take(24).hashCode().toString(16)
        pathImages = listOf(
            ToolCallImage(
                id = "path-${preview.mediaType}-$fp",
                mimeType = preview.mediaType,
                base64 = preview.dataBase64,
                artifactUri = preview.path,
            ),
        )
    }
    // 两条通道互补：行内 display.media（CUA/node-repl）+ 路径拉取（Read 类）
    val allImages = call.images + pathImages
    // V-07：折叠态工具卡去除四边封闭线框，改为左侧 2dp 墨竖线引出（消除连续多张工具卡 12 条横线的切割感）；展开态恢复卡片外框
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (expanded) {
                    Modifier
                        .clip(ZhupiRadius.medium)
                        .background(ZhupiBgCard)
                        .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                } else {
                    Modifier
                },
            )
            .testTag("05-tool-call"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .heightIn(min = 44.dp)
                .combinedClickableSafe { expanded = !expanded }
                .padding(
                    start = if (expanded) ZhupiSpacing.md else ZhupiSpacing.xs,
                    end = ZhupiSpacing.md,
                    top = ZhupiSpacing.xs,
                    bottom = ZhupiSpacing.xs,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!expanded) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .padding(vertical = ZhupiSpacing.xxs)
                        .background(ZhupiBorderStrong, RoundedCornerShape(1.dp)),
                )
                Spacer(Modifier.size(ZhupiSpacing.sm))
            }
            // 文件类走彩色文件徽标（web `renderFileChip` → `FileDisplayIcon`，
            // ToolCallBlocks/renderers.tsx:77-121 + lib/fileDisplayHelpers.ts:5-40
            // 的 ICON_COLOR_MAP 逐值同表）；命令/检索等非文件族仍用族图标。
            // 用户 2026-11-29「图标也没有和 web 的保持一致」。
            if (model.filePath != null) {
                FileTypeBadge(path = model.filePath)
            } else {
                androidx.compose.material3.Icon(
                    imageVector = toolFamilyIcon(model.family),
                    contentDescription = null,
                    tint = if (model.phase == ToolPhase.Failed) ZhupiOrange else ZhupiText3,
                    modifier = Modifier.size(14.dp),
                )
            }
            Spacer(Modifier.size(ZhupiSpacing.xs))
            Text(
                text = toolActionLabel(model),
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                color = when (model.phase) {
                    ToolPhase.Failed -> ZhupiOrange
                    else -> ZhupiText
                },
            )
            Spacer(Modifier.size(ZhupiSpacing.xs))
            Text(
                text = model.primary.ifBlank {
                    model.toolName.ifBlank { stringResource(R.string.chat_tool_fallback_name) }
                },
                style = TextStyle(
                    fontSize = 12.sp,
                    fontFamily = if (model.family == ToolFamily.Shell || model.filePath != null) {
                        FontFamily.Monospace
                    } else {
                        FontFamily.Default
                    },
                    // 文件类主文案是「要看的对象」，比命令更该立住——与 iOS
                    // `MessageViews.swift:1065-1067`（basename 用 mono semibold + T.text）同口径
                    fontWeight = if (model.filePath != null) FontWeight.SemiBold else null,
                ),
                // 主次层级（用户「web 有黑和灰，有主有次」）：文件/命令是主角用墨，
                // 其余弱化为次要灰；动作词（toolActionLabel）恒为墨——与 iOS 同层级
                color = if (model.filePath != null) ZhupiText else ZhupiText2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // 父目录弱化段（iOS :1069-1077 同构：文件名完整、目录头部截断、text3 灰）
            model.filePath?.let { path ->
                val leaf = path.trimEnd('/').substringAfterLast('/')
                val dir = path.trimEnd('/').removeSuffix(leaf).trimEnd('/')
                if (dir.isNotEmpty()) {
                    Spacer(Modifier.size(ZhupiSpacing.xs))
                    Text(
                        text = dir.substringAfterLast('/').let { "$it/" },
                        style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                        color = ZhupiText3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // 增删行数（web `renderDiffCount` ToolCallBlocks/renderers.tsx:14-60 同口径）：
            // 加/减各自独立渲染 + 分色（`text-diff-added` 绿 / removed 红）。
            // 此前拼成单串共用 ZhupiText3 灰，且一旦某侧为 0 也照拼 `+0`。
            if (model.addedLines != null && model.addedLines > 0) {
                Spacer(Modifier.size(ZhupiSpacing.xs))
                Text(
                    text = "+${model.addedLines}",
                    style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    color = ZhupiGreen,
                )
            }
            if (model.removedLines != null && model.removedLines > 0) {
                Spacer(Modifier.size(ZhupiSpacing.xs))
                Text(
                    text = "-${model.removedLines}",
                    style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    color = ZhupiRed,
                )
            }
            Spacer(Modifier.size(ZhupiSpacing.xs))
            when (model.phase) {
                ToolPhase.Pending, ToolPhase.Running -> CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = ZhupiText3,
                )
                ToolPhase.Done -> Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    tint = ZhupiAccent,
                    modifier = Modifier.size(14.dp),
                )
                ToolPhase.Failed -> Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = null,
                    tint = ZhupiRed,
                    modifier = Modifier.size(14.dp),
                )
                ToolPhase.Stopped -> Icon(
                    imageVector = Icons.Filled.Stop,
                    contentDescription = null,
                    tint = ZhupiText3,
                    modifier = Modifier.size(12.dp),
                )
            }
            Spacer(Modifier.size(ZhupiSpacing.xs))
            Icon(
                imageVector = if (expanded) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(15.dp),
            )
        }
        if (expanded) {
            HorizontalDivider(color = ZhupiBorder)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ZhupiBgCode)
                    .padding(ZhupiSpacing.md),
            ) {
                // 工具结果图片（2026-11-27 用户「应该要允许我点击查看图片」；2026-11-30
                // 用户「不能点击预览图片」二次报障）。
                //
                // 三通道（活→死排序）：
                // ① 行附件链（attachmentRefs → AttachmentThumbView，attachmentReadV4
                //    分块读 + 点开全屏）——iOS diag 实证 tool-result artifact ref 字节可读，
                //    **首选**；
                // ② 行内 display.media[]（ToolResultImageStrip，CUA/node-repl 等才有）；
                // ③ 路径 mediaPreview（file.readMediaPreview；ref 空才拉——此前它是唯一
                //    通道且静默失败无反馈，失败现写 diag.mediapreview 供取证 §11）。
                if (attachmentRefs.isNotEmpty() && attachmentContext != null) {
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                        modifier = Modifier.fillMaxWidth().testTag("05-tool-attach-images"),
                    ) {
                        attachmentRefs.forEach { ref ->
                            AttachmentThumbView(
                                store = attachmentContext.store,
                                sessionId = attachmentContext.sessionId,
                                ref = ref,
                                fullscreen = attachmentContext.fullscreen,
                            )
                        }
                    }
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                }
                if (allImages.isNotEmpty()) {
                    ToolResultImageStrip(allImages)
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                }
                // 三通道全空 + 路径是图片路径 = 图片没取到：一行占位（可感知、不静默）
                if (attachmentRefs.isEmpty() && allImages.isEmpty() && isImagePath && pathLoadFailed) {
                    Text(
                        text = stringResource(R.string.chat_tool_image_unavailable),
                        fontSize = 11.sp,
                        color = ZhupiOrange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("05-tool-image-failed"),
                    )
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                }
                model.secondary?.let { description ->
                    Text(
                        text = description,
                        style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
                        color = ZhupiText2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                }
                model.filePath?.let { path ->
                    // 路径 / 命令行不折行、横向滚动：溢出侧渐隐（长行硬切在卡缘看不出还能
                    // 横滑，§5-30⑥ 同语义；iOS 对位是折行 Text，无此面）。渐隐排 horizontalScroll 外侧
                    val pathScroll = rememberScrollState()
                    Text(
                        text = path,
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 17.sp,
                        ),
                        color = ZhupiText,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalEdgeFade(pathScroll, ZhupiBgCode)
                            .horizontalScroll(pathScroll),
                    )
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                }
                model.command?.let { command ->
                    val commandScroll = rememberScrollState()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalEdgeFade(commandScroll, ZhupiBgCode)
                            .horizontalScroll(commandScroll),
                    ) {
                        Text(
                            text = "$ ",
                            style = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                            color = ZhupiGreen,
                        )
                        Text(
                            text = command,
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 17.sp,
                            ),
                            color = ZhupiText,
                        )
                    }
                }
                model.parameters?.let { parameters ->
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                    ToolBodyBlock(
                        title = stringResource(R.string.chat_tool_parameters),
                        body = parameters,
                        color = ZhupiText2,
                    )
                }
                model.output?.let { output ->
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                    ToolBodyBlock(
                        title = stringResource(R.string.chat_tool_output),
                        body = output,
                        color = ZhupiText2,
                    )
                }
                model.errorText?.let { error ->
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                    ToolBodyBlock(
                        title = stringResource(R.string.chat_tool_failed),
                        body = error,
                        color = ZhupiOrange,
                    )
                }
            }
        }
    }
}

/**
 * 工具结果图片区（2026-11-27）：缩略图横排 + 点开全屏。
 *
 * 为什么需要：Read 工具读图片时桌面把 `[Attached image/jpeg: Read image]` 写进
 * `output.text`，而**图片本体在 `output.display.media[]`**（base64）。移动端此前
 * 完全不解析 display，用户只看到一行占位文字、点不开。
 *
 * 全屏用 Dialog（非新路由）：工具卡嵌在 LazyColumn 深处处，Dialog 是最稳的呈现位。
 */
@Composable
private fun ToolResultImageStrip(images: List<ToolCallImage>) {
    var fullscreen by remember { mutableStateOf<ToolCallImage?>(null) }
    androidx.compose.foundation.lazy.LazyRow(
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        modifier = Modifier.fillMaxWidth().testTag("05-tool-images"),
    ) {
        items(images.size, key = { images[it].id }) { index ->
            val image = images[index]
            val bitmap = remember(image.id) {
                image.bytes?.let { raw ->
                    android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size)
                }
            }
            if (bitmap != null) {
                Box(
                    modifier = Modifier
                        .size(width = 132.dp, height = 96.dp)
                        .clip(ZhupiRadius.small)
                        .background(ZhupiBgCard)
                        .border(1.dp, ZhupiBorder, ZhupiRadius.small)
                        .clickable { fullscreen = image }
                        .testTag("05-tool-image-${image.id}"),
                    contentAlignment = Alignment.Center,
                ) {
                    androidx.compose.foundation.Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.chat_tool_image_view),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    // 放大提示角标（单色矢量图标）
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(ZhupiSpacing.xs)
                            .background(Color.Black.copy(alpha = ZhupiAlpha.half), ZhupiRadius.small)
                            .padding(horizontal = ZhupiSpacing.xxs, vertical = ZhupiSpacing.xxs),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.OpenInFull,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }
        }
    }
    fullscreen?.let { image ->
        val bitmap = remember(image.id) {
            image.bytes?.let { raw ->
                android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size)
            }
        }
        if (bitmap != null) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { fullscreen = null },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .testTag("05-tool-image-full"),
                ) {
                    androidx.compose.foundation.Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.chat_tool_image_view),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(ZhupiSpacing.lg),
                    )
                    Text(
                        text = "✕",
                        fontSize = 17.sp,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(ZhupiSpacing.lg)
                            .clip(ZhupiRadius.medium)
                            .background(Color.Black.copy(alpha = ZhupiAlpha.half))
                            .clickable { fullscreen = null }
                            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                            .testTag("05-tool-image-close"),
                    )
                }
            }
        }
    }
}

/** 展开体块（输出/参数/错误共用：标题 + 限高竖向滚动 mono 文本）。 */
@Composable
private fun ToolBodyBlock(title: String, body: String, color: Color) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
            color = ZhupiText3,
        )
        Spacer(Modifier.height(ZhupiSpacing.xs))
        Text(
            text = body,
            style = TextStyle(
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                lineHeight = 17.sp,
            ),
            color = color,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState()),
        )
    }
}

/** 工具族字形（web 各 renderer 图标字符对位；无矢量资产，沿用字符口径）。 */
private fun toolFamilyGlyph(family: ToolFamily): String = when (family) {
    ToolFamily.Shell -> "$"
    ToolFamily.FileRead -> "▤"
    ToolFamily.FileWrite -> "✎"
    ToolFamily.Search -> "⌕"
    ToolFamily.WebFetch -> "◉"
    ToolFamily.Mcp -> "⚙"
    ToolFamily.Agent -> "◈"
    ToolFamily.Todo -> "☑"
    ToolFamily.Workflow -> "◆"
    ToolFamily.Generic -> "•"
}

/**
 * 工具族矢量图标（2026-11-29 用户「没有图标，有图标更直观」）。
 *
 * 此前用字符字形（`$`/`▤`/`✎`/`⌕`/`◉`/`⚙`/🤖）——真机上 emoji 族（🤖）与符号族
 * 字重/基线各不相同，读起来不像一套图标；web 各 renderer 用的是 lucide 统一描边图标。
 * 这里换成 Material Outlined 单色描边，与 web 的「统一描边」视觉语言一致。
 * 字形保留给纯文本场景（日志/诊断），卡片一律走矢量。
 */
private fun toolFamilyIcon(family: ToolFamily): androidx.compose.ui.graphics.vector.ImageVector = when (family) {
    ToolFamily.Shell -> Icons.Outlined.Terminal
    ToolFamily.FileRead -> Icons.Outlined.Description
    ToolFamily.FileWrite -> Icons.Outlined.Edit
    ToolFamily.Search -> Icons.Outlined.Search
    ToolFamily.WebFetch -> Icons.Outlined.Public
    ToolFamily.Mcp -> Icons.Outlined.Extension
    ToolFamily.Agent -> Icons.Outlined.SmartToy
    ToolFamily.Todo -> Icons.Outlined.Checklist
    ToolFamily.Workflow -> Icons.Outlined.AccountTree
    ToolFamily.Generic -> Icons.Outlined.Bolt
}

/**
 * 文件类型彩色徽标（web `FileDisplayIcon` 的 Material File Icons 移动端同构）。
 *
 * 配色**逐值对齐** web `ICON_COLOR_MAP`（`packages/ui/src/lib/fileDisplayHelpers.ts:5-40`：
 * accent 色画字、浅 background 铺底的双色调）。用户 2026-11-29「图标也没有和 web
 * 的保持一致」——此前移动端只有通用族图标，没有按文件类型区分的标识。
 *
 * 尺寸对齐 iOS `FileTypeBadgeView`（20dp 槽 + 8sp 缩写）。
 */
@Composable
private fun FileTypeBadge(path: String) {
    val ext = path.substringAfterLast('.', "").lowercase()
    val isDark = cn.zhupi.android.app.ui.theme.ZhupiColors.current === cn.zhupi.android.app.ui.theme.ZhupiDarkPalette
    val (accent, lightBackground) = remember(ext, isDark) { fileBadgePalette(ext, isDark) }
    val background = if (isDark) accent.copy(alpha = ZhupiAlpha.faint) else lightBackground
    Box(
        modifier = Modifier.width(20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = fileBadgeAbbr(ext),
            // 字阶最小档 10sp（`TypographyScaleGuardTest.fontSizesStayOnScale` 强制：
            // 文本只允许 10/11/12/13/14/15/17/22）。iOS 徽标用 8pt，Android 取最小合法档
            maxLines = 1,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = accent,
            modifier = Modifier
                .background(background, RoundedCornerShape(3.5.dp))
                // padding 只允许 ZhupiSpacing 令牌（noBarePaddingLiterals）
                .padding(horizontal = ZhupiSpacing.xxs, vertical = ZhupiSpacing.xxs),
        )
    }
}

/** 扩展名缩写（iOS `FileTypeBadgeView.abbr` 同表）。 */
private fun fileBadgeAbbr(ext: String): String = when (ext) {
    "ts", "tsx" -> "TS"
    "js", "jsx", "mjs", "cjs" -> "JS"
    "json" -> "{}"
    "md", "markdown" -> "MD"
    "py" -> "PY"
    "rs" -> "RS"
    "go" -> "GO"
    "java" -> "JV"
    "kt", "kts" -> "KT"
    "rb" -> "RB"
    "php" -> "PHP"
    "c", "h" -> "C"
    "cpp", "cc", "hpp", "mm" -> "C++"
    "sh", "zsh", "bash" -> "SH"
    "yml", "yaml" -> "YML"
    "toml" -> "TOML"
    "html", "htm" -> "<>"
    "css", "scss", "less" -> "CSS"
    "png", "jpg", "jpeg", "gif", "webp", "svg" -> "IMG"
    "pdf" -> "PDF"
    "zip", "tar", "gz" -> "ZIP"
    "lock" -> "LOCK"
    else -> ext.take(3).uppercase().ifEmpty { "FILE" }
}

/**
 * 扩展名 → (accent, background)。
 * **逐值对齐 web `ICON_COLOR_MAP`**（`lib/fileDisplayHelpers.ts:5-40`）。
 */
private fun fileBadgePalette(ext: String, isDark: Boolean = false): Pair<Color, Color> {
    fun c(v: Int) = Color(red = (v shr 16) and 0xFF, green = (v shr 8) and 0xFF, blue = v and 0xFF)
    if (isDark) {
        val fg = when (ext) {
            "ts", "tsx", "md", "markdown", "py" -> c(0x93C5FD)
            "js", "jsx", "mjs", "cjs", "toml", "zip", "tar", "gz" -> c(0xFCD34D)
            "json" -> c(0x5EEAD4)
            "rs", "html", "htm" -> c(0xFDBA74)
            "go", "c", "h", "cpp", "cc", "hpp", "mm", "css", "scss", "less" -> c(0x7DD3FC)
            "java", "php", "kt", "kts" -> c(0xC4B5FD)
            "rb", "yml", "yaml", "pdf" -> c(0xFCA5A5)
            "png", "jpg", "jpeg", "gif", "webp", "svg" -> c(0xF9A8D4)
            else -> c(0xCBD5E1)
        }
        return fg to fg.copy(alpha = ZhupiAlpha.faint)
    }
    return when (ext) {
        "ts", "tsx" -> c(0x2563EB) to c(0xDBEAFE)              // typescript
        "js", "jsx", "mjs", "cjs" -> c(0xCA8A04) to c(0xFEF9C3) // javascript
        "json" -> c(0x0F766E) to c(0xCCFBF1)
        "md", "markdown" -> c(0x2563EB) to c(0xDBEAFE)          // markdown
        "py" -> c(0x2563EB) to c(0xDBEAFE)                      // python
        "rs" -> c(0x9A3412) to c(0xFFEDD5)                      // rust
        "go" -> c(0x0EA5E9) to c(0xE0F2FE)                      // go
        "java", "php", "kt", "kts" -> c(0x7C3AED) to c(0xEDE9FE)
        "rb" -> c(0xDC2626) to c(0xFEE2E2)
        "c", "h", "cpp", "cc", "hpp", "mm" -> c(0x1572B6) to c(0xE0F2FE)
        "sh", "zsh", "bash" -> c(0x64748B) to c(0xE2E8F0)      // document
        "yml", "yaml" -> c(0xB91C1C) to c(0xFEE2E2)             // yaml
        "toml" -> c(0xB45309) to c(0xFEF3C7)
        "html", "htm" -> c(0xE44D26) to c(0xFEE2E2)
        "css", "scss", "less" -> c(0x1572B6) to c(0xE0F2FE)
        "png", "jpg", "jpeg", "gif", "webp", "svg" -> c(0xDB2777) to c(0xFCE7F3) // image
        "pdf" -> c(0xDC2626) to c(0xFEE2E2)
        "zip", "tar", "gz" -> c(0xB45309) to c(0xFEF3C7)
        "lock" -> c(0x4B5563) to c(0xE5E7EB)                    // settings
        else -> c(0x64748B) to c(0xE2E8F0)                      // document
    }
}

/** 动作词（族 × 阶段 → 资源；web kind label 的进行/完成时态口径）。 */
@Composable
private fun toolActionLabel(model: ToolDisplayModel): String = when (model.phase) {
    ToolPhase.Pending -> stringResource(R.string.chat_tool_pending)
    ToolPhase.Running -> when (model.family) {
        ToolFamily.Shell -> stringResource(R.string.chat_tool_running_shell)
        ToolFamily.FileRead -> stringResource(R.string.chat_tool_running_read)
        ToolFamily.FileWrite -> stringResource(R.string.chat_tool_running_write)
        ToolFamily.Search -> stringResource(R.string.chat_tool_running_search)
        ToolFamily.WebFetch -> stringResource(R.string.chat_tool_running_fetch)
        ToolFamily.Agent, ToolFamily.Workflow -> stringResource(R.string.chat_tool_running_agent)
        ToolFamily.Mcp, ToolFamily.Todo, ToolFamily.Generic -> stringResource(R.string.chat_tool_running_call)
    }
    ToolPhase.Done -> when (model.family) {
        ToolFamily.Shell -> stringResource(R.string.chat_tool_done_shell)
        ToolFamily.FileRead -> stringResource(R.string.chat_tool_done_read)
        ToolFamily.FileWrite -> stringResource(R.string.chat_tool_done_write)
        ToolFamily.Search -> stringResource(R.string.chat_tool_done_search)
        ToolFamily.WebFetch -> stringResource(R.string.chat_tool_done_fetch)
        ToolFamily.Agent, ToolFamily.Workflow -> stringResource(R.string.chat_tool_done_agent)
        ToolFamily.Mcp, ToolFamily.Todo, ToolFamily.Generic -> stringResource(R.string.chat_tool_done_call)
    }
    ToolPhase.Failed -> stringResource(R.string.chat_tool_failed)
    ToolPhase.Stopped -> stringResource(R.string.chat_tool_stopped)
}

private fun toolDiffLabel(model: ToolDisplayModel): String {
    val added = model.addedLines
    val removed = model.removedLines
    return buildString {
        if (added != null) append("+$added")
        if (removed != null) {
            if (isNotEmpty()) append(" ")
            append("-$removed")
        }
    }
}

/** 工具种类字形（桌面工具行同构；iOS kindIcon 的字符对位——无 SF Symbols 向量资产）。 */
private fun kindGlyph(kind: ToolKind): String = when (kind) {
    ToolKind.bash -> "$"
    ToolKind.read -> "▤"
    ToolKind.edit -> "✎"
    ToolKind.ask -> "?"
    ToolKind.browser -> "◉"
    ToolKind.todo -> "☑"
    ToolKind.mcp -> "⌘"
    ToolKind.webfetch -> "↗"
    ToolKind.search -> "⌕"
}

/** 工具种类中文动词（桌面「编辑/读取/正在执行」同构；资源化）。 */
@Composable
private fun kindLabel(kind: ToolKind): String = when (kind) {
    ToolKind.bash -> stringResource(R.string.chat_tool_verb_bash)
    ToolKind.read -> stringResource(R.string.chat_tool_verb_read)
    ToolKind.edit -> stringResource(R.string.chat_tool_verb_edit)
    ToolKind.ask -> stringResource(R.string.chat_tool_verb_ask)
    ToolKind.browser -> stringResource(R.string.chat_tool_verb_browser)
    ToolKind.todo -> stringResource(R.string.chat_tool_verb_todo)
    ToolKind.mcp -> stringResource(R.string.chat_tool_verb_mcp)
    ToolKind.webfetch -> stringResource(R.string.chat_tool_verb_webfetch)
    ToolKind.search -> stringResource(R.string.chat_tool_verb_search)
}

// MARK: - ExitPlanMode 计划预览卡（官方 SwitchModeToolCallBlock 移动端同构，iOS :697-811 直译）

/** 预览排版上限（>4k 字计划正文截断防卡顿；全文在 sheet——官方 max-h-64 渐隐同思路）。 */
private const val PLAN_PREVIEW_LIMIT = 4_000

/** 渐隐预览窗高（iOS maxHeight 220 对位；底部留胶囊浮钮位）。 */
private val PLAN_PREVIEW_HEIGHT = 200.dp

/**
 * 预览体底部给「查看完整计划」胶囊浮钮让出的高度：浮钮本体 ~40dp + 下内边距 16dp。
 * 2026-12-21 走查修：此前只让 34dp，短计划的末行被浮钮压住半行。
 */
private val PLAN_PREVIEW_BUTTON_INSET = 56.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanToolCallCard(plan: PlanToolCallContent, modifier: Modifier = Modifier) {
    var showSheet by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val title = remember(plan.markdown) { PlanToolCallSupport.planTitle(plan.markdown) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .combinedClickableSafe { showSheet = true }, // 整卡点按同开（官方整卡可点）
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.md)
                .padding(top = ZhupiSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Description,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.size(ZhupiSpacing.xs))
            Text(
                text = stringResource(R.string.chat_plan_card_title),
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                color = ZhupiText3,
            )
            plan.planFilePath?.let { path ->
                Spacer(Modifier.size(ZhupiSpacing.xs))
                Text(
                    text = PlanToolCallSupport.planFileLabel(path),
                    style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    color = ZhupiText3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.weight(1f))
            androidx.compose.material3.TextButton(
                onClick = {
                    clipboard.setText(AnnotatedString(plan.markdown)) // 复制 plan 原文
                    copied = true
                },
            ) {
                Icon(
                    imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    tint = if (copied) ZhupiAccent else ZhupiText3,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        // 预览体：markdown 渲染（标题 / 列表成样式，不出裸 #）+ 渐隐（三段渐变 mask 同构）+
        // 居中「查看完整计划」胶囊浮钮。2026-12-21 走查修：此前是裸 Text——计划里的
        // `#` / `##` 原样上屏，且正文没有横向内边距、贴着卡片描边起排。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = ZhupiSpacing.sm),
        ) {
            val preview = if (plan.markdown.length > PLAN_PREVIEW_LIMIT) {
                plan.markdown.take(PLAN_PREVIEW_LIMIT) + "…"
            } else {
                plan.markdown
            }
            MarkdownText(
                text = preview,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.md)
                    .heightIn(max = PLAN_PREVIEW_HEIGHT)
                    // 底部留给胶囊浮钮的位置
                    .padding(bottom = PLAN_PREVIEW_BUTTON_INSET)
                    .clipToBounds()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        // 官方 mask-image 三段渐变同构（0→0.55 不透明，1 透明）
                        drawRect(
                            brush = Brush.verticalGradient(
                                0f to Color.Black,
                                0.55f to Color.Black,
                                1f to Color.Transparent,
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    },
                fontSize = 13f,
                codeFontSize = 12f,
            )
            androidx.compose.material3.Button(
                onClick = { showSheet = true },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = ZhupiSpacing.md),
                shape = RoundedCornerShape(999.dp),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = ZhupiAccent,
                    contentColor = ZhupiOnAccent,
                ),
            ) {
                Text(
                    text = stringResource(R.string.chat_plan_card_open),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.size(ZhupiSpacing.xs))
                Text(text = "→", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        LaunchedEffect(copied) {
            if (copied) {
                delay(2_000)
                copied = false
            }
        }
    }
    // 全文 sheet（官方 onOpenPlanDetail 侧栏的移动端形态：全量 markdown 可滚动）
    if (showSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSheet = false },
            containerColor = cn.zhupi.android.app.ui.theme.ZhupiBgElevated,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(bottom = ZhupiSpacing.xl),
            ) {
                Text(
                    text = title ?: stringResource(R.string.chat_plan_card_title),
                    style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                    color = ZhupiText,
                )
                Spacer(Modifier.height(ZhupiSpacing.md))
                // 全文按 markdown 渲染；首个 H1 已是上面的标题，正文不再重复
                MarkdownText(
                    text = PlanToolCallSupport.planBody(plan.markdown),
                    fontSize = 14f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

// MARK: - userselect 引用卡（官方 ContextAttachmentPill 移动端形态；iOS :522-566 直译）

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserSelectionCard(selections: List<UserSelectionReference>, modifier: Modifier = Modifier) {
    var showDetail by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .widthIn(max = 320.dp)
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .combinedClickableSafe { showDetail = true }
            .padding(ZhupiSpacing.md),
    ) {
        // label 三规则（官方 ConversationSelectionReferenceChip.tsx:24-38）
        when (val label = UserSelectionSupport.cardLabel(selections)) {
            is UserSelectionSupport.CardLabel.SingleFile ->
                CardLabelText(stringResource(R.string.chat_userselect_single_ref, label.filename))
            is UserSelectionSupport.CardLabel.CountReferences ->
                CardLabelText(stringResource(R.string.chat_userselect_n_refs, label.count))
            is UserSelectionSupport.CardLabel.CountConversationRefs ->
                CardLabelText(stringResource(R.string.chat_userselect_n_dialog_refs, label.count))
        }
        Spacer(Modifier.height(2.dp))
        // 首条 2 行预览
        Text(
            text = selections.first().text,
            style = TextStyle(fontSize = 13.sp, lineHeight = 17.sp),
            color = ZhupiText3,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (showDetail) {
        // 详情 sheet（呈现期捕获 selections；§5-15 关闭单路径置否）
        ModalBottomSheet(
            onDismissRequest = { showDetail = false },
            containerColor = cn.zhupi.android.app.ui.theme.ZhupiBgElevated,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(bottom = ZhupiSpacing.xl),
            ) {
                Text(
                    text = stringResource(R.string.chat_userselect_detail_title),
                    style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                    color = ZhupiText,
                )
                Spacer(Modifier.height(ZhupiSpacing.md))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    selections.forEach { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ZhupiRadius.medium)
                                .background(ZhupiBgCard)
                                .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                                .padding(ZhupiSpacing.md),
                        ) {
                            // 全文（逐条；选中文本可复制由系统选区承担，长按复制用卡面）
                            Text(
                                text = item.text,
                                style = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
                                color = ZhupiText,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = item.path
                                    ?: stringResource(R.string.chat_userselect_source_dialog),
                                style = TextStyle(fontSize = 12.sp),
                                color = ZhupiText3,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CardLabelText(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text = "❝", fontSize = 12.sp, color = ZhupiText3)
        Spacer(Modifier.size(ZhupiSpacing.xs))
        Text(
            text = text,
            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            color = ZhupiText,
        )
    }
}

// MARK: - 交互卡（审批/提问/计划/hook 四分支；宿主统一限高 240dp + 内部滚动）

/** 交互卡回调面（决议经 VM 下发 store，失败/未知态由卡内错误行如实呈现）。 */
data class InteractionActions(
    /** 权限族：拼好的 optionId（allowOnce/allowAlways/rejectOnce/rejectAlways 或服务端自定义）；
     * G21 feedback = 拒绝时可选反馈原文（非空才携带 answer.freeText——command.ts:317【实证·上游仓】）。 */
    val onPermissionOption: suspend (RemotePendingInteraction, String, String?) -> ChatViewModel.InteractionFailure?,
    /** 计划族：{action:"accept"|"decline", freeText?}。 */
    val onPlanAction: suspend (RemotePendingInteraction, String, String?) -> ChatViewModel.InteractionFailure?,
    /** 提问族自由文本：{freeText}。 */
    val onQuestionFreeText: suspend (RemotePendingInteraction, String) -> ChatViewModel.InteractionFailure?,
    /** 提问族选项：{optionId}。 */
    val onQuestionOption: suspend (RemotePendingInteraction, RemoteInteractionOption) -> ChatViewModel.InteractionFailure?,
    /** G22 多题向导应答：{action:"accept",content:{answer_N,answers}}（iOS
     * submitQuestions 同构）或跳过 {action:"cancel"}。 */
    val onQuestionAnswer: suspend (RemotePendingInteraction, JSONValue) -> ChatViewModel.InteractionFailure?,
    /** hook 信任审核：reviewItemId 列表逐字回传。 */
    val onHookTrust: suspend (RemotePendingInteraction, List<String>) -> ChatViewModel.InteractionFailure?,
    /** D13a「稍后处理」（snoozeInteractionAutoResolution {interactionId}；null = 成功）。
     * 旧桌面无命令时回执 unknown → VM 置降级位，按钮退化为纯关闭。 */
    val onSnooze: suspend (RemotePendingInteraction) -> ChatViewModel.InteractionFailure? = { null },
    /** D13a 降级判定读取器（失败回执后卡上取 VM 降级位——iOS :1520-1521 同构）。 */
    val isSnoozeUnsupported: () -> Boolean = { false },
    /** D13a 降级路径「关闭」纯本地收起（仅 UI 遮罩，不下发命令）。 */
    val onDismissInteractionLocally: (RemotePendingInteraction) -> Unit = {},
)

/** 卡内快捷短语条的宿主底色：独立卡 = 卡底色；内嵌卡（待批页展开区）无自身底色，宿主为页面底色。 */
@Composable
private fun quickPhraseHostColor(): Color =
    if (LocalInteractionCardStyle.current.embedded) ZhupiTabbarBg else ZhupiBgCard

/** P-12：单手快捷朱批短语胶囊条（审批反馈框与主聊天输入栏共用）。 */
object QuickSealPhrases {
    val defaultZh = listOf(
        "继续",
        "先给方案别改代码",
        "补上单测并验证",
        "只改当前文件",
    )
}

@Composable
fun QuickSealPhrasesRow(
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String = "05-quick-phrase",
    /** 宿主底色（两端渐隐是叠色，须与该行所在容器底色一致——HorizontalEdgeFade）。 */
    backgroundColor: Color = ZhupiTabbarBg,
) {
    val phrases = listOf(
        stringResource(R.string.quick_seal_phrase_continue),
        stringResource(R.string.quick_seal_phrase_plan_only),
        stringResource(R.string.quick_seal_phrase_add_tests),
        stringResource(R.string.quick_seal_phrase_current_file),
    )
    // A-D17 同轮补齐（2026-12-20 第 11 轮）：四枚短语在 360dp 宽恒溢出，末枚此前硬切无
    // 「可横滑」提示（§5-30⑥）；渐隐排 horizontalScroll 外侧（顺序要求见 HorizontalEdgeFade）
    val scroll = rememberScrollState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalEdgeFade(scroll, backgroundColor)
            .horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        phrases.forEachIndexed { idx, phrase ->
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(ZhupiBgElevated)
                    .border(1.dp, ZhupiBorder, RoundedCornerShape(999.dp))
                    .clickable { onSelect(phrase) }
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.tiny)
                    .testTag("$tagPrefix-$idx"),
            ) {
                Text(
                    text = phrase,
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    color = ZhupiText2,
                )
            }
        }
    }
}

@Composable
fun InteractionCard(
    interaction: RemotePendingInteraction,
    actions: InteractionActions,
    modifier: Modifier = Modifier,
    onInputFocusChanged: ((Boolean) -> Unit)? = null,
    embedded: Boolean = false,
    isRejected: Boolean = false,
) {
    DisposableEffect(interaction.id) {
        onDispose { onInputFocusChanged?.invoke(false) }
    }
    CompositionLocalProvider(
        LocalInteractionCardStyle provides InteractionCardStyle(embedded = embedded, isRejected = isRejected),
    ) {
        when {
            interaction.isPermission ->
                PermissionInteractionCard(interaction, actions, modifier, onInputFocusChanged)
            interaction.isPlanApproval ->
                PlanInteractionCard(interaction, actions, modifier, onInputFocusChanged)
            interaction.isWorkspaceHookReview -> HookReviewInteractionCard(interaction, actions, modifier)
            // G23 插件安装卡（此前未知 kind 落提问卡误渲染——现在独立分派）
            interaction.isPluginInstall -> PluginInstallInteractionCard(interaction, actions, modifier)
            // userInput / elicitation / question → 提问卡（蓝描边）
            else -> QuestionInteractionCard(interaction, actions, modifier, onInputFocusChanged)
        }
    }
}

private data class InteractionCardStyle(
    val embedded: Boolean = false,
    val isRejected: Boolean = false,
)

private val LocalInteractionCardStyle = androidx.compose.runtime.compositionLocalOf {
    InteractionCardStyle()
}

/** 审批卡结构行（类型 / 路径；iOS structureRow 同位：图标 + 标签 + 等宽值，值最多两行）。 */
@Composable
private fun PermissionMetaRow(icon: ImageVector, label: String, value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
    ) {
        Icon(icon, contentDescription = null, tint = ZhupiText3, modifier = Modifier.size(14.dp))
        Text(text = label, style = TextStyle(fontSize = 12.sp), color = ZhupiText3)
        Text(
            text = value,
            style = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace),
            color = ZhupiText2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 卡面框架（V-03 宋体标题 + V-09 拒绝划除 + V-12 内嵌去二重外框）。 */
@Composable
private fun InteractionCardFrame(
    title: String,
    accent: Color,
    modifier: Modifier = Modifier,
    headerTrailing: (@Composable () -> Unit)? = null,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val cardStyle = LocalInteractionCardStyle.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (cardStyle.embedded) {
                    Modifier.padding(vertical = ZhupiSpacing.xs)
                } else {
                    Modifier
                        .clip(ZhupiRadius.medium)
                        .background(ZhupiBgCard)
                        .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                        .padding(ZhupiSpacing.md)
                },
            ),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.tiny),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(accent, CircleShape),
            )
            Text(
                text = title,
                style = ZhupiFont.serifTitle(15.sp, FontWeight.SemiBold).copy(
                    textDecoration = if (cardStyle.isRejected) TextDecoration.LineThrough else TextDecoration.None,
                ),
                color = if (cardStyle.isRejected) ZhupiText3 else ZhupiText,
                modifier = Modifier.weight(1f),
            )
            headerTrailing?.invoke()
        }
        content()
    }
}

/** 决议失败行（错误路径上屏：服务层拒因原文/未送达/未知态三态；不撤卡、控件恢复）。 */
@Composable
private fun DecisionFailureRow(failure: ChatViewModel.InteractionFailure) {
    val text = when (failure) {
        is ChatViewModel.InteractionFailure.Rejected ->
            stringResource(R.string.chat_decision_rejected, failure.text)
        ChatViewModel.InteractionFailure.Undelivered ->
            stringResource(R.string.chat_decision_undelivered)
        ChatViewModel.InteractionFailure.UnknownState ->
            stringResource(R.string.chat_decision_unknown)
    }
    Text(
        text = text,
        style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
        color = ZhupiOrange,
    )
}

/** 44pt 胶囊 chip（选中 accent 实底；两处权限 UI 同构语言，降级设计 §3.6）。 */
@Composable
private fun SelectChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) ZhupiAccent else ZhupiBgInput)
            .border(1.dp, if (selected) ZhupiAccent else ZhupiBorderStrong, RoundedCornerShape(999.dp))
            .combinedClickableSafe(enabled = enabled, onClick = onClick)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md),
    ) {
        Text(
            text = label,
            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
            color = if (selected) ZhupiOnAccent else ZhupiText,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableSafe(enabled: Boolean, onClick: () -> Unit): Modifier =
    this.combinedClickable(enabled = enabled, onClick = onClick)

// MARK: G23 插件安装卡（web PluginInstallCard.tsx 移动端同构，2026-11-25 与 iOS 同步）
/**
 * 应答形状【实证·上游仓 V4InteractionDialogs.tsx:357-367】：answer 只带
 * {optionId: "install"|"skip"}（choice 字面量直接作 optionId）；确认按钮文案按
 * 应答形状【实证·上游仓 V4InteractionDialogs.tsx:357-367】：answer 只带
 * {optionId: "install"|"skip"}（choice 字面量直接作 optionId）；确认按钮文案按
 * action("install"|"enable") × scope("user"|"workspace") 分叉（PluginInstallCard.tsx:68-98）。
 */
@Composable
private fun PluginInstallInteractionCard(
    interaction: RemotePendingInteraction,
    actions: InteractionActions,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var deciding by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<ChatViewModel.InteractionFailure?>(null) }

    val confirmLabel = when {
        interaction.pluginAction == "enable" && interaction.pluginScope == "workspace" ->
            stringResource(R.string.chat_card_plugin_enable_ws)
        interaction.pluginAction == "enable" ->
            stringResource(R.string.chat_card_plugin_enable)
        interaction.pluginScope == "workspace" ->
            stringResource(R.string.chat_card_plugin_install_ws)
        else -> stringResource(R.string.chat_card_plugin_install)
    }

    fun respond(optionId: String) {
        if (deciding) return
        deciding = true
        scope.launch {
            failure = actions.onPermissionOption(interaction, optionId, null)
            deciding = false
        }
    }

    InteractionCardFrame(
        title = stringResource(R.string.chat_card_plugin_title),
        accent = ZhupiSeal,
        modifier = modifier,
    ) {
        interaction.pluginName?.takeIf { it.isNotEmpty() }?.let { name ->
            Text(
                text = name,
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                color = ZhupiText,
                modifier = Modifier.testTag("05-plugin-name"),
            )
        }
        interaction.pluginDescription?.takeIf { it.isNotEmpty() }?.let { desc ->
            Text(
                text = desc,
                style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
                color = ZhupiText2,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        interaction.pluginReason?.takeIf { it.isNotEmpty() }?.let { reason ->
            Text(
                text = reason,
                style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
                color = ZhupiText3,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
            DecisionButton(
                label = stringResource(R.string.chat_card_plugin_skip),
                container = Color.Transparent,
                content = ZhupiText,
                enabled = !deciding,
                onClick = { respond("skip") },
                modifier = Modifier
                    .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                    .testTag("05-act-plugin-skip"),
            )
            DecisionButton(
                label = confirmLabel,
                container = ZhupiSeal,
                content = ZhupiOnSeal,
                enabled = !deciding,
                onClick = { respond("install") },
                modifier = Modifier.testTag("05-act-plugin-install"),
            )
        }
        failure?.let { DecisionFailureRow(it) }
    }
}

/** 权限族（默认两档 chips + 批准/拒绝；四族混合态方向钮禁用；全非四族单选即决）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermissionInteractionCard(
    interaction: RemotePendingInteraction,
    actions: InteractionActions,
    modifier: Modifier = Modifier,
    onInputFocusChanged: ((Boolean) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var deciding by remember(interaction.id) { mutableStateOf(false) }
    var failure by remember(interaction.id) { mutableStateOf<ChatViewModel.InteractionFailure?>(null) }
    // P2 对齐 CLI product-projection.ts:4385-4419：按 option.kind + optionId 精确归桶，
    // 兼容真实 CLI 下发的 allowOnce / allowAlways / allowSession / deny / refine 与旧替身 rejectOnce/rejectAlways
    val allowOnceOption = interaction.options.firstOrNull {
        it.kind == "allowOnce" || it.id == "allowOnce" || it.id == "allow_once"
    }
    val allowAlwaysOption = interaction.options.firstOrNull {
        it.kind == "allowAlways" || it.id == "allowAlways" || it.id == "allowSession" ||
            it.id == "allow_always" || it.id == "allow_project"
    }
    val rejectOnceOption = interaction.options.firstOrNull {
        it.id == "rejectOnce" || it.id == "deny" || it.kind == "deny"
    }
    val rejectAlwaysOption = interaction.options.firstOrNull {
        it.id == "rejectAlways"
    } ?: interaction.options.firstOrNull {
        it.id == "deny" || it.kind == "deny"
    }
    val mappedIds = setOfNotNull(
        allowOnceOption?.id,
        allowAlwaysOption?.id,
        rejectOnceOption?.id,
        rejectAlwaysOption?.id,
    )
    val extraCustomOptions = interaction.options.filter { it.id !in mappedIds }
    val hasOnce = allowOnceOption != null || rejectOnceOption != null
    val hasAlways = allowAlwaysOption != null || interaction.options.any { it.id == "rejectAlways" }
    val singleSelect = interaction.options.isNotEmpty() && mappedIds.isEmpty()
    var selectedScope by remember(interaction.id) {
        mutableStateOf(if (hasOnce || interaction.options.isEmpty()) "once" else "always")
    }

    // G21：拒绝/调整反馈原文（permissionFreeText=true 或含 refine 选项时显示；仅拒绝/refine 携带）
    var feedbackText by remember(interaction.id) { mutableStateOf("") }

    fun decide(approved: Boolean) {
        if (deciding) return
        val optionId = if (approved) {
            if (selectedScope == "always") allowAlwaysOption?.id ?: "allowAlways"
            else allowOnceOption?.id ?: "allowOnce"
        } else {
            if (selectedScope == "always") rejectAlwaysOption?.id ?: "deny"
            else rejectOnceOption?.id ?: "deny"
        }
        deciding = true
        scope.launch {
            failure = actions.onPermissionOption(
                interaction,
                optionId,
                if (approved) null else feedbackText,
            )
            deciding = false
        }
    }

    InteractionCardFrame(
        // D31-A（2026-12-20 走查，iOS ChatApprovalCards.swift:274/281/296 同构）：标题固定为
        // 本地化「关键操作待批准」——`interaction.title` 是工具类型数据（真桌面 = "Bash"，
        // 替身给了中文），此前直接当卡标题：英文态直出中文、真桌面下整张卡没有一句说明它
        // 是什么。类型 / 路径降为结构行（原两行整行缺失，命令块孤悬）。
        title = stringResource(R.string.chat_card_permission_title),
        accent = ZhupiOrange,
        modifier = modifier,
    ) {
        interaction.title?.takeIf { it.isNotEmpty() }?.let { toolType ->
            PermissionMetaRow(
                icon = Icons.Outlined.Handyman,
                label = stringResource(R.string.chat_card_field_type),
                value = toolType,
            )
        }
        interaction.command?.takeIf { it.isNotEmpty() }?.let { command ->
            var commandExpanded by remember(interaction.id) { mutableStateOf(false) }
            val canExpand = command.length > 120 || command.count { it == '\n' } >= 2
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ZhupiRadius.small)
                    .background(ZhupiBgCode)
                    .border(1.dp, ZhupiBorder, ZhupiRadius.small)
                    .then(
                        if (canExpand) Modifier.clickable { commandExpanded = !commandExpanded }
                        else Modifier,
                    )
                    .padding(ZhupiSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xxs),
            ) {
                Text(
                    text = command,
                    style = TextStyle(
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 17.sp,
                    ),
                    color = ZhupiText,
                    maxLines = if (commandExpanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (canExpand) {
                    Text(
                        text = stringResource(if (commandExpanded) R.string.tool_cmd_collapse else R.string.tool_cmd_expand),
                        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                        color = ZhupiAccent,
                    )
                }
            }
        }
        interaction.path?.takeIf { it.isNotEmpty() }?.let { path ->
            PermissionMetaRow(
                icon = Icons.Outlined.Folder,
                label = stringResource(R.string.chat_card_field_path),
                value = path,
            )
        }
        interaction.impact?.takeIf { it.isNotEmpty() }?.let { impact ->
            Text(
                text = impact,
                style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
                color = ZhupiText3,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        when {
            singleSelect -> {
                // 全非四族 id：chips 即选项（点选即发，自带方向语义；两步矩阵整组隐藏）
                if (interaction.permissionFreeText) {
                    BasicTextField(
                        value = feedbackText,
                        onValueChange = { feedbackText = it },
                        textStyle = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, color = ZhupiText),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged?.invoke(it.isFocused) }
                            .background(ZhupiBgInput, ZhupiRadius.small)
                            .padding(ZhupiSpacing.sm)
                            .testTag("05-approval-feedback"),
                        decorationBox = { inner ->
                            if (feedbackText.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.chat_card_feedback_placeholder),
                                    style = TextStyle(fontSize = 12.sp),
                                    color = ZhupiText3,
                                )
                            }
                            inner()
                        },
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                    ) {
                        interaction.options.forEach { option ->
                            SelectChip(label = option.label, selected = false, enabled = !deciding) {
                                deciding = true
                                scope.launch {
                                    failure = actions.onPermissionOption(
                                        interaction,
                                        option.id,
                                        feedbackText.takeIf { it.isNotBlank() },
                                    )
                                    deciding = false
                                }
                            }
                        }
                    }
                    interaction.options.forEach { option ->
                        option.description?.takeIf { it.isNotBlank() }?.let { desc ->
                            Text(
                                text = "${option.label}：$desc",
                                style = TextStyle(fontSize = 11.sp),
                                color = ZhupiText3,
                            )
                        }
                    }
                }
            }
            else -> {
                // 默认两档（服务端 options 空或含四族）；可见性按四族命中推导
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                ) {
                    if (hasOnce || interaction.options.isEmpty()) {
                        SelectChip(
                            label = stringResource(R.string.chat_card_scope_once),
                            selected = selectedScope == "once",
                            enabled = !deciding,
                        ) { selectedScope = "once" }
                    }
                    if (hasAlways || interaction.options.isEmpty()) {
                        SelectChip(
                            label = allowAlwaysOption?.label?.takeIf { it.isNotBlank() && allowAlwaysOption.id == "allowSession" }
                                ?: stringResource(R.string.chat_card_scope_always),
                            selected = selectedScope == "always",
                            enabled = !deciding,
                        ) { selectedScope = "always" }
                    }
                }
                // 方向钮启用规则：按服务端真实选项（含 CLI 下发的 deny / allowSession）精确判定
                val approveEnabled = !deciding && (
                    interaction.options.isEmpty() ||
                        (if (selectedScope == "always") allowAlwaysOption != null else allowOnceOption != null)
                    )
                val rejectEnabled = !deciding && (
                    interaction.options.isEmpty() ||
                        (if (selectedScope == "always") rejectAlwaysOption != null else rejectOnceOption != null)
                    )
                val hasRefineOption = extraCustomOptions.any { it.id == "refine" }
                // G21 + P-12：拒绝/调整反馈输入行 + 快捷朱批短语胶囊条
                if (interaction.permissionFreeText || hasRefineOption) {
                    QuickSealPhrasesRow(
                        tagPrefix = "05-perm-quick-phrase",
                        onSelect = { phrase ->
                            feedbackText = if (feedbackText.isBlank()) phrase else "${feedbackText.trimEnd()} $phrase"
                        },
                        backgroundColor = quickPhraseHostColor(),
                    )
                    BasicTextField(
                        value = feedbackText,
                        onValueChange = { feedbackText = it },
                        textStyle = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, color = ZhupiText),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged?.invoke(it.isFocused) }
                            .background(ZhupiBgInput, ZhupiRadius.small)
                            .padding(ZhupiSpacing.sm)
                            .testTag("05-approval-feedback"),
                        decorationBox = { inner ->
                            if (feedbackText.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.chat_card_feedback_placeholder),
                                    style = TextStyle(fontSize = 12.sp),
                                    color = ZhupiText3,
                                )
                            }
                            inner()
                        },
                        maxLines = 3,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
                    DecisionButton(
                        label = stringResource(R.string.chat_card_reject),
                        container = Color.Transparent,
                        content = ZhupiText,
                        enabled = rejectEnabled,
                        modifier = Modifier.border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium),
                        onClick = { decide(approved = false) },
                    )
                    DecisionButton(
                        label = stringResource(R.string.chat_card_approve),
                        container = ZhupiSeal,
                        content = ZhupiOnSeal,
                        enabled = approveEnabled,
                        onClick = { decide(approved = true) },
                    )
                }
                // 额外自定义选项（如工作流 refine / fullAccess）原样渲染并透传服务端 optionId
                if (extraCustomOptions.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                    ) {
                        extraCustomOptions.forEach { option ->
                            val isRefine = option.id == "refine"
                            SelectChip(
                                label = option.label,
                                selected = false,
                                enabled = !deciding && (!isRefine || feedbackText.isNotBlank()),
                            ) {
                                deciding = true
                                scope.launch {
                                    failure = actions.onPermissionOption(
                                        interaction,
                                        option.id,
                                        if (isRefine) feedbackText.trim() else null,
                                    )
                                    deciding = false
                                }
                            }
                        }
                    }
                }
            }
        }
        failure?.let { DecisionFailureRow(it) }
    }
}

/** 计划族（{action:"accept"|"revise"|"decline", freeText?}；有批注自动切「按修改意见重拟」防静默丢输入）。 */
@Composable
private fun PlanInteractionCard(
    interaction: RemotePendingInteraction,
    actions: InteractionActions,
    modifier: Modifier = Modifier,
    onInputFocusChanged: ((Boolean) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var deciding by remember(interaction.id) { mutableStateOf(false) }
    var feedbackText by remember(interaction.id) { mutableStateOf("") }
    var failure by remember(interaction.id) { mutableStateOf<ChatViewModel.InteractionFailure?>(null) }
    var showFullscreen by remember(interaction.id) { mutableStateOf(false) }
    val hasFeedback = feedbackText.trim().isNotEmpty()
    val primaryLabel = stringResource(
        if (hasFeedback) R.string.chat_card_plan_revise else R.string.chat_card_plan_accept,
    )

    fun submitPrimary(closeOnSuccess: Boolean = false) {
        if (deciding) return
        val trimmed = feedbackText.trim()
        deciding = true
        scope.launch {
            failure = if (trimmed.isNotEmpty()) {
                actions.onPlanAction(interaction, "revise", trimmed)
            } else {
                actions.onPlanAction(interaction, "accept", null)
            }
            deciding = false
            if (closeOnSuccess && failure == null) showFullscreen = false
        }
    }

    fun submitDecline(closeOnSuccess: Boolean = false) {
        if (deciding) return
        val trimmed = feedbackText.trim().ifEmpty { null }
        deciding = true
        scope.launch {
            failure = actions.onPlanAction(interaction, "decline", trimmed)
            deciding = false
            if (closeOnSuccess && failure == null) showFullscreen = false
        }
    }

    InteractionCardFrame(
        // D31-A 同规（iOS ChatApprovalCards.swift:710/734 同构）：标题固定为本地化「计划待确认」，
        // `interaction.title`（模型写的计划首句，可能是英文长句）降为副标题行——此前直接当卡
        // 标题：两行长英文顶在卡头，与下方计划正文首句重复。
        title = stringResource(R.string.chat_card_plan_title),
        accent = ZhupiAccent,
        modifier = modifier,
        headerTrailing = if (!interaction.planText.isNullOrBlank()) {
            {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xxs),
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(ZhupiRadius.small)
                        .clickable { showFullscreen = true }
                        .padding(horizontal = ZhupiSpacing.xs)
                        .testTag("05-plan-fullscreen"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.OpenInFull,
                        contentDescription = stringResource(R.string.chat_card_plan_fullscreen),
                        tint = ZhupiText2,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.chat_card_plan_fullscreen),
                        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                        color = ZhupiText2,
                    )
                }
            }
        } else null,
    ) {
        // 副标题行只在非紧凑高度屏显示：小屏（640dp）上常驻卡区限高 46% ≈ 294dp，多这一行
        // 「放行计划」下半被挤进内部滚动（iOS PlanApprovalCard.isCompactHeight 同构）；
        // 标题在全屏审阅页里仍完整可见
        val compactHeight = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 700
        if (!compactHeight) {
            interaction.title?.takeIf { it.isNotEmpty() }?.let { planTitle ->
                Text(
                    text = planTitle,
                    style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
                    color = ZhupiText2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // 计划正文预览（renderContext.plan / planText；有界 Markdown 预览 + 右上角全屏审阅；
        // 代码底色块与 iOS `05-plan-body` 同观感）
        interaction.planText?.takeIf { it.isNotEmpty() }?.let { plan ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 160.dp)
                    .verticalScroll(rememberScrollState())
                    .clip(ZhupiRadius.small)
                    .background(ZhupiBgCode)
                    .padding(ZhupiSpacing.sm)
                    .testTag("05-plan-body"),
            ) {
                MarkdownText(text = plan)
            }
        }
        QuickSealPhrasesRow(
            tagPrefix = "05-plan-quick-phrase",
            onSelect = { phrase ->
                feedbackText = if (feedbackText.isBlank()) phrase else "${feedbackText.trimEnd()} $phrase"
            },
            backgroundColor = quickPhraseHostColor(),
        )
        BasicTextField(
            value = feedbackText,
            onValueChange = { feedbackText = it },
            singleLine = false,
            maxLines = 4,
            textStyle = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, color = ZhupiText),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { onInputFocusChanged?.invoke(it.isFocused) }
                .background(ZhupiBgInput, ZhupiRadius.small)
                .padding(ZhupiSpacing.sm)
                .testTag("05-plan-feedback"),
            decorationBox = { inner ->
                if (feedbackText.isEmpty()) {
                    Text(
                        text = stringResource(R.string.chat_card_plan_feedback_placeholder),
                        style = TextStyle(fontSize = 12.sp),
                        color = ZhupiText3,
                    )
                }
                inner()
            },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
            DecisionButton(
                label = stringResource(R.string.chat_card_plan_decline),
                container = Color.Transparent,
                content = ZhupiText,
                enabled = !deciding,
                modifier = Modifier.border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium),
                onClick = { submitDecline() },
            )
            DecisionButton(
                label = primaryLabel,
                container = ZhupiSeal,
                content = ZhupiOnSeal,
                enabled = !deciding,
                onClick = { submitPrimary() },
            )
        }
        failure?.let { DecisionFailureRow(it) }
    }

    if (showFullscreen) {
        Dialog(
            onDismissRequest = { if (!deciding) showFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ZhupiBgCard)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .testTag("05-plan-fullscreen-dialog"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        // 全屏页头固定为本地化标题（iOS 导航标题「计划审阅」同位）；计划自身的
                        // 首句 interaction.title 进正文首行（iOS PlanFullscreenReviewSheet 同构）
                        text = stringResource(R.string.chat_card_plan_title),
                        style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                        color = ZhupiText,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(ZhupiRadius.small)
                            .clickable(enabled = !deciding) { showFullscreen = false }
                            .testTag("05-plan-fullscreen-close"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.action_close),
                            tint = ZhupiText2,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                HorizontalDivider(color = ZhupiBorder)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(ZhupiSpacing.lg),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.md)) {
                        interaction.title?.takeIf { it.isNotEmpty() }?.let { planTitle ->
                            Text(
                                text = planTitle,
                                style = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold),
                                color = ZhupiText,
                            )
                        }
                        MarkdownText(text = interaction.planText.orEmpty())
                    }
                }
                HorizontalDivider(color = ZhupiBorder)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(ZhupiSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    BasicTextField(
                        value = feedbackText,
                        onValueChange = { feedbackText = it },
                        singleLine = false,
                        maxLines = 4,
                        textStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, color = ZhupiText),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ZhupiBgInput, ZhupiRadius.small)
                            .border(1.dp, ZhupiBorderStrong, ZhupiRadius.small)
                            .padding(ZhupiSpacing.md)
                            .testTag("05-plan-fullscreen-feedback"),
                        decorationBox = { inner ->
                            if (feedbackText.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.chat_card_plan_feedback_placeholder),
                                    style = TextStyle(fontSize = 13.sp),
                                    color = ZhupiText3,
                                )
                            }
                            inner()
                        },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
                        DecisionButton(
                            label = stringResource(R.string.chat_card_plan_decline),
                            container = Color.Transparent,
                            content = ZhupiText,
                            enabled = !deciding,
                            modifier = Modifier.border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium),
                            onClick = { submitDecline(closeOnSuccess = true) },
                        )
                        DecisionButton(
                            label = primaryLabel,
                            container = ZhupiSeal,
                            content = ZhupiOnSeal,
                            enabled = !deciding,
                            onClick = { submitPrimary(closeOnSuccess = true) },
                        )
                    }
                    failure?.let { DecisionFailureRow(it) }
                }
            }
        }
    }
}

/** 多题向导是否已有任何草稿选择或非空输入（取消点按防误毁判定，纯函数单测直测）。 */
internal fun hasAnyWizardDraft(
    selections: Map<Int, Set<String>>,
    texts: Map<Int, String>,
): Boolean = selections.values.any { it.isNotEmpty() } || texts.values.any { it.trim().isNotEmpty() }

/** 多题向导「跳过此题」：仅清空当前题草稿，非末题前进一题，末题停留原题绝不直接裸交整卷。 */
internal fun applyWizardSkip(
    index: Int,
    totalQuestions: Int,
    selections: MutableMap<Int, Set<String>>,
    texts: MutableMap<Int, String>,
): Int {
    selections.remove(index)
    texts.remove(index)
    return if (index < totalQuestions - 1) index + 1 else index
}

/** U-06：提问卡头部精确读秒倒计时格式化（向上取整到秒，输出 `mm:ss`）。 */
fun formatCountdownMmSs(remainingMs: Long): String {
    val totalSeconds = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L).toInt()
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
}

/** 提问族（options 点选即发 {optionId}；输入行 {freeText}；墨线描边 + 蓝色分类圆点）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionInteractionCard(
    interaction: RemotePendingInteraction,
    actions: InteractionActions,
    modifier: Modifier = Modifier,
    onInputFocusChanged: ((Boolean) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var failure by remember(interaction.id) { mutableStateOf<ChatViewModel.InteractionFailure?>(null) }
    var reply by remember(interaction.id) { mutableStateOf("") }
    var sending by remember(interaction.id) { mutableStateOf(false) }
    var snoozing by remember(interaction.id) { mutableStateOf(false) }
    var snoozeUnsupported by remember(interaction.id) { mutableStateOf(false) }
    var autoSnoozeSent by remember(interaction.id) { mutableStateOf(false) }
    // P4 对齐 Web ElicitationDialog：用户开始交互（点选/输入/翻题）时静默暂停 5 分钟自动提交定时器，绝不隐藏卡片
    fun snoozeOnInteract() {
        if (autoSnoozeSent || snoozeUnsupported) return
        val state = interaction.autoResolutionState ?: return
        if (state == "snoozed") return
        autoSnoozeSent = true
        scope.launch {
            actions.onSnooze(interaction)
            if (actions.isSnoozeUnsupported()) snoozeUnsupported = true
        }
    }
    fun pauseCountdown() {
        if (snoozing || autoSnoozeSent || snoozeUnsupported) return
        snoozing = true
        autoSnoozeSent = true
        scope.launch {
            actions.onSnooze(interaction)
            if (actions.isSnoozeUnsupported()) snoozeUnsupported = true
            snoozing = false
        }
    }
    // G22 多题向导（questions.size>1 时逐题呈现；selections/texts 按题序键保留——
    // 上游 ElicitationDialog「drafts 引用不重置，回退不清已答」同语义
    // 【实证·上游仓 ElicitationDialog.tsx:353-373】；hasPrevious = index>0 :686）
    // 2026-11-26 实机报障根修：questions.size==1（AskUserQuestion 常态）此前落进
    // 无 questions 分支只渲染 command+顶层 options——题面与题目选项全丢。改为
    // questions 非空即走逐题渲染（单题=无进度条/无上一题/直接提交——web
    // normalizeElicitationQuestions 单多题同构 ElicitationDialog.tsx:164-192）。
    val wizardQuestions = interaction.questions
    val hasQuestions = wizardQuestions.isNotEmpty()
    val isMultiQuestion = wizardQuestions.size > 1
    var wizardIndex by remember(interaction.id) { mutableStateOf(0) }
    // 题序 → 已选 optionId 集合（multiSelect 多选；单选互斥——iOS toggle 同构）
    val wizardSelections = remember(interaction.id) { mutableStateMapOf<Int, Set<String>>() }
    // 题序 → 自由输入（回退不清已答）
    val wizardTexts = remember(interaction.id) { mutableStateMapOf<Int, String>() }
    var showCancelConfirm by remember(interaction.id) { mutableStateOf(false) }
    var lastQuestionSkipped by remember(interaction.id) { mutableStateOf(false) }

    fun performWizardCancel() {
        if (sending) return
        sending = true
        scope.launch {
            failure = actions.onQuestionAnswer(
                interaction,
                JSONValue.Obj(mapOf("action" to JSONValue.Str("cancel"))),
            )
            sending = false
        }
    }

    if (showCancelConfirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showCancelConfirm = false },
            title = { Text(stringResource(R.string.chat_wizard_cancel_confirm_title)) },
            text = { Text(stringResource(R.string.chat_wizard_cancel_confirm_body)) },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        showCancelConfirm = false
                        performWizardCancel()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.chat_wizard_cancel_confirm_act),
                        color = ZhupiRed,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showCancelConfirm = false }) {
                    Text(stringResource(R.string.chat_wizard_cancel_keep_act))
                }
            },
        )
    }

    val countdownActive = !autoSnoozeSent && !snoozeUnsupported &&
        interaction.autoResolutionState != "snoozed" &&
        (interaction.autoResolutionDeadline != null || interaction.autoResolutionState == "visibleCountdown")
    var nowMs by remember(interaction.id, interaction.autoResolutionDeadline) {
        mutableStateOf(System.currentTimeMillis())
    }
    LaunchedEffect(countdownActive, interaction.autoResolutionDeadline) {
        while (countdownActive && interaction.autoResolutionDeadline != null) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    InteractionCardFrame(
        title = interaction.title ?: stringResource(R.string.chat_card_question_title),
        accent = ZhupiBlue,
        modifier = modifier,
        headerTrailing = if (isMultiQuestion) {
            {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(ZhupiRadius.small)
                        .clickable(enabled = !sending) {
                            if (hasAnyWizardDraft(wizardSelections, wizardTexts)) {
                                showCancelConfirm = true
                            } else {
                                performWizardCancel()
                            }
                        }
                        .testTag("05-userinput-cancel"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_cancel),
                        tint = ZhupiText3,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else null,
    ) {
        // U-06：提问卡头部精确 1s 读秒倒计时条（minHeight = 36dp，暂停钮热区 ≥ 48×36dp）
        if (countdownActive) {
            val remainingMs = interaction.autoResolutionDeadline?.let { (it - nowMs).coerceAtLeast(0L) }
            val countdownLabel = if (remainingMs != null) {
                stringResource(R.string.question_countdown_auto_submit_fmt, formatCountdownMmSs(remainingMs))
            } else {
                stringResource(R.string.question_countdown_auto_submit_fmt, "--:--")
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = 36.dp)
                    .clip(ZhupiRadius.small)
                    .background(ZhupiBlueDim.copy(alpha = ZhupiBlueDim.alpha * ZhupiAlpha.half))
                    .border(1.dp, ZhupiBlue.copy(alpha = ZhupiAlpha.subtle), ZhupiRadius.small)
                    .padding(horizontal = ZhupiSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = ZhupiBlue,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = countdownLabel,
                    style = TextStyle(
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = ZhupiBlue,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 36.dp)
                        .clip(ZhupiRadius.small)
                        .clickable(enabled = !snoozing && !sending) { pauseCountdown() }
                        .padding(horizontal = ZhupiSpacing.sm)
                        .testTag("05-userinput-act-later"),
                ) {
                    Text(
                        text = if (snoozing) {
                            stringResource(R.string.chat_card_later_ing)
                        } else {
                            stringResource(R.string.question_countdown_pause)
                        },
                        style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                        color = ZhupiBlue,
                    )
                }
            }
        }
        if (hasQuestions) {
            val index = wizardIndex.coerceIn(0, wizardQuestions.size - 1)
            val current = wizardQuestions[index]
            // 题面短标签（header——userInputQuestionPayloadSchema 必带键
            // snapshot.ts:298【实证·上游仓】；web titleHeader / iOS questionBlock 同位）
            current.header?.takeIf { it.isNotBlank() }?.let { header ->
                Text(
                    text = header,
                    style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                    color = ZhupiText3,
                )
            }
            Text(
                text = current.question,
                style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
                color = ZhupiText,
            )
            if (isMultiQuestion) {
                Text(
                    text = stringResource(R.string.userinput_progress_fmt, index + 1, wizardQuestions.size),
                    style = TextStyle(fontSize = 11.sp),
                    color = ZhupiText3,
                    modifier = Modifier.testTag("05-userinput-progress"),
                )
            }
            // 选项 chips：点选存草稿不即发（multiSelect 多选、单选互斥——iOS toggle
            // 同构；最后一题统一提交 answers 信封）
            if (current.options.isNotEmpty()) {
                if (current.options.any { !it.description.isNullOrBlank() }) {
                    Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
                        current.options.forEach { option ->
                            val selected = wizardSelections[index]?.contains(option.id) == true
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ZhupiRadius.small)
                                    .background(if (selected) ZhupiAccent else ZhupiBgInput)
                                    .clickable(enabled = !sending) {
                                        snoozeOnInteract()
                                        val chosen = wizardSelections[index] ?: emptySet()
                                        wizardSelections[index] = if (current.multiSelect) {
                                            if (selected) chosen - option.id else chosen + option.id
                                        } else {
                                            if (selected) {
                                                emptySet()
                                            } else {
                                                // U6：单选题选项与自定义文本互斥
                                                wizardTexts[index] = ""
                                                setOf(option.id)
                                            }
                                        }
                                    }
                                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
                            ) {
                                Text(
                                    text = (if (selected) "✓ " else "") + option.label,
                                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                                    color = if (selected) ZhupiOnAccent else ZhupiText,
                                )
                                option.description?.takeIf { it.isNotBlank() }?.let { desc ->
                                    Text(
                                        text = desc,
                                        style = TextStyle(fontSize = 11.sp),
                                        color = if (selected) ZhupiOnAccent.copy(alpha = ZhupiAlpha.nearSolid) else ZhupiText3,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                    ) {
                        current.options.forEach { option ->
                            val selected = wizardSelections[index]?.contains(option.id) == true
                            SelectChip(
                                label = (if (selected) "✓ " else "") + option.label,
                                selected = selected,
                                enabled = !sending,
                            ) {
                                snoozeOnInteract()
                                val chosen = wizardSelections[index] ?: emptySet()
                                wizardSelections[index] = if (current.multiSelect) {
                                    if (selected) chosen - option.id else chosen + option.id
                                } else {
                                    if (selected) {
                                        emptySet()
                                    } else {
                                        // U6：单选题选项与自定义文本互斥
                                        wizardTexts[index] = ""
                                        setOf(option.id)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // 补充输入（无选项题恒显 + freeText 开关——iOS questionBlock 同条件；
            // 回退不清已答：texts 按题序键保留；sensitive 开启遮掩）
            if (current.options.isEmpty() || interaction.freeTextEnabled) {
                BasicTextField(
                    value = wizardTexts[index] ?: "",
                    onValueChange = {
                        if (it.isNotEmpty()) snoozeOnInteract()
                        if (!current.multiSelect && it.trim().isNotEmpty()) {
                            // U6：单选题输入自定义文本时清空已选预设项
                            wizardSelections[index] = emptySet()
                        }
                        wizardTexts[index] = it
                    },
                    singleLine = true,
                    visualTransformation = if (interaction.sensitive) {
                        androidx.compose.ui.text.input.PasswordVisualTransformation()
                    } else {
                        androidx.compose.ui.text.input.VisualTransformation.None
                    },
                    textStyle = TextStyle(fontSize = 13.sp, color = ZhupiText),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { onInputFocusChanged?.invoke(it.isFocused) }
                        .clip(ZhupiRadius.medium)
                        .background(ZhupiBgInput)
                        .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
                    decorationBox = { inner ->
                        if ((wizardTexts[index] ?: "").isEmpty()) {
                            Text(
                                text = if (interaction.sensitive) stringResource(R.string.userinput_sensitive_hint)
                                else stringResource(R.string.chat_wizard_supplement),
                                style = TextStyle(fontSize = 13.sp),
                                color = ZhupiText3,
                            )
                        }
                        inner()
                    },
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                // G22「上一题」（hasPrevious = index>0——上游 :686 同判；drafts 不重置）
                if (index > 0) {
                    Text(
                        text = stringResource(R.string.chat_wizard_previous),
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                        color = ZhupiText2,
                        modifier = Modifier
                            .clip(ZhupiRadius.medium)
                            .clickable(enabled = !sending) {
                                snoozeOnInteract()
                                wizardIndex = index - 1
                            }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                            .testTag("05-userinput-previous"),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = if (isMultiQuestion) {
                        stringResource(R.string.chat_wizard_skip_current)
                    } else {
                        stringResource(R.string.chat_card_question_skip)
                    },
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    color = ZhupiText3,
                    modifier = Modifier
                        .clip(ZhupiRadius.medium)
                        .clickable(enabled = !sending) {
                            if (isMultiQuestion) {
                                snoozeOnInteract()
                                val isLast = index >= wizardQuestions.size - 1
                                wizardIndex = applyWizardSkip(
                                    index = index,
                                    totalQuestions = wizardQuestions.size,
                                    selections = wizardSelections,
                                    texts = wizardTexts,
                                )
                                if (isLast) {
                                    lastQuestionSkipped = true
                                }
                            } else {
                                performWizardCancel()
                            }
                        }
                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                        .testTag("05-userinput-skip"),
                )
                val highlightSubmit = index >= wizardQuestions.size - 1 && lastQuestionSkipped
                DecisionButton(
                    label = if (index < wizardQuestions.size - 1) {
                        stringResource(R.string.chat_wizard_next)
                    } else {
                        stringResource(R.string.chat_card_question_submit_all)
                    },
                    container = if (highlightSubmit) ZhupiSeal else ZhupiAccent,
                    content = if (highlightSubmit) ZhupiOnSeal else ZhupiOnAccent,
                    enabled = !sending,
                    onClick = {
                        if (index < wizardQuestions.size - 1) {
                            snoozeOnInteract()
                            lastQuestionSkipped = false
                            wizardIndex = index + 1
                        } else {
                            sending = true
                            scope.launch {
                                failure = actions.onQuestionAnswer(
                                    interaction,
                                    questionAnswersAnswer(wizardQuestions, wizardSelections, wizardTexts),
                                )
                                sending = false
                            }
                        }
                    },
                    modifier = Modifier.testTag(
                        if (index < wizardQuestions.size - 1) "05-userinput-next" else "05-userinput-submit",
                    ),
                )
            }
        } else {
        interaction.command?.takeIf { it.isNotEmpty() }?.let { question ->
            Text(
                text = question,
                style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
                color = ZhupiText,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // 服务端 options chips（点击即发 {optionId}——web「按钮即选项」同构）
        if (interaction.options.isNotEmpty()) {
            if (interaction.options.any { !it.description.isNullOrBlank() }) {
                Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
                    interaction.options.forEach { option ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgInput)
                                .clickable(enabled = !sending) {
                                    sending = true
                                    scope.launch {
                                        failure = actions.onQuestionOption(interaction, option)
                                        sending = false
                                    }
                                }
                                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
                        ) {
                            Text(
                                text = option.label,
                                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                                color = ZhupiText,
                            )
                            option.description?.takeIf { it.isNotBlank() }?.let { desc ->
                                Text(
                                    text = desc,
                                    style = TextStyle(fontSize = 11.sp),
                                    color = ZhupiText3,
                                )
                            }
                        }
                    }
                }
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                ) {
                    interaction.options.forEach { option ->
                        SelectChip(label = option.label, selected = false, enabled = !sending) {
                            sending = true
                            scope.launch {
                                failure = actions.onQuestionOption(interaction, option)
                                sending = false
                            }
                        }
                    }
                }
            }
        }
        // 自由文本行（U6：遵循 freeTextEnabled 门控；无选项题恒显；空文本禁发；sensitive 开启密码掩码）
        if (interaction.options.isEmpty() || interaction.freeTextEnabled) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = reply,
                onValueChange = {
                    if (it.isNotEmpty()) snoozeOnInteract()
                    reply = it
                },
                singleLine = true,
                visualTransformation = if (interaction.sensitive) {
                    androidx.compose.ui.text.input.PasswordVisualTransformation()
                } else {
                    androidx.compose.ui.text.input.VisualTransformation.None
                },
                textStyle = TextStyle(fontSize = 13.sp, color = ZhupiText),
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { onInputFocusChanged?.invoke(it.isFocused) }
                    .clip(ZhupiRadius.medium)
                    .background(ZhupiBgInput)
                    .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
                decorationBox = { inner ->
                    if (reply.isEmpty()) {
                        Text(
                            text = if (interaction.sensitive) stringResource(R.string.userinput_sensitive_hint)
                            else stringResource(R.string.chat_card_question_hint),
                            style = TextStyle(fontSize = 13.sp),
                            color = ZhupiText3,
                        )
                    }
                    inner()
                },
            )
            Spacer(Modifier.size(ZhupiSpacing.sm))
            DecisionButton(
                label = stringResource(R.string.chat_card_question_send),
                container = ZhupiAccent,
                content = ZhupiOnAccent,
                enabled = !sending && reply.trim().isNotEmpty(),
                onClick = {
                    sending = true
                    scope.launch {
                        failure = actions.onQuestionFreeText(interaction, reply.trim())
                        sending = false
                    }
                },
            )
        }
        }
        }
        failure?.let { DecisionFailureRow(it) }
    }
}

/** U-12：workspace hook 信任审核（支持逐项勾选信任项 + 显式确认闭环，默认全选可按需取消单条）。 */
@Composable
private fun HookReviewInteractionCard(
    interaction: RemotePendingInteraction,
    actions: InteractionActions,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var deciding by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<ChatViewModel.InteractionFailure?>(null) }
    val allIds = remember(interaction.hookReviewItems) { interaction.hookReviewItems.map { it.id } }
    var selectedIds by remember(interaction.id, allIds) { mutableStateOf(allIds.toSet()) }

    InteractionCardFrame(
        // D31-A 同规（iOS ChatApprovalCards.swift:1066/1085 同构）：标题固定，impact / title 降为摘要行
        title = stringResource(R.string.chat_card_hook_title),
        accent = ZhupiOrange,
        modifier = modifier,
    ) {
        (interaction.impact ?: interaction.title)?.takeIf { it.isNotEmpty() }?.let { summary ->
            Text(
                text = summary,
                style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
                color = ZhupiText2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        interaction.hookReviewItems.takeIf { it.isNotEmpty() }?.let { items ->
            Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
                items.forEach { item ->
                    val checked = item.id in selectedIds
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .clip(ZhupiRadius.small)
                            .background(ZhupiBgInput)
                            .clickable(enabled = !deciding) {
                                selectedIds = if (checked) selectedIds - item.id else selectedIds + item.id
                            }
                            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                            .testTag("05-hook-item-${item.id}"),
                    ) {
                        androidx.compose.material3.Checkbox(
                            checked = checked,
                            onCheckedChange = null,
                            enabled = !deciding,
                        )
                        Text(
                            text = item.title ?: item.id,
                            style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
                            color = ZhupiText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        val canSubmit = !deciding && (allIds.isEmpty() || selectedIds.isNotEmpty())
        DecisionButton(
            label = if (allIds.size > 1) {
                "${stringResource(R.string.chat_card_hook_trust)} (${selectedIds.size}/${allIds.size})"
            } else {
                stringResource(R.string.chat_card_hook_trust)
            },
            container = ZhupiSeal,
            content = ZhupiOnSeal,
            enabled = canSubmit,
            onClick = {
                deciding = true
                scope.launch {
                    val chosen = if (allIds.isEmpty()) emptyList() else allIds.filter { it in selectedIds }
                    failure = actions.onHookTrust(interaction, chosen)
                    deciding = false
                }
            },
        )
        failure?.let { DecisionFailureRow(it) }
    }
}

/** 44pt 热区决定钮（禁用 = 弱底灰字；批准 accent 实底 / 拒绝弱底）。 */
@Composable
private fun DecisionButton(
    label: String,
    container: Color,
    content: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 决议 = 主 CTA：按压实 + 轻击触觉（motion-spec 的「印随批准权走」在触屏的
    // 手指反馈对应物——按下就有回应，落印在 ACK 之后）
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(
        modifier = Modifier
            .then(modifier)
            .ctaPress(interaction)
            .clip(ZhupiRadius.medium)
            .background(if (enabled) container else ZhupiBgInput)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.md),
    ) {
        Text(
            text = label,
            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
            color = if (enabled) content else ZhupiText3,
        )
    }
}

// MARK: - 决议答案构造（A-3 对象分形；纯函数单测直测）

/** 权限应答：{optionId}。 */
/** G21 权限应答 + 拒绝反馈：{optionId, freeText?}（feedback trim 非空才带——
 * command.ts:317【实证·上游仓】；web PermissionDialog.tsx:680-703 同映射）。 */
fun permissionAnswerWithFeedback(optionId: String, feedback: String?): JSONValue {
    val fields = linkedMapOf<String, JSONValue>("optionId" to JSONValue.Str(optionId))
    val trimmed = feedback?.trim()
    if (!trimmed.isNullOrEmpty()) fields["freeText"] = JSONValue.Str(trimmed)
    return JSONValue.Obj(fields)
}

fun permissionAnswer(optionId: String): JSONValue =
    JSONValue.Obj(mapOf("optionId" to JSONValue.Str(optionId)))

/**
 * 计划审批载荷（对齐上游 CLI interaction-broker.ts:457-476, 551-598 与 Web ElicitationDialog）：
 * - 批准：{ action: "accept", content: { answers: { [q]: "approve" }, answer_0: "approve", answer: "approve" } }
 * - 带意见驳回：{ action: "accept", content: { answers: { [q]: feedback }, answer_0: feedback, answer: feedback } }
 * - 无意见驳回：{ action: "decline" }
 */
fun planAnswer(
    action: String,
    feedback: String? = null,
    question: String? = null,
): JSONValue {
    val promptKey = question?.trim().takeUnless { it.isNullOrEmpty() }
        ?: "Review this implementation plan."
    val trimmed = feedback?.trim()
    if (!trimmed.isNullOrEmpty()) {
        // U-02 防丢输入：只要用户填写了非空批注意见（无论点主钮「按修改意见重拟」还是驳回），
        // 一律携带意见正文走修订应答，绝不硬编码丢弃为 "approve" 或空 decline。
        val value = JSONValue.Str(trimmed)
        return JSONValue.Obj(
            linkedMapOf(
                "action" to JSONValue.Str("accept"),
                "content" to JSONValue.Obj(
                    linkedMapOf(
                        "answers" to JSONValue.Obj(linkedMapOf(promptKey to value)),
                        "answer_0" to value,
                        "answer" to value,
                    ),
                ),
            ),
        )
    }
    if (action == "accept") {
        val approve = JSONValue.Str("approve")
        return JSONValue.Obj(
            linkedMapOf(
                "action" to JSONValue.Str("accept"),
                "content" to JSONValue.Obj(
                    linkedMapOf(
                        "answers" to JSONValue.Obj(linkedMapOf(promptKey to approve)),
                        "answer_0" to approve,
                        "answer" to approve,
                    ),
                ),
            ),
        )
    }
    return JSONValue.Obj(linkedMapOf("action" to JSONValue.Str("decline")))
}

/** 提问自由文本应答：{freeText}。 */
fun freeTextAnswer(text: String): JSONValue =
    JSONValue.Obj(mapOf("freeText" to JSONValue.Str(text)))

/** 提问选项应答：{optionId}。 */
fun optionAnswer(optionId: String): JSONValue = permissionAnswer(optionId)

/**
 * G22 多题向导应答（iOS ChatView.submitQuestions 同构【实证·上游仓
 * ElicitationDialog】：content.answer_N 逐题 + content.answers{题面→值} 汇总，
 * 选项存 optionId、自由文本 trim 后并入；单题补 content.answer 捷径键）。
 */
fun questionAnswersAnswer(
    questions: List<RemoteInteractionQuestion>,
    selections: Map<Int, Set<String>>,
    texts: Map<Int, String>,
): JSONValue {
    val answers = LinkedHashMap<String, JSONValue>()
    val content = LinkedHashMap<String, JSONValue>()
    questions.forEachIndexed { index, question ->
        val text = (texts[index] ?: "").trim()
        val values = if (!question.multiSelect && text.isNotEmpty()) {
            // U6：单选题自定义文本优先（与选项互斥），避免 values[0] 丢弃用户输入
            mutableListOf(text)
        } else {
            val list = (selections[index] ?: emptySet()).sorted().toMutableList()
            if (text.isNotEmpty()) list.add(text)
            list
        }
        if (values.isEmpty()) return@forEachIndexed
        answers[question.question] = JSONValue.Str(values.joinToString(", "))
        content["answer_$index"] = if (question.multiSelect) {
            JSONValue.Arr(values.map { JSONValue.Str(it) })
        } else {
            JSONValue.Str(values[0])
        }
    }
    content["answers"] = JSONValue.Obj(answers)
    if (questions.size == 1) {
        content["answer_0"]?.let { content["answer"] = it }
    }
    return JSONValue.Obj(
        linkedMapOf(
            "action" to JSONValue.Str("accept"),
            "content" to JSONValue.Obj(content),
        ),
    )
}

// MARK: - 工作流完成卡（桌面 WorkflowCompletionCard 同款；iOS MessageViews.swift:1885-2083 直译）
//
// 三段收据式：表头（种类词+run 名+状态灯）→ 交付物行/产物索引（通知载荷 artifacts，
// join 活投影补 bytes/条目）→ 四格数字（时间/tokens/子代理/阶段）。数字的诚实：拿不到
// 的格写「—」不写 0【实证·上游仓 WorkflowCompletionCard.tsx:13 注释 +
// ConversationWorkflowCompletion.tsx:39-48】。

@Composable
fun WorkflowCompletionCardView(
    card: WorkflowCompletionCard,
    /** 活投影 run（按 runId 对位；null = tokens/子代理/阶段三格「—」）。 */
    run: WorkflowRunSummary?,
    /** ⤢ 打开工作流面板（宿主门控接线；null = 不渲染入口）。 */
    onOpenRun: (() -> Unit)?,
    /** 产物点按 → 内容详情 sheet（markdown/plain 渲染全文；其余类型 sheet 内如实标注）。 */
    onOpenArtifact: ((WorkflowCompletionArtifact) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .padding(ZhupiSpacing.md)
            .testTag("05-wf-completion"),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.md),
    ) {
        // 表头：单色工作流矢量图标 + 「工作流已完成」+ run 名，右侧完成点 + 展开按钮
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
            Icon(
                imageVector = Icons.Outlined.AccountTree,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(16.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.wf_completion_title),
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                    color = ZhupiText,
                )
                Text(
                    text = card.name,
                    style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
                    color = ZhupiText2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
                Box(modifier = Modifier.size(7.dp).background(ZhupiAccent, CircleShape))
                Text(
                    text = stringResource(R.string.wf_completion_done),
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    color = ZhupiAccent,
                )
                if (onOpenRun != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                            .testTag("05-wf-completion-open")
                            .combinedClickableSafe(enabled = true, onClick = onOpenRun),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.OpenInFull,
                            contentDescription = null,
                            tint = ZhupiText3,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
        // 交付物行/产物索引（primary 大卡置顶 + 其余索引行；truncated 如实声明）
        val primary = card.artifacts.firstOrNull { it.primary }
        val rest = card.artifacts.filter { !it.primary }
        if (primary != null || rest.isNotEmpty() || card.truncated) {
            Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
                primary?.let { artifact ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ZhupiRadius.small)
                            .background(ZhupiBgElevated)
                            .combinedClickableSafe(enabled = onOpenArtifact != null) {
                                onOpenArtifact?.invoke(artifact)
                            }
                            .padding(ZhupiSpacing.sm)
                            .testTag("05-wf-completion-artifact"),
                        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                    ) {
                        Text(
                            text = artifact.title ?: artifact.id,
                            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                            color = ZhupiText,
                        )
                        artifact.description?.takeIf { it.isNotEmpty() }?.let {
                            Text(
                                text = it,
                                style = TextStyle(fontSize = 13.sp, lineHeight = 17.sp),
                                color = ZhupiText3,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = artifactMetaText(artifact, run),
                            style = TextStyle(fontSize = 12.sp),
                            color = ZhupiText3,
                        )
                    }
                }
                rest.forEach { artifact ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 36.dp)
                            .combinedClickableSafe(enabled = onOpenArtifact != null) {
                                onOpenArtifact?.invoke(artifact)
                            }
                            .padding(vertical = ZhupiSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    ) {
                        Text(text = "☰", fontSize = 11.sp, color = ZhupiText3)
                        Text(
                            text = artifact.title ?: artifact.id,
                            style = TextStyle(fontSize = 13.sp),
                            color = ZhupiText2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Text(
                            text = artifactMetaText(artifact, run),
                            style = TextStyle(fontSize = 12.sp),
                            color = ZhupiText3,
                        )
                    }
                }
                if (card.truncated) {
                    Text(
                        text = stringResource(R.string.wf_truncated_artifacts),
                        style = TextStyle(fontSize = 12.sp),
                        color = ZhupiText3,
                    )
                }
            }
        }
        // 四格数字（桌面 figures 同序：时间/tokens/子代理/阶段；拿不到写「—」不写 0）
        Row(modifier = Modifier.fillMaxWidth()) {
            Figure(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.wf_stat_time),
                value = completionDurationParts(card.durationMs)?.let { completionDurationText(it) },
            )
            Figure(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.wf_stat_tokens),
                value = run?.spentTokens?.let { compactCount(it) },
            )
            Figure(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.wf_stat_subagents),
                value = run?.actors?.size?.toString(),
            )
            Figure(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.wf_stat_phases),
                value = run?.phaseCount?.toString(),
            )
        }
    }
}

/** 种类词 + 大小/条目（bytes/itemCount 来自活投影 join，缺席只显种类词）（iOS :2019-2028）。 */
@Composable
private fun artifactMetaText(artifact: WorkflowCompletionArtifact, run: WorkflowRunSummary?): String {
    val parts = mutableListOf(stringResource(kindLabelRes(artifact.kind)))
    val joined = run?.artifactBriefs?.firstOrNull { it.id == artifact.id }
    (joined?.bytes ?: artifact.bytes)?.let { parts.add(byteText(it)) }
    (joined?.itemCount ?: artifact.itemCount)?.let { parts.add(pluralStringResource(R.plurals.wf_artifact_items_fmt_pl, it, it)) }
    return parts.joinToString(" · ")
}

/** 四格数字单格（值缺席显「—」；等宽布局四格均分）。 */
@Composable
private fun Figure(modifier: Modifier = Modifier, label: String, value: String?) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text(
            text = value ?: "—",
            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
            color = ZhupiText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = label,
            style = TextStyle(fontSize = 11.sp),
            color = ZhupiText3,
        )
    }
}

/** tokens 紧凑写法（上游 formatCompactCount 逐字移植：固定位数让四格等宽数字对齐）。 */
fun compactCount(count: Int): String = when {
    count < 1_000 -> "$count"
    count < 1_000_000 -> String.format("%.1fk", count / 1_000.0)
    else -> String.format("%.2fM", count / 1_000_000.0)
}

/** 字节格式化（iOS byteText :2066-2070 同构）。 */
fun byteText(bytes: Int): String = when {
    bytes < 1_000 -> "$bytes B"
    bytes < 1_000_000 -> String.format("%.1f KB", bytes / 1_000.0)
    else -> String.format("%.1f MB", bytes / 1_000_000.0)
}

/**
 * 毫秒时长档位（「N 小时 M 分钟」桌面同款；P2ExtrasViews.durationText :634-643 直译）。
 * 纯函数返回档位不返回文案，上屏经 [completionDurationText] 资源解析（UI 走查英文轮收口）。
 */
fun completionDurationParts(ms: Int?): DurationParts? {
    if (ms == null || ms <= 0) return null
    val minutes = Math.round(ms / 60_000.0).toInt()
    return DurationParts(hours = minutes / 60, minutes = minutes % 60)
}

/**
 * 产物种类词资源键（六态闭集【实证·上游仓 workflow-row-meta.ts:60】；文档=markdown 桌面同款）。
 * 纯函数返回键不返回文案，上屏经 stringResource 解析。
 */
fun kindLabelRes(kind: String): Int = when (kind) {
    "markdown" -> R.string.artifact_kind_document
    "chart" -> R.string.artifact_kind_chart
    "table" -> R.string.artifact_kind_table
    "metrics" -> R.string.artifact_kind_metrics
    "board" -> R.string.artifact_kind_board
    else -> R.string.artifact_kind_file
}


/**
 * P-019 变更摘要条（web `MessageChangeSummaryPanel.tsx:73-140` 折叠头）：
 * 箭头 + `N 个文件已更改` + `+A`(绿) / `-D`(红)。数据来自 turnHeader 行 fileChanges。
 *
 * **可点开（2026-11-29 用户「一个文件已更改不能点开」）**：web 点开走
 * `conversationFileChangesV4` 拉每文件明细【实证·上游仓 SessionPane.tsx:2550-2583
 * fetchFileChanges + transport.ts:629-648 回执 strict】；旧注释「明细在持久化快照里
 * 行流不带 → 不渲染展开」是对数据通道的误判——明细是**按需 RPC**，不随行流下发。
 * - 游标（turnHeader.rowId/entityId）在场且 [onLoad] 接线 → 可点；
 * - 展开时单飞拉取 + 失败原文上屏（§5-12 禁静默）；
 * - reverted 轮不渲染展开入口（变更已撤销——web 同口径）。
 */
@Composable
internal fun MessageChangeSummaryBar(
    turnChanges: cn.zhupi.android.protocol.TurnFileChanges,
    onLoad: (suspend () -> List<cn.zhupi.android.protocol.TurnFileChangeItem>)?,
) {
    val scope = rememberCoroutineScope()
    val hasDetail = onLoad != null && !turnChanges.reverted &&
        turnChanges.targetRowId != null && turnChanges.targetEntityId != null
    var expanded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var items by remember { mutableStateOf<List<cn.zhupi.android.protocol.TurnFileChangeItem>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = ZhupiSpacing.xxl),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ZhupiRadius.medium)
                .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                .background(ZhupiBgCard)
                .then(
                    if (hasDetail) {
                        Modifier.clickable {
                            if (items != null) {
                                // 已拉到过明细：直接翻面（不重复拉）
                                expanded = !expanded
                            } else if (!loading) {
                                loading = true
                                failure = null
                                scope.launch {
                                    try {
                                        items = onLoad?.invoke()
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        failure = e.message ?: e.javaClass.simpleName
                                    } finally {
                                        loading = false
                                        expanded = true
                                    }
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.tiny)
                .testTag("05-change-summary"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text = if (expanded) "▾" else "▸", fontSize = 12.sp, color = ZhupiText3)
            Text(
                text = pluralStringResource(R.plurals.change_summary_files_fmt_pl, turnChanges.files, turnChanges.files),
                fontSize = 13.sp,
                color = ZhupiText,
                modifier = Modifier.weight(1f),
            )
            if (turnChanges.reverted) {
                Text(text = stringResource(R.string.changes_reverted_badge), fontSize = 12.sp, color = ZhupiText3)
            } else if (turnChanges.discontinuous) {
                Text(
                    text = stringResource(cn.zhupi.android.app.R.string.change_summary_separate_edits),
                    fontSize = 12.sp,
                    color = ZhupiText3,
                )
            } else {
                Text(text = "+" + turnChanges.additions, fontSize = 13.sp, color = ZhupiGreen)
                Text(text = "-" + turnChanges.deletions, fontSize = 13.sp, color = ZhupiRed)
            }
        }
        if (expanded && hasDetail) {
            when {
                loading -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = ZhupiSpacing.sm)
                        .testTag("05-change-summary-loading"),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = ZhupiText3,
                    )
                }
                failure != null -> Text(
                    // §5-12：读面失败原文上屏，不折叠成空态
                    text = stringResource(R.string.change_detail_failed_fmt, failure!!),
                    fontSize = 12.sp,
                    color = ZhupiOrange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ZhupiSpacing.tiny)
                        .testTag("05-change-summary-failure"),
                )
                items != null -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ZhupiSpacing.xs)
                        .testTag("05-change-summary-items"),
                ) {
                    var selectedDiffItem by remember {
                        mutableStateOf<cn.zhupi.android.protocol.TurnFileChangeItem?>(null)
                    }
                    items.orEmpty().forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (item.patches.isNotEmpty()) {
                                        Modifier.clickable { selectedDiffItem = item }
                                    } else Modifier,
                                )
                                .padding(vertical = ZhupiSpacing.xxs),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FileTypeBadge(item.path)
                            Spacer(Modifier.size(ZhupiSpacing.xs))
                            Text(
                                // 文件名主角 + 父目录弱化（工具卡同口径）
                                text = item.path.substringAfterLast('/'),
                                fontSize = 13.sp,
                                color = ZhupiText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(
                                text = item.path.substringBeforeLast('/'),
                                fontSize = 11.sp,
                                color = ZhupiText3,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.size(ZhupiSpacing.xs))
                            Text(text = "+" + item.additions, fontSize = 12.sp, color = ZhupiGreen)
                            Spacer(Modifier.size(ZhupiSpacing.xxs))
                            Text(text = "-" + item.deletions, fontSize = 12.sp, color = ZhupiRed)
                            if (item.patches.isNotEmpty()) {
                                Spacer(Modifier.size(ZhupiSpacing.xs))
                                Text(text = "›", fontSize = 13.sp, color = ZhupiText3)
                            }
                        }
                    }
                    selectedDiffItem?.let { diffItem ->
                        @OptIn(ExperimentalMaterial3Api::class)
                        ModalBottomSheet(
                            onDismissRequest = { selectedDiffItem = null },
                            containerColor = cn.zhupi.android.app.ui.theme.ZhupiBgElevated,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 520.dp)
                                    .padding(horizontal = ZhupiSpacing.lg)
                                    .padding(bottom = ZhupiSpacing.xl),
                                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                            ) {
                                Text(
                                    text = diffItem.path,
                                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace),
                                    color = ZhupiText,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState()),
                                ) {
                                    cn.zhupi.android.app.ui.screen.DiffLineList(lines = diffItem.patches)
                                }
                            }
                        }
                    }
                    if (items.orEmpty().isEmpty()) {
                        Text(
                            text = stringResource(R.string.change_detail_missing),
                            fontSize = 12.sp,
                            color = ZhupiText3,
                        )
                    }
                }
                else -> Unit
            }
        }
    }
}
