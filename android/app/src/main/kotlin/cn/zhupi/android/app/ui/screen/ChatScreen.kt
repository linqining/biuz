package cn.zhupi.android.app.ui.screen

// 会话流（iOS ChatView 连接态直译的对位）。渲染权威规则 = 协议文档 §10.1；
// 降级呈现：交互卡应答、发送失败如实上屏（失败不静默，AGENTS §5-12）。
//
// 结构（自上而下）：
// - 顶栏（返回 + 标题）；
// - 消息流 LazyColumn（weight 1f；key=message.id 增量复用；新行到达滚底）；
// - 读面失败行（last-good 与失败文案共存 §5-12）；
// - **常驻交互卡区**：composer 上方固定（不随消息滚动顶走，AGENTS §6 审批卡可用性口径），
//   **限高 240dp + 内部滚动（三卡统一）**——无界卡 + 键盘会把 chips 物理顶到键盘下
//   （iOS v1.36④ 实证 P0：chip y=513 < 键盘顶、hittable=false，点击从未发出）；
// - composer（错误行 + 协作模式 chip + 输入框 + 发送）；imePadding 承接键盘避让。
//
// 换源重绑：VM 以 store 实例重绑（attach 幂等），surface.epoch 变化即新实例链路。
// 面板呈现：撤焦先行 + 120ms 延迟（openComposerPanel；焦点在场时面板与键盘收起转场
// 互撞被吞 = 真机「点了没反应」根因）。

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import cn.zhupi.android.protocol.PlanPanelSummary
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.LocalAppSession
import cn.zhupi.android.app.ui.LocalAppSettings
import cn.zhupi.android.app.ui.chat.AttachmentFullscreenState
import cn.zhupi.android.app.ui.chat.AttachmentFullscreenHost
import cn.zhupi.android.app.ui.chat.AttachmentStripContext
import cn.zhupi.android.app.ui.chat.ChatMentionHandoffBox
import cn.zhupi.android.app.ui.chat.MessageActionRow
import cn.zhupi.android.app.ui.common.HumanErrorBanner
import cn.zhupi.android.app.ui.common.HumanErrorTranslator
import cn.zhupi.android.app.ui.common.RecoveryActionKind
import cn.zhupi.android.app.ui.common.horizontalEdgeFade
import cn.zhupi.android.app.ui.chat.ChatViewModel
import cn.zhupi.android.app.ui.chat.InteractionActions
import cn.zhupi.android.app.ui.chat.InteractionCard
import cn.zhupi.android.app.ui.chat.MessageRow
import cn.zhupi.android.app.ui.chat.SealStamp
import cn.zhupi.android.app.ui.chat.ModelOptionSection
import cn.zhupi.android.app.ui.chat.ModelRefetchRow
import cn.zhupi.android.app.ui.chat.PendingAttachmentThumb
import cn.zhupi.android.app.ui.chat.QueueBar
import cn.zhupi.android.app.ui.chat.SessionPanelKind
import cn.zhupi.android.app.ui.chat.SessionPanelsSection
import cn.zhupi.android.app.ui.chat.SessionWorkflowTrackView
import cn.zhupi.android.app.ui.chat.ThoughtOptionSection
import cn.zhupi.android.app.ui.chat.freeTextAnswer
import cn.zhupi.android.app.ui.chat.optionAnswer
import cn.zhupi.android.app.ui.chat.permissionAnswer
import cn.zhupi.android.app.ui.chat.permissionAnswerWithFeedback
import cn.zhupi.android.app.ui.chat.planAnswer
import cn.zhupi.android.store.ModelSelectionInfo
import cn.zhupi.android.protocol.ChatMessage
import cn.zhupi.android.protocol.WorkspaceMcpAdmissionState
import cn.zhupi.android.protocol.ToolCall
import cn.zhupi.android.protocol.MessageStatus
import cn.zhupi.android.protocol.TurnWorkStatus
import cn.zhupi.android.app.ui.theme.ZhupiOnSeal
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ctaPress
import cn.zhupi.android.app.ui.theme.pressableScale
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiAccentDim
import androidx.compose.foundation.interaction.MutableInteractionSource
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiBgElevated
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBorderStrong
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiGreen
import cn.zhupi.android.app.ui.theme.ZhupiBlue
import cn.zhupi.android.app.ui.theme.ZhupiBlueDim
import cn.zhupi.android.app.ui.theme.ZhupiOrange
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiTabbarBg
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.app.ui.theme.ZhupiSeal
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 常驻交互卡区限高（三卡统一；iOS v1.36④ maxHeight 240 同口径）。 */
private val INTERACTION_ZONE_MAX_HEIGHT = 240.dp

/**
 * D21 本地检索命中判定（iOS ChatViewModel.filteredMessages :921-928 同构）：正文 +
 * 工具卡目标/输出三面大小写不敏感包含。
 */
fun messageMatchesInChatQuery(message: ChatMessage, query: String): Boolean {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return true
    if (message.text.lowercase().contains(q)) return true
    val call = message.toolCall ?: return false
    return call.target.lowercase().contains(q) ||
        (call.output?.lowercase()?.contains(q) ?: false)
}

/**
 * U-08：会话内搜索保留完整时间线上下文（不过滤非命中行），计算精确命中回合下标序列，
 * 使 `currentHit / totalHits` 与 `↑`/`↓` 跳步目标一一对应。
 */
fun computeInChatSearchMatches(
    turnUnits: List<cn.zhupi.android.app.ui.chat.TurnUnit>,
    query: String,
): List<Int> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return emptyList()
    return buildList {
        turnUnits.forEachIndexed { index, turn ->
            val hit = turn.userMessages.any { messageMatchesInChatQuery(it, trimmed) } ||
                turn.workItems.any { messageMatchesInChatQuery(it, trimmed) }
            if (hit) add(index)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    sessionId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenTaskOutput: () -> Unit = {},
    /** G24「去审核」：切设置 tab 的 MCP 区（web 纯导航同款——不发 RPC）。 */
    onOpenMcpReview: () -> Unit = {},
    /** D21/D22 ⋯「更改」：会话变更集页（显式 sessionId 预设——iOS
     * SessionChangesSheet 同位；Android 等效承载 = 全页 Diff 审查）。 */
    onOpenSessionChanges: () -> Unit = {},
    /** R4 B8 ⋯「文件」（iOS ChatView :577-582 同位）：会话内嵌 sheet 的等效承载 =
     * 全页文件（显式带 sessionId；内嵌 sheet 不做——差异登记 R4 报告）。 */
    onOpenFiles: () -> Unit = {},
    /** R4 B7 ⋯「统一搜索」（iOS ChatView :584-589 同位）：CommandCenter 页导航。 */
    onOpenCommandCenter: () -> Unit = {},
    /** 打开关联会话（fork 新建后打开 / timelineMarker forkNotice 跳父会话）。 */
    onOpenConversation: (String) -> Unit = {},
) {
    val session = LocalAppSession.current
    val appSettings = LocalAppSettings.current
    val showTodosInStream by appSettings.showTodosInStream.collectAsStateWithLifecycle()
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val focusManager: FocusManager = LocalFocusManager.current
    // 输入框聚焦态（ghost hint 触发口径 + U-01 软键盘焦点互斥折叠）
    var composerFocused by remember { androidx.compose.runtime.mutableStateOf(false) }
    var isApprovalInputFocused by remember { androidx.compose.runtime.mutableStateOf(false) }
    var approvalExpandedWhileTyping by remember { androidx.compose.runtime.mutableStateOf(false) }
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(composerFocused, imeVisible) {
        if (!composerFocused || !imeVisible) {
            approvalExpandedWhileTyping = false
        }
    }
    val composerTypingActive = composerFocused && imeVisible && !isApprovalInputFocused
    // D24-A（2026-12-20 走查，小屏 360×640dp + 软键盘；iOS 同轮 D24 同根因）：composer 按
    // 内容定高，键盘占约四成屏高时「待批折叠条 + 横杆 + 176dp 触发候选面板 + 采纳行 +
    // 输入行」超出可用高度——Column 不收缩子项，溢出部分排到键盘之下：**正在打字的输入行
    // 被键盘盖住**（模拟器实拍：只见候选面板、不见输入框）。修法：聚焦打字期间给 composer
    // 封顶 = 根内容高 − composer 顶边（不设保留量：会话内查找条是根列的独立行，会话区压到
    // 0 高也不外溢），内部候选面板取 weight(fill=false) 先收缩内部滚动，输入行恒在键盘上方。
    var rootContentHeightPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var composerTopPx by remember { androidx.compose.runtime.mutableIntStateOf(-1) }
    var messageListHeightPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }

    // VM 宿主 = 路由会话；store 换源（StoreSurface.epoch 换装配世代 → conversation 新实例）
    // 走 attach 重绑（同实例幂等短路）
    val viewModel = remember(sessionId) { ChatViewModel(conversationId = sessionId, scope = scope) }
    var overflowOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
    // D21 顶栏：检索开合 + ⋯ 菜单二段确认/重命名呈现（§5-15 呈现期捕获——确认回调
    // 不回读宿主 @State）+ 菜单写面失败行（重命名/归档拒因如实上屏 §5-12）
    var searchActive by remember { androidx.compose.runtime.mutableStateOf(false) }
    var searchQuery by remember { androidx.compose.runtime.mutableStateOf("") }
    // A-D13（2026-12-20 Android 小屏走查）：查找态激活时系统返回键先退出查找（Android
    // 返回键逐层剥离惯例；与 ✕ 同口径——关闭查找不重置当前滚动位置）。此前无
    // BackHandler，返回键直接落到导航栈：一次返回同时关掉查找并退出整个会话。
    androidx.activity.compose.BackHandler(enabled = searchActive) {
        searchActive = false
        searchQuery = ""
    }
    var renameOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
    var renameText by remember { androidx.compose.runtime.mutableStateOf("") }
    var archivedUndoActive by remember { androidx.compose.runtime.mutableStateOf(false) }
    var menuActionError by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var forkCreatedNotice by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var askInNewSessionMessage by remember { androidx.compose.runtime.mutableStateOf<ChatMessage?>(null) }
    var askQuestionDraft by remember { androidx.compose.runtime.mutableStateOf("") }
    // 036 白板浮层（web 侧栏面板的移动对位；零 RPC 纯客户端——语义见 WhiteboardModel 头注）
    var whiteboardOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
    // G24 MCP 待审核快照 + 本地忽略态（renderer 内存态，web reminderStates 同口径）
    var mcpAdmissionState by remember { androidx.compose.runtime.mutableStateOf<WorkspaceMcpAdmissionState?>(null) }
    var mcpAdmissionDismissed by remember { androidx.compose.runtime.mutableStateOf(false) }
    // G6 待办清单展开 sheet
    var todoSheetOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
    // G15 @ 文件提及面板（Box 内整页覆盖，点选插 @path 回草稿）
    var mentionPickerOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
    val planPanel by viewModel.planPanel.collectAsStateWithLifecycle()
    val latestFileChanges by viewModel.latestFileChanges.collectAsStateWithLifecycle()
    // P-08：监听文件页 / 文件预览页「引用到对话 (@)」回传的提及 token 并直接注入输入框
    val mentionHandoffVersion by ChatMentionHandoffBox.version.collectAsStateWithLifecycle()
    LaunchedEffect(sessionId, mentionHandoffVersion) {
        val tokens = ChatMentionHandoffBox.drain(sessionId)
        if (tokens.isNotEmpty()) {
            var nextDraft = viewModel.draft.value
            tokens.forEach { token ->
                nextDraft = ChatViewModel.appendMentionToken(nextDraft, token)
            }
            viewModel.updateDraft(nextDraft)
        }
    }
    DisposableEffect(sessionId) {
        onDispose { viewModel.detach() } // 离开会话：撤面板/提示行（真退订交 store 租约池）
    }
    LaunchedEffect(surface.conversation) {
        viewModel.attach(surface.conversation)
    }

    val messages by viewModel.messages.collectAsStateWithLifecycle()
    // 首屏装载中（attach→store.messages 返回）：空消息期间区分「加载中」与「会话真空」
    val initialLoading by viewModel.initialLoading.collectAsStateWithLifecycle()
    val loadFailure by viewModel.loadFailure.collectAsStateWithLifecycle()
    // 向上翻页三态（顶部「加载更早消息」行：显隐/在途转圈/失败原文——iOS ChatView :744-770 同构）
    val canLoadOlder by viewModel.canLoadOlder.collectAsStateWithLifecycle()
    val isLoadingOlder by viewModel.isLoadingOlder.collectAsStateWithLifecycle()
    val olderLoadFailure by viewModel.olderLoadFailure.collectAsStateWithLifecycle()
    // 会话投影错误（`control.lastError`；用户报障「执行错误在 app 端无显示」）
    val visibleSessionError by viewModel.visibleSessionError.collectAsStateWithLifecycle()
    val apiRetryState by viewModel.apiRetry.collectAsStateWithLifecycle()
    val pendingInteractions by viewModel.pendingInteractions.collectAsStateWithLifecycle()
    // G24：快照随挂载与交互刷新重读（pendingInteractions 尺寸作失效键——审批流与
    // MCP 准入同属会话面，近似 web 的投影刷新时机）
    LaunchedEffect(pendingInteractions.size) {
        mcpAdmissionState = viewModel.workspaceMcpAdmission()
    }
    // G15 @ 提及面板（全屏 Dialog 承载——点选回调经 updateDraft 插 @"path" 并关面板）
    if (mentionPickerOpen) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { mentionPickerOpen = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = cn.zhupi.android.app.ui.theme.ZhupiBg,
            ) {
                MentionPickerScreen(
                    session = session,
                    onBack = { mentionPickerOpen = false },
                    onPick = { node ->
                        mentionPickerOpen = false
                        val mention = ChatViewModel.buildFileMentionMarkdown(
                            path = node.path,
                            label = node.name,
                            isDirectory = node.isDirectory,
                            workspaceRoot = surface.workspace?.path,
                        )
                        viewModel.updateDraft(
                            ChatViewModel.appendMentionToken(viewModel.draft.value, mention),
                        )
                    },
                    // 插件点选（web plugins 分组对位）：插 `[@名称](plugin://pluginId) `
                    // ——身份只在 destination，裸 @名称 在桌面解析为 subagent 类别不可用
                    // 【实证·上游仓 mentionMarkdown.ts buildPluginMentionMarkdown】
                    onPickPlugin = { entry ->
                        mentionPickerOpen = false
                        val reference = pluginMentionMarkdown(entry.name, entry.pluginId)
                        viewModel.updateDraft(
                            ChatViewModel.appendMentionToken(viewModel.draft.value, reference),
                        )
                    },
                )
            }
        }
    }
    val decidedIds by viewModel.decidedInteractionIds.collectAsStateWithLifecycle()
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    // 3.17.2 输入预测 ghost hint（灰字续写，点按采纳；iOS ComposerBar 05-input-hint 同构）
    val inputHint by viewModel.inputHint.collectAsStateWithLifecycle()
    val sending by viewModel.isSending.collectAsStateWithLifecycle()
    val sendFailureReason by viewModel.sendFailureReason.collectAsStateWithLifecycle()
    val feedbackFailure by viewModel.feedbackFailure.collectAsStateWithLifecycle()
    val slashHint by viewModel.slashHint.collectAsStateWithLifecycle()
    val collabMode by viewModel.collaborationMode.collectAsStateWithLifecycle()
    val collabModeFailure by viewModel.collaborationModeFailure.collectAsStateWithLifecycle()
    val composerPanel by viewModel.composerPanel.collectAsStateWithLifecycle()
    val modelSelection by viewModel.modelSelection.collectAsStateWithLifecycle()
    val thoughtLevels by viewModel.thoughtLevels.collectAsStateWithLifecycle()
    val modelSwitchFailure by viewModel.modelSwitchFailure.collectAsStateWithLifecycle()
    val queueInfoState by viewModel.queueInfo.collectAsStateWithLifecycle()
    val queueActionFailure by viewModel.queueActionFailure.collectAsStateWithLifecycle()
    val activeEditQueueItemId by viewModel.activeEditQueueItemId.collectAsStateWithLifecycle()
    val deliveryMode by viewModel.deliveryMode.collectAsStateWithLifecycle()
    val contextUsage by viewModel.contextUsage.collectAsStateWithLifecycle()
    val isCompacting by viewModel.isCompacting.collectAsStateWithLifecycle()
    val heldConfirmVisible by viewModel.heldConfirmVisible.collectAsStateWithLifecycle()
    var compactConfirmOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
    var searchCursor by remember { androidx.compose.runtime.mutableStateOf(0) }
    // D13a「稍后处理」反馈行（卡片外存活——卡片可能随即被回流撤下；iOS snoozeFeedback 同构）
    val snoozeHint by viewModel.snoozeHint.collectAsStateWithLifecycle()
    // 面板区投影（chips 行数据源）+ 聊天页顶迷你轨道数据源（行自带 workflowActivity）
    val workflowRuns by viewModel.workflowRuns.collectAsStateWithLifecycle()
    val currentConversation by viewModel.currentConversation.collectAsStateWithLifecycle()
    // 会话面板展开态（SessionPanelsSection 绑定；iOS ChatView expandedPanel 同位——
    // 键盘弹出即收起的正向联动在 iOS 由 FocusState 承担，Compose 输入框聚焦不冲突，
    // 面板体自身滚动即收键盘，此处保留显式收起单路径）
    var expandedPanel by remember { mutableStateOf<cn.zhupi.android.app.ui.chat.SessionPanelKind?>(null) }
    // 工作流完成卡产物详情 sheet（点交付物/产物索引行；null = 收起）
    var artifactSheet by remember { mutableStateOf<WorkflowArtifactSheetRequest?>(null) }

    // 待发附件投影（service 是命令式可变对象——版本计数 + 快照读面驱动重组；
    // 提示行镜像随同一版本号重读）
    val uploadsVersion by viewModel.uploadsVersion.collectAsStateWithLifecycle()
    val uploadItems = remember(uploadsVersion) { viewModel.uploadsSnapshot() }
    val uploadHint = remember(uploadsVersion) { viewModel.uploadHint.value }
    val uploadFailureText = remember(uploadsVersion) { viewModel.uploadFailureText() }
    val uploadsBlocksSend = remember(uploadsVersion) { viewModel.uploadsBlocksSend() }

    // 全屏单一宿主状态（图片/视频合流一个位点——v1.32③ 双 cover 遮蔽坑的对位）
    val fullscreenState = remember { AttachmentFullscreenState() }

    // 消息行附件条上下文（store 读面 + 全屏宿主状态；行 refs 空则行内不渲染）
    val attachmentContext = remember(surface.conversation, sessionId, fullscreenState) {
        AttachmentStripContext(
            store = surface.conversation,
            sessionId = sessionId,
            fullscreen = fullscreenState,
        )
    }

    val context = LocalContext.current
    // 附件选择器（filter 含 video：ImageAndVideo——iOS photosPicker
    // matching .any(of: [.images, .videos]) ChatView.swift:1747 同口径）；
    // 多选上限 10 = AttachmentUploadService.MAX_ITEMS（服务端 staged 64MB 预算闸；ZCode v4.2.0）
    val pickAttachments = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            uris.forEach { uri -> readPickedAttachmentInto(context, uri, viewModel) }
        }
    }
    // ＋ 附件来源三通道（iOS AttachmentSourceSheet 同构 2026-11-26「上传不了」真机反馈：
    // 原仅照片选择器单通道，文件类无法上传）——文件走 OpenMultipleDocuments、拍照走
    // TakePicture+FileProvider（cache uri 读回字节入待发）
    var attachSheetOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
    var cameraTarget by remember { androidx.compose.runtime.mutableStateOf<android.net.Uri?>(null) }
    val pickFiles = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            uris.forEach { uri -> readPickedAttachmentInto(context, uri, viewModel) }
        }
    }
    val takePicture = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { ok ->
        val target = cameraTarget
        cameraTarget = null
        if (ok && target != null) {
            scope.launch { readCameraAttachmentInto(context, target, viewModel) }
        }
        // 用户取消不提示（iOS 同口径；读取失败由 readCameraAttachmentInto 如实 hint）
    }

    val listState = rememberLazyListState()
    // 回合分组（web conversationTurnRenderUnits 子集）：已完成回合折叠为工作摘要，
    // 运行中回合保持展开；散行（回显/会话级卡）独立尾单元。
    // U-08：会话内查找保留完整时间线上下文（不再过滤掉非命中消息），仅原位高亮并按命中回合索引精准跳步
    val effectiveSearchQuery = if (searchActive) searchQuery.trim() else ""
    val turnUnits = remember(messages) { cn.zhupi.android.app.ui.chat.TurnGrouping.group(messages) }
    val matchedTurnIndices = remember(turnUnits, effectiveSearchQuery) {
        computeInChatSearchMatches(turnUnits, effectiveSearchQuery)
    }
    val matchedTurnKeys = remember(turnUnits, matchedTurnIndices) {
        matchedTurnIndices.mapNotNullTo(HashSet()) { turnUnits.getOrNull(it)?.key }
    }
    var expandedTurns by remember { androidx.compose.runtime.mutableStateOf(emptySet<String>()) }
    // U-10：进会话默认落底，若存在历史阅读位置则浮现 3.5s「回到上次位置 ↑」胶囊
    val rememberedScrollIndex = remember(sessionId) {
        ChatScrollMemory.load(ChatScrollMemory.key(sessionId))
    }
    var restoreScrollIndex by remember(sessionId) {
        androidx.compose.runtime.mutableStateOf<Int?>(null)
    }
    LaunchedEffect(restoreScrollIndex) {
        if (restoreScrollIndex != null) {
            delay(3_500L)
            restoreScrollIndex = null
        }
    }
    // G9：行高缓存（messageId 键 LRU 4000，会话切换 clear）+ 活尾跟随判定
    //（「冻结史/尾轮」分区移动端等效——用户滚离底部时新行到达不抢滚底；回底钮恢复跟随。
    // 上游 user-scroll-intent 同语义）
    val rowHeightCache = remember(sessionId) { cn.zhupi.android.store.TimelineRowHeightCache() }
    var followingTail by remember(sessionId) { androidx.compose.runtime.mutableStateOf(true) }

    // 新行到达滚底（乐观回显 + 服务端行都走同一投影）；**进入会话首帧自动到最底**
    //（用户裁决 2026-11-26）；用户在史区（非跟随）不抢滚底（G9 活尾判定保留）
    var initialScrollDone by remember(sessionId) {
        androidx.compose.runtime.mutableStateOf(false)
    }
    // 向上翻页 prepend 锚定（iOS loadOlderAnchored :1021-1032 同构）：翻页开始时记
    // 「当前首可见 turn key」，头部插入完成后复位到该 key 的新 index——阅读位置不跳。
    // followingTail（用户在底部）时改锚「滚底」：底部内容未变，直接回底即保位且活尾
    // 判定不翻转（回底钮不闪现）。锚定在途时 size-effect 滚底让位（防双滚互打）。
    var prependAnchorKey by remember(sessionId) {
        androidx.compose.runtime.mutableStateOf<Any?>(null)
    }
    // 调用 loadOlderAnchored **当场**捕获的活尾态（收口决策依据）。不能收口时读
    // followingTail——prepend 窗口内 atTail 派生已被索引位移污染（见上方 atTail 守卫）。
    var prependWasAtTail by remember(sessionId) {
        androidx.compose.runtime.mutableStateOf(false)
    }
    // 视口变矮触发的回底补滚在途标记（A-D5b，见消息流 Box 的 onSizeChanged）
    var tailRepinInFlight by remember(sessionId) {
        androidx.compose.runtime.mutableStateOf(false)
    }
    // U9：距底判定对齐 LazyColumn 真实项数（含顶部 LOAD_OLDER_HEAD_KEY 偏移）并校验末项底边像素贴近视口底
    val headerOffset = if (canLoadOlder) 1 else 0
    val layoutInfo = listState.layoutInfo
    val totalItems = layoutInfo.totalItemsCount
    val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()
    val atTail = turnUnits.isEmpty() ||
        totalItems == 0 ||
        (lastVisible != null &&
            lastVisible.index >= totalItems - 1 &&
            lastVisible.offset + lastVisible.size <= layoutInfo.viewportEndOffset + 48)

    LaunchedEffect(atTail) {
        // 锚定在途（头部插入后、收口前）atTail 会瞬时翻 false——此时**不得**翻转
        // followingTail：收口用 loadOlderAnchored 当场捕获的 prependWasAtTail 决策，
        // 这里若抢先翻 false，收口就走「史区锚行复位」→ 进会话落在历史中部
        //（用户 2026-11-29「点进会话不是默认最底部需要翻页到会话最底部」主因）。
        if (prependAnchorKey != null) return@LaunchedEffect
        // 视口变矮触发的回底补滚在途（见消息流 Box 的 onSizeChanged）：此刻 atTail 的
        // 瞬时 false 是视口收缩造成的、不是用户滚离——不得据此翻 followingTail（否则
        // 「回到底部」钮闪现、补滚落点读作「不在底部」）
        if (tailRepinInFlight) return@LaunchedEffect
        if (atTail && !followingTail) followingTail = true
        if (!atTail && followingTail) followingTail = false
    }
    // 空表锚哨兵（列表无首可见行时仍需占位表达「翻页在途」，与 null=无翻页区分）
    val anchorNone = remember(sessionId) { Any() }
    // 「加载更早」头行 LazyColumn key（锚定排除项；items 的 turn key 不会撞——turn key
    // 是 turnId 派生）
    val LOAD_OLDER_HEAD_KEY = "load-older-head"

    /**
     * **底对齐**滚底（瞬时）：内容最底端贴视口底（iOS `defaultScrollAnchor(.bottom)` 同义；
     * 不用 `scrollToItem(last)`——那是**顶对齐**，末轮比一屏高时落点读作「没到底」）。
     * 实现见顶层 [alignToBottom]（A-D5 根修）；expectedTotal = 当前组合应有的总项数
     * （翻页头行 + turn 数），用于等布局追上组合后再取几何。
     */
    suspend fun androidx.compose.foundation.lazy.LazyListState.scrollToBottomAligned() {
        alignToBottom(animated = false, expectedTotal = headerOffset + turnUnits.size)
    }

    /** [scrollToBottomAligned] 的动画版（新行到达跟随时用；对齐语义相同）。 */
    suspend fun androidx.compose.foundation.lazy.LazyListState.animateScrollToBottomAligned() {
        alignToBottom(animated = true, expectedTotal = headerOffset + turnUnits.size)
    }

    fun loadOlderAnchored() {
        if (prependAnchorKey != null) return
        prependWasAtTail = followingTail
        scope.launch {
            // 锚 = 首可见 **turn** 行（排除「加载更早」头行自身 key——它不在 turnUnits，
            // 锚到它会让复位落空走回底兜底）
            prependAnchorKey = listState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.key != LOAD_OLDER_HEAD_KEY }?.key ?: anchorNone
            runCatching { viewModel.loadOlder() }
        }
    }
    LaunchedEffect(prependAnchorKey, turnUnits, isLoadingOlder) {
        val key = prependAnchorKey ?: return@LaunchedEffect
        // 在途 = 头部尚未插入：等 fetch 完成（本 effect 随 isLoadingOlder/turnUnits 重启）
        if (isLoadingOlder) return@LaunchedEffect
        if (key === anchorNone || turnUnits.isEmpty()) {
            prependAnchorKey = null
            return@LaunchedEffect
        }
        // 决策依据 = loadOlderAnchored 当场捕获的 prependWasAtTail（不是现在的
        // followingTail——prepend 窗口内它可能已被索引位移污染）
        val wasAtTail = prependWasAtTail
        val index = turnUnits.indexOfFirst { it.key == key }
        when {
            // 锚行已被挤出窗口外（异常兜底）：直接回底
            index < 0 -> listState.scrollToBottomAligned()
            // 底部翻页：内容未变，回底保位（瞬时，不动画——头部插入后逐项动画会闪）
            wasAtTail -> listState.scrollToBottomAligned()
            // 史区翻页：锚行新 index 复位（U9：补算顶部 LOAD_OLDER_HEAD_KEY 偏移）
            index >= 0 -> listState.scrollToItem(index + headerOffset)
        }
        prependAnchorKey = null
    }
    // U9：同回合内流式文本/工具输出增长时也触发自动跟随滚底（不仅看 turnUnits.size）
    val tailFollowSignature = remember(turnUnits, messages) {
        val last = messages.lastOrNull()
        val lastMetric = last?.let {
            it.id.hashCode() * 31 +
                it.text.length +
                (it.toolCall?.output?.length ?: 0) +
                (it.thinking?.text?.length ?: 0)
        } ?: 0
        Triple(turnUnits.size, messages.size, lastMetric)
    }
    LaunchedEffect(tailFollowSignature) {
        if (turnUnits.isEmpty()) return@LaunchedEffect
        if (!initialScrollDone) {
            initialScrollDone = true
            listState.scrollToBottomAligned()
            if (rememberedScrollIndex != null && rememberedScrollIndex in 0 until turnUnits.lastIndex) {
                restoreScrollIndex = rememberedScrollIndex
            }
            return@LaunchedEffect
        }
        if (!followingTail) return@LaunchedEffect
        // 头部插入锚定中：位置由锚定收口（防「锚定 + 滚底」双滚互打）
        if (prependAnchorKey != null) return@LaunchedEffect
        listState.animateScrollToBottomAligned()
    }
    // 「最近 ~200 条先行」首帧后补一页（用户裁决 2026-11-26）：首帧 = 订阅快照尾窗
    // （wire 恒 ≤60 行【实证·上游仓 snapshotTailWindowRows=60】），立即上屏；此处后台
    // 补拉一页 rowsRange（limit≤200）凑满 ~200 行档。走 loadOlderAnchored 单路径
    // （锚定保位：底部态瞬时回底 / 史区态锚 key 复位）。每会话一次，此后交给上翻逐页。
    var olderPrefillDone by remember(sessionId) {
        androidx.compose.runtime.mutableStateOf(false)
    }
    LaunchedEffect(initialLoading, canLoadOlder) {
        if (!initialLoading && canLoadOlder && !olderPrefillDone && !searchActive) {
            olderPrefillDone = true
            loadOlderAnchored()
        }
    }
    DisposableEffect(sessionId) {
        onDispose {
            val memKey = ChatScrollMemory.key(sessionId)
            if (turnUnits.isNotEmpty() && !followingTail) {
                ChatScrollMemory.save(
                    key = memKey,
                    itemIndex = (listState.firstVisibleItemIndex - headerOffset).coerceAtLeast(0),
                )
            } else {
                ChatScrollMemory.clearKey(memKey)
            }
        }
    }
    // G6 待办清单展开 sheet（web PlanStatusSection 全量渲染同构）
    if (todoSheetOpen) {
        val plan = planPanel
        if (plan != null) {
            ModalBottomSheet(
                onDismissRequest = { todoSheetOpen = false },
                containerColor = ZhupiBgElevated,
            ) {
                TodoListSheetContent(
                    plan = plan,
                    onDismiss = { todoSheetOpen = false },
                )
            }
        }
    }

    // D21 ⋯「重命名」（iOS alert :281-294 同构：呈现期捕获——确认回调只消费
    // renameText 快照，不回读宿主 @State；新名称同步到桌面端任务列表）
    if (renameOpen) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { renameOpen = false },
            title = { Text(stringResource(R.string.chat_rename_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
                    BasicTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        textStyle = TextStyle(fontSize = 14.sp, color = ZhupiText),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ZhupiBgInput, ZhupiRadius.small)
                            .padding(ZhupiSpacing.sm)
                            .testTag("05-rename-field"),
                        decorationBox = { inner ->
                            if (renameText.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.chat_rename_placeholder),
                                    fontSize = 14.sp,
                                    color = ZhupiText3,
                                )
                            }
                            inner()
                        },
                    )
                    Text(
                        text = stringResource(R.string.chat_rename_message),
                        fontSize = 11.sp,
                        color = ZhupiText3,
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        // §5-15：先取快照再关弹层；执行在回调外单路径。
                        // 演示态（Empty*Store）写面不可达——如实提示不发（§5-13）
                        val newTitle = renameText
                        renameOpen = false
                        val store = surface.conversation
                        if (!viewModel.isReadOnly) {
                            menuActionError =
                                context.getString(R.string.chat_menu_unavailable)
                        } else {
                            scope.launch {
                                store.renameConversation(
                                    title = newTitle,
                                    conversationId = sessionId,
                                )
                                val failure = store.lastTaskWriteFailureText()
                                menuActionError = failure.takeIf { it.isNotBlank() }
                            }
                        }
                    },
                    modifier = Modifier.testTag("05-rename-save"),
                ) {
                    Text(
                        text = stringResource(R.string.chat_rename_save),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ZhupiAccent,
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { renameOpen = false },
                    modifier = Modifier.testTag("05-rename-cancel"),
                ) {
                    Text(
                        text = stringResource(R.string.chat_rename_cancel),
                        fontSize = 14.sp,
                        color = ZhupiText2,
                    )
                }
            },
        )
    }
    androidx.compose.runtime.LaunchedEffect(archivedUndoActive) {
        if (archivedUndoActive) {
            kotlinx.coroutines.delay(4_000)
            archivedUndoActive = false
        }
    }
    // P-12：原生语音听写启动器（RecognizerIntent.ACTION_RECOGNIZE_SPEECH，无需桌面语音 RPC）
    val speechLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()?.trim().orEmpty()
            if (spoken.isNotEmpty()) {
                val cur = viewModel.draft.value
                val next = if (cur.isBlank()) spoken else "${cur.trimEnd()} $spoken"
                viewModel.updateDraft(next)
            }
        }
    }

    // 交互卡应答（A-3 对象分形；失败/未知态由卡内错误行如实呈现不撤卡）
    val actions = remember(viewModel) {
        InteractionActions(
            onPermissionOption = { interaction, optionId, feedback ->
                viewModel.resolveInteraction(
                    interaction,
                    permissionAnswerWithFeedback(optionId, feedback),
                )
            },
            onPlanAction = { interaction, action, feedback ->
                viewModel.resolveInteraction(
                    interaction,
                    planAnswer(action, feedback, interaction.questions.firstOrNull()?.question),
                )
            },
            onQuestionFreeText = { interaction, text ->
                viewModel.resolveInteraction(interaction, freeTextAnswer(text))
            },
            onQuestionOption = { interaction, option ->
                viewModel.resolveInteraction(interaction, optionAnswer(option.id))
            },
            onQuestionAnswer = { interaction, answer ->
                viewModel.resolveInteraction(interaction, answer)
            },
            onHookTrust = { interaction, itemIds ->
                viewModel.respondHookReview(interaction, itemIds)
            },
            onSnooze = { interaction ->
                viewModel.snoozeInteraction(interaction)
            },
            isSnoozeUnsupported = { viewModel.snoozeUnsupported.value },
            onDismissInteractionLocally = { interaction ->
                viewModel.dismissInteractionLocally(interaction)
            },
        )
    }
    // 盖章停驻（motion-spec）：权威成功后卡留 700ms 供落印——投影已撤但停驻未满
    // 的卡由 stampHolds 本地副本顶住，期满 VM 摘除并入账 decidedIds 收卡
    val stampHolds by viewModel.stampHolds.collectAsStateWithLifecycle()
    val visibleInteractions = remember(pendingInteractions, decidedIds, stampHolds) {
        pendingInteractions.filter { it.id !in decidedIds } +
            stampHolds.values.map { it.interaction }
                .filter { hold -> pendingInteractions.none { it.id == hold.id } }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(cn.zhupi.android.app.ui.theme.ZhupiBg)
            .statusBarsPadding()
            .imePadding() // 键盘避让：composer 与其上方 chips/交互卡整体升到键盘上方
            .onSizeChanged { rootContentHeightPx = it.height }, // D24-A composer 封顶的根内容高
    ) {
        // MARK: 顶栏（U-01 + P-07 瘦身：去掉左侧装饰机器人图标与顶栏拥挤按钮，
        // 中区 weight(1f) 展示 6dp 状态点 + 单行会话标题 + 可选项目副标题；
        // 右侧仅保留常驻「更改」胶囊（有改动时显示 +N/-M）与「⋯」更多菜单）
        val headerConversation = currentConversation
        val projectSubtitle = remember(headerConversation?.directory, surface.workspace?.path) {
            val rawDir = headerConversation?.directory?.takeIf { it.isNotBlank() }
                ?: surface.workspace?.path.orEmpty()
            rawDir.trimEnd('/', '\\')
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .takeIf { it.isNotBlank() }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .background(ZhupiBg)
                .padding(horizontal = ZhupiSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.sizeIn(minWidth = 44.dp, minHeight = 44.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_back),
                    contentDescription = stringResource(R.string.chat_back),
                    tint = ZhupiText,
                )
            }
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.tiny),
            ) {
                when {
                    headerConversation?.isFailed == true -> Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(ZhupiRed, CircleShape)
                            .testTag("05-chat-failed-dot"),
                    )
                    headerConversation?.isRunning == true -> HeartbeatOnlineDot(
                        isOnline = true,
                        modifier = Modifier.testTag("05-chat-running-pill"),
                    )
                    else -> Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(ZhupiBorderStrong, CircleShape),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = headerConversation?.title?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.chat_title),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ZhupiText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("05-chat-title"),
                    )
                    if (projectSubtitle != null) {
                        Text(
                            text = projectSubtitle,
                            fontSize = 11.sp,
                            color = ZhupiText3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            // P-07：常驻「更改」入口（有变更显示 +N/-M 或文件计数，无变更显示「更改」；热区 ≥ 44×44dp）
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(ZhupiRadius.small)
                    .clickable { onOpenSessionChanges() }
                    .testTag("05-act-changes"),
            ) {
                Row(
                    modifier = Modifier
                        .height(30.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(ZhupiBgCard)
                        .border(1.dp, ZhupiBorder, RoundedCornerShape(999.dp))
                        .padding(horizontal = ZhupiSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xxs),
                ) {
                    val changes = latestFileChanges
                    if (changes != null && !changes.reverted && !changes.discontinuous &&
                        (changes.additions > 0 || changes.deletions > 0)
                    ) {
                        if (changes.additions > 0) {
                            Text(
                                text = "+${changes.additions}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = ZhupiGreen,
                            )
                        }
                        if (changes.deletions > 0) {
                            Text(
                                text = "-${changes.deletions}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = ZhupiRed,
                            )
                        }
                    } else if (changes != null && changes.files > 0) {
                        Text(
                            text = "${stringResource(R.string.chat_topbar_changes)} ${changes.files}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = ZhupiText2,
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.chat_topbar_changes),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = ZhupiText2,
                        )
                    }
                }
            }
            Box {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable { overflowOpen = true }
                        .testTag("05-chat-overflow"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MoreHoriz,
                        contentDescription = null,
                        tint = ZhupiText2,
                        modifier = Modifier.size(20.dp),
                    )
                }
                androidx.compose.material3.DropdownMenu(
                    expanded = overflowOpen,
                    onDismissRequest = { overflowOpen = false },
                ) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_menu_search)) },
                        onClick = {
                            overflowOpen = false
                            searchActive = true
                            scope.launch {
                                runCatching { surface.conversation.loadOlder(sessionId) }
                            }
                        },
                        modifier = Modifier
                            .sizeIn(minHeight = 44.dp)
                            .testTag("05-act-search"),
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_menu_files)) },
                        onClick = {
                            overflowOpen = false
                            onOpenFiles()
                        },
                        modifier = Modifier
                            .sizeIn(minHeight = 44.dp)
                            .testTag("05-menu-files"),
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_menu_changes)) },
                        onClick = {
                            overflowOpen = false
                            onOpenSessionChanges()
                        },
                        modifier = Modifier
                            .sizeIn(minHeight = 44.dp)
                            .testTag("05-menu-changes"),
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.task_output_title)) },
                        onClick = {
                            overflowOpen = false
                            onOpenTaskOutput()
                        },
                        modifier = Modifier
                            .sizeIn(minHeight = 44.dp)
                            .testTag("05-menu-task-output"),
                    )
                    androidx.compose.material3.HorizontalDivider(color = ZhupiBorder)
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_menu_rename)) },
                        onClick = {
                            overflowOpen = false
                            renameText = currentConversation?.title.orEmpty()
                            renameOpen = true
                        },
                        modifier = Modifier
                            .sizeIn(minHeight = 44.dp)
                            .testTag("05-menu-rename"),
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.row_action_mark_unread)) },
                        onClick = {
                            overflowOpen = false
                            scope.launch {
                                menuActionError = null
                                runCatching { surface.conversation.markUnread(sessionId) }
                                val failure = surface.conversation.lastTaskWriteFailureText()
                                if (failure.isNotEmpty()) menuActionError = failure
                            }
                        },
                        modifier = Modifier
                            .sizeIn(minHeight = 44.dp)
                            .testTag("05-menu-mark-unread"),
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_menu_archive)) },
                        onClick = {
                            overflowOpen = false
                            val store = surface.conversation
                            if (!viewModel.isReadOnly) {
                                menuActionError = context.getString(R.string.chat_menu_unavailable)
                            } else {
                                scope.launch {
                                    menuActionError = null
                                    store.setArchived(archived = true, conversationId = sessionId)
                                    val failure = store.lastArchiveFailureText()
                                    if (failure.isBlank()) {
                                        archivedUndoActive = true
                                    } else {
                                        menuActionError = failure
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .sizeIn(minHeight = 44.dp)
                            .testTag("05-menu-archive"),
                    )
                }
            }
        }
        HorizontalDivider(color = ZhupiBorder)
        if (currentConversation?.isRunning == true) {
            LinearProgressIndicator(
                color = ZhupiBlue,
                trackColor = ZhupiBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
            )
        }

        // U-08 会话内查找条（不隐藏非命中上下文，原位高亮 + 精确 currentHit/totalHits 跳步，关闭保位）
        if (searchActive) {
            val trimmedQuery = searchQuery.trim()
            val totalHits = matchedTurnIndices.size
            val clampedHitCursor = if (totalHits == 0) 0 else searchCursor.coerceIn(0, totalHits - 1)
            LaunchedEffect(trimmedQuery) {
                searchCursor = 0
                if (trimmedQuery.isNotEmpty() && matchedTurnIndices.isNotEmpty()) {
                    followingTail = false
                    listState.animateScrollToItem(headerOffset + matchedTurnIndices[0])
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xs)
                    .clip(RoundedCornerShape(999.dp))
                    .background(ZhupiBgInput)
                    .padding(start = ZhupiSpacing.md, end = ZhupiSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = ZhupiText3,
                    modifier = Modifier.size(15.dp),
                )
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    textStyle = TextStyle(fontSize = 14.sp, color = ZhupiText),
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = ZhupiSpacing.xs)
                        .testTag("05-search-messages"),
                    decorationBox = { inner ->
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = stringResource(R.string.chat_search_placeholder),
                                fontSize = 14.sp,
                                color = ZhupiText3,
                            )
                        }
                        inner()
                    },
                )
                Text(
                    text = when {
                        trimmedQuery.isEmpty() -> pluralStringResource(R.plurals.chat_search_hits_pl, 0, 0)
                        totalHits == 0 -> stringResource(R.string.chat_search_zero_counter)
                        else -> stringResource(R.string.chat_search_counter_fmt, clampedHitCursor + 1, totalHits)
                    },
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (totalHits > 0) ZhupiAccent else ZhupiText3,
                    modifier = Modifier.testTag("05-search-hit-count"),
                )
                if (trimmedQuery.isNotEmpty() && totalHits > 0) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                            .clip(ZhupiRadius.small)
                            .clickable {
                                val prev = (clampedHitCursor - 1 + totalHits) % totalHits
                                searchCursor = prev
                                followingTail = false
                                scope.launch {
                                    listState.animateScrollToItem(headerOffset + matchedTurnIndices[prev])
                                }
                            }
                            .testTag("05-search-prev"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.KeyboardArrowUp,
                            contentDescription = null,
                            tint = ZhupiText2,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                            .clip(ZhupiRadius.small)
                            .clickable {
                                val next = (clampedHitCursor + 1) % totalHits
                                searchCursor = next
                                followingTail = false
                                scope.launch {
                                    listState.animateScrollToItem(headerOffset + matchedTurnIndices[next])
                                }
                            }
                            .testTag("05-search-next"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.KeyboardArrowDown,
                            contentDescription = null,
                            tint = ZhupiText2,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable {
                            // U-08：关闭会话内查找不重置当前滚动位置
                            searchActive = false
                            searchQuery = ""
                        }
                        .testTag("05-search-close"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = ZhupiText3,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        val isDeveloperMode = LocalAppSettings.current.effectiveDeveloperMode
        val isEnglishLocale = remember {
            java.util.Locale.getDefault().language.startsWith("en", ignoreCase = true)
        }
        menuActionError?.let { error ->
            val pres = remember(error, isDeveloperMode, isEnglishLocale) {
                HumanErrorTranslator.translate(error, developerMode = isDeveloperMode, isEnglish = isEnglishLocale)
            }
            HumanErrorBanner(
                presentation = pres,
                onDismiss = { menuActionError = null },
                isWarning = true,
                modifier = Modifier
                    .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xxs),
                bannerTag = "05-menu-action-error",
            )
        }

        // G24 工作区 MCP 待审核指示条（热区 ≥ 44dp）
        val mcpAdmission = mcpAdmissionState
        if (mcpAdmission != null && mcpAdmission.pendingCount > 0 && !mcpAdmissionDismissed) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(bottom = ZhupiSpacing.xs)
                    .clip(ZhupiRadius.medium)
                    .background(ZhupiBgElevated)
                    .border(1.dp, ZhupiOrange.copy(alpha = ZhupiAlpha.subtle), ZhupiRadius.medium)
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs)
                    .testTag("05-mcp-pending-banner"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Extension,
                    contentDescription = null,
                    tint = ZhupiOrange,
                    modifier = Modifier.size(16.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.chat_mcp_banner_title),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ZhupiText,
                    )
                    Text(
                        text = if (mcpAdmission.pendingCount == 1) {
                            stringResource(R.string.chat_mcp_pending_one)
                        } else {
                            pluralStringResource(R.plurals.chat_mcp_pending_n_pl, mcpAdmission.pendingCount, mcpAdmission.pendingCount)
                        },
                        fontSize = 11.sp,
                        color = ZhupiText3,
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable { onOpenMcpReview() }
                        .padding(horizontal = ZhupiSpacing.sm)
                        .testTag("05-mcp-banner-review"),
                ) {
                    Text(
                        text = stringResource(R.string.chat_mcp_banner_review),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ZhupiSeal,
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable { mcpAdmissionDismissed = true }
                        .testTag("05-mcp-banner-dismiss"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = ZhupiText3,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        forkCreatedNotice?.let { createdId ->
            LaunchedEffect(createdId) {
                delay(6_000)
                if (forkCreatedNotice == createdId) forkCreatedNotice = null
            }
            val forkPres = remember(createdId, isDeveloperMode, isEnglishLocale) {
                HumanErrorTranslator.translateForkNotice(
                    sessionId = createdId,
                    developerMode = isDeveloperMode,
                    isEnglish = isEnglishLocale,
                )
            }
            HumanErrorBanner(
                presentation = forkPres,
                onAction = {
                    forkCreatedNotice = null
                    onOpenConversation(createdId)
                },
                onDismiss = { forkCreatedNotice = null },
                modifier = Modifier
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(bottom = ZhupiSpacing.xs),
                bannerTag = "05-fork-notice",
                actionTag = "05-fork-open",
            )
        }

        // U-01：工作流三重指示归一为单行 32dp 面板胶囊条；主输入框弹起软键盘时自动收起腾出阅读视口
        if (!composerTypingActive) {
            SessionPanelsSection(
                viewModel = viewModel,
                expanded = expandedPanel,
                onExpandedChange = { expandedPanel = it },
                onOpenChanges = null,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(bottom = ZhupiSpacing.xs),
            )
        }

        // 单条消息渲染（回合区块与会话级散行共用）
        val renderMessage: @Composable (ChatMessage, Boolean) -> Unit = { message, isLatestAssistant ->
            MessageRow(
                message = message,
                // 工作流完成卡四格 join（活投影按 runId 对位；冷恢复 run 被淘汰 = 三格
                // 「—」桌面同口径）+ ⤢ 门控（仅卡对应 run 是面板当前 run 时接线）
                workflowCompletionRun = message.workflowCompletion?.let { card ->
                    workflowRuns.firstOrNull {
                        (it.workId ?: it.id) == card.runId || it.id == card.runId
                    }
                },
                onOpenWorkflowRun = message.workflowCompletion?.let { card ->
                    viewModel.workflowRun
                        ?.takeIf { (it.workId ?: it.id) == card.runId }
                        ?.let { { expandedPanel = cn.zhupi.android.app.ui.chat.SessionPanelKind.Workflow } }
                },
                onOpenWorkflowArtifact = { card, artifact ->
                    artifactSheet = WorkflowArtifactSheetRequest(card = card, artifact = artifact)
                },
                onRetryToolCall = { origin: ChatMessage, call: ToolCall ->
                    // G-015：retryTurn 经 store；rowId 来自行合成 id（"row-<n>"），
                    // entityId 由卡片渲染门槛保证在场（无游标 store 拒发如实反馈）
                    scope.launch {
                        val rowId = origin.id.removePrefix("row-").toIntOrNull()
                            ?: return@launch
                        viewModel.attachedStore?.retryTurn(
                            conversationId = viewModel.conversationId,
                            rowId = rowId,
                            entityId = call.entityId,
                        )
                    }
                },
                // P1-3 编辑重发（null 回调 = 未接线不渲染入口；未连接态 store 返回
                // null → VM 判 Undelivered 如实提示，禁假成功）
                onEditResend = { origin: ChatMessage, newText: String ->
                    viewModel.editUserQuery(origin, newText)
                },
                // G-014 附件条（refs 空的行内部自行不渲染；全屏经单一宿主）
                attachmentContext = attachmentContext,
                // P-020 行级反馈（赞/踩/取消）：onFeedback 接线 → MessageActionRow
                // 渲染入口（MessageActionRow 内部 canFeedback 门槛控制显示——
                // rowKind=assistantText 且 entityId 在场才渲染）
                onFeedback = { origin: ChatMessage, value: Boolean? ->
                    scope.launch { viewModel.setAssistantFeedback(origin, value) }
                },
                // 消息动作「Fork」（web 同入口）：横幅直跳新会话（失败原因落常驻错误行）
                onFork = {
                    scope.launch {
                        val rowId = message.id.removePrefix("row-").toIntOrNull()
                        viewModel.forkConversation(rowId = rowId, entityId = message.entityId)?.let { newId ->
                            forkCreatedNotice = newId
                        }
                    }
                },
                // Read 类工具卡按路径拉图（file.readMediaPreview；2026-11-27）
                fileStore = surface.file,
                isLatestAssistantInTurn = isLatestAssistant,
                // 动作行 defer（web deferAssistantActions）：轮内一律不在正文下渲染，
                // 由 TurnSection 在回合末尾统一渲染（文件变更条之后）
                deferActions = true,
                // 轮维度文件变更明细（conversationFileChangesV4；变更条点开拉取）——
                // 游标由变更条自带（turnHeader rowId/entityId），store 拼信封与水位
                onLoadTurnFileChanges = (viewModel.attachedStore
                    as? cn.zhupi.android.store.RemoteConversationStore)?.let { store ->
                    return@let {
                        val changes = message.turnChanges
                        val rowId = changes?.targetRowId
                        val entityId = changes?.targetEntityId
                        if (rowId == null || entityId == null) {
                            emptyList()
                        } else {
                            store.turnFileChanges(
                                sessionId = viewModel.conversationId,
                                targetRowId = rowId,
                                targetEntityId = entityId,
                            )
                        }
                    }
                },
                highlightQuery = effectiveSearchQuery,
                onOpenParentSession = onOpenConversation,
                onQuoteToComposer = { origin ->
                    viewModel.quoteToComposer(origin)
                },
                onAskInNewSession = { origin ->
                    askQuestionDraft = ""
                    askInNewSessionMessage = origin
                },
                showTodosInStream = showTodosInStream,
            )
        }

        // MARK: 消息流（Box 承载列表 + G9 回底浮动钮 overlay）
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { size ->
                    // A-D5b：视口变矮（审批卡区出现 / 键盘弹起 / composer 封顶）时，贴底
                    // 阅读者要跟着贴回底——否则最新内容被挤出视口，只剩「回到底部」钮
                    // （小屏 + 待批卡 / 键盘弹起实拍）。onSizeChanged 在布局期回调，此刻
                    // followingTail 还是尺寸变化**前**的值，正是「用户是否在贴底阅读」的依据。
                    if (initialScrollDone && followingTail && messageListHeightPx > 0 &&
                        size.height != messageListHeightPx && !tailRepinInFlight
                    ) {
                        tailRepinInFlight = true
                        scope.launch {
                            runCatching { listState.scrollToBottomAligned() }
                            tailRepinInFlight = false
                            followingTail = listState.isAtTailNow()
                        }
                    }
                    messageListHeightPx = size.height // D24-A composer 封顶基数
                },
        ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = ZhupiSpacing.lg,
                vertical = ZhupiSpacing.sm,
            ),
            // 短会话内容贴底（2026-12-21 渲染走查；iOS ChatView `.defaultScrollAnchor(.bottom)`
            // 同构）：内容装不满视口时按聊天惯例靠底排布——此前三行短会话顶头起排、下方
            // 整屏空白；内容超出视口时 alignment 不参与（仍是自顶顺序布局 + 滚动）。
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.md, Alignment.Bottom),
        ) {
            // 向上翻页头行（iOS ChatView :744-770 同构：点击加载 + 滚顶自动加载）。
            // 有更早历史才渲染；无更早（firstRowId 已到顶 / loadOlder 探测回收）隐藏
            // 不形成循环；锚定选首可见 **turn** key（排除本行自身 key，防锚到非行项）。
            if (canLoadOlder) {
                item(key = LOAD_OLDER_HEAD_KEY) {
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { loadOlderAnchored() }
                                .padding(vertical = ZhupiSpacing.sm)
                                .testTag("05-act-load-older"),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (isLoadingOlder) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 2.dp,
                                    color = ZhupiText3,
                                )
                            } else {
                                Text(
                                    text = "↑",
                                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                                    color = cn.zhupi.android.app.ui.theme.ZhupiAccent,
                                )
                            }
                            Text(
                                text = stringResource(R.string.chat_load_older),
                                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                                color = cn.zhupi.android.app.ui.theme.ZhupiAccent,
                                modifier = Modifier.padding(start = ZhupiSpacing.xs),
                            )
                        }
                        // 翻页失败原文（失败 ≠ 没有更早：入口保留供再试，§5-12）
                        olderLoadFailure?.let { failure ->
                            Text(
                                text = failure,
                                style = TextStyle(fontSize = 11.sp),
                                color = cn.zhupi.android.app.ui.theme.ZhupiOrange,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = ZhupiSpacing.xs)
                                    .testTag("05-older-failure-text"),
                            )
                        }
                    }
                    // 滚顶自动加载：本行进入组合即拉下一页（与点击共用 loadOlderAnchored；
                    // 在途由 VM isLoadingOlder 单飞防重入——iOS onAppear 同语义）
                    LaunchedEffect(Unit) {
                        if (!isLoadingOlder) loadOlderAnchored()
                    }
                }
            }
            if (messages.isEmpty() && loadFailure == null && initialLoading) {
                // 首屏装载中（订阅/快照在途；缓存命中瞬时通过不留痕）——与「会话真空」
                // 空态可区分（真机反馈 2026-11-26「加载慢」：此前误显空态文案）
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = ZhupiSpacing.offsetLg)
                            .testTag("05-messages-loading"),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = ZhupiText3,
                        )
                        Text(
                            text = stringResource(R.string.chat_initial_loading),
                            style = TextStyle(fontSize = 12.sp),
                            color = ZhupiText3,
                            modifier = Modifier.padding(start = ZhupiSpacing.sm),
                        )
                    }
                }
            } else if (messages.isEmpty() && loadFailure == null) {
                item {
                    Text(
                        text = stringResource(R.string.chat_empty_hint),
                        style = TextStyle(fontSize = 13.sp),
                        color = ZhupiText3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = ZhupiSpacing.offsetLg),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
            items(turnUnits, key = { it.key }) { turn ->
                TurnSection(
                    turn = turn,
                    // U-08：搜索激活时仅自动展开命中的回合，既保留完整时间线又不把无关回合全部撑开
                    expanded = (turn.key in expandedTurns) ||
                        (effectiveSearchQuery.isNotEmpty() && turn.key in matchedTurnKeys),
                    onToggleWork = {
                        expandedTurns = if (turn.key in expandedTurns) {
                            expandedTurns - turn.key
                        } else {
                            expandedTurns + turn.key
                        }
                    },
                    // 工时行只挂末轮（用户 2026-11-29「只要在末尾增加进行中就行，
                    // 中间不用加」）——散行（turn-loose）不算末轮
                    isLastTurn = turn.key == turnUnits.lastOrNull()?.key,
                    onFeedback = { origin: ChatMessage, value: Boolean? ->
                        scope.launch { viewModel.setAssistantFeedback(origin, value) }
                    },
                    onForkMessage = { origin ->
                        scope.launch {
                            val rowId = origin.id.removePrefix("row-").toIntOrNull()
                            viewModel.forkConversation(rowId = rowId, entityId = origin.entityId)?.let { newId ->
                                forkCreatedNotice = newId
                            }
                        }
                    },
                    onLoadCollapsedTurnChanges = (viewModel.attachedStore
                        as? cn.zhupi.android.store.RemoteConversationStore).let { store ->
                        if (store == null) {
                            null
                        } else {
                            val loader: suspend (cn.zhupi.android.protocol.TurnFileChanges) -> List<cn.zhupi.android.protocol.TurnFileChangeItem> = { changes ->
                                val rowId = changes.targetRowId
                                val entityId = changes.targetEntityId
                                if (rowId == null || entityId == null) {
                                    emptyList()
                                } else {
                                    store.turnFileChanges(
                                        sessionId = viewModel.conversationId,
                                        targetRowId = rowId,
                                        targetEntityId = entityId,
                                    )
                                }
                            }
                            loader
                        }
                    },
                    renderMessage = renderMessage,
                )
            }
        }

        // U-11 读面失败人话翻译 + 一键自愈 CTA（热区 ≥ 44dp）
        loadFailure?.let { failure ->
            val loadPres = remember(failure, isDeveloperMode, isEnglishLocale) {
                HumanErrorTranslator.translate(
                    raw = failure,
                    developerMode = isDeveloperMode,
                    isEnglish = isEnglishLocale,
                )
            }
            HumanErrorBanner(
                presentation = loadPres,
                onAction = {
                    scope.launch {
                        runCatching {
                            surface.conversation.triggerResync(viewModel.conversationId)
                        }
                    }
                },
                isWarning = true,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xs),
            )
        }

        // U-10：存在历史阅读滚动记忆时，进会话落底后顶部浮现 3.5s「回到上次位置 ↑」胶囊
        val savedRestoreTarget = restoreScrollIndex
        if (savedRestoreTarget != null && turnUnits.isNotEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = ZhupiSpacing.sm)
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(ZhupiBgElevated)
                    .border(1.dp, ZhupiBorderStrong, RoundedCornerShape(999.dp))
                    .clickable {
                        restoreScrollIndex = null
                        followingTail = false
                        scope.launch {
                            val total = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                            listState.animateScrollToItem((headerOffset + savedRestoreTarget).coerceIn(0, total))
                        }
                    }
                    .padding(horizontal = ZhupiSpacing.md)
                    .testTag("05-act-restore-scroll"),
            ) {
                Text(
                    text = stringResource(R.string.chat_restore_last_scroll),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ZhupiAccent,
                )
            }
        }

        // U-10：底部居中「回到底部」悬浮胶囊（不遮挡右侧用户气泡；运行态保留 ↓ 箭头并搭配 14dp 细进度环）
        if (!followingTail && turnUnits.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = ZhupiSpacing.md)
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(ZhupiBgCard)
                    .border(1.dp, ZhupiBorderStrong, RoundedCornerShape(999.dp))
                    .clickable {
                        followingTail = true
                        scope.launch {
                            listState.animateScrollToBottomAligned()
                        }
                    }
                    .padding(horizontal = ZhupiSpacing.md)
                    .testTag("05-act-back-to-bottom"),
            ) {
                if (currentConversation?.isRunning == true) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 1.5.dp,
                        color = ZhupiAccent,
                    )
                }
                Icon(
                    imageVector = Icons.Outlined.ArrowDownward,
                    contentDescription = stringResource(R.string.chat_scroll_bottom_cd),
                    tint = ZhupiText,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        } // G9 Box 闭合（消息流 + 悬浮胶囊 overlay）

        // MARK: 常驻交互卡区（U-01：主输入框弹起软键盘时自动折叠为 36dp 提醒条，点击收键盘展开批阅）
        if (visibleInteractions.isNotEmpty()) {
            val collapsePendingCards = composerTypingActive && !approvalExpandedWhileTyping
            if (collapsePendingCards) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .sizeIn(minHeight = 44.dp)
                        .clickable {
                            focusManager.clearFocus(force = true)
                            approvalExpandedWhileTyping = true
                        }
                        .padding(horizontal = ZhupiSpacing.lg)
                        .testTag("05-approval-collapsed-bar"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(ZhupiBgElevated)
                            .border(1.dp, ZhupiSeal.copy(alpha = ZhupiAlpha.half), RoundedCornerShape(999.dp))
                            .padding(horizontal = ZhupiSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(ZhupiSeal, CircleShape),
                        )
                        Text(
                            text = if (visibleInteractions.size > 1) {
                                stringResource(R.string.chat_pending_collapsed_count_fmt, visibleInteractions.size)
                            } else {
                                stringResource(R.string.chat_pending_collapsed_reminder)
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiSeal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                val screenHeightDp = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
                // 限高口径与 iOS 对齐（2026-12-20 双端同步）：iOS 会话页底部栈限高取屏高 46%
                // （max(220, H×0.46)），足以整卡容纳最高形态卡（快捷朱批短语条 + 反馈输入行
                // 的权限卡 ~316dp）。Android 此前非聚焦态只给 35%（220–300dp）——单张标准卡
                // 就超限，按钮被挤进内部滚动；现非聚焦态同取 46%（上限 440dp 防平板上整屏）。
                // 聚焦态（键盘在场）维持 48%（240–360dp）。
                val interactionZoneMax = if (isApprovalInputFocused) {
                    (screenHeightDp * 0.48f).dp.coerceIn(240.dp, 360.dp)
                } else {
                    (screenHeightDp * 0.46f).dp.coerceIn(220.dp, 440.dp)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = interactionZoneMax)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = ZhupiSpacing.lg)
                        .padding(bottom = ZhupiSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    visibleInteractions.forEach { interaction ->
                        androidx.compose.runtime.key(interaction.id) {
                            val hold = stampHolds[interaction.id]
                            Box(modifier = Modifier.fillMaxWidth()) {
                                InteractionCard(
                                    interaction = interaction,
                                    actions = actions,
                                    onInputFocusChanged = { focused ->
                                        isApprovalInputFocused = focused
                                    },
                                    isRejected = hold?.approved == false,
                                )
                                // V-09：右侧落款印区（CenterEnd），不居中遮挡公文正文
                                hold?.let {
                                    SealStamp(
                                        approved = it.approved,
                                        modifier = Modifier
                                            .align(Alignment.CenterEnd)
                                            .padding(end = ZhupiSpacing.md),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // D13a「稍后处理」反馈行（3s 自动清除/失败常驻；05-approval-snooze-hint 对位——
        // 卡片可能随即被回流撤下，提示需在卡片之外存活；iOS ChatView :436-445 同构）
        snoozeHint?.let { hint ->
            Text(
                text = when (hint) {
                    ChatViewModel.SnoozeHint.Accepted ->
                        stringResource(R.string.chat_snooze_hint_accepted)
                    is ChatViewModel.SnoozeHint.Failed ->
                        stringResource(
                            R.string.chat_snooze_hint_failed,
                            when (val failure = hint.failure) {
                                is ChatViewModel.InteractionFailure.Rejected -> failure.text
                                ChatViewModel.InteractionFailure.Undelivered ->
                                    stringResource(R.string.chat_decision_undelivered)
                                ChatViewModel.InteractionFailure.UnknownState ->
                                    stringResource(R.string.chat_decision_unknown)
                            },
                        )
                },
                style = TextStyle(fontSize = 11.sp),
                color = ZhupiOrange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(bottom = ZhupiSpacing.xs)
                    .testTag("05-approval-snooze-hint"),
            )
        }

        // MARK: 排队消息条（U-01：审批/提问卡内输入框聚焦时暂隐 QueueBar 与 Composer 腾出软键盘上方空间）
        if (!isApprovalInputFocused) {
            queueInfoState?.let { queue ->
                QueueBar(
                    queue = queue,
                    failureText = queueActionFailure?.let { failure ->
                        when (failure) {
                            is ChatViewModel.QueueActionFailure.Rejected -> failure.text
                            ChatViewModel.QueueActionFailure.Undelivered ->
                                stringResource(R.string.queue_fail_undelivered)
                            ChatViewModel.QueueActionFailure.UnknownState ->
                                stringResource(R.string.queue_fail_unknown)
                        }
                    },
                    onSendNow = { id -> scope.launch { viewModel.sendQueuedNow(id) } },
                    onEditSave = { id, text -> scope.launch { viewModel.editQueueItem(id, text) } },
                    onReorder = { dragged, target ->
                        scope.launch { viewModel.reorderQueueItem(dragged, target) }
                    },
                    onMoveUp = { id -> scope.launch { viewModel.moveQueueItemUp(id) } },
                    onDelete = { id -> scope.launch { viewModel.deleteQueueItem(id) } },
                    onToggleAutoDrain = { enabled -> scope.launch { viewModel.setAutoDrain(enabled) } },
                    onBeginEdit = { id -> scope.launch { viewModel.beginQueueItemEdit(id) } },
                    onCancelEdit = { id -> scope.launch { viewModel.cancelQueueItemEdit(id) } },
                    onReleaseLock = { id -> scope.launch { viewModel.releaseExternalEditLock(id) } },
                    lockOwner = { item -> viewModel.editLockOwner(item) },
                    activeEditItemId = activeEditQueueItemId,
                    forceCollapsed = composerTypingActive,
                )
            }
        }

        // MARK: 会话投影错误横幅（`control.lastError`）
        //
        // **位置对齐 web**：`ConversationComposer.tsx:2938-2950` 把它放在
        // `chat-composer-region` 内、**输入框上方**（独立于输入 surface）——不在消息流
        // 顶部（那样会被滚出视野用户看不到）。注释原文：「仅展示附件错误会漏掉会话级
        // lastError，任务失败后也应在输入框上方显示原因。」
        // 用户报障「执行错误在 app 端无显示」：此前双端从未读这个键。
        visibleSessionError?.let { error ->
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(bottom = ZhupiSpacing.sm),
            ) {
                ChatErrorBannerRow(
                    error = error,
                    onDismiss = { viewModel.dismissSessionError() },
                )
            }
        }
        apiRetryState?.let { retry ->
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(bottom = ZhupiSpacing.sm),
            ) {
                ApiRetryBannerRow(retry = retry)
            }
        }

        // MARK: composer（U-01：审批/提问卡内输入框聚焦时暂隐，确保卡片与批准/拒绝按钮在软键盘上方完整可点）
        if (!isApprovalInputFocused) {
        // D24-A：聚焦打字期间封顶（根内容高 − composer 顶边）——未聚焦/空间充裕时不封顶，
        // 行为与此前逐像素一致
        val composerCap = if (composerTypingActive && rootContentHeightPx > 0 && composerTopPx >= 0) {
            // 封顶基数 = composer 顶边之上的**固定**行（顶栏/查找条/待批折叠条/横幅…）= 顶边
            // 位置 − 消息区高度。消息区是 weight(1f) 弹性项必须扣除：否则封顶随消息区当前
            // 高度漂移，固定点落在「面板压成 0、消息区照旧」而非「面板占满、消息区让位」
            //（模拟器首轮实证：输入行回来了但候选面板不可见）
            val fixedAbove = (composerTopPx - messageListHeightPx).coerceAtLeast(0)
            Modifier.heightIn(
                max = with(LocalDensity.current) { (rootContentHeightPx - fixedAbove).coerceAtLeast(0).toDp() },
            )
        } else {
            Modifier
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords -> composerTopPx = coords.positionInParent().y.roundToInt() }
                .then(composerCap)
                .background(ZhupiTabbarBg),
        ) {
            HorizontalDivider(thickness = 1.dp, color = ZhupiBorder)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(top = ZhupiSpacing.xs, bottom = ZhupiSpacing.md),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
            ) {
            // 发送失败持久错误行（U-11 人话翻译 + 一键自愈 CTA）
            feedbackFailure?.let { text ->
                val fbPres = remember(text, isDeveloperMode, isEnglishLocale) {
                    HumanErrorTranslator.translate(text, developerMode = isDeveloperMode, isEnglish = isEnglishLocale)
                }
                ComposerErrorRow(text = fbPres.humanMessage)
            }
            sendFailureReason?.let { reason ->
                val sendPres = remember(reason, isDeveloperMode, isEnglishLocale) {
                    HumanErrorTranslator.translate(reason, developerMode = isDeveloperMode, isEnglish = isEnglishLocale)
                }
                ComposerErrorRow(
                    text = sendPres.humanMessage,
                    actionLabel = sendPres.actionLabel ?: stringResource(R.string.composer_retry),
                    onAction = {
                        scope.launch {
                            if (sendPres.actionKind == RecoveryActionKind.RESYNC_AND_RETRY) {
                                runCatching { surface.conversation.triggerResync(viewModel.conversationId) }
                            }
                            viewModel.retrySend()
                        }
                    },
                )
            }
            // 协作模式切换失败/未知态常驻错误行（05-composer-mode-fail 同位；禁 3s 闪过）
            collabModeFailure?.let { failure ->
                ComposerErrorRow(
                    text = when (failure) {
                        is ChatViewModel.CollabModeFailure.Rejected ->
                            stringResource(R.string.composer_mode_fail_rejected, failure.text)
                        ChatViewModel.CollabModeFailure.UnknownAckState ->
                            stringResource(R.string.composer_mode_fail_unknown)
                    },
                )
            }
            // 模型/思考切换失败/未知态常驻错误行（05-composer-model-fail 同位；
            // v1.37 口径：失败/未知态常驻，权威成功即清）
            modelSwitchFailure?.let { failure ->
                ComposerErrorRow(
                    text = when (failure) {
                        is ChatViewModel.ModelSwitchFailure.Rejected ->
                            stringResource(R.string.composer_model_fail_rejected, failure.text)
                        ChatViewModel.ModelSwitchFailure.ProviderUnavailable ->
                            stringResource(R.string.composer_model_fail_provider_unavailable)
                        ChatViewModel.ModelSwitchFailure.Undelivered ->
                            stringResource(R.string.composer_model_fail_undelivered)
                        ChatViewModel.ModelSwitchFailure.UnknownAckState ->
                            stringResource(R.string.composer_model_fail_unknown)
                    },
                )
            }
            // 斜杠反馈行（3s 自动清除；Raw = 服务层原文直出）
            slashHint?.let { hint ->
                Text(
                    text = when (hint) {
                        ChatViewModel.SlashHint.PlanBlocked ->
                            stringResource(R.string.slash_plan_blocked)
                        ChatViewModel.SlashHint.PlanSwitched ->
                            stringResource(R.string.slash_plan_switched)
                        is ChatViewModel.SlashHint.Raw -> hint.text
                    },
                    style = TextStyle(fontSize = 12.sp),
                    color = ZhupiText2,
                )
            }
            // P1-1 待发附件条 + 提示/失败原文行（iOS ChatView.swift:1638-1652 同构：
            // 无待发不渲染整行；hint 优先、失败原文次之——「05-attach-hint / 05-attach-fail-hint」
            // 对位锚点；失败原文 = service errorText 直出，禁折叠成笼统文案）
            if (uploadItems.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("05-attach-strip"),
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    uploadItems.forEach { item ->
                        PendingAttachmentThumb(
                            item = item,
                            onRemove = { viewModel.removeAttachment(item.id) },
                            onRetry = { viewModel.retryAttachment(item.id) },
                        )
                    }
                }
            }
            val hintValue = uploadHint
            if (hintValue != null) {
                Text(
                    text = hintValue,
                    style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
                    color = ZhupiOrange,
                    modifier = Modifier.testTag("05-attach-hint"),
                )
            } else if (uploadFailureText != null) {
                Text(
                    text = uploadFailureText ?: "",
                    style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
                    color = ZhupiOrange,
                    modifier = Modifier.testTag("05-attach-fail-hint"),
                )
            }
            // 胶囊栏：[Mode] [Delivery] [Model | brain Thought] [@] [ContextMeter]
            // D30-A（2026-12-20 走查，iOS ChatComposerBar.toolbarRow 同构）：英文态四枚胶囊
            // 占满行宽，末尾「@」被裁成一道弧、小屏整枚不可见且无「可横滑」提示——溢出侧渐隐。
            // A-D17（同日第 10 轮像素复验）：渐隐必须排在 horizontalScroll **外侧**——写在内侧时
            // drawWithContent 的 size 是内容宽，渐隐矩形按内容坐标落在视口之外，两侧都是硬切
            //（此前从未真正渲染过）。
            val chipRowScroll = rememberScrollState()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalEdgeFade(chipRowScroll, ZhupiTabbarBg)
                    .horizontalScroll(chipRowScroll),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModeChip(
                    label = collaborationModeLabel(collabMode),
                    onClick = {
                        viewModel.openComposerPanel(
                            ChatViewModel.ComposerPanelKind.Collaboration,
                        ) {
                            focusManager.clearFocus(force = true)
                        }
                    },
                )
                Spacer(Modifier.size(ZhupiSpacing.sm))
                ModeChip(
                    label = deliveryModeLabel(deliveryMode),
                    onClick = {
                        viewModel.openComposerPanel(ChatViewModel.ComposerPanelKind.Delivery) {
                            focusManager.clearFocus(force = true)
                        }
                    },
                )
                Spacer(Modifier.size(ZhupiSpacing.sm))
                val activeSelection = modelSelection
                val activeThought = activeSelection?.activeThoughtLevel
                val thoughtLabel = if (!activeThought.isNullOrEmpty()) {
                    activeThought
                } else {
                    val modelLevels = activeSelection?.activeModel?.let { model ->
                        activeSelection.thoughtByModel[model]
                    } ?: activeSelection?.thoughtLevels.orEmpty()
                    if (modelLevels.isNotEmpty()) {
                        stringResource(R.string.composer_thought_select)
                    } else {
                        "…"
                    }
                }
                ModelThoughtCompositeChip(
                    modelLabel = activeSelection?.activeModel ?: "…",
                    thoughtLabel = thoughtLabel,
                    onModelClick = {
                        viewModel.openComposerPanel(ChatViewModel.ComposerPanelKind.Model) {
                            focusManager.clearFocus(force = true)
                        }
                    },
                    onThoughtClick = {
                        viewModel.openComposerPanel(ChatViewModel.ComposerPanelKind.Thought) {
                            focusManager.clearFocus(force = true)
                        }
                    },
                )
                Spacer(Modifier.size(ZhupiSpacing.xs))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clickable { mentionPickerOpen = true }
                        .testTag("05-chip-mention"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(ZhupiBgInput)
                            .padding(horizontal = ZhupiSpacing.md),
                    ) {
                        Text(
                            text = "@",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiText2,
                        )
                    }
                }
                contextUsage?.let { usage ->
                    val ratio = (usage.percentText.removeSuffix("%").trim().toFloatOrNull()?.div(100f) ?: 0f)
                        .coerceIn(0f, 1f)
                    val meterColor = when {
                        ratio >= 0.85f -> ZhupiRed
                        ratio >= 0.65f -> ZhupiOrange
                        else -> ZhupiBlue
                    }
                    Spacer(Modifier.size(ZhupiSpacing.xs))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                            .clickable(enabled = !isCompacting) { compactConfirmOpen = true }
                            .testTag("05-composer-context"),
                    ) {
                        Row(
                            modifier = Modifier
                                .height(32.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(ZhupiBgInput)
                                .padding(horizontal = ZhupiSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.tiny),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(48.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(ZhupiBorder),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(ratio)
                                        .height(4.dp)
                                        .background(meterColor),
                                )
                            }
                            Text(
                                text = if (isCompacting) stringResource(R.string.chat_compacting) else usage.percentText,
                                fontSize = 11.sp,
                                color = ZhupiText3,
                            )
                        }
                    }
                }
            }
            // 3.17.2 输入预测 ghost hint（灰字续写，点按采纳拼到草稿尾部）。仅连接态 +
            // Host 能力门开启时 store 才返候选；无 hint 不渲染整行（同附件条「无排队不渲染」）
            val ghostHint = inputHint
            if (ghostHint != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            viewModel.acceptInputHint()
                        }
                        .testTag("05-input-hint"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "⌨",
                        fontSize = 11.sp,
                        color = ZhupiText3,
                    )
                    Spacer(Modifier.size(ZhupiSpacing.sm))
                    Text(
                        text = ghostHint,
                        style = TextStyle(fontSize = 13.sp),
                        color = ZhupiText2,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.size(ZhupiSpacing.sm))
                    Text(
                        text = stringResource(R.string.composer_input_hint_accept),
                        style = TextStyle(fontSize = 11.sp),
                        color = ZhupiText3,
                    )
                }
            }
            // composer 触发候选面（web promptInputTriggers 四触发对位："/"命令 "$"技能
            // "#"会话——@ 走提及面板对话框（上方 G15）；连接态才呈现。触发 = draft
            // 首符 + 纯 token 字符（无空格即仍在候选段，web ACTIVE_TRIGGER_RE 同界）；
            // 裸触发符即呈现全量候选（web 空查询返回全量同构）。点选插入：命令 "/name "
            // 由用户补参数、发送走既有拦截语义；技能 "$name "（桌面技能激活正则裸 token
            // 【实证·上游仓 skillsService.ts:238 collectMentionedSkillNames】）；会话
            // "#<sessionId> "（web INLINE_MENTION_TOKEN_PATTERN 认 #sess_/session_ 前缀
            // 【mentionMarkdown.ts】）；命令面 = 内建 + 桌面 config 下发 slashCommands
            // 同名去重（iOS ChatViewModel.mergedSlashCommands :1513-1523 同构）
            val composerTrigger = remember(draft) { ChatViewModel.parseComposerTrigger(draft) }
            var configSlashCommands by remember {
                androidx.compose.runtime.mutableStateOf(
                    listOf<cn.zhupi.android.store.WorkspaceConfigInfo.SlashCommand>(),
                )
            }
            var savedWorkflowList by remember {
                androidx.compose.runtime.mutableStateOf(
                    listOf<cn.zhupi.android.store.SavedWorkflowSummary>(),
                )
            }
            LaunchedEffect(composerTrigger?.first == '/') {
                if (composerTrigger?.first == '/' && viewModel.isReadOnly) {
                    configSlashCommands = runCatching {
                        surface.conversation.workspaceConfig()?.slashCommands ?: emptyList()
                    }.getOrDefault(emptyList())
                    savedWorkflowList = runCatching {
                        surface.conversation.savedWorkflows(sessionId)
                    }.getOrDefault(emptyList())
                }
            }
            var triggerSkills by remember {
                androidx.compose.runtime.mutableStateOf(listOf<cn.zhupi.android.store.SkillInfo>())
            }
            var triggerSkillsLoading by remember { androidx.compose.runtime.mutableStateOf(false) }
            LaunchedEffect(composerTrigger?.first, surface.epoch) {
                if (composerTrigger?.first != '$' || !viewModel.isReadOnly) return@LaunchedEffect
                triggerSkillsLoading = true
                triggerSkills = runCatching { surface.conversation.skills() }
                    .getOrDefault(emptyList())
                triggerSkillsLoading = false
            }
            var triggerSessions by remember {
                androidx.compose.runtime.mutableStateOf(
                    listOf<cn.zhupi.android.protocol.Conversation>(),
                )
            }
            var triggerSessionsLoading by remember { androidx.compose.runtime.mutableStateOf(false) }
            LaunchedEffect(composerTrigger?.first, composerTrigger?.second) {
                if (composerTrigger?.first != '#' || !viewModel.isReadOnly) return@LaunchedEffect
                triggerSessionsLoading = true
                delay(300) // 服务端检索防抖（web deferred query 同窗）
                triggerSessions = runCatching {
                    surface.conversation.searchSessions(composerTrigger?.second ?: "")
                }.getOrDefault(emptyList())
                triggerSessionsLoading = false
            }
            val builtinResolved = builtinSlashCommands.map { (name, descRes) ->
                name to stringResource(descRes)
            }
            val slashCommandRows = remember(builtinResolved, configSlashCommands) {
                buildList {
                    addAll(builtinResolved)
                    for (cmd in configSlashCommands) {
                        if (none { it.first == cmd.name }) add(cmd.name to cmd.description)
                    }
                }
            }
            val slashMatches = if (composerTrigger?.first == '/' && viewModel.isReadOnly) {
                val prefix = composerTrigger.second.lowercase()
                if (prefix.isEmpty()) slashCommandRows
                else slashCommandRows.filter { it.first.lowercase().startsWith(prefix) }
            } else {
                emptyList()
            }
            val savedWorkflowMatches = if (composerTrigger?.first == '/' && viewModel.isReadOnly) {
                val prefix = composerTrigger.second.lowercase()
                if (prefix.isEmpty()) savedWorkflowList
                else savedWorkflowList.filter { it.name.lowercase().contains(prefix) }
            } else {
                emptyList()
            }
            val skillMatches = if (composerTrigger?.first == '$' && viewModel.isReadOnly) {
                val prefix = composerTrigger.second
                if (prefix.isEmpty()) triggerSkills
                else triggerSkills.filter { it.name.lowercase().startsWith(prefix) }
            } else {
                emptyList()
            }
            val triggerPanelVisible = slashMatches.isNotEmpty() ||
                savedWorkflowMatches.isNotEmpty() ||
                composerTrigger?.first == '$' ||
                composerTrigger?.first == '#'
            if (triggerPanelVisible) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        // D24-A：空间不足时先于输入行收缩（面板内滚动），上限 176dp 不变
                        .weight(1f, fill = false)
                        .heightIn(max = 176.dp)
                        .verticalScroll(rememberScrollState())
                        .clip(ZhupiRadius.medium)
                        .background(ZhupiBgCard)
                        .border1()
                        .testTag(
                            when (composerTrigger?.first) {
                                '$' -> "05-skill-menu"
                                '#' -> "05-session-menu"
                                else -> "05-slash-menu"
                            },
                        ),
                ) {
                    when (composerTrigger?.first) {
                        '$' -> {
                            PanelSectionHeader(stringResource(R.string.trigger_section_skills))
                            if (triggerSkillsLoading) {
                                PanelHintRow(stringResource(R.string.trigger_loading), "05-skill-loading")
                            } else if (skillMatches.isEmpty()) {
                                PanelHintRow(stringResource(R.string.trigger_skills_empty), "05-skill-empty")
                            } else {
                                skillMatches.forEach { skill ->
                                    TriggerCandidateRow(
                                        symbol = "$",
                                        title = skill.name,
                                        description = skill.description.ifBlank {
                                            stringResource(R.string.trigger_skill_scope_fmt, skill.scope)
                                        },
                                        onClick = { viewModel.replaceTrailingTrigger("$" + skill.name + " ") },
                                        tag = "05-skill-row-" + skill.name,
                                    )
                                }
                            }
                        }
                        '#' -> {
                            PanelSectionHeader(stringResource(R.string.trigger_section_sessions))
                            if (triggerSessionsLoading) {
                                PanelHintRow(stringResource(R.string.trigger_loading), "05-session-loading")
                            } else if ((composerTrigger.second).isEmpty()) {
                                PanelHintRow(stringResource(R.string.trigger_sessions_hint), "05-session-hint")
                            } else if (triggerSessions.isEmpty()) {
                                PanelHintRow(stringResource(R.string.trigger_sessions_empty), "05-session-empty")
                            } else {
                                triggerSessions.forEach { conversation ->
                                    TriggerCandidateRow(
                                        symbol = "#",
                                        title = conversation.title,
                                        description = conversation.directory.split('/', '\\')
                                            .lastOrNull { it.isNotBlank() } ?: conversation.directory,
                                        onClick = {
                                            viewModel.replaceTrailingTrigger("#" + conversation.id + " ")
                                        },
                                        tag = "05-session-row-" + conversation.id,
                                    )
                                }
                            }
                        }
                        else -> {
                            slashMatches.forEach { (name, description) ->
                                TriggerCandidateRow(
                                    symbol = "/",
                                    title = name,
                                    description = description,
                                    onClick = { viewModel.replaceTrailingTrigger("/" + name + " ") },
                                    tag = "05-slash-row-" + name,
                                )
                            }
                            if (savedWorkflowMatches.isNotEmpty()) {
                                PanelSectionHeader(stringResource(R.string.saved_workflows_section))
                                savedWorkflowMatches.forEach { wf ->
                                    val scopeLabel = if (wf.scope == "global") {
                                        stringResource(R.string.saved_workflows_scope_global)
                                    } else {
                                        stringResource(R.string.saved_workflows_scope_project)
                                    }
                                    TriggerCandidateRow(
                                        symbol = "▶ ",
                                        title = wf.name,
                                        description = wf.description.ifBlank { scopeLabel },
                                        onClick = {
                                            viewModel.replaceTrailingTrigger("")
                                            scope.launch {
                                                val ack = surface.conversation.startSavedWorkflow(
                                                    conversationId = null,
                                                    name = wf.name,
                                                    scope = wf.scope,
                                                    args = null,
                                                )
                                                val cmdAck = cn.zhupi.android.protocol.CommandAck(ack)
                                                if (ack == null || cmdAck.isFailure) {
                                                    menuActionError = cmdAck.failureText
                                                        ?: context.getString(R.string.err_human_generic)
                                                } else {
                                                    val createdId = ack["sessionId"]?.stringValue
                                                        ?: ack["result"]?.objectValue?.get("sessionId")?.stringValue
                                                    if (!createdId.isNullOrEmpty()) {
                                                        onOpenConversation(createdId)
                                                    }
                                                }
                                            }
                                        },
                                        tag = "05-slash-wf-" + wf.name,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (archivedUndoActive) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = ZhupiSpacing.xs)
                        .clip(ZhupiRadius.medium)
                        .background(ZhupiBgElevated)
                        .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs)
                        .testTag("05-archive-undo-toast"),
                ) {
                    Text(
                        text = stringResource(R.string.archive_undo_toast_label),
                        fontSize = 13.sp,
                        color = ZhupiText,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .heightIn(min = 36.dp)
                            .clickable {
                                archivedUndoActive = false
                                scope.launch {
                                    surface.conversation.setArchived(archived = false, conversationId = sessionId)
                                }
                            }
                            .padding(horizontal = ZhupiSpacing.sm)
                            .testTag("05-archive-undo-btn"),
                    ) {
                        Text(
                            text = stringResource(R.string.action_undo),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiSeal,
                        )
                    }
                }
            }
            // P-12：主输入框聚焦且草稿为空时浮出单手快捷朱批短语胶囊条
            if (composerFocused && draft.isBlank() && !isApprovalInputFocused) {
                cn.zhupi.android.app.ui.chat.QuickSealPhrasesRow(
                    tagPrefix = "05-composer-quick-phrase",
                    onSelect = { phrase -> viewModel.updateDraft(phrase) },
                    modifier = Modifier.padding(bottom = ZhupiSpacing.xs),
                )
            }
            // 输入行（web 心智复刻：`[＋] [输入框] [🎤] [↑]`——@/历史/粘贴三能力收编进
            // ＋ 面板与输入触发（用户 2026-11-26 裁决「哪些功能必要重新设计面板」）：
            // @=输入 "@" 自动弹提及面板；历史/粘贴=＋面板两行）
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                // 附件/输入工具总入口（＋；sheet 四通道 + 提及/历史两行）
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clickable {
                            // 撤焦先行（iOS 附件入口 :3264-3266 同根因——同事务呈现
                            // 会与键盘收起转场相撞被吞）
                            focusManager.clearFocus(force = true)
                            attachSheetOpen = true
                        }
                        .testTag("05-attach-button"),
                    contentAlignment = Alignment.Center,
                ) {
                    androidx.compose.material3.Icon(
                        imageVector = Icons.Outlined.AddCircleOutline,
                        contentDescription = null,
                        tint = ZhupiText2,
                        modifier = Modifier.size(20.dp),
                    )
                }
                BasicTextField(
                    value = draft,
                    onValueChange = { text ->
                        viewModel.updateDraft(text)
                        // G15 / U8 @ 自动触发（对齐 web promptInputTriggers.ts:44-45：
                        // 支持行首、空白/非字母数字、以及汉字/CJK 标点后紧接 "@" 即弹提及面板）
                        if (text.endsWith("@") &&
                            (text.length == 1 ||
                                !text[text.length - 2].isLetterOrDigit() ||
                                ChatViewModel.isCjkTriggerBoundary(text[text.length - 2]))
                        ) {
                            viewModel.updateDraft(text.dropLast(1))
                            mentionPickerOpen = true
                        }
                        // 3.17.2 输入预测：非空草稿停顿即预测续写；空草稿仅失焦+空闲时预测
                        // 下一条（spec「输入框为空、失焦且会话空闲」——聚焦清空〔发送后〕
                        // 不立即触发）。iOS ChatView onChange :1806-1813 同口径
                        if (text.isNotEmpty() || !composerFocused) {
                            viewModel.scheduleInputPrediction()
                        } else {
                            viewModel.invalidateInputHint()
                        }
                    },
                    // iOS inputRow 同构：16sp·minHeight 44dp·Capsule 实底无框
                    // （真机反馈 2026-11-26「输入框太小拥挤」——原 15sp 方角带框读作
                    // 次级输入；capsule+去框=主输入地位，与 iOS 视觉等重）
                    textStyle = TextStyle(fontSize = 16.sp, color = ZhupiText, lineHeight = 22.sp),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { composerFocused = it.isFocused }
                        .heightIn(min = 44.dp)
                        // 2026-11-28 用户「输入框圆角过大，回到第一行或最后一行编辑困难」：
                        // 原 RoundedCornerShape(999.dp) = 半圆胶囊，多行时首/末行左右被吃掉
                        // 大半，文字贴边不可读也难点到。改固定 16dp（单行 44 高≈胶囊观感，
                        // 多行不再变形）——iOS composer 同改（Capsule → rL）。
                        .clip(RoundedCornerShape(16.dp))
                        .background(ZhupiBgInput)
                        // 纵向留白对称：多行时首/末行不被圆角切掉
                        .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.sm),
                    maxLines = 6,
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (draft.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.composer_hint),
                                    style = TextStyle(fontSize = 16.sp),
                                    color = ZhupiText3,
                                )
                            }
                            inner()
                        }
                    },
                )
                // 发送闸（iOS canSend :1056 直译）：`!draft.isEmpty && !uploads.blocksSend`
                // ——有待发且存在未 committed 项禁发（防直发文本丢附件）
                // 主 CTA = 朱磦实底（严格「朱只落笔」：同屏存在待批卡时发送钮降为墨描边，
                // 把朱磦聚焦给批准落印）。按压实 + 轻击触觉只给主实底 CTA。
                // P-12：手机原生语音听写入口（RecognizerIntent.ACTION_RECOGNIZE_SPEECH）
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable {
                            val speechIntent = android.content.Intent(
                                android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH,
                            ).apply {
                                putExtra(
                                    android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                    android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                                )
                                putExtra(
                                    android.speech.RecognizerIntent.EXTRA_PROMPT,
                                    context.getString(R.string.dictation_prompt),
                                )
                            }
                            try {
                                speechLauncher.launch(speechIntent)
                            } catch (_: android.content.ActivityNotFoundException) {
                                android.widget.Toast.makeText(
                                    context,
                                    context.getString(R.string.dictation_unavailable),
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                        .testTag("05-act-dictation"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Mic,
                        contentDescription = stringResource(R.string.dictation_label),
                        tint = ZhupiText2,
                        modifier = Modifier.size(20.dp),
                    )
                }
                val hasDraftToSubmit = draft.isNotBlank() || viewModel.uploadsSnapshot().isNotEmpty()
                val sessionIsRunning = currentConversation?.isRunning == true ||
                    messages.any {
                        it.status == MessageStatus.streaming ||
                            it.turnWork?.state == cn.zhupi.android.protocol.TurnWorkStatus.State.Running
                    }
                val showStopCta = viewModel.isReadOnly && sessionIsRunning && !hasDraftToSubmit
                val sendCanFire = hasDraftToSubmit && !sending && !uploadsBlocksSend
                val approvalCoPresent = visibleInteractions.isNotEmpty()
                val sendInteraction = remember { MutableInteractionSource() }
                if (showStopCta) {
                    // V-06「一屏一印」：紧急停止改用松烟墨实心圆（ZhupiAccent + ZhupiOnAccent），避免与朱磦发送钮撞色
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .ctaPress(sendInteraction)
                            .clip(CircleShape)
                            .background(ZhupiAccent)
                            .clickable(
                                interactionSource = sendInteraction,
                                indication = null,
                            ) {
                                scope.launch { viewModel.stopTurn() }
                            }
                            .testTag("05-composer-stop"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Stop,
                            contentDescription = stringResource(R.string.subagent_stop),
                            tint = ZhupiOnAccent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .then(
                                if (sendCanFire && !approvalCoPresent) {
                                    Modifier.ctaPress(sendInteraction)
                                } else {
                                    Modifier.pressableScale(sendInteraction)
                                },
                            )
                            .clip(CircleShape)
                            .background(
                                when {
                                    !sendCanFire -> ZhupiBgInput
                                    approvalCoPresent -> androidx.compose.ui.graphics.Color.Transparent
                                    else -> ZhupiSeal
                                },
                            )
                            .then(
                                if (sendCanFire && approvalCoPresent) {
                                    Modifier.border(1.5.dp, ZhupiAccent, CircleShape)
                                } else {
                                    Modifier
                                },
                            )
                            .clickable(
                                interactionSource = sendInteraction,
                                indication = null,
                                enabled = sendCanFire,
                            ) {
                                scope.launch { viewModel.send() }
                            }
                            .testTag("05-composer-send"),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (sending) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = if (approvalCoPresent) ZhupiAccent else ZhupiOnSeal,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.ArrowUpward,
                                contentDescription = stringResource(R.string.composer_send),
                                tint = when {
                                    !sendCanFire -> ZhupiText3
                                    approvalCoPresent -> ZhupiAccent
                                    else -> ZhupiOnSeal
                                },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
        }
        } // !isApprovalInputFocused 闭合
    }

    // MARK: composer 面板（协作模式/模型/思考三态分派；单路径关闭 §5-15：
    // onDismiss / 选中成功均走 closeComposerPanel）
    val panel = composerPanel
    if (panel != null) {
        // APP-DIFF[D001] platform: web 侧边抽屉（side pane，宽 min(88vw,28rem)）在 Android
        // 投影为 ModalBottomSheet 原生弹层组，手势/焦点/遮罩由系统承担（ChatScreen.kt:775/888）
        ModalBottomSheet(
            onDismissRequest = { viewModel.closeComposerPanel() },
            containerColor = cn.zhupi.android.app.ui.theme.ZhupiBgElevated,
        ) {
            when (panel) {
                ChatViewModel.ComposerPanelKind.Collaboration -> CollaborationPanel(
                    viewModel = viewModel,
                    collabMode = collabMode,
                    onSwitched = { scope.launch { viewModel.closeComposerPanel() } },
                )
                ChatViewModel.ComposerPanelKind.Delivery -> DeliveryPanel(
                    viewModel = viewModel,
                    deliveryMode = deliveryMode,
                    onSwitched = { viewModel.closeComposerPanel() },
                )
                ChatViewModel.ComposerPanelKind.Model -> ModelPanel(
                    viewModel = viewModel,
                    info = modelSelection,
                )
                ChatViewModel.ComposerPanelKind.Thought -> ThoughtPanel(
                    viewModel = viewModel,
                    info = modelSelection,
                    storeLevels = thoughtLevels,
                )
            }
        }
    }

    if (compactConfirmOpen) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { compactConfirmOpen = false },
            title = {
                Text(
                    stringResource(R.string.chat_compact_confirm_title),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    stringResource(R.string.chat_compact_confirm_message),
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        compactConfirmOpen = false
                        scope.launch { viewModel.compactContext() }
                    },
                ) {
                    Text(
                        stringResource(R.string.chat_compact_confirm_action),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ZhupiAccent,
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { compactConfirmOpen = false }) {
                    Text(stringResource(R.string.action_cancel), fontSize = 14.sp)
                }
            },
        )
    }

    if (heldConfirmVisible) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { viewModel.dismissHeldConfirm() },
            title = {
                Text(
                    stringResource(R.string.chat_queue_blocked_title),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
                    Text(
                        stringResource(R.string.chat_queue_blocked_message),
                        fontSize = 13.sp,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    ) {
                        androidx.compose.material3.TextButton(
                            onClick = { scope.launch { viewModel.confirmHeldSend(clearQueue = true) } },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.chat_queue_clear_send), fontSize = 13.sp, color = ZhupiAccent) }
                        androidx.compose.material3.TextButton(
                            onClick = { scope.launch { viewModel.confirmHeldSend(clearQueue = false) } },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.chat_queue_keep_send), fontSize = 13.sp, color = ZhupiAccent) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { viewModel.dismissHeldConfirm() }) {
                    Text(stringResource(R.string.action_cancel), fontSize = 14.sp)
                }
            },
        )
    }

    askInNewSessionMessage?.let { quotedMessage ->
        ModalBottomSheet(
            onDismissRequest = {
                askQuestionDraft = ""
                askInNewSessionMessage = null
            },
            containerColor = ZhupiBgElevated,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(bottom = ZhupiSpacing.xl),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.chat_fork_ask_title),
                    style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                    color = ZhupiText,
                )
                Text(
                    text = quotedMessage.text,
                    style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
                    color = ZhupiText3,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.small)
                        .background(ZhupiBgInput)
                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs),
                )
                BasicTextField(
                    value = askQuestionDraft,
                    onValueChange = { askQuestionDraft = it },
                    textStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, color = ZhupiText),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp, max = 140.dp)
                        .clip(ZhupiRadius.small)
                        .background(ZhupiBgInput)
                        .border(1.dp, ZhupiBorderStrong, ZhupiRadius.small)
                        .padding(ZhupiSpacing.sm)
                        .testTag("05-ask-new-field"),
                    decorationBox = { inner ->
                        if (askQuestionDraft.isEmpty()) {
                            Text(
                                text = stringResource(R.string.chat_fork_question_hint),
                                style = TextStyle(fontSize = 13.sp),
                                color = ZhupiText3,
                            )
                        }
                        inner()
                    },
                )
                val canSubmit = askQuestionDraft.trim().isNotEmpty()
                // 展示期解析（scope.launch 协程不能调 stringResource）
                val forkFailedText = stringResource(R.string.chat_fork_create_failed)
                Row(horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
                    androidx.compose.material3.OutlinedButton(
                        onClick = {
                            askQuestionDraft = ""
                            askInNewSessionMessage = null
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.action_close), fontSize = 13.sp)
                    }
                    androidx.compose.material3.Button(
                        onClick = {
                            val question = askQuestionDraft.trim()
                            askQuestionDraft = ""
                            askInNewSessionMessage = null
                            scope.launch {
                                val newSid = viewModel.createSelectionSideSession(quotedMessage, question)
                                if (newSid != null) {
                                    forkCreatedNotice = newSid
                                } else {
                                    menuActionError = forkFailedText
                                }
                            }
                        },
                        enabled = canSubmit,
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = ZhupiAccent,
                            contentColor = ZhupiOnAccent,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("05-ask-new-submit"),
                    ) {
                        Text(
                            stringResource(R.string.chat_ask_action),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }

    // ＋ 附件来源 sheet（拍照/照片与视频/文件三通道；iOS AttachmentSourceSheet 同构）
    if (attachSheetOpen) {
        // 展示期解析（pasteClipboardInto 是 suspend 函数，toast 文案在 Composable 作用域预解析传入）
        val pasteReadFailText = stringResource(R.string.chat_paste_read_fail)
        val pasteEmptyText = stringResource(R.string.chat_paste_empty)
        AttachSourceSheet(
            onDismiss = { attachSheetOpen = false },
            onCamera = {
                attachSheetOpen = false
                val file = java.io.File(context.cacheDir, "camera/IMG_" +
                    System.currentTimeMillis() + ".jpg")
                file.parentFile?.mkdirs()
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    context,
                    context.packageName + ".fileprovider",
                    file,
                )
                cameraTarget = uri
                takePicture.launch(uri)
            },
            onPhotos = {
                attachSheetOpen = false
                pickAttachments.launch(
                    PickVisualMediaRequest(
                        ActivityResultContracts.PickVisualMedia.ImageAndVideo,
                    ),
                )
            },
            onFiles = {
                attachSheetOpen = false
                pickFiles.launch(arrayOf("*/*"))
            },
            onPasteClipboard = {
                attachSheetOpen = false
                scope.launch { pasteClipboardInto(context, viewModel, pasteReadFailText, pasteEmptyText) }
            },
            onMentionFile = {
                attachSheetOpen = false
                // 120ms 接力（sheet 收起转场与 Dialog 呈现不同窗——iOS sheet 接力
                // 同纪律 :2990-2994）
                scope.launch {
                    kotlinx.coroutines.delay(120)
                    mentionPickerOpen = true
                }
            },
            onLastInput = {
                attachSheetOpen = false
                viewModel.cyclePromptHistory()?.let { text -> viewModel.updateDraft(text) }
            },
            onWhiteboard = {
                attachSheetOpen = false
                whiteboardOpen = true
            },
        )
    }

    // 全屏附件单一宿主（图片/视频合流一个 Dialog 位点——v1.32③ 后挂遮蔽先挂坑对位；
    // item == null 不挂载）
    AttachmentFullscreenHost(state = fullscreenState)

    // 工作流完成卡产物详情 sheet（点交付物/产物索引行；store.workflowArtifactContent
    // 分块拼装，markdown/plain 全文渲染；宿主注入 store 读面——VM 内 store 私有的
    // iOS 过桥同位）
    val sheetRequest = artifactSheet
    if (sheetRequest != null) {
        WorkflowArtifactSheet(
            request = sheetRequest,
            sessionId = sessionId,
            load = { request ->
                surface.conversation.workflowArtifactContent(
                    sessionId = sessionId,
                    runId = request.card.runId,
                    artifactId = request.artifact.id,
                    version = request.artifact.version,
                )
            },
            onClose = { artifactSheet = null },
        )
    }

        // 036 白板浮层（覆盖整屏；web 侧栏面板同位。零 RPC 纯客户端——进程内存活、
        // workspace 键同 web buildWhiteboardWorkspaceKey 口径 identity||path）
        if (whiteboardOpen) {
            val ws = surface.workspace
            val whiteboardKey = ws?.workspaceIdentity?.takeIf { it.isNotBlank() }
                ?: ws?.path?.takeIf { it.isNotBlank() }
                ?: "default"
            cn.zhupi.android.app.ui.whiteboard.WhiteboardPanel(
                workspaceKey = whiteboardKey,
                onAddToChat = { bytes ->
                    viewModel.enqueueAttachment(
                        name = "白板.png",
                        mediaType = "image/png",
                        data = bytes,
                    )
                },
                onClose = { whiteboardOpen = false },
            )
        }
}

/** 产物详情 sheet 请求（完成卡产物点按；iOS WorkflowArtifactRequest 直译）。 */
data class WorkflowArtifactSheetRequest(
    val card: cn.zhupi.android.protocol.WorkflowCompletionCard,
    val artifact: cn.zhupi.android.protocol.WorkflowCompletionArtifact,
)

/**
 * 工作流产物详情 sheet（iOS WorkflowArtifactSheetView :2095-2178 直译）：
 * workflowRunArtifactReadV4 分块拼装 markdown/plain 全文渲染；其余 mediaType 如实标注
 * 「暂不支持手机端预览」；加载失败保留错误行 + 重试（读面失败不折叠成空态，§5-12 口径）。
 * 【平台偏差】iOS 正文走 TinyMarkdown 富渲染；Android v1 正文原样呈现（可读性够用，
 * 富文本渲染器未移植，见交付 deviations）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkflowArtifactSheet(
    request: WorkflowArtifactSheetRequest,
    sessionId: String,
    load: suspend (WorkflowArtifactSheetRequest) -> cn.zhupi.android.store.ArtifactContent?,
    onClose: () -> Unit,
) {
    var content by remember(request) { mutableStateOf<String?>(null) }
    var failureText by remember(request) { mutableStateOf<String?>(null) }
    var isLoading by remember(request) { mutableStateOf(true) }
    var reloadTick by remember(request) { mutableStateOf(0) }

    LaunchedEffect(request, reloadTick) {
        isLoading = true
        failureText = null
        content = null
        val result = load(request)
        isLoading = false
        if (result == null) {
            failureText = "" // UI 层映射资源文案（VM 零文案纪律同款：sheet 内自持文案位）
            return@LaunchedEffect
        }
        if (isRenderableArtifact(result.mediaType)) {
            val text = result.data.toString(Charsets.UTF_8)
            // >6k 字内置截断护解析（iOS MarkdownMessageBody 同口径）
            content = if (text.length > 6_000) text.take(6_000) else text.ifEmpty { null }
        } else {
            content = null // 非文本族：不出空态，出如实提示（产物元数据仍可见）
        }
    }

    ModalBottomSheet(onDismissRequest = onClose, containerColor = ZhupiBgElevated) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp),
        ) {
            // 头部：标题 + 关闭
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = request.artifact.title ?: request.artifact.id,
                    style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                    color = ZhupiText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.foundation.layout.Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clickable(onClick = onClose)
                        .testTag("07-wf-artifact-close"),
                ) {
                    Text(
                        text = stringResource(R.string.action_close),
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                        color = ZhupiText2,
                    )
                }
            }
            when {
                isLoading -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = ZhupiSpacing.xl),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = ZhupiAccent,
                    )
                    Spacer(Modifier.size(ZhupiSpacing.sm))
                    Text(
                        text = stringResource(R.string.wf_artifact_loading),
                        style = TextStyle(fontSize = 13.sp),
                        color = ZhupiText3,
                    )
                }

                failureText != null -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    Text(
                        text = stringResource(R.string.wf_artifact_load_failed),
                        style = TextStyle(fontSize = 13.sp),
                        color = ZhupiText3,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.composer_retry),
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                        color = ZhupiAccent,
                        modifier = Modifier
                            .clickable { reloadTick++ }
                            .padding(ZhupiSpacing.sm),
                    )
                }

                content != null -> Text(
                    text = content ?: "",
                    style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, color = ZhupiText),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ZhupiSpacing.lg)
                        .verticalScroll(rememberScrollState()),
                )

                else -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xl),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = request.artifact.title ?: request.artifact.id,
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                        color = ZhupiText,
                    )
                    Text(
                        text = stringResource(R.string.wf_artifact_unsupported),
                        style = TextStyle(fontSize = 13.sp, lineHeight = 17.sp),
                        color = ZhupiText3,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            Spacer(Modifier.height(ZhupiSpacing.xl))
        }
    }
}

/** 可渲染判定：markdown/纯文本族（v1 渲染面；二进制族如实体签名出提示页）（iOS :2153-2158）。 */
private fun isRenderableArtifact(mediaType: String): Boolean {
    val mt = mediaType.lowercase()
    return mt.startsWith("text/") || mt.contains("markdown") || mt == "application/json"
}

// MARK: - 附件选择器入队（iOS addPhotoPickerItems ChatView.swift:2457-2476 同构）

/** 读 picker 产物字节并入队（失败落提示行「附件读取失败，已跳过」，不静默丢选）。 */
private suspend fun readPickedAttachmentInto(
    context: android.content.Context,
    uri: android.net.Uri,
    viewModel: ChatViewModel,
) {
    if (!viewModel.canAttach) {
        viewModel.setUploadHint(context.getString(R.string.attach_desktop_only))
        return
    }
    val data = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
    }
    if (data == null || data.isEmpty()) {
        viewModel.setUploadHint(context.getString(R.string.attach_read_fail))
        return
    }
    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
    val name = queryDisplayName(context, uri) ?: fallbackAttachmentName(mime)
    viewModel.enqueueAttachment(name = name, mediaType = mime, data = data)
}

/** ＋「拍照」产物读回（FileProvider cache uri；失败如实 hint §5-12）。 */
private suspend fun readCameraAttachmentInto(
    context: android.content.Context,
    uri: android.net.Uri,
    viewModel: ChatViewModel,
) {
    val data = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
    }
    if (data == null || data.isEmpty()) {
        viewModel.setUploadHint(context.getString(R.string.attach_camera_fail))
        return
    }
    viewModel.enqueueAttachment(
        name = "IMG_cam_" + System.currentTimeMillis() + ".jpg",
        mediaType = "image/jpeg",
        data = data,
    )
}

/** 内容名查询（OpenableColumns.DISPLAY_NAME；photo picker 产物大多携带）。 */
private fun queryDisplayName(context: android.content.Context, uri: android.net.Uri): String? =
    runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

/** 展示名兜底（iOS VID_/IMG_+毫秒时间戳 同构；扩展名按 mime 推导）。 */
private fun fallbackAttachmentName(mime: String): String {
    val isVideo = mime.startsWith("video/")
    val ext = when (mime) {
        "video/quicktime" -> "mov"
        "video/webm" -> "webm"
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        else -> if (isVideo) "mp4" else "jpg"
    }
    return "${if (isVideo) "VID" else "IMG"}_${System.currentTimeMillis()}.$ext"
}

/**
 * G16 粘贴附件（2026-11-25 与 iOS ChatView.pasteAttachment 同构）：剪贴板图片 →
 * 读字节入待发（mime 取 ClipDescription 类型）；纯文本 → 追加草稿；无可粘内容
 * 如实 toast 不静默。上限 10 件·20MB 由 enqueueAttachment→uploads.add 同门。
 */
/** G16：mime → 扩展名（粘贴命名用；词表外回退 null 由调用方兜底 jpg）。 */
private fun attachmentExtensionForMime(mime: String): String? = when (mime.lowercase()) {
    "image/png" -> "png"
    "image/jpeg" -> "jpg"
    "image/gif" -> "gif"
    "image/webp" -> "webp"
    "application/pdf" -> "pdf"
    else -> null
}

suspend fun pasteClipboardInto(
    context: android.content.Context,
    viewModel: ChatViewModel,
    /** toast 文案（调用方 Composable 作用域经 stringResource 预解析传入——suspend 函数不能调 stringResource） */
    readFailText: String,
    emptyText: String,
) {
    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
        as? android.content.ClipboardManager
    val clip = clipboard?.primaryClip
    if (clip != null && clip.itemCount > 0) {
        val description = clip.description
        val item = clip.getItemAt(0)
        val uri = item.uri
        val hasImage = description.filterMimeTypes("image/*").isNotEmpty() ||
            (uri != null && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    context.contentResolver.getType(uri)?.startsWith("image/") == true
                }.getOrDefault(false)
            })
        if (hasImage) {
            if (uri != null) {
                val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }.getOrNull()
                }
                if (loaded != null && loaded.isNotEmpty()) {
                    val mime = description.getMimeType(0).takeIf { it != null && it != "*/*" }
                        ?: "image/jpeg"
                    val name = "IMG_paste_${System.currentTimeMillis()}." +
                        (attachmentExtensionForMime(mime) ?: "jpg")
                    viewModel.enqueueAttachment(name, mime, loaded)
                    return
                }
            }
            // 图片 URI 无法读取时直接提示失败，不再跌落 coerceToText 把 content:// URI 粘进草稿
            android.widget.Toast.makeText(context, readFailText, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
    }
    val text = clip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
    if (text.isNotBlank()) {
        val current = viewModel.draft.value
        viewModel.updateDraft(if (current.isEmpty()) text else current + "\n" + text)
        return
    }
    android.widget.Toast.makeText(context, emptyText, android.widget.Toast.LENGTH_SHORT).show()
}

// 投递模式标签查表（裸中文在英文 locale 直出——iOS 2026-12-20 走查第 3 轮英文轮同缺陷，双端同修）
@Composable
private fun deliveryModeLabel(mode: String): String = stringResource(
    when (mode) {
        "queue" -> R.string.composer_delivery_queue
        "guide" -> R.string.composer_delivery_guide
        else -> R.string.composer_delivery_now
    },
)

@Composable
private fun DeliveryPanel(
    viewModel: ChatViewModel,
    deliveryMode: String,
    onSwitched: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var failureText by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ZhupiSpacing.lg)
            .padding(bottom = ZhupiSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Text(
            text = stringResource(R.string.composer_delivery_panel_title),
            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
            color = ZhupiText,
        )
        ChatViewModel.DELIVERY_MODES.forEach { mode ->
            val detail = stringResource(
                when (mode) {
                    "now" -> R.string.composer_delivery_now_detail
                    "queue" -> R.string.composer_delivery_queue_detail
                    else -> R.string.composer_delivery_guide_detail
                },
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ZhupiRadius.medium)
                    .background(ZhupiBgInput)
                    .clickable {
                        scope.launch {
                            val err = viewModel.setDeliveryMode(mode)
                            if (err == null) onSwitched() else failureText = err
                        }
                    }
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = deliveryModeLabel(mode),
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                        color = ZhupiText,
                        modifier = Modifier.weight(1f),
                    )
                    if (mode == deliveryMode) {
                        Text(text = "✓", color = ZhupiAccent, fontSize = 14.sp)
                    }
                }
                Text(text = detail, fontSize = 12.sp, color = ZhupiText3)
            }
        }
        failureText?.let { err ->
            Text(text = err, fontSize = 12.sp, color = ZhupiOrange)
        }
    }
}

/** 协作模式面板（原面板体抽出；选中成功由宿主单路径关闭）。 */
@Composable
private fun CollaborationPanel(
    viewModel: ChatViewModel,
    collabMode: String,
    onSwitched: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ZhupiSpacing.lg)
            .padding(bottom = ZhupiSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Text(
            text = stringResource(R.string.composer_mode_panel_title),
            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
            color = ZhupiText,
        )
        Text(
            text = stringResource(R.string.composer_mode_panel_hint),
            style = TextStyle(fontSize = 12.sp),
            color = ZhupiText3,
        )
        ChatViewModel.COLLABORATION_MODES.forEach { mode ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(ZhupiRadius.medium)
                    .background(ZhupiBgInput)
                    .clickable {
                        scope.launch {
                            val failure = viewModel.switchCollaborationMode(mode)
                            if (failure == null) onSwitched()
                        }
                    }
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = collaborationModeLabel(mode),
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    color = ZhupiText,
                    modifier = Modifier.weight(1f),
                )
                if (mode == collabMode) {
                    Text(text = "✓", color = ZhupiAccent, fontSize = 14.sp)
                }
            }
        }
        // 协作模式失败/未知态常驻错误行（面板内在场呈现，不撤面板）
        viewModel.collaborationModeFailure.collectAsStateWithLifecycle().value?.let { failure ->
            Text(
                text = when (failure) {
                    is ChatViewModel.CollabModeFailure.Rejected -> failure.text
                    ChatViewModel.CollabModeFailure.UnknownAckState ->
                        stringResource(R.string.composer_mode_fail_unknown)
                },
                style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
                color = cn.zhupi.android.app.ui.theme.ZhupiOrange,
            )
        }
    }
}

/**
 * 模型面板（套餐分节 + 复合键勾选；恒开面板——空清单呈「重新获取」行承载重试，
 * 拒开+一次性重试+3s 提示的旧路在 getView 持续失败时表现为「点了没反应」死胡同）。
 * 【平台偏差】iOS「重新获取」经 onDismiss 单路径重开（present-while-dismissing 竞态）；
 * Compose 面板不随重取关闭，行点击后就地刷新内容，竞态不存在。
 */
@Composable
private fun ModelPanel(
    viewModel: ChatViewModel,
    info: ModelSelectionInfo?,
) {
    val scope = rememberCoroutineScope()
    val failure by viewModel.modelSwitchFailure.collectAsStateWithLifecycle()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()) // 模型清单可超一屏（iOS detent medium/large 同需求）
            .padding(horizontal = ZhupiSpacing.lg)
            .padding(bottom = ZhupiSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Text(
            text = stringResource(R.string.composer_model_panel_title),
            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
            color = ZhupiText,
        )
        if (info == null || !info.hasSelectableModels) {
            ModelRefetchRow(
                onRefetch = { scope.launch { viewModel.refetchModelSelection() } },
            )
        } else {
            // 会话侧勾跟随桌面绑定（乐观落 chip 后 activeModel/activeProviderId 即新值；
            // 无独立 pickedRowKey——点选成功即关面板，失败勾不动）
            ModelOptionSection(
                info = info,
                pickedRowKey = null,
                onPickModel = { rowKey ->
                    scope.launch {
                        val switchFailure = viewModel.switchModel(rowKey)
                        if (switchFailure == null) {
                            // 批4：最近使用记账（成功才记；rowKey 复合键原样）
                            cn.zhupi.android.app.ui.chat.ModelRecentsStore.record(rowKey)
                            viewModel.closeComposerPanel()
                        }
                    }
                },
            )
        }
        PanelFailureLine(failure)
    }
}

/** 思考档面板（词表按当前模型查询，缺席退化静态梯；switchThought 沿用当前绑定模型）。 */
@Composable
private fun ThoughtPanel(
    viewModel: ChatViewModel,
    info: ModelSelectionInfo?,
    storeLevels: List<String>,
) {
    val scope = rememberCoroutineScope()
    val failure by viewModel.modelSwitchFailure.collectAsStateWithLifecycle()
    val levels = storeLevels.takeIf { it.isNotEmpty() }
        ?: info?.thoughtLevels?.takeIf { it.isNotEmpty() }
        ?: ChatViewModel.FALLBACK_THOUGHT_LEVELS
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ZhupiSpacing.lg)
            .padding(bottom = ZhupiSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Text(
            text = stringResource(R.string.composer_thought_panel_title),
            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
            color = ZhupiText,
        )
        ThoughtOptionSection(
            levels = levels,
            pickedLevel = null,
            activeLevel = info?.activeThoughtLevel,
            onPickThought = { level ->
                scope.launch {
                    val switchFailure = viewModel.switchThought(level)
                    if (switchFailure == null) viewModel.closeComposerPanel()
                }
            },
        )
        PanelFailureLine(failure)
    }
}

/** 面板内失败/未知态错误行（常驻：拒因原文/未送达/未知三态如实呈现，不撤面板）。 */
@Composable
private fun PanelFailureLine(failure: ChatViewModel.ModelSwitchFailure?) {
    failure?.let {
        Text(
            text = when (it) {
                is ChatViewModel.ModelSwitchFailure.Rejected -> it.text
                ChatViewModel.ModelSwitchFailure.ProviderUnavailable ->
                    stringResource(R.string.composer_model_fail_provider_unavailable)
                ChatViewModel.ModelSwitchFailure.Undelivered ->
                    stringResource(R.string.composer_model_fail_undelivered)
                ChatViewModel.ModelSwitchFailure.UnknownAckState ->
                    stringResource(R.string.composer_model_fail_unknown)
            },
            style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
            color = cn.zhupi.android.app.ui.theme.ZhupiOrange,
        )
    }
}

/** 协作模式档位 → 展示名（§7.2 v1.12 四档词表的移动端呈现）。 */
@Composable
private fun collaborationModeLabel(mode: String): String = when (mode) {
    "plan" -> stringResource(R.string.composer_mode_plan)
    "build" -> stringResource(R.string.composer_mode_build)
    "edit" -> stringResource(R.string.composer_mode_edit)
    "yolo" -> stringResource(R.string.composer_mode_yolo)
    "guarded" -> stringResource(R.string.composer_mode_guarded)
    else -> mode
}

/** 协作模式 chip（44pt 最小热区；触发面板经 openComposerPanel 撤焦+延迟）。 */
@Composable
private fun ModeChip(label: String, onClick: () -> Unit) {
    Chip(label = label, onClick = onClick)
}

/** 模型/思考复合胶囊（Batch 3：同一胶囊内拆左右热区，保持 05-chip-model 与 05-chip-thought testTag）。 */
@Composable
private fun ModelThoughtCompositeChip(
    modelLabel: String,
    thoughtLabel: String,
    onModelClick: () -> Unit,
    onThoughtClick: () -> Unit,
) {
    val modelInteraction = remember { MutableInteractionSource() }
    val thoughtInteraction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.sizeIn(minHeight = 44.dp),
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(ZhupiBgInput),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .sizeIn(minWidth = 44.dp, minHeight = 32.dp)
                    .pressableScale(modelInteraction)
                    .clickable(interactionSource = modelInteraction, indication = null, onClick = onModelClick)
                    .padding(horizontal = ZhupiSpacing.sm)
                    .testTag("05-chip-model"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = modelLabel,
                    style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                    color = ZhupiText2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 148.dp),
                )
                Spacer(Modifier.width(ZhupiSpacing.xxs))
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    tint = ZhupiText3,
                    modifier = Modifier.size(12.dp),
                )
            }
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(14.dp)
                    .background(ZhupiBorder),
            )
            Row(
                modifier = Modifier
                    .sizeIn(minWidth = 44.dp, minHeight = 32.dp)
                    .pressableScale(thoughtInteraction)
                    .clickable(interactionSource = thoughtInteraction, indication = null, onClick = onThoughtClick)
                    .padding(horizontal = ZhupiSpacing.sm)
                    .testTag("05-chip-thought"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Psychology,
                    contentDescription = null,
                    tint = ZhupiText3,
                    modifier = Modifier.size(12.dp),
                )
                Spacer(Modifier.width(ZhupiSpacing.xxs))
                Text(
                    text = thoughtLabel,
                    style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                    color = ZhupiText2,
                    maxLines = 1,
                )
                Spacer(Modifier.width(ZhupiSpacing.xxs))
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    tint = ZhupiText3,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

/** 胶囊基形（U-07：视觉高 32dp，外层触控热区 ≥ 44×44dp） */
@Composable
private fun Chip(label: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
            .pressableScale(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(ZhupiBgInput)
                .padding(horizontal = ZhupiSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                color = ZhupiText2,
            )
            Spacer(Modifier.width(ZhupiSpacing.xxs))
            Icon(
                imageVector = Icons.Outlined.KeyboardArrowDown,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

/** composer 错误行（弱底红字 + 可选动作钮；持久语义不自动消失）。 */
@Composable
private fun ComposerErrorRow(
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.small)
            .background(cn.zhupi.android.app.ui.theme.ZhupiRedDim)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "⚠",
            fontSize = 12.sp,
            color = cn.zhupi.android.app.ui.theme.ZhupiRed,
        )
        Spacer(Modifier.size(ZhupiSpacing.sm))
        Text(
            text = text,
            style = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
            color = cn.zhupi.android.app.ui.theme.ZhupiRed,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(ZhupiRadius.small)
                    .clickable(onClick = onAction)
                    .padding(horizontal = ZhupiSpacing.xs),
            ) {
                Text(
                    text = actionLabel,
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                    color = cn.zhupi.android.app.ui.theme.ZhupiRed,
                )
            }
        }
    }
}

/** 输入框/panel 行描边（ZhupiBorderStrong 1dp + 卡片圆角）。 */
private fun Modifier.border1(): Modifier = this.border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)

/**
 * 回合区块（web `ConversationTurnGroup` 简化同构）：用户输入 → 助手工作项。
 *
 * **折叠语义对齐 web（2026-11-29 用户「为什么会话全部收在已处理里面了」）**：
 * 【实证·上游仓 `conversationTurnWorkSegments.ts:196-206`】折叠区 = 最后一条
 * assistantText **之前**的过程行（工具/思考）；**轮尾回复正文恒可见**
 * （visibleAssistantTextRow 及其后行在折叠区外）。Android 此前把整轮
 * （含最终回复）都收进折叠摘要——用户进会话只看到「已处理 · 探索 N 项…」和
 * 用户气泡，agent 的回答全被埋掉。
 *
 * 触发条标签也对齐 web `AssistantHistoryStatus`（ConversationTurnGroup.tsx:574-583）：
 * 有权威工时 → 「已工作 N 分 M 秒」（web workedFor）；中断 → 「已停止」；
 * 无工时（旧桌面）→ 退化统计串「已处理 · 探索 N 项…」。
 * 散行单元（turnIndex < 0：在途回显/会话级卡）恒展开且不出触发条。
 */
@Composable
private fun TurnSection(
    turn: cn.zhupi.android.app.ui.chat.TurnUnit,
    expanded: Boolean,
    onToggleWork: () -> Unit,
    /** 是否为本会话最后一个回合（「工作中」行只挂末轮）。 */
    isLastTurn: Boolean,
    /** 行级反馈回调（轮尾动作行用；null = 演示态不出入口）。 */
    onFeedback: ((ChatMessage, Boolean?) -> Unit)?,
    /** 消息动作「Fork」回调（携带具体行游标）。 */
    onForkMessage: ((ChatMessage) -> Unit)?,
    /** P-11：纯工具轮或折叠区外提取轮文件变更摘要条加载回调。 */
    onLoadCollapsedTurnChanges: ((suspend (cn.zhupi.android.protocol.TurnFileChanges) -> List<cn.zhupi.android.protocol.TurnFileChangeItem>))? = null,
    renderMessage: @Composable (ChatMessage, Boolean) -> Unit,
) {
    val loose = turn.index < 0
    val allVisible = loose || turn.isRunning || expanded
    Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.md)) {
        turn.userMessages.forEach { renderMessage(it, false) }
        if (turn.workItems.isNotEmpty()) {
            if (!loose && !turn.isRunning) {
                // 完成态触发条（轮顶，web AssistantHistoryStatus 同位；折叠/展开共用）
                TurnWorkSummaryRow(
                    summary = turn.summary(),
                    collapsed = !expanded,
                    onClick = onToggleWork,
                    workedFor = turn.workItems.lastOrNull()?.turnWork
                        ?.takeIf { it.state == TurnWorkStatus.State.Completed }
                        ?.durationMs?.let { formatWorkedDuration(it) },
                    interrupted = turn.workItems.lastOrNull()?.turnWork
                        ?.state == TurnWorkStatus.State.Interrupted,
                )
            }
            if (allVisible) {
                turn.workItems.forEachIndexed { workIndex, workItem ->
                    // 轮尾裁决（2026-11-28 用户「多出几个点赞的行」）：赞/踩只挂轮内最后
                    // 一条 assistantText（web hideAssistantActions={!item.latest} 同义）
                    renderMessage(
                        workItem,
                        cn.zhupi.android.app.ui.chat.TurnGrouping.isLatestAssistantText(
                            turn.workItems, workIndex,
                        ),
                    )
                }
            } else {
                // 折叠态：只渲染**末条 assistantText 起**的尾部（回复正文 + 其后行恒可见
                // ——web visibleAssistantTextRow 折叠区外同口径）；无正文轮（纯工具）不出
                val lastTextIndex = turn.workItems.indexOfLast { it.rowKind == "assistantText" }
                if (lastTextIndex >= 0) {
                    turn.workItems.forEachIndexed { workIndex, workItem ->
                        if (workIndex >= lastTextIndex) {
                            renderMessage(
                                workItem,
                                cn.zhupi.android.app.ui.chat.TurnGrouping.isLatestAssistantText(
                                    turn.workItems, workIndex,
                                ),
                            )
                        }
                    }
                }
                // P-11：将被折叠区（纯工具轮 lastTextIndex < 0 或 workIndex < lastTextIndex）吞掉的轮文件变更摘要条外提呈现
                val hiddenTurnChanges = turn.workItems
                    .filterIndexed { idx, _ -> lastTextIndex < 0 || idx < lastTextIndex }
                    .mapNotNull { it.turnChanges?.takeIf { c -> c.files > 0 } }
                hiddenTurnChanges.forEach { changes ->
                    cn.zhupi.android.app.ui.chat.MessageChangeSummaryBar(
                        turnChanges = changes,
                        onLoad = onLoadCollapsedTurnChanges?.let { loader -> { loader(changes) } },
                    )
                }
            }
            // 轮尾动作行（web deferAssistantActions：渲染在**回合最末尾**——
            // ConversationTurnGroup.tsx:1592-1613 文件 summary 之后；条件同
            // canRenderAssistantActions :1407 = 轮尾 assistantText 行 complete；
            // 中间段行内不渲染，只有这一处）
            val tailText = turn.workItems.lastOrNull { it.rowKind == "assistantText" }
            if (tailText != null && tailText.status != MessageStatus.streaming) {
                MessageActionRow(
                    message = tailText,
                    onFeedback = onFeedback,
                    onFork = onForkMessage?.let { cb -> { cb(tailText) } },
                    isLatestInTurn = true,
                )
            }
            // 「工作中 N 分 N 秒」只挂末轮**运行中**时（web TurnChatLoadingSlot 轮尾同位；
            // 完成态时长已上移到轮顶触发条——web AssistantHistoryStatus 在历史段头，
            // 轮尾不再重复出「已工作」）
            val trailingWork = turn.workItems.lastOrNull()?.turnWork
            if (isLastTurn && trailingWork?.state == TurnWorkStatus.State.Running) {
                TurnWorkFooterRow(trailingWork)
            }
        }
    }
}

/**
 * 会话投影错误横幅（web `ChatErrorBanner` 移动端子集；iOS `ChatErrorBannerView` 同构）。
 *
 * 用户报障「执行错误在 app 端无显示」：web 有
 * 「ⓘ Cannot connect to API: write EPIPE | 展开详情 | 复制 | 反馈问题 | ✕」，
 * App 此前完全没有这一面（`control.lastError` 零消费点）。
 *
 * 移动端裁剪（如实登记）：保留图标 + 文案 + 展开详情（detail 在场）+ 复制 + 关闭；
 * 去掉「反馈问题」（web 走桌面上报后台，移动端无该服务，§5-13 不造假入口）与
 * 模型配置类专用 CTA（属设置面链路）。
 * 【实证·上游仓 ChatErrorBanner.tsx:277-400 渲染结构 + 306-357 详情 dialog】
 */
/**
 * 错误横幅人话文案参数（调用方 Composable 作用域预解析传入——本函数非 Composable，
 * 判定词表 epipe/econn 等是英文原文关键词匹配，与文案资源解耦）。
 */
private data class FriendlyChatErrorCopy(
    val connInterrupted: String,
    val desktopFault: String,
    val desktopFolder: String,
)

@Composable
private fun rememberFriendlyChatErrorCopy(): FriendlyChatErrorCopy = FriendlyChatErrorCopy(
    connInterrupted = stringResource(R.string.chat_err_conn_interrupted),
    desktopFault = stringResource(R.string.chat_err_desktop_fault),
    desktopFolder = stringResource(R.string.chat_err_desktop_folder),
)

private fun friendlyChatErrorText(raw: String, developerMode: Boolean, copy: FriendlyChatErrorCopy): String {
    if (developerMode) return raw
    val lower = raw.lowercase()
    if ("epipe" in lower || "econn" in lower || "socket" in lower || "timeout" in lower || "timed out" in lower) {
        return copy.connInterrupted
    }
    if ("rpcerror" in lower || "fault." in lower || "proto." in lower) {
        return copy.desktopFault
    }
    return raw.replace(Regex("""/(?:Users|var|tmp|private)/[^\s，。,;:]+"""), copy.desktopFolder)
}

@Composable
private fun ApiRetryBannerRow(retry: cn.zhupi.android.protocol.ApiRetryState) {
    val isDeveloperMode = LocalAppSettings.current.effectiveDeveloperMode
    var nowMs by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis())
    }
    LaunchedEffect(retry) {
        nowMs = System.currentTimeMillis()
        if (retry.nextRetryAt != null) {
            while (true) {
                kotlinx.coroutines.delay(1_000L)
                nowMs = System.currentTimeMillis()
            }
        }
    }
    val remainingSec = retry.nextRetryAt?.let { next ->
        val diff = ((next - nowMs) + 999L) / 1000L
        diff.coerceAtLeast(0L).toInt()
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(cn.zhupi.android.app.ui.theme.ZhupiOrangeDim)
            .border(1.dp, ZhupiOrange.copy(alpha = cn.zhupi.android.app.ui.theme.ZhupiAlpha.half), ZhupiRadius.medium)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
            .testTag("05-api-retry-banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(12.dp),
            strokeWidth = 2.dp,
            color = ZhupiOrange,
        )
        Text(
            text = stringResource(R.string.chat_api_retry_reconnecting),
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            color = ZhupiText,
        )
        Text(
            text = if (retry.maxAttempts > 0) "${retry.attempt}/${retry.maxAttempts}" else "${retry.attempt}",
            style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
            color = ZhupiOrange,
        )
        if (remainingSec != null) {
            Text(
                text = if (remainingSec > 0) {
                    stringResource(R.string.chat_api_retry_in_seconds, remainingSec)
                } else {
                    stringResource(R.string.chat_api_retry_soon)
                },
                style = TextStyle(fontSize = 11.sp),
                color = ZhupiText2,
            )
        }
        val reason = retry.reasonCode?.takeIf { it.isNotEmpty() }
        if (isDeveloperMode && reason != null) {
            Text(
                text = reason,
                style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                color = ZhupiText3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ChatErrorBannerRow(
    error: cn.zhupi.android.protocol.SessionErrorInfo,
    onDismiss: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val isDeveloperMode = LocalAppSettings.current.effectiveDeveloperMode
    val errorCopy = rememberFriendlyChatErrorCopy()
    val displayMessage = remember(error.message, isDeveloperMode, errorCopy) {
        friendlyChatErrorText(error.message, isDeveloperMode, errorCopy)
    }
    var showDetail by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgElevated)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
            .testTag("05-error-banner"),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            androidx.compose.material3.Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = ZhupiOrange,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = displayMessage,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = ZhupiText,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = ZhupiSpacing.sm),
            )
            androidx.compose.material3.IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .testTag("05-error-banner-dismiss"),
            ) {
                androidx.compose.material3.Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.chat_error_dismiss),
                    tint = ZhupiText3,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
            if (error.detail != null && isDeveloperMode) {
                ErrorBannerAction(stringResource(R.string.chat_error_details), "05-error-banner-details") {
                    showDetail = true
                }
            }
            ErrorBannerAction(
                if (copied) stringResource(R.string.chat_error_copied)
                else stringResource(R.string.chat_error_copy),
                "05-error-banner-copy",
            ) {
                // web `buildErrorCopyText`（ChatErrorBanner.tsx:255-269）：摘要 + TraceID + 详情
                val parts = buildList {
                    add(displayMessage)
                    if (isDeveloperMode) {
                        error.traceId?.let { add("TraceID: $it") }
                        error.detail?.let { add(it) }
                    }
                }
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(parts.joinToString("\n\n")))
                copied = true
            }
        }
    }
    if (showDetail) {
        // web 用 Dialog（长错误内嵌会把消息区撑高、滚动跳动——注释 :332-335 同理由）
        androidx.compose.ui.window.Dialog(onDismissRequest = { showDetail = false }) {
            androidx.compose.foundation.layout.Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ZhupiRadius.medium)
                    .background(ZhupiBg)
                    .padding(ZhupiSpacing.lg)
                    .testTag("05-error-detail-sheet"),
            ) {
                Text(
                    text = error.message,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ZhupiText,
                )
                androidx.compose.foundation.rememberScrollState().let { scroll ->
                    Text(
                        text = error.detail ?: "",
                        fontSize = 12.sp,
                        color = ZhupiText2,
                        modifier = Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(scroll)
                            .padding(top = ZhupiSpacing.md),
                    )
                }
            }
        }
    }
}

@Composable
private fun ErrorBannerAction(title: String, tag: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
            .clip(ZhupiRadius.small)
            .background(ZhupiBgCard)
            .clickable(onClick = onClick)
            .padding(horizontal = ZhupiSpacing.md)
            .testTag(tag),
    ) {
        Text(
            text = title,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = ZhupiText2,
        )
    }
}

/**
 * 轮尾工时行（web `ConversationTurnGroup.tsx:574-583` 四态文案 +
 * `chat-loading.tsx` 运行态计时；iOS `TurnWorkFooterView` 同构）。
 *
 * - `Running` → 「工作中 {时长}」（时长 = 权威 durationMs，缺则按 startedAt 对当前时钟求差）
 * - `Interrupted` → 「已停止」（不再报时长，web 同口径）
 * - `Completed` 有 durationMs → 「已工作 {时长}」
 * - `Completed` 无 durationMs → 「已处理」
 *
 * 时长**绝不本地累积**：只有 Running 才吃当前时钟（web 注释：「完成态缺少
 * activeMs/endedAt 时不能继续吃当前时钟，否则历史『已工作』会随时间增长」）。
 */
@Composable
private fun TurnWorkFooterRow(work: cn.zhupi.android.protocol.TurnWorkStatus) {
    // 运行中且无权威时长才起计时器（完成态零成本，web 同纪律）
    val ticking = work.state == cn.zhupi.android.protocol.TurnWorkStatus.State.Running &&
        work.durationMs == null
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ticking) {
        if (!ticking) return@LaunchedEffect
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val text: String = when (work.state) {
        cn.zhupi.android.protocol.TurnWorkStatus.State.Running -> {
            val elapsed: Long = work.durationMs
                ?: work.startedAt?.let { (now - it).coerceAtLeast(0L) }
                ?: 0L
            stringResource(R.string.chat_turn_working_for, formatRunningWorkDuration(elapsed))
        }
        cn.zhupi.android.protocol.TurnWorkStatus.State.Interrupted ->
            stringResource(R.string.chat_turn_stopped)
        cn.zhupi.android.protocol.TurnWorkStatus.State.Completed -> {
            val duration = work.durationMs
            if (duration != null) {
                stringResource(R.string.chat_turn_worked_for, formatWorkedDuration(duration))
            } else {
                stringResource(R.string.chat_turn_worked)
            }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 正文左沿 = AgentAvatar 22dp + 行内间距 8dp（chat 页正文统一缩进）。
            // 写成令牌组合（ZhupiSpacing.xxl 32dp ≈ 30dp 视觉同位）——TypographyScaleGuardTest
            // 禁止 padding 里出现 dp 字面量，这里走令牌档
            .padding(start = ZhupiSpacing.xxl, top = ZhupiSpacing.xxs)
            .testTag("05-turn-work-footer"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (work.state == cn.zhupi.android.protocol.TurnWorkStatus.State.Running) {
            CircularProgressIndicator(
                modifier = Modifier.size(11.dp),
                strokeWidth = 2.dp,
                color = ZhupiText3,
            )
            Spacer(Modifier.size(ZhupiSpacing.xs))
        }
        Text(
            text = text,
            fontSize = 12.sp,
            color = ZhupiText3,
            // 等宽数字：每秒跳动时文字宽度不抖（web font-mono tabular-nums 同义）
            style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

/**
 * 工作流里一秒一秒涨的时长（web `formatRunningWorkDuration` 逐条对齐）：
 * **按已完整经过的秒向下取整**（秒表感），且一旦到分钟就**恒显分钟**
 * （`1 分 0 秒` 而不是 `1 分`）——运行中数字每秒变，省略零段会让宽度跳动。
 * 段位文案走资源模板（zh「N 时/N 分/N 秒」· en「Nh/Nm/Ns」与 iOS 同源）。
 */
@Composable
private fun formatRunningWorkDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    val parts = mutableListOf<String>()
    if (hours > 0) parts.add(stringResource(R.string.dur_h, hours))
    if (hours > 0 || minutes > 0) parts.add(stringResource(R.string.dur_m, minutes))
    parts.add(stringResource(R.string.dur_s, seconds))
    return parts.joinToString(" ")
}

/**
 * 已完成回合的工时文案（web `formatConversationWorkDuration` 同口径）：
 * 天/时/分/秒里只写非零的，**最多两段**（`1 时 3 分`，不写秒）；
 * 秒向最近取整且至少 1 秒（`0.4 秒` 写成 `1 秒` 而不是 `0 秒`）。
 * 段位文案走资源模板（zh「N 天/N 时/N 分/N 秒」· en「Nd/Nh/Nm/Ns」）。
 */
@Composable
private fun formatWorkedDuration(durationMs: Long): String {
    val totalSeconds = ((durationMs + 500) / 1000).coerceAtLeast(1)
    val days = totalSeconds / 86400
    val hours = (totalSeconds % 86400) / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    val parts = mutableListOf<String>()
    if (days > 0) parts.add(stringResource(R.string.dur_d, days))
    if (hours > 0) parts.add(stringResource(R.string.dur_h, hours))
    if (minutes > 0) parts.add(stringResource(R.string.dur_m, minutes))
    if (seconds > 0 || parts.isEmpty()) parts.add(stringResource(R.string.dur_s, seconds))
    return parts.take(2).joinToString(" ")
}

/** 回合工作摘要行（「已工作 · 探索 N 项 · 运行 N 条命令 · 更改 N 个文件」；运行中=工作中…）。 */
@Composable
private fun TurnWorkSummaryRow(
    summary: cn.zhupi.android.app.ui.chat.WorkSummary,
    collapsed: Boolean,
    onClick: () -> Unit,
    running: Boolean = false,
    /** 权威工时标签（「已工作 22 分 32 秒」；web workedFor——有工时**替代**统计串） */
    workedFor: String? = null,
    /** 中断态（「已停止」不报时长——web 同口径） */
    interrupted: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.small)
            .clickable(onClick = onClick)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.tiny)
            .testTag("05-turn-summary"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (running) {
            CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            Text(if (collapsed) "▸" else "▾", fontSize = 11.sp, color = ZhupiText3)
        }
        Spacer(Modifier.size(6.dp))
        Text(
            text = when {
                interrupted -> stringResource(R.string.chat_turn_stopped)
                workedFor != null -> stringResource(R.string.chat_turn_worked_for, workedFor)
                else -> turnWorkSummaryText(summary, running)
            },
            fontSize = 12.sp,
            color = ZhupiText3,
            // 两行：摘要有五个分段（探索/命令/更改/思考…），单行在 400dp 屏必被截成
            // 「… · 思考 20 …」——真机上读作「信息不全」（折叠态本身已省空间，不必再省这一行）
            maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun turnWorkSummaryText(
    summary: cn.zhupi.android.app.ui.chat.WorkSummary,
    running: Boolean,
): String {
    if (running) return stringResource(R.string.chat_turn_working)
    val parts = ArrayList<String>()
    if (summary.exploreCount > 0) {
        parts.add(pluralStringResource(R.plurals.chat_turn_summary_explore_pl, summary.exploreCount, summary.exploreCount))
    }
    if (summary.commandCount > 0) {
        parts.add(stringResource(R.string.chat_turn_summary_command, summary.commandCount))
    }
    if (summary.changeCount > 0) {
        parts.add(pluralStringResource(R.plurals.chat_turn_summary_change_pl, summary.changeCount, summary.changeCount))
    }
    if (summary.reasoningCount > 0) {
        parts.add(stringResource(R.string.chat_turn_summary_reasoning, summary.reasoningCount))
    }
    val head = stringResource(R.string.chat_turn_worked)
    return if (parts.isEmpty()) head else "$head · ${parts.joinToString(" · ")}"
}

// MARK: - G49 滚动位置记忆（web chatSessionScrollMemory.ts 同构，2026-11-25 与 iOS 同步）
//
// 进程内 LRU 200（web MAX_ENTRIES 同值；web 存绝对 scrollTop、键 workspace::pane::session
// ——Android 单 pane，键 workspace::session:{id}；恢复面 = 顶层可见条目下标的移动端近似）。
// 只在内存：进程死即清，与 web 行为一致。

object ChatScrollMemory {
    private const val capacity = 200
    private val entries = LinkedHashMap<String, Int>() // 键 → 顶层可见条目下标；迭代序 = 访问序

    /** 键格式：workspace::session:{conversationId}（当前连接单工作区，workspace 恒同——
     * 键内含 sessionId 已足够隔离；前缀保留 workspace 语义与 web 对齐）。 */
    fun key(conversationId: String): String = "ws::session:$conversationId"

    fun save(key: String, itemIndex: Int) {
        entries.remove(key)
        entries[key] = itemIndex
        while (entries.size > capacity) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
    }

    /** 读即 touch（web :116-125 同口径）。 */
    fun load(listKey: String): Int? {
        val value = entries.remove(listKey) ?: return null
        entries[listKey] = value
        return value
    }

    fun clearKey(listKey: String) {
        entries.remove(listKey)
    }
}

// MARK: - G6 待办清单展开 sheet 内容（web ConversationStatusPanel PlanStatusSection 同构）
//
// 上游展开态 = 全量渲染 plan.items（completed 删除线+最淡色、inProgress 箭头、pending
// 空心点）；v4.0.0 无「>6 条焦点窗」，全量直出。

@Composable
internal fun TodoListSheetContent(
    plan: PlanPanelSummary,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ZhupiSpacing.lg)
            .padding(bottom = ZhupiSpacing.lg)
            .testTag("05-todo-sheet"),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
    ) {
        plan.title?.takeIf { it.isNotBlank() }?.let { title ->
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiText,
            )
        }
        plan.items.forEach { item ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("05-todo-item"),
            ) {
                Text(
                    text = item.glyph,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (item.isDone) ZhupiAccent else (if (item.isRunning) ZhupiSeal else ZhupiText3),
                )
                Text(
                    text = item.title,
                    fontSize = 13.sp,
                    color = if (item.isDone) ZhupiText3 else ZhupiText,
                    textDecoration = if (item.isDone) TextDecoration.LineThrough else null,
                )
            }
        }
        if (plan.items.isEmpty()) {
            Text(text = stringResource(R.string.chat_todos_empty), fontSize = 12.sp, color = ZhupiText3)
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
/** 斜杠命令内建集（iOS builtinSlashCommands :1494-1503 同表——/goal 客户端拦截、
 * /plan /compact 客户端拦截语义、/workflow 桌面本体技能命令原文直发）。 */
private val builtinSlashCommands = listOf(
    "goal" to R.string.slash_desc_goal,
    "plan" to R.string.slash_desc_plan,
    "workflow" to R.string.slash_desc_workflow,
    "compact" to R.string.slash_desc_compact,
)

/**
 * 插件提及插入载体（web buildPluginMentionMarkdown 移植）：`[@名称](plugin://pluginId)`
 * ——label 仅展示、身份只在 destination；label 的 `\` `[` `]` 逐字转义（mentionMarkdown.ts
 * escapeMarkdownLabel 同规）。
 */
private fun pluginMentionMarkdown(name: String, pluginId: String): String {
    val label = name
        .replace("\\", "\\\\")
        .replace("[", "\\[")
        .replace("]", "\\]")
    return "[@$label](plugin://$pluginId)"
}

/** 触发候选面分节标题（web slashCommandPanelSections 段标题的移动对位）。 */
@Composable
private fun PanelSectionHeader(title: String) {
    Text(
        text = title,
        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
        color = ZhupiText3,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
    )
}

/** 触发候选面状态行（载入中/空态/输入提示——读面失败退空态如实，不造假面）。 */
@Composable
private fun PanelHintRow(text: String, tag: String) {
    Text(
        text = text,
        style = TextStyle(fontSize = 11.sp),
        color = ZhupiText3,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
            .testTag(tag),
    )
}

/** 触发候选行（"/cmd" "$skill" "#session" 同构；iOS slashMenu 行 38dp 同规格）。 */
@Composable
private fun TriggerCandidateRow(
    symbol: String,
    title: String,
    description: String,
    onClick: () -> Unit,
    tag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
            .heightIn(min = 38.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = symbol + title,
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            ),
            color = ZhupiAccent,
        )
        Spacer(Modifier.size(ZhupiSpacing.sm))
        Text(
            text = description,
            style = TextStyle(fontSize = 11.sp),
            color = ZhupiText3,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

/** ＋ 附件来源（iOS AttachmentSourceSheet 同构三通道：拍照/照片与视频/文件——
 * 「上传不了」真机反馈 2026-11-26：原仅照片选择器单通道，文件类无法上传）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachSourceSheet(
    onDismiss: () -> Unit,
    onCamera: () -> Unit,
    onPhotos: () -> Unit,
    onFiles: () -> Unit,
    onPasteClipboard: () -> Unit,
    onMentionFile: () -> Unit,
    onLastInput: () -> Unit,
    onWhiteboard: () -> Unit = {},
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = cn.zhupi.android.app.ui.theme.ZhupiBgElevated,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = ZhupiSpacing.lg)
                .padding(bottom = ZhupiSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            Text(
                text = stringResource(R.string.attach_source_title),
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                color = ZhupiText3,
                modifier = Modifier.padding(horizontal = ZhupiSpacing.xs),
            )
            AttachSourceRow(
                imageVector = Icons.Outlined.PhotoCamera,
                label = stringResource(R.string.attach_source_camera),
                onClick = onCamera,
            )
            AttachSourceRow(
                imageVector = Icons.Outlined.PhotoLibrary,
                label = stringResource(R.string.attach_source_photos),
                onClick = onPhotos,
            )
            AttachSourceRow(
                imageVector = Icons.Outlined.Folder,
                label = stringResource(R.string.attach_source_files),
                onClick = onFiles,
            )
            AttachSourceRow(
                imageVector = Icons.Outlined.ContentPaste,
                label = stringResource(R.string.add_paste_clipboard),
                onClick = onPasteClipboard,
            )
            HorizontalDivider(color = ZhupiBorder)
            AttachSourceRow(
                imageVector = Icons.Outlined.AlternateEmail,
                label = stringResource(R.string.add_mention_file),
                onClick = onMentionFile,
            )
            AttachSourceRow(
                imageVector = Icons.Outlined.History,
                label = stringResource(R.string.add_last_input),
                onClick = onLastInput,
            )
            AttachSourceRow(
                imageVector = Icons.Outlined.Draw,
                label = stringResource(R.string.whiteboard_title),
                onClick = onWhiteboard,
                tag = "05-act-whiteboard",
            )
            Spacer(Modifier.height(ZhupiSpacing.xs))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(ZhupiBgInput)
                    .clickable(onClick = onDismiss),
            ) {
                Text(
                    text = stringResource(R.string.action_cancel),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = ZhupiText2,
                )
            }
        }
    }
}

@Composable
private fun AttachSourceRow(
    imageVector: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    tag: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = 48.dp)
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .clickable(onClick = onClick)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(ZhupiAccentDim),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = imageVector,
                contentDescription = null,
                tint = ZhupiAccent,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.size(ZhupiSpacing.md))
        Text(
            text = label,
            style = TextStyle(fontSize = 14.sp),
            color = ZhupiText,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = ZhupiText3,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * LazyColumn 底对齐滚底（2026-12-20 Android 小屏走查 A-D5 根修）。
 *
 * 旧实现 `scrollToItem(last, -viewport)`：负 offset 的语义是「末项顶边落在视口顶**以下**
 * |offset| 处」——LazyColumn 先向更早项回退补位，补不满就钳到列表**起点**。末轮短于一屏时
 * 因越界被钳到末端才碰巧正确；末轮高过视口（小屏 / 键盘弹起 / 长回复 / 带审批卡的会话）时
 * 落点是末轮**之前**的内容甚至列表顶部：进会话首帧不在底部、发消息后看不到回复，
 * 「回到底部」钮点了也原地不动（点击已置 followingTail=true，钮还随即消失）。
 *
 * 现实现三步：① 等布局追上组合（首屏 / 新行刚进组合时 `layoutInfo` 还是上一帧的——
 * 项数与尺寸都不可信）；② 用**已测得**的末项高度直接算「末轮最后一屏」的顶对齐 offset
 * （末项尚未量过则先落其顶边）；③ 按真实几何差值补滚（`scrollBy` 自带末端钳制——
 * 末轮短于一屏时差值为负即零滚动）。`scrollToItem`/`animateScrollToItem` 返回时布局已
 * 重新测量，③ 读到的是当前内容的高度。
 *
 * @param expectedTotal 当前组合应有的总项数（翻页头行 + turn 数）
 */
private suspend fun LazyListState.alignToBottom(animated: Boolean, expectedTotal: Int) {
    withTimeoutOrNull(2_000) {
        snapshotFlow { layoutInfo.totalItemsCount }.first { it >= expectedTotal }
    }
    val last = (layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
    if (last < 0) return
    val knownSize = layoutInfo.visibleItemsInfo.firstOrNull { it.index == last }?.size
    val viewport = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).coerceAtLeast(0)
    val headOffset = if (knownSize != null) (knownSize - viewport).coerceAtLeast(0) else 0
    if (animated) animateScrollToItem(last, headOffset) else scrollToItem(last, headOffset)
    val info = withTimeoutOrNull(2_000) {
        snapshotFlow { layoutInfo.visibleItemsInfo.firstOrNull { it.index == last } }.first { it != null }
    } ?: return
    // 目标 = 列表真底（末项底边 + 列表底部 contentPadding 贴视口底）
    val distance = info.offset + info.size + layoutInfo.afterContentPadding - layoutInfo.viewportEndOffset
    if (distance > 0) {
        if (animated) animateScrollBy(distance.toFloat()) else scrollBy(distance.toFloat())
    }
}

/** 贴底复核（与 ChatScreen 的 atTail 同口径：末项底边距视口底 ≤ 48px）。 */
private fun LazyListState.isAtTailNow(): Boolean {
    val info = layoutInfo
    val total = info.totalItemsCount
    val lastVisible = info.visibleItemsInfo.lastOrNull() ?: return total == 0
    return lastVisible.index >= total - 1 &&
        lastVisible.offset + lastVisible.size <= info.viewportEndOffset + 48
}
