package cn.zhupi.android.app.ui.chat

// 会话面板区（iOS SessionPanelsView.swift 直译；goal/plan/工作流/btw 后台/side 子代理）。
//
// 三点桌面基准诉求（iOS 文件头 :1-13 逐字语义）：
// 1. 可折叠——默认收起为一行 chips（数据在场的面板才出 chip），点选展开、再点收起；
//    面板自带收起头（chips 行在消息滚动流内会被推出可视区，收起动作必须在面板本体上）；
// 2. 逐项展开——工作流阶段行**无条件可展开**（桌面 WorkflowRunPhaseList.tsx 同构：
//    此前「有子代理实例才可展开」时无实例行点了没反应——用户报障「点击工作流某项不
//    展开」）；带 sessionId 的子代理实例行可下钻只读转录；
// 3. 控制面——目标暂停/继续（pauseGoal/resumeGoal）、子代理模型（amendWorkflowRunSettings
//    .subagentModel）、并发 agent 数（amendWorkflowRunSettings.maxConcurrency）、运行
//    取消/恢复（cancelBackgroundWork/resumeWorkflowRun【实证·上游仓 command.ts:221/:228】）。
// 边界不变：全部为「客户端发命令、桌面代执行」（ReadOnlyGate command 类放行）。
//
// 面板控制失败反馈**常驻**（下次动作或离开会话清；「失败 3s 气泡一律改常驻」任务口径），
// 成功提示 3s 自清（VM ControlSuccessHint 计时）。VM 零文案：枚举/布尔由本层映射资源。

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Anchor
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.TrackChanges
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import cn.zhupi.android.protocol.TurnFileChanges
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.common.horizontalEdgeFade
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiAccentDim
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgElevated
import cn.zhupi.android.app.ui.theme.ZhupiBgCode
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBlue
import cn.zhupi.android.app.ui.theme.ZhupiBlueDim
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiGreen
import cn.zhupi.android.app.ui.theme.ZhupiBorderStrong
import cn.zhupi.android.app.ui.theme.ZhupiOrange
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiRedDim
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.app.ui.theme.ZhupiSeal
import cn.zhupi.android.app.ui.theme.ZhupiTabbarBg
import cn.zhupi.android.app.ui.theme.pressableScale
import cn.zhupi.android.protocol.BackgroundWorkSummary
import cn.zhupi.android.protocol.BackgroundBashOutputInfo
import cn.zhupi.android.protocol.ChatMessage
import cn.zhupi.android.protocol.MessageRole
import cn.zhupi.android.protocol.PlanPanelSummary
import cn.zhupi.android.protocol.RemoteGoalSummary
import cn.zhupi.android.protocol.SubagentSessionSummary
import cn.zhupi.android.protocol.WorkflowActorSummary
import cn.zhupi.android.protocol.WorkflowNodeSummary
import cn.zhupi.android.protocol.WorkflowRunSummary
import cn.zhupi.android.protocol.WorkflowRunSavedRef
import cn.zhupi.android.protocol.WorkflowRunSaveOutcome
import cn.zhupi.android.protocol.WorkflowStepStatus
import kotlinx.coroutines.launch

/** 面板体限高（iOS maxHeight 292 同口径：小内容贴合、大内容封顶内部滚动）。 */
private val PANEL_BODY_MAX_HEIGHT = 280.dp

/** 会话面板种类（iOS SessionPanelKind :15-38 直译）。 */
enum class SessionPanelKind {
    Goal,
    Plan,
    Workflow,
    Works,
    Subagents,
    ;

    val labelRes: Int
        get() = when (this) {
            Goal -> R.string.panel_goal
            Plan -> R.string.panel_plan
            Workflow -> R.string.panel_workflow
            Works -> R.string.panel_works
            Subagents -> R.string.panel_subagents
        }

    /** 单色线性矢量图标（对齐 Material Outlined 视觉语言）。 */
    val icon: ImageVector
        get() = when (this) {
            Goal -> Icons.Outlined.Flag
            Plan -> Icons.Outlined.FormatListBulleted
            Workflow -> Icons.Outlined.AccountTree
            Works -> Icons.Outlined.Schedule
            Subagents -> Icons.Outlined.SmartToy
        }
}

/**
 * 会话面板区（chips 行 + 半屏 Sheet 承载面板体；数据缺席的 Panel 不出 chip）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionPanelsSection(
    viewModel: ChatViewModel,
    expanded: SessionPanelKind?,
    onExpandedChange: (SessionPanelKind?) -> Unit,
    modifier: Modifier = Modifier,
    onOpenChanges: (() -> Unit)? = null,
) {
    val goal by viewModel.goalSummary.collectAsStateWithLifecycle()
    val plan by viewModel.planPanel.collectAsStateWithLifecycle()
    val runs by viewModel.workflowRuns.collectAsStateWithLifecycle()
    val works by viewModel.backgroundWorks.collectAsStateWithLifecycle()
    val subagents by viewModel.subagentSessions.collectAsStateWithLifecycle()
    val subagentProjection by viewModel.subagentProjection.collectAsStateWithLifecycle()
    val chatMessages by viewModel.messages.collectAsStateWithLifecycle()
    val activityDismissed by viewModel.activitySummaryDismissed.collectAsStateWithLifecycle()
    val activityAvatarDismissed by viewModel.activityAvatarDismissed.collectAsStateWithLifecycle()
    val completedActivityCount by viewModel.completedActivityCount.collectAsStateWithLifecycle()
    val latestFileChanges by viewModel.latestFileChanges.collectAsStateWithLifecycle()
    val subagentDirectory by viewModel.subagentDirectory.collectAsStateWithLifecycle()
    val directoryFailure by viewModel.subagentDirectoryFailure.collectAsStateWithLifecycle()
    val directorySupported by viewModel.subagentDirectorySupported.collectAsStateWithLifecycle()
    val directoryFailureText by viewModel.directoryFailureText.collectAsStateWithLifecycle()
    val controlFailure by viewModel.controlFailure.collectAsStateWithLifecycle()
    val controlSuccess by viewModel.controlSuccess.collectAsStateWithLifecycle()
    val transcript by viewModel.actorTranscriptSheet.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val available = remember(goal, plan, runs, works, subagents) {
        buildList {
            if (goal != null) add(SessionPanelKind.Goal)
            if (plan != null) add(SessionPanelKind.Plan)
            if (runs.isNotEmpty()) add(SessionPanelKind.Workflow)
            if (works.isNotEmpty()) add(SessionPanelKind.Works)
            if (subagents.isNotEmpty()) add(SessionPanelKind.Subagents)
        }
    }

    // 本轮 Hook 详情（hookInvocation 行不进消息流，按轮汇总；web 同构）
    val hooksThisTurn = remember(chatMessages) {
        chatMessages.mapNotNull { it.hookInvocation }
    }
    val hookInvocationCount = hooksThisTurn.sumOf { it.hookCount }

    // 子代理目录能力探测（有历史 + 未探测才打一发；结果缓存到 store）
    LaunchedEffect(subagentProjection, directorySupported) {
        val endedTotal = subagentProjection?.endedTotal ?: 0
        if (directorySupported == null && endedTotal > 0) {
            viewModel.probeSubagentDirectorySupport()
        }
    }

    // v4.0.0 活动摘要行（web ConversationStatusPanel 的 activity 胶囊）：
    // 运行中/已结束/历史目录三块，数据全空整行不渲染。
    val activitySummary = remember(
        runs, works, subagentProjection, activityDismissed, activityAvatarDismissed, completedActivityCount,
    ) {
        buildActivitySummaryModel(
            workflowRuns = runs,
            backgroundWorks = works,
            subagentProjection = subagentProjection,
            dismissed = activityDismissed,
            completedActivityCount = completedActivityCount,
            // 历史目录条目数：子代理取 endedTotal（v4 权威历史目录总数），
            // 工作流取已结束 run 数（平台侧派生，web endedWorkflowRunCount 同义）
            endedSubagentCount = subagentProjection?.endedTotal ?: 0,
            endedWorkflowRunCount = runs.count { !it.isLive },
            // 子代理目录入口：本端已有 `session/subagents` 查询面（web
            // useSessionSubagents/EndedDirectoryRow 同源）→ 恒可开；是否显示由
            // 「有历史身份（dismissed.subagentIds 非空）+ endedTotal > 0」决定
            // （ActivitySummaryModel 内判，与 web :1252-1273 同口径）。
            // ⚠ 不可写成 `subagentDirectory != null`——那会造成「入口等数据、数据等入口」
            // 的死锁（目录是按需拉取的，点开才加载）。
            // 只在桌面确实暴露 `session/subagents` 时才出入口（能力探测缓存：
            // 桌面 4.0.0 返 `Method not found` → 隐藏，不留坏 affordance）。
            // 未探测（null）时先不出，等探测结果；探测在下方 LaunchedEffect 触发。
            hasDirectoryTargets = directorySupported == true,
            avatarDismissed = activityAvatarDismissed,
        )
    }

    var activitySheetOpen by remember { mutableStateOf(false) }
    var hookSheetOpen by remember { mutableStateOf(false) }
    val latest = latestFileChanges
    val hasAnyStripChip = activitySummary.visible || hookInvocationCount > 0 ||
        available.isNotEmpty() || (latest != null && onOpenChanges != null)

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
        // U-01 单行 32dp 面板胶囊条（全部芯片收束为单行横向滚动条，热区 ≥ 44dp；详情统一走 ModalBottomSheet）
        if (hasAnyStripChip) {
            // A-D17 同轮补齐（2026-12-20）：胶囊条溢出侧两端渐隐（§5-30⑥；iOS 05-session-panels
            // 同构）；渐隐排 horizontalScroll 外侧（顺序要求见 HorizontalEdgeFade）
            val stripScroll = rememberScrollState()
            Row(
                modifier = Modifier
                    .horizontalEdgeFade(stripScroll, ZhupiTabbarBg)
                    .horizontalScroll(stripScroll),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                if (activitySummary.visible) {
                    ActivitySummaryChip(
                        model = activitySummary,
                        selected = activitySheetOpen,
                        onClick = { activitySheetOpen = true },
                    )
                }
                if (hookInvocationCount > 0) {
                    HookDetailsChip(
                        hooks = hooksThisTurn,
                        selected = hookSheetOpen,
                        onClick = { hookSheetOpen = true },
                    )
                }
                available.forEach { kind ->
                    PanelChip(
                        kind = kind,
                        selected = expanded == kind,
                        badge = panelBadgeText(kind, goal, plan, runs, works, subagents),
                        onClick = { onExpandedChange(if (expanded == kind) null else kind) },
                    )
                }
                if (latest != null && onOpenChanges != null) {
                    LatestChangesCapsule(changes = latest, onClick = onOpenChanges)
                }
            }
        }
        if (activitySheetOpen && activitySummary.visible) {
            ActivitySummaryBottomSheet(
                model = activitySummary,
                directory = subagentDirectory,
                directoryFailed = directoryFailure,
                directoryFailureText = directoryFailureText,
                onLoadDirectory = { scope.launch { viewModel.loadSubagentDirectory() } },
                onLoadMore = {
                    val cursor = subagentDirectory?.nextCursor
                    if (cursor != null) scope.launch { viewModel.loadSubagentDirectory(cursor) }
                },
                onDismiss = { activitySheetOpen = false },
            )
        }
        if (hookSheetOpen && hookInvocationCount > 0) {
            HookDetailsBottomSheet(
                hooks = hooksThisTurn,
                onDismiss = { hookSheetOpen = false },
            )
        }
        // 展开面板改为半屏 BottomSheet 承载（chips 常驻顶部占最小高，详情不挤压消息阅读区）
        val kind = expanded
        if (kind != null && kind in available) {
            ModalBottomSheet(
                onDismissRequest = { onExpandedChange(null) },
                containerColor = ZhupiBgElevated,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ZhupiSpacing.lg)
                        .padding(bottom = ZhupiSpacing.xl),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    PanelCollapseHeader(kind = kind, onCollapse = { onExpandedChange(null) })
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = PANEL_BODY_MAX_HEIGHT)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    ) {
                        when (kind) {
                            SessionPanelKind.Goal -> goal?.let { goalValue ->
                                GoalPanelView(
                                    goal = goalValue,
                                    onTogglePause = { scope.launch { viewModel.toggleGoalPause() } },
                                    onEditGoal = { newText ->
                                        scope.launch { viewModel.sendGoal(newText) }
                                    },
                                )
                            }

                            SessionPanelKind.Plan -> plan?.let { PlanPanelView(plan = it) }

                            SessionPanelKind.Workflow -> {
                                // 多 run 逐卡（store 排序：活 run 在前、新 run 优先；被替换旧 run
                                // 沉底为历史，活→死分界处标「历史 run」；每 run 独立控制条）
                                runs.forEachIndexed { index, run ->
                                    if (index > 0 && !run.isLive &&
                                        runs.subList(0, index).any { it.isLive }
                                    ) {
                                        HistoryCaption()
                                    }
                                    WorkflowPanelCard(
                                        viewModel = viewModel,
                                        run = run,
                                        goal = goal,
                                        ordinal = index + 1,
                                    )
                                    if (index < runs.size - 1) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = ZhupiSpacing.xs)
                                                .height(1.dp)
                                                .background(ZhupiBorder),
                                        )
                                    }
                                }
                            }

                            SessionPanelKind.Works -> WorksPanelView(
                                works = works,
                                onCancel = { workId -> scope.launch { viewModel.cancelWork(workId) } },
                                onResume = { workId, name -> scope.launch { viewModel.resumeWork(workId, name) } },
                                onBashOutput = { workId -> viewModel.backgroundBashOutput(workId) },
                            )

                            SessionPanelKind.Subagents -> SubagentsPanelView(
                                subagents = subagents,
                                onOpen = { sub ->
                                    viewModel.openActorTranscript(
                                        title = sub.name ?: sub.agentType,
                                        sessionId = sub.childSessionId,
                                    )
                                },
                                onStop = { sub ->
                                    scope.launch { viewModel.stopSubagent(sub) }
                                },
                            )
                        }
                    }
                }
            }
        }
        // 面板控制反馈行：失败常驻（拒因原文/未送达/未知三态），成功 3s（VM 计时）
        controlFailure?.let { failure ->
            Text(
                text = when (failure) {
                    is ChatViewModel.ControlFailure.Rejected -> failure.text
                    ChatViewModel.ControlFailure.Undelivered ->
                        stringResource(R.string.panel_control_undelivered)
                    ChatViewModel.ControlFailure.UnknownState ->
                        stringResource(R.string.panel_control_unknown)
                },
                style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
                color = ZhupiOrange,
                modifier = Modifier.testTag("05-panel-feedback"),
            )
        }
        if (controlSuccess) {
            Text(
                text = stringResource(R.string.panel_control_success),
                style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
                color = ZhupiAccent,
            )
        }
    }
    // 子代理转录 sheet（工作流 actor 行 / 子代理面板行共用下钻；单路径关闭）
    val transcriptState = transcript
    if (transcriptState != null) {
        ActorTranscriptSheet(
            title = transcriptState.title,
            isLoading = transcriptState.loading,
            messages = transcriptState.messages,
            onClose = { viewModel.closeActorTranscript() },
        )
    }
}

// MARK: 本轮 Hook 详情（v4 hookInvocation 汇总）

/**
 * 本轮 Hook 详情入口（web `ConversationHookDetailsAction` 同构）：
 * 折叠标题「Hook · N 次」+ 展开明细（事件名 / 来源 / 时长 / 状态）。
 *
 * 只统计 `didExecute == true` 的执行（web buildHookDetailItems 同口径：admission-only
 * blocked 不算一次执行）。整行在无执行时不出（调用方已按 hookCount>0 门控）。
 */
@Composable
private fun HookDetailsChip(
    hooks: List<cn.zhupi.android.protocol.HookInvocationInfo>,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val executedCount = remember(hooks) {
        hooks.sumOf { hook -> hook.executions.count { it.didExecute } }
    }
    val hookInteraction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
            .pressableScale(hookInteraction)
            .clickable(interactionSource = hookInteraction, indication = null, onClick = onClick)
            .testTag("05-hook-details-trigger"),
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(
                    if (selected) ZhupiAccentDim.copy(alpha = ZhupiAccentDim.alpha * ZhupiAlpha.half) else ZhupiBgCard,
                )
                .border(
                    1.dp,
                    if (selected) ZhupiAccent.copy(alpha = ZhupiAlpha.half) else ZhupiBorder,
                    RoundedCornerShape(999.dp),
                )
                .padding(horizontal = ZhupiSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Anchor,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = stringResource(R.string.hook_details_label),
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                color = ZhupiText2,
            )
            Text(
                text = "$executedCount",
                style = TextStyle(
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = ZhupiText3,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HookDetailsBottomSheet(
    hooks: List<cn.zhupi.android.protocol.HookInvocationInfo>,
    onDismiss: () -> Unit,
) {
    val items = remember(hooks) {
        hooks.flatMap { hook ->
            hook.executions
                .filter { it.didExecute }
                .sortedBy { it.hookIndex }
                .map { it to hook.hookEventName }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ZhupiBgElevated,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.lg)
                .padding(bottom = ZhupiSpacing.xl)
                .testTag("05-hook-details-content"),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.hook_sheet_title),
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold),
                    color = ZhupiText,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable(onClick = onDismiss),
                ) {
                    Text(
                        text = stringResource(R.string.action_close),
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                        color = ZhupiText2,
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = PANEL_BODY_MAX_HEIGHT)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
            ) {
                items.forEach { (exec, eventName) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // 标题占满余宽后才省略（A-D3，SessionsScreen.SessionRow 同修）：等权
                        // `Text(fill=false)+Spacer` 会把余宽对半分，标题只有一半可用
                        Box(modifier = Modifier.weight(1f)) {
                            Text(
                                text = eventName,
                                style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                                color = ZhupiText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = hookSourceLabel(exec.sourceKind),
                            style = TextStyle(fontSize = 11.sp),
                            color = ZhupiText3,
                        )
                        exec.durationMs?.let { ms ->
                            Text(
                                text = hookDurationText(ms),
                                style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                                color = ZhupiText3,
                            )
                        }
                        exec.displayStatus?.let { status ->
                            hookStatusUi(status)?.let { (statusIcon, color) ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    if (status == "running") {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(9.dp),
                                            strokeWidth = 1.2.dp,
                                            color = ZhupiText3,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = statusIcon,
                                            contentDescription = null,
                                            tint = color,
                                            modifier = Modifier.size(11.dp),
                                        )
                                    }
                                    Text(
                                        text = hookStatusLabel(status),
                                        style = TextStyle(fontSize = 11.sp),
                                        color = color,
                                    )
                                }
                                exec.blockReason?.let { reason ->
                                    Text(
                                        text = "：$reason",
                                        style = TextStyle(fontSize = 11.sp),
                                        color = ZhupiOrange,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 来源词（user / plugin / project；未知原样）。 */
@Composable
private fun hookSourceLabel(sourceKind: String): String = when (sourceKind) {
    "user" -> stringResource(R.string.hook_source_user)
    "plugin" -> stringResource(R.string.hook_source_plugin)
    "project" -> stringResource(R.string.hook_source_project)
    else -> sourceKind
}

/** 时长（web formatHookDuration：<1s 用 ms，否则 s 两位/一位小数）。 */
private fun hookDurationText(durationMs: Long): String {
    val ms = durationMs.coerceAtLeast(0)
    if (ms < 1000) return "${ms}ms"
    val seconds = ms / 1000.0
    return if (ms < 10_000) String.format("%.2fs", seconds) else String.format("%.1fs", seconds)
}

/** 状态图标与色（running 另用转圈，调用方处理；V-05 单色线性矢量替代彩绘 Emoji ⏱）。 */
private fun hookStatusUi(status: String): Pair<ImageVector, Color>? = when (status) {
    "running" -> Icons.Outlined.Sync to ZhupiText3
    "blocked" -> Icons.Outlined.WarningAmber to ZhupiOrange
    "timedOut" -> Icons.Outlined.Schedule to ZhupiOrange
    "cancelled" -> Icons.Outlined.Block to ZhupiText3
    "failed" -> Icons.Outlined.Close to ZhupiRed
    else -> null
}

@Composable
private fun hookStatusLabel(status: String): String = when (status) {
    "running" -> stringResource(R.string.hook_state_running)
    "blocked" -> stringResource(R.string.hook_state_blocked)
    "timedOut" -> stringResource(R.string.hook_state_timed_out)
    "cancelled" -> stringResource(R.string.hook_state_cancelled)
    "failed" -> stringResource(R.string.hook_state_failed)
    else -> status
}

// MARK: v4.0.0 活动摘要行

/**
 * 活动摘要行（web `ConversationStatusPanel` activity 胶囊的移动端同构）：
 * 一行胶囊 = 状态色点/转圈 + 标签（活跃中/已完成/已停止/失败）+ 计数，
 * 点按展开明细（运行中在上、已结束在下，各自带结果点）。
 *
 * 与 web 的**有意简化**（触屏适配，非功能缺失）：
 * - web 头像是多张 agent 面孔叠图 + 结果徽标；移动端用状态色点 + 计数（信息密度等价）；
 * - web 历史目录入口指向侧栏专属页面（子代理目录/工作流目录），移动端无该面 →
 *   [ActivitySummaryModel.hasSubagentDirectory] 恒 false（`hasDirectoryTargets=false`）。
 */
@Composable
private fun ActivitySummaryChip(
    model: ActivitySummaryModel,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val label = stringResource(
        when {
            model.isRunningAny -> R.string.activity_running
            model.result == ActivityResult.Failed -> R.string.activity_failed
            model.result == ActivityResult.Stopped -> R.string.activity_stopped
            else -> R.string.activity_completed
        },
    )
    val accentColor = when {
        model.isRunningAny -> ZhupiAccent
        model.result == ActivityResult.Failed -> ZhupiRed
        model.result == ActivityResult.Stopped -> ZhupiText3
        else -> ZhupiGreen
    }
    val summaryInteraction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
            .pressableScale(summaryInteraction)
            .clickable(interactionSource = summaryInteraction, indication = null, onClick = onClick)
            .testTag("05-activity-summary"),
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(
                    if (selected) ZhupiAccentDim.copy(alpha = ZhupiAccentDim.alpha * ZhupiAlpha.half) else ZhupiBgCard,
                )
                .border(
                    1.dp,
                    if (selected) ZhupiAccent.copy(alpha = ZhupiAlpha.half) else ZhupiBorder,
                    RoundedCornerShape(999.dp),
                )
                .padding(horizontal = ZhupiSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (model.avatarSubagents.isNotEmpty()) {
                Row {
                    model.avatarSubagents.take(3).forEachIndexed { index, avatar ->
                        Box(
                            modifier = Modifier
                                .offset(x = (-4 * index).dp)
                                .size(14.dp)
                                .background(ZhupiBgInput, CircleShape)
                                .border(1.dp, ZhupiBgCard, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = avatar.name.take(1).uppercase(),
                                style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                                color = ZhupiText2,
                            )
                            if (avatar.parked) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .offset(x = (-1).dp, y = 1.dp)
                                        .size(5.dp)
                                        .background(ZhupiOrange, CircleShape),
                                )
                            } else if (avatar.result != null) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .offset(x = (-1).dp, y = 1.dp)
                                        .size(4.dp)
                                        .background(
                                            when (avatar.result) {
                                                ActivityResult.Completed -> ZhupiGreen
                                                ActivityResult.Failed -> ZhupiRed
                                                ActivityResult.Stopped -> ZhupiText3
                                            },
                                            CircleShape,
                                        ),
                                )
                            }
                        }
                    }
                }
            } else if (model.isRunningAny) {
                CircularProgressIndicator(
                    modifier = Modifier.size(10.dp),
                    strokeWidth = 1.5.dp,
                    color = accentColor,
                )
            } else {
                Box(modifier = Modifier.size(6.dp).background(accentColor, CircleShape))
            }
            Text(
                text = label,
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                color = if (model.isRunningAny) ZhupiAccent else ZhupiText2,
            )
            val countText = when {
                model.count == null -> stringResource(R.string.activity_completed_unknown)
                model.count == 0 && !model.isRunningAny -> null
                else -> "${model.count}"
            }
            countText?.let {
                Text(
                    text = it,
                    style = TextStyle(
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = accentColor,
                )
            }
            if (model.isRunningAny && model.failedCount > 0) {
                Text(
                    text = "· ✕ ${model.failedCount}",
                    style = TextStyle(
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = ZhupiRed,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActivitySummaryBottomSheet(
    model: ActivitySummaryModel,
    directory: cn.zhupi.android.protocol.SessionSubagentDirectory? = null,
    directoryFailed: Boolean = false,
    directoryFailureText: String? = null,
    onLoadDirectory: (() -> Unit)? = null,
    onLoadMore: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    var directoryOpen by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ZhupiBgElevated,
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
                    text = stringResource(R.string.activity_sheet_title),
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold),
                    color = ZhupiText,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable(onClick = onDismiss),
                ) {
                    Text(
                        text = stringResource(R.string.action_close),
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                        color = ZhupiText2,
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = PANEL_BODY_MAX_HEIGHT)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
            ) {
                model.running.forEach { item ->
                    ActivityDetailLine(
                        kind = item.kind,
                        title = item.title,
                        result = null,
                        summary = null,
                    )
                }
                model.ended.forEach { item ->
                    ActivityDetailLine(
                        kind = item.kind,
                        title = item.title,
                        result = item.result,
                        summary = item.summary,
                    )
                }
                if (model.hasSubagentDirectory && onLoadDirectory != null) {
                    val dirInteraction = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 44.dp)
                            .pressableScale(dirInteraction)
                            .clip(ZhupiRadius.small)
                            .clickable(interactionSource = dirInteraction, indication = null) {
                                directoryOpen = !directoryOpen
                                if (directoryOpen && directory == null) onLoadDirectory()
                            }
                            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                            .testTag("05-activity-subagent-directory"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(text = "⌗", fontSize = 10.sp, color = ZhupiText3)
                        Text(
                            text = stringResource(R.string.activity_directory_subagents),
                            style = TextStyle(fontSize = 11.sp),
                            color = ZhupiText2,
                        )
                        Text(
                            text = "${model.subagentDirectoryCount}",
                            style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                            color = ZhupiText3,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(text = if (directoryOpen) "▴" else "▸", fontSize = 10.sp, color = ZhupiText3)
                    }
                    if (directoryOpen) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgCard)
                                .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                                .testTag("05-activity-subagent-directory-content"),
                            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xxs),
                        ) {
                            if (directory == null && directoryFailed) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.activity_directory_failed),
                                        style = TextStyle(fontSize = 11.sp),
                                        color = ZhupiOrange,
                                    )
                                    directoryFailureText?.take(40)?.let { reason ->
                                        Text(
                                            text = reason,
                                            style = TextStyle(fontSize = 10.sp),
                                            color = ZhupiText3,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                    }
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                                            .clickable { onLoadDirectory() }
                                            .testTag("05-activity-subagent-directory-retry"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.activity_directory_retry),
                                            style = TextStyle(fontSize = 11.sp),
                                            color = ZhupiAccent,
                                        )
                                    }
                                }
                            } else if (directory == null) {
                                Text(
                                    text = stringResource(R.string.activity_directory_loading),
                                    style = TextStyle(fontSize = 11.sp),
                                    color = ZhupiText3,
                                )
                            } else {
                                directory.items.forEach { item ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(text = "⌗", fontSize = 10.sp, color = ZhupiText3)
                                        // 标题占满余宽后才省略（A-D3，SessionsScreen.SessionRow 同修）
                                        Box(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = item.title.ifEmpty { item.subagentType },
                                                style = TextStyle(fontSize = 11.sp),
                                                color = ZhupiText2,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            text = directoryStatusLabel(item.status),
                                            style = TextStyle(fontSize = 10.sp),
                                            color = when (item.status) {
                                                "success" -> ZhupiGreen
                                                "failed" -> ZhupiRed
                                                "lost" -> ZhupiOrange
                                                else -> ZhupiText3
                                            },
                                        )
                                    }
                                }
                                val next = directory.nextCursor
                                if (next != null && onLoadMore != null) {
                                    Box(
                                        contentAlignment = Alignment.CenterStart,
                                        modifier = Modifier
                                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                                            .clickable { onLoadMore() }
                                            .padding(vertical = ZhupiSpacing.xxs)
                                            .testTag("05-activity-subagent-directory-more"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.activity_directory_more),
                                            style = TextStyle(fontSize = 11.sp),
                                            color = ZhupiAccent,
                                        )
                                    }
                                }
                                if (directory.items.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.activity_directory_empty),
                                        style = TextStyle(fontSize = 11.sp),
                                        color = ZhupiText3,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 目录条目状态词（success|failed|cancelled|lost）。 */
@Composable
private fun directoryStatusLabel(status: String): String = when (status) {
    "success" -> stringResource(R.string.activity_directory_status_success)
    "failed" -> stringResource(R.string.activity_directory_status_failed)
    "cancelled" -> stringResource(R.string.activity_directory_status_cancelled)
    "lost" -> stringResource(R.string.activity_directory_status_lost)
    else -> status
}

/** 明细行：种类字形 + 标题 + 结果点 + 摘要（单行截断）。 */
@Composable
private fun ActivityDetailLine(
    kind: EndedActivity.Kind,
    title: String,
    result: ActivityResult?,
    summary: String?,
) {
    val kindIcon = when (kind) {
        EndedActivity.Kind.Bash -> Icons.Outlined.Terminal
        EndedActivity.Kind.Workflow -> Icons.Outlined.AccountTree
        EndedActivity.Kind.Subagent -> Icons.Outlined.SmartToy
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = kindIcon,
            contentDescription = null,
            tint = ZhupiText3,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = title,
            style = TextStyle(fontSize = 11.sp),
            color = ZhupiText2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (summary != null && summary.isNotEmpty()) {
            Text(
                text = summary,
                style = TextStyle(fontSize = 10.sp),
                color = ZhupiText3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (result != null) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .background(
                        when (result) {
                            ActivityResult.Completed -> ZhupiGreen
                            ActivityResult.Failed -> ZhupiRed
                            ActivityResult.Stopped -> ZhupiText3
                        },
                        CircleShape,
                    ),
            )
        }
    }
}

// MARK: chips 行

@Composable
private fun PanelChip(
    kind: SessionPanelKind,
    selected: Boolean,
    badge: String?,
    onClick: () -> Unit,
) {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
            .pressableScale(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .testTag("05-panel-chip-${kind.name.lowercase()}"),
    ) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(999.dp))
                // 选中底 = accentDim(10%) × 50% ≈ 5% 墨（iOS SessionPanelsView.swift:196
                // `accentDim.opacity(0.55)` 同义）。`copy(alpha=)` 是赋值不是相乘，写成 half 会
                // 直接变 50% 墨——墨字压中灰底，实测对比 ≈1.9:1（WCAG 不过）。
                .background(
                    if (selected) {
                        ZhupiAccentDim.copy(alpha = ZhupiAccentDim.alpha * ZhupiAlpha.half)
                    } else {
                        ZhupiBgCard
                    },
                )
                .border(
                    1.dp,
                    if (selected) ZhupiAccent.copy(alpha = ZhupiAlpha.half) else ZhupiBorder,
                    RoundedCornerShape(999.dp),
                )
                .padding(horizontal = ZhupiSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = kind.icon,
                contentDescription = null,
                // V-06「一屏一印」：常规面板胶囊图标用墨，不刷朱磦
                tint = if (selected) ZhupiAccent else ZhupiText2,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = stringResource(kind.labelRes),
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                color = if (selected) ZhupiAccent else ZhupiText2,
            )
            badge?.let {
                Text(
                    text = it,
                    style = TextStyle(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = if (selected) ZhupiAccent else ZhupiText3,
                )
            }
        }
    }
}

/** chip 徽标：工作流进度 n/m（多 run「N活/M」）；后台运行中计数；子代理条目数；目标暂停标。 */
@Composable
private fun panelBadgeText(
    kind: SessionPanelKind,
    goal: RemoteGoalSummary?,
    plan: PlanPanelSummary?,
    runs: List<WorkflowRunSummary>,
    works: List<BackgroundWorkSummary>,
    subagents: List<SubagentSessionSummary>,
): String? = when (kind) {
    SessionPanelKind.Goal -> if (goal?.isPaused == true) stringResource(R.string.wf_badge_paused) else null

    // 进度徽标（web todo 胶囊 secondary `completedCount/totalCount` 同义）
    SessionPanelKind.Plan -> plan?.takeIf { it.totalCount > 0 }
        ?.let { "${it.completedCount}/${it.totalCount}" }

    SessionPanelKind.Workflow ->
        if (runs.size > 1) {
            stringResource(R.string.wf_badge_live_fmt, runs.count { it.isLive }, runs.size)
        } else {
            runs.firstOrNull()?.let { "${it.doneCount}/${it.nodes.size}" }
        }

    // 运行中优先（用户裁决「运行中的参考价值更大」；上游 hasBackgroundWork 派生口径同源）
    SessionPanelKind.Works -> works.count { it.isRunning }.takeIf { it > 0 }
        ?.let { stringResource(R.string.wf_badge_running_n, it) }
        ?: "${works.size}"

    SessionPanelKind.Subagents -> "${subagents.size}"
}

@Composable
private fun PanelCollapseHeader(kind: SessionPanelKind, onCollapse: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onCollapse)
            .padding(vertical = ZhupiSpacing.xs)
            .testTag("05-panel-act-collapse-${kind.name.lowercase()}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
    ) {
        Icon(
            imageVector = kind.icon,
            contentDescription = null,
            tint = ZhupiText2,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = stringResource(kind.labelRes),
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            // 标题取墨：朱磦留给「决议面」（字形一枚留作印记即可）
            color = ZhupiText2,
        )
        Spacer(Modifier.weight(1f))
        Text(text = "▴", fontSize = 10.sp, color = ZhupiText3)
    }
}

@Composable
private fun HistoryCaption() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = ZhupiSpacing.xs)
            .testTag("05-wf-history-caption"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
    ) {
        Text(
            text = stringResource(R.string.wf_history_caption),
            style = TextStyle(
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            ),
            color = ZhupiText3,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(ZhupiBorder),
        )
    }
}

// MARK: 目标面板（goal 文本 + 暂停/继续；命令面 setGoalPaused → pauseGoal/resumeGoal）

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoalPanelView(
    goal: RemoteGoalSummary,
    onTogglePause: () -> Unit,
    onEditGoal: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var editing by remember { androidx.compose.runtime.mutableStateOf(false) }
    var draft by remember(goal.text) { androidx.compose.runtime.mutableStateOf(goal.text) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("05-panel-goal"),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            Icon(
                imageVector = Icons.Outlined.TrackChanges,
                contentDescription = null,
                tint = ZhupiText2,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = stringResource(R.string.panel_goal_title),
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                color = ZhupiText,
            )
            Spacer(Modifier.weight(1f))
            if (onEditGoal != null) {
                PanelCapsuleButton(
                    label = stringResource(R.string.goal_edit),
                    onClick = {
                        draft = goal.text
                        editing = true
                    },
                    modifier = Modifier.testTag("05-goal-act-edit"),
                )
            }
            PanelCapsuleButton(
                label = stringResource(if (goal.isPaused) R.string.goal_resume else R.string.goal_pause),
                onClick = onTogglePause,
                modifier = Modifier.testTag("05-goal-act-pause"),
            )
        }
        Text(
            text = goal.text,
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = ZhupiText2,
        )
    }
    if (editing && onEditGoal != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(text = stringResource(R.string.goal_edit_title)) },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth().testTag("05-goal-edit-input"),
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        val trimmed = draft.trim()
                        editing = false
                        if (trimmed.isNotEmpty()) onEditGoal(trimmed)
                    },
                    enabled = draft.trim().isNotEmpty(),
                    modifier = Modifier.testTag("05-goal-edit-act-send"),
                ) {
                    Text(stringResource(R.string.goal_edit_send))
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { editing = false }) {
                    Text(stringResource(R.string.chat_userselect_close))
                }
            },
        )
    }
}

// MARK: 计划面板（plan 正文只读卡；审批仍走会话流审批卡，不在此重复）

@Composable
fun PlanPanelView(plan: PlanPanelSummary, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("05-panel-plan"),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            Icon(
                imageVector = Icons.Outlined.Checklist,
                contentDescription = null,
                tint = ZhupiText2,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = plan.title ?: stringResource(R.string.panel_plan_title),
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                color = ZhupiText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            plan.rawStatus?.takeIf { it.isNotEmpty() }?.let { rawStatus ->
                val statusLabel = planStatusKey(rawStatus)?.let { stringResource(it) } ?: rawStatus
                StatusPill(text = statusLabel, color = ZhupiText3)
            }
        }
        if (plan.items.isNotEmpty()) {
            // 逐条渲染（web todo 列表同构）：前置字形占固定槽，标题独立成文本 ——
            // 换行时悬挂缩进对到标题左缘，而不是顶回字形下面（整段渲染的老毛病）。
            Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
                plan.items.forEach { item ->
                    Row(verticalAlignment = Alignment.Top) {
                        Text(
                            text = item.glyph,
                            fontSize = 12.sp,
                            color = if (item.isDone) ZhupiGreen else if (item.isRunning) ZhupiSeal else ZhupiText3,
                            modifier = Modifier.width(ZhupiSpacing.md),
                        )
                        Text(
                            text = item.title,
                            style = TextStyle(
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                textDecoration = if (item.isDone) TextDecoration.LineThrough else null,
                            ),
                            color = if (item.isDone) ZhupiText3 else ZhupiText2,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        } else {
            // 无 items 的旧桌面形态：整段正文（保留原渲染，不丢内容）
            Text(
                text = plan.content,
                style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                color = ZhupiText2,
            )
        }
    }
}

/**
 * 计划状态原词 → 资源键（宽容映射；未知原词返回 null，调用方回退原文显示）。
 * （iOS planStatusText :512-521 同表；纯函数返回键不返回文案，上屏经 stringResource 解析
 * ——UI 走查英文轮收口，测试断言键等价覆盖。）
 */
fun planStatusKey(raw: String): Int? = when (raw) {
    "running", "active" -> R.string.status_running
    "completed", "done" -> R.string.status_completed
    "failed", "errored" -> R.string.status_failed
    "stopped" -> R.string.status_stopped
    "pending", "draft" -> R.string.status_pending
    else -> null
}

// MARK: 工作流面板卡（单 run：头部 + 阶段链 + 控制条；iOS WorkflowPanelContent :551-925 直译）

@Composable
fun WorkflowPanelCard(
    viewModel: ChatViewModel,
    run: WorkflowRunSummary,
    goal: RemoteGoalSummary?,
    /** 面板内序号（1 起）：桌面无 name 时用「运行 N」区分多张卡 */
    ordinal: Int? = null,
    modifier: Modifier = Modifier,
) {
    var expandedPhases by remember(run.id) { mutableStateOf(setOf<String>()) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("05-panel-workflow"),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        // 头部：工作流名 + 五态胶囊 + 进度计数
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            Icon(
                imageVector = Icons.Outlined.AccountTree,
                contentDescription = null,
                tint = ZhupiText2,
                modifier = Modifier.size(15.dp),
            )
            // 名字占满余宽后才省略（A-D3，SessionsScreen.SessionRow 同修）
            Box(modifier = Modifier.weight(1f)) {
                Text(
                    // 桌面这两类 run 的 name 实测都等于面板名「工作流」（或缺席），8 张卡
                    // 全同名、与上面板头也同名——读作「八张一模一样的卡」。名字等于面板名
                    // 时按序号显示「运行 N」，真名字（非通用词）照常显示。
                    text = run.name.takeIf {
                        it.isNotBlank() && it != stringResource(R.string.panel_workflow)
                    } ?: ordinal?.let { stringResource(R.string.wf_run_ordinal, it) }
                        ?: stringResource(R.string.panel_workflow),
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                    color = ZhupiText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StatusPill(text = stringResource(runStatusKey(run.rawStatus)), color = runStatusColor(run.rawStatus))
            if (run.truncated) {
                Text(
                    text = stringResource(R.string.wf_truncated),
                    style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                    color = ZhupiOrange,
                )
            }
            Text(
                text = "${run.doneCount}/${run.nodes.size}",
                style = TextStyle(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                ),
                color = if (run.rawStatus == "completed") ZhupiAccent else ZhupiText3,
            )
        }
        // G25 血缘行（web WorkflowRunSidePaneSections.tsx:264-304 同构；iOS 面板为
        // 全部 run 平铺卡，supersededBy 的后继卡同屏在场——静态行承载同一信息即可达）
        if (run.resumedFrom != null || run.supersededBy != null) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                run.resumedFrom?.takeIf { it.isNotEmpty() }?.let { parent ->
                    LineageRow(
                        label = stringResource(R.string.wf_lineage_amends),
                        ref = parent,
                        testTag = "05-wf-lineage-amends",
                    )
                }
                run.supersededBy?.takeIf { it.isNotEmpty() }?.let { child ->
                    LineageRow(
                        label = stringResource(R.string.wf_lineage_superseded),
                        ref = child,
                        testTag = "05-wf-lineage-superseded",
                    )
                }
            }
        }
        // G25 并发冷却 chip（live 才渲染；数据 = cooldownMs 近似 receivedAt——解析即入池）
        if (run.isLive && (run.concurrencyCooldownMs ?: 0) > 0) {
            Text(
                text = stringResource(R.string.wf_cooldown_active),
                style = TextStyle(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                ),
                color = ZhupiOrange,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(ZhupiOrange.copy(alpha = ZhupiAlpha.faint))
                    .padding(horizontal = ZhupiSpacing.tiny, vertical = ZhupiSpacing.xxs)
                    .testTag("05-wf-cooldown-chip"),
            )
        }
        // G25 终态区（web WorkflowRunResultSections 同位：完成预览 / 错误面板 + 停止原因）
        if (!run.isLive) {
            run.resultPreview?.takeIf { it.isNotEmpty() }?.let { preview ->
                if (run.rawStatus == "completed") {
                    TerminalBlock(
                        icon = "✓",
                        tint = ZhupiAccent,
                        body = preview,
                        testTag = "05-wf-result",
                    )
                }
            }
            run.error?.takeIf { it.isNotEmpty() }?.let { errorText ->
                TerminalBlock(
                    icon = "!",
                    tint = ZhupiRed,
                    body = errorText,
                    testTag = "05-wf-error",
                )
            }
            if (run.rawStatus == "stopped" && run.error == null) {
                run.stopReason?.takeIf { it.isNotEmpty() }?.let { rawReason ->
                    val reasonLabel = stopReasonKey(rawReason)?.let { stringResource(it) } ?: rawReason
                    TerminalBlock(
                        icon = "■",
                        tint = ZhupiText3,
                        body = stringResource(R.string.wf_stop_reason_fmt, reasonLabel),
                        testTag = "05-wf-stopreason",
                    )
                }
            }
        }
        WorkflowPhaseChain(
            run = run,
            expandedPhases = expandedPhases,
            onTogglePhase = { nodeId ->
                expandedPhases = if (nodeId in expandedPhases) {
                    expandedPhases - nodeId
                } else {
                    expandedPhases + nodeId
                }
            },
            onOpenActor = { actor ->
                viewModel.openActorTranscript(title = actor.name, sessionId = actor.sessionId)
            },
        )
        // G25 保存 / 再次运行行（web saveVerb「保存/再次运行」同构；已保存判定 = forRun）
        WorkflowSaveRow(viewModel = viewModel, run = run)
        WorkflowControlBar(
            viewModel = viewModel,
            run = run,
            goal = goal,
        )
    }
}

/** G25 血缘单行（图标 + 标签 + runId mono）。 */
@Composable
private fun LineageRow(label: String, ref: String, testTag: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
        modifier = Modifier.testTag(testTag),
    ) {
        Text(text = "↳", fontSize = 10.sp, color = ZhupiText3)
        Text(text = label, fontSize = 11.sp, color = ZhupiText3)
        Text(
            text = ref,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = ZhupiText2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** G25 终态区单块（图标 + 正文；bgElevated 圆角块）。 */
@Composable
private fun TerminalBlock(icon: String, tint: Color, body: String, testTag: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ZhupiBgElevated, ZhupiRadius.small)
            .padding(ZhupiSpacing.sm)
            .testTag(testTag),
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Text(text = icon, fontSize = 11.sp, color = tint)
        Text(
            text = body,
            style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
            color = ZhupiText2,
            maxLines = 8,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * G25 stopReason 资源键表（web WorkflowRunSidePaneSections.tsx:432-440 同表；词表外
 * 返回 null，调用方原词透传上屏——纯函数返回键不返回文案，上屏经 stringResource 解析）。
 */
internal fun stopReasonKey(raw: String?): Int? = when (raw) {
    null, "" -> null
    "user" -> R.string.wf_stop_user
    "model" -> R.string.wf_stop_model
    "provider" -> R.string.wf_stop_provider
    "interrupted" -> R.string.wf_stop_interrupted
    "superseded" -> R.string.wf_stop_superseded
    else -> null
}

/**
 * G25 保存 / 再次运行行（web useWorkflowRunSave 同构）：已保存判定 = findSavedWorkflowForRun
 * （entry 缺席 = 未保存）；保存表单（name/description/scope）→ saveSavedWorkflowFromRun；
 * target_exists 走覆盖确认 AlertDialog 后带 overwrite=true 重发（覆盖是用户决定，
 * 不是保存副作用——zcode-protocol/index.ts:3610-3613 纪律）。
 */
@Composable
private fun WorkflowSaveRow(viewModel: ChatViewModel, run: WorkflowRunSummary) {
    val coroutineScope = rememberCoroutineScope()
    var savedRef by remember(run.id) { mutableStateOf<WorkflowRunSavedRef?>(null) }
    var queried by remember(run.id) { mutableStateOf(false) }
    var formOpen by remember(run.id) { mutableStateOf(false) }
    var overwritePrompt by remember(run.id) { mutableStateOf(false) }
    var pendingName by remember(run.id) { mutableStateOf("") }
    var pendingDesc by remember(run.id) { mutableStateOf("") }
    var pendingScope by remember(run.id) { mutableStateOf("project") }
    var pendingOverwrite by remember(run.id) { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeIsError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    // 展示期解析（suspend 回调不能调 stringResource；locale 变化随 Activity 重建刷新）
    val savedNoticeText = stringResource(R.string.wf_saved)
    val savedOverwrittenNoticeText = stringResource(R.string.wf_saved_overwritten)
    val rerunLaunchedText = stringResource(R.string.wf_rerun_launched)
    val undeliveredText = stringResource(R.string.panel_control_undelivered)

    LaunchedEffect(run.id) {
        if (!queried) {
            queried = true
            savedRef = viewModel.savedWorkflowForRun(run.id)
        }
    }

    suspend fun submit(name: String, description: String, scope: String, overwrite: Boolean) {
        busy = true
        val outcome = viewModel.saveWorkflowRun(
            runId = run.id,
            name = name,
            description = description,
            scope = scope,
            overwrite = overwrite,
        )
        busy = false
        when (outcome) {
            is WorkflowRunSaveOutcome.Saved -> {
                savedRef = WorkflowRunSavedRef(name = outcome.name, scope = outcome.scope)
                formOpen = false
                notice = if (outcome.overwritten) savedOverwrittenNoticeText else savedNoticeText
                noticeIsError = false
            }
            is WorkflowRunSaveOutcome.TargetExists -> {
                formOpen = false
                overwritePrompt = true
            }
            is WorkflowRunSaveOutcome.Failed -> {
                notice = outcome.message
                noticeIsError = true
            }
        }
    }

    if (savedRef != null) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            TextButton(
                onClick = {
                    if (busy) return@TextButton
                    busy = true
                    coroutineScope.launch {
                        try {
                            val failure = viewModel.rerunSavedWorkflow(savedRef!!.name, savedRef!!.scope)
                            if (failure != null) {
                                notice = when (failure) {
                                    is ChatViewModel.InteractionFailure.Rejected -> failure.text
                                    else -> undeliveredText
                                }
                                noticeIsError = true
                            } else {
                                notice = rerunLaunchedText
                                noticeIsError = false
                            }
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                modifier = Modifier.testTag("05-wf-act-rerun"),
            ) {
                Text(
                    stringResource(R.string.wf_run_again),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ZhupiSeal,
                )
            }
            Text(stringResource(R.string.wf_saved), fontSize = 11.sp, color = ZhupiText3)
            notice?.let {
                Text(
                    text = it,
                    fontSize = 11.sp,
                    color = if (noticeIsError) ZhupiRed else ZhupiText3,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        TextButton(
            onClick = {
                pendingName = run.name
                pendingDesc = ""
                pendingScope = savedRef?.scope ?: "project"
                pendingOverwrite = false
                formOpen = true
            },
            enabled = !busy,
            modifier = Modifier.testTag("05-wf-act-save"),
        ) {
            Text(
                stringResource(R.string.wf_save_as_workflow),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiAccent,
            )
        }
        notice?.let {
            Text(
                text = it,
                fontSize = 11.sp,
                color = if (noticeIsError) ZhupiRed else ZhupiText3,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    if (formOpen) {
        WorkflowSaveFormDialog(
            initialName = run.name,
            initialScope = savedRef?.scope ?: "project",
            busy = busy,
            onSubmit = { name, description, scopeId, overwrite ->
                // U5：同步捕获用户编辑后的字段，确保 target_exists 确认覆盖时保存用户输入而非初始默认值
                pendingName = name
                pendingDesc = description
                pendingScope = scopeId
                coroutineScope.launch { submit(name, description, scopeId, overwrite) }
            },
            onDismiss = { formOpen = false },
        )
    }
    if (overwritePrompt) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { overwritePrompt = false },
            title = { Text(stringResource(R.string.wf_overwrite_title)) },
            text = { Text(stringResource(R.string.wf_overwrite_message)) },
            confirmButton = {
                TextButton(onClick = {
                    overwritePrompt = false
                    pendingOverwrite = true
                    coroutineScope.launch {
                        submit(pendingName, pendingDesc, pendingScope, overwrite = true)
                    }
                }) { Text(stringResource(R.string.wf_overwrite_save), color = ZhupiRed) }
            },
            dismissButton = {
                TextButton(onClick = { overwritePrompt = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

/** G25 保存表单（name/description/scope 三行；§5-15 呈现期捕获同口径）。 */
@Composable
private fun WorkflowSaveFormDialog(
    initialName: String,
    initialScope: String,
    busy: Boolean,
    onSubmit: (String, String, String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var description by remember { mutableStateOf("") }
    var scope by remember { mutableStateOf(initialScope) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.wf_save_as_workflow)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.subagents_field_name)) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.testTag("05-wf-save-name"),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.subagents_field_description)) },
                    enabled = !busy,
                    modifier = Modifier.testTag("05-wf-save-desc"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
                    FilterChip(
                        selected = scope == "project",
                        onClick = { scope = "project" },
                        label = { Text(stringResource(R.string.saved_workflows_scope_project)) },
                        enabled = !busy,
                    )
                    FilterChip(
                        selected = scope == "global",
                        onClick = { scope = "global" },
                        label = { Text(stringResource(R.string.saved_workflows_scope_global)) },
                        enabled = !busy,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(name.trim(), description.trim(), scope, false) },
                enabled = name.isNotBlank() && !busy,
                modifier = Modifier.testTag("05-wf-save-submit"),
            ) { Text(stringResource(R.string.chat_rename_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * run 五态原词 → 资源键（桌面五态闭集；未知回退待执行键）（iOS runStatusText :906-914）。
 * 纯函数返回键不返回文案，上屏经 stringResource 解析（UI 走查英文轮收口）。
 */
fun runStatusKey(rawStatus: String): Int = when (rawStatus) {
    "running" -> R.string.status_running
    "completed" -> R.string.status_completed
    "errored" -> R.string.status_failed
    "stopped" -> R.string.status_stopped
    else -> R.string.status_pending
}

fun runStatusColor(rawStatus: String): Color = when (rawStatus) {
    "running" -> ZhupiBlue
    "completed" -> ZhupiAccent
    "errored" -> ZhupiRed
    else -> ZhupiText3
}

/** 状态胶囊（compact tag 同构）。 */
@Composable
fun StatusPill(text: String, color: Color) {
    Text(
        text = text,
        style = TextStyle(
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
        ),
        color = color,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = ZhupiAlpha.faint))
            .padding(horizontal = ZhupiSpacing.tiny, vertical = ZhupiSpacing.xxs),
    )
}

// MARK: 阶段链（桌面同构：阶段行 n/m + chevron；展开为子代理实例行）

@Composable
fun WorkflowPhaseChain(
    run: WorkflowRunSummary,
    expandedPhases: Set<String>,
    onTogglePhase: (String) -> Unit,
    onOpenActor: (WorkflowActorSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        run.nodes.forEachIndexed { index, node ->
            PhaseRowScope(
                run = run,
                node = node,
                index = index,
                isLast = index == run.nodes.size - 1,
                expanded = node.id in expandedPhases,
                onTogglePhase = onTogglePhase,
                onOpenActor = onOpenActor,
            )
        }
    }
}

/** 单阶段行（节点圆点 + 连接线 + 阶段头 + 展开体；remember(run, node) 缓存 actors 归属）。 */
@Composable
private fun PhaseRowScope(
    run: WorkflowRunSummary,
    node: WorkflowNodeSummary,
    index: Int,
    isLast: Boolean,
    expanded: Boolean,
    onTogglePhase: (String) -> Unit,
    onOpenActor: (WorkflowActorSummary) -> Unit,
) {
    val actors = remember(run, node) { run.actors(boundTo = node) }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.md),
    ) {
        // 左列：节点状态圆点 + 连接线
        Column(modifier = Modifier.width(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            NodeDot(node.status)
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(1.5.dp)
                        .height(18.dp)
                        .background(ZhupiBorder),
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (!isLast) ZhupiSpacing.md else 0.dp),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
        ) {
            // 阶段行（**无条件可展开**——桌面同构；无实例行翻面为空也不给死按钮）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onTogglePhase(node.id) }
                    .padding(vertical = ZhupiSpacing.xxs)
                    .testTag("05-wf-phase-$index"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                Text(
                    text = node.label,
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = if (node.status == WorkflowStepStatus.running) {
                            FontWeight.SemiBold
                        } else {
                            FontWeight.Normal
                        },
                    ),
                    color = if (node.status == WorkflowStepStatus.done) ZhupiText3 else ZhupiText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (actors.isNotEmpty()) {
                    Text(
                        text = "${actors.count { it.status == WorkflowStepStatus.done }}/${actors.size}",
                        style = TextStyle(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = ZhupiText3,
                    )
                }
                Text(text = if (expanded) "▾" else "▸", fontSize = 10.sp, color = ZhupiText3)
            }
            if (expanded) {
                // 子代理实例行（桌面「N 个任务」同构；sessionId 在场可下钻转录）
                actors.forEach { actor -> ActorRow(actor, onOpenActor) }
            } else {
                node.summary?.takeIf { it.isNotEmpty() }?.let {
                    Text(
                        text = it,
                        style = TextStyle(fontSize = 11.sp),
                        color = ZhupiText3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActorRow(actor: WorkflowActorSummary, onOpen: (WorkflowActorSummary) -> Unit) {
    val actionable = actor.sessionId != null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = ZhupiSpacing.md)
            .clip(ZhupiRadius.small)
            // 同 works 行口径：dim 色自带 alpha 必须**相乘**（iOS :782 `blueDim.opacity(0.5)`）
            .background(ZhupiBlueDim.copy(alpha = ZhupiBlueDim.alpha * ZhupiAlpha.half))
            .clickable(enabled = actionable) { onOpen(actor) }
            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
            .testTag("05-wf-actor-${actor.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Text(
            text = "⌗",
            fontSize = 11.sp,
            color = if (actor.status == WorkflowStepStatus.running) ZhupiBlue else ZhupiText3,
        )
        Text(
            text = actor.name ?: stringResource(R.string.wf_actor_default),
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
            color = ZhupiText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        actor.tasksTotal?.let {
            Text(
                text = pluralStringResource(R.plurals.wf_actor_tasks_pl, it, it),
                style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                color = ZhupiText3,
            )
        }
        if (actionable) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(14.dp),
            )
        }
        when (actor.status) {
            WorkflowStepStatus.running -> PanelSpinner(size = 11.dp, color = ZhupiBlue)
            WorkflowStepStatus.done -> Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = null,
                tint = ZhupiAccent,
                modifier = Modifier.size(13.dp),
            )
            else -> Box(
                modifier = Modifier
                    .size(10.dp)
                    .border(1.2.dp, ZhupiBorderStrong, CircleShape),
            )
        }
    }
}

/** 节点状态圆点（done 复选 / running spinner / failed 红叉 / pending 空心）（iOS nodeDot :884-904）。 */
@Composable
private fun NodeDot(status: WorkflowStepStatus) {
    when (status) {
        WorkflowStepStatus.done -> Icon(
            imageVector = Icons.Outlined.Check,
            contentDescription = null,
            tint = ZhupiAccent,
            modifier = Modifier.size(15.dp),
        )
        WorkflowStepStatus.running -> PanelSpinner(size = 14.dp, color = ZhupiBlue)
        WorkflowStepStatus.failed -> Icon(
            imageVector = Icons.Outlined.Close,
            contentDescription = null,
            tint = ZhupiRed,
            modifier = Modifier.size(15.dp),
        )
        WorkflowStepStatus.pending -> Box(
            modifier = Modifier
                .size(13.dp)
                .border(1.5.dp, ZhupiBorderStrong, CircleShape),
        )
    }
}

// MARK: 控制条（暂停/继续 + 子代理模型 + 并发数 + 取消/恢复）

@Composable
private fun WorkflowControlBar(
    viewModel: ChatViewModel,
    run: WorkflowRunSummary,
    goal: RemoteGoalSummary?,
) {
    val scope = rememberCoroutineScope()
    val models by viewModel.modelSelection.collectAsStateWithLifecycle()
    // U5：仅在既非活态又不可恢复时省略控制条；已停止但 resumable 的 run 仍保留「恢复运行」按钮，
    // 而不渲染仅对活 run 有意义的暂停目标 / 子代理模型 / 并发上限控件。
    if (!run.isLive && !run.resumable) return
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        if (run.isLive) {
            // 目标暂停/继续（桌面顶栏同语义；无 goal 不渲染——pauseGoal 对无目标会话是 noop）
            if (goal != null) {
                PanelCapsuleButton(
                    label = stringResource(if (goal.isPaused) R.string.goal_resume_act else R.string.goal_pause_act),
                    onClick = { scope.launch { viewModel.toggleGoalPause() } },
                    modifier = Modifier.testTag("05-wf-act-pause"),
                )
            }
            // 子代理模型（amendWorkflowRunSettings.subagentModel；null = 跟随主模型；
            // 按套餐分组展示，数据缺席退化为平铺列表）
            ControlMenuCapsule(
                icon = "⌗",
                text = run.subagentModel?.let { shortModelName(it) }
                    ?: stringResource(R.string.wf_follow_main_model),
                items = buildList {
                    add(stringResource(R.string.wf_follow_main_model) to null)
                    if (models?.planGroups.isNullOrEmpty()) {
                        models?.models?.forEach { model -> add(model to model) }
                    } else {
                        models?.planGroups?.forEach { group ->
                            group.models.forEach { model -> add("${group.plan} · $model" to model) }
                        }
                    }
                },
                currentKey = run.subagentModel,
                onPick = { model -> scope.launch { viewModel.setSubagentModel(model, run.workId ?: run.id) } },
                modifier = Modifier.testTag("05-wf-act-model"),
            )
            // 并发 agent 数（amendWorkflowRunSettings.maxConcurrency；优先读 concurrencyLimit，null = 跟随默认）
            val upper = maxOf(16, run.concurrencyLimit ?: 0, run.concurrencyCeiling ?: 0)
            val choices = remember(upper) { (1..upper).toList() }
            ControlMenuCapsule(
                icon = "≡",
                text = run.concurrencyLimit?.let { stringResource(R.string.wf_concurrency_n, it) }
                    ?: stringResource(R.string.wf_concurrency_default),
                items = buildList {
                    choices.forEach { limit -> add("$limit" to limit.toString()) }
                    add(stringResource(R.string.wf_concurrency_default) to null)
                },
                currentKey = run.concurrencyLimit?.toString(),
                onPick = { raw ->
                    scope.launch { viewModel.setMaxConcurrency(raw?.toIntOrNull(), run.workId ?: run.id) }
                },
                modifier = Modifier.testTag("05-wf-act-concurrency"),
            )
        }
        Spacer(Modifier.weight(1f))
        // 运行取消（live 且 cancellable）/ 恢复（stopped+resumable）——workId 取该 run 卡
        // 自带值（store.workflowRuns 仲裁已把滞留活态旧 run 降级 stopped，命令不再打到
        // 死 workId——「取消按钮取活 run」的完整链路）
        if (run.isLive && run.cancellable) {
            PanelCapsuleButton(
                label = stringResource(R.string.wf_cancel_run),
                onClick = { scope.launch { viewModel.cancelWork(run.workId ?: run.id) } },
                modifier = Modifier.testTag("05-wf-act-cancel"),
            )
        } else if (!run.isLive && run.resumable) {
            PanelCapsuleButton(
                label = stringResource(R.string.wf_resume_run),
                onClick = { scope.launch { viewModel.resumeWork(run.workId ?: run.id, run.name) } },
                modifier = Modifier.testTag("05-wf-act-resume"),
            )
        }
    }
}

/** 长模型名缩短显示（iOS shortModelName :824-831 逐字直译）。 */
fun shortModelName(raw: String): String {
    val afterSlash = if (raw.contains('/')) raw.substringAfterLast('/') else raw
    val dollar = afterSlash.indexOf('$')
    return if (dollar >= 0) {
        "${afterSlash.substring(0, dollar)}·${afterSlash.substring(dollar + 1)}"
    } else {
        afterSlash
    }
}

/** 下拉菜单胶囊（iOS Menu 控制钮对位：icon + 文案 + 候选；当前值打勾）。 */
@Composable
private fun ControlMenuCapsule(
    icon: String,
    text: String,
    items: List<Pair<String, String?>>,
    currentKey: String?,
    onPick: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(ZhupiBgInput)
                .clickable { open = true }
                .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(text = icon, fontSize = 10.sp, color = ZhupiText3)
            Text(
                text = text,
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                color = ZhupiText2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEach { (label, key) ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (key == currentKey) "✓ $label" else label,
                            fontSize = 13.sp,
                            color = ZhupiText,
                        )
                    },
                    onClick = {
                        open = false
                        onPick(key)
                    },
                )
            }
        }
    }
}

/** 面板小钮（Capsule 语言：弱底 + 文案）。 */
@Composable
private fun PanelCapsuleButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Text(
        text = label,
        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
        color = ZhupiText2,
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(ZhupiBgInput)
            .clickable(onClick = onClick)
            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs),
    )
}

@Composable
private fun PanelSpinner(size: Dp, color: Color) {
    CircularProgressIndicator(
        modifier = Modifier.size(size),
        strokeWidth = 1.5.dp,
        color = color,
    )
}

// MARK: btw 后台工作面板
//
// **口径（2026-11-24 真机取证修复）**：运行中置顶 → 已结束（按 endedAt 降序）。
//
// 原实现「只渲染运行中条目」制造了一个自相矛盾的界面：chip 徽标统计**全部**条目
// （`panelBadgeText` 的 Works 分支运行中优先、否则显总数），而面板体只画 running——
// 徽标写着「后台 4」、展开却是**空白面板**（真机实测，4 条 bash 全为 resultPending）。
// 用户无法判断是「没有内容」还是「渲染坏了」。
//
// 与 web 的对位：web 没有独立的后台胶囊，backgroundWorks 的 running 进 activity 胶囊的
// 运行组、已结束进 `endedActivities`（ConversationStatusPanel.tsx:1064-1072）——**两者都
// 可见**。移动端保留独立 chip（下钻入口更直接），因此面板必须同样把两类都列出来。
// 运行中判定 = rawStatus == "running"（上游 backgroundWorkSummarySchema 官方派生口径）。

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorksPanelView(
    works: List<BackgroundWorkSummary>,
    onCancel: (String) -> Unit,
    onResume: (String, String?) -> Unit,
    /** G27：后台 bash 输出查询（null = 演示态不渲染「输出」入口） */
    onBashOutput: (suspend (String) -> BackgroundBashOutputInfo?)? = null,
    modifier: Modifier = Modifier,
) {
    val ordered = remember(works) { orderWorksForPanel(works) }
    // G27 输出下钻 sheet 呈现态
    var bashOutputWorkId by remember { mutableStateOf<String?>(null) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("05-panel-works"),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
    ) {
        ordered.forEach { work ->
            WorkRow(
                work = work,
                onCancel = onCancel,
                onResume = onResume,
                onBashOutput = if (onBashOutput != null) {
                    { bashOutputWorkId = it }
                } else null,
            )
        }
    }
    // G27 输出 sheet（running 时 1s 轮询——useBackgroundBashOutput.ts:41-59 同频）
    if (bashOutputWorkId != null && onBashOutput != null) {
        ModalBottomSheet(
            onDismissRequest = { bashOutputWorkId = null },
            containerColor = ZhupiBgElevated,
        ) {
            BackgroundBashOutputSheetContent(
                workId = bashOutputWorkId!!,
                fetch = onBashOutput,
                onDismiss = { bashOutputWorkId = null },
            )
        }
    }
}

/**
 * 后台面板行序（纯函数，可单测）：运行中在前；已结束按 `endedAt`（缺席退 `startedAt`）
 * 降序、再缺席沉底。与活动摘要的 `startedAt` 升序**不同**——面板看的是「最近发生了什么」。
 */
internal fun orderWorksForPanel(works: List<BackgroundWorkSummary>): List<BackgroundWorkSummary> =
    works.sortedWith(
        compareByDescending<BackgroundWorkSummary> { it.isRunning }
            .thenByDescending { it.endedAt ?: it.startedAt ?: Long.MIN_VALUE },
    )

@Composable
private fun WorkRow(
    work: BackgroundWorkSummary,
    onCancel: (String) -> Unit,
    onResume: (String, String?) -> Unit,
    /** G27「输出」入口（null = 演示态不渲染；仅 bash 族有输出面——kind 闭集） */
    onBashOutput: ((String) -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.small)
            // 底色按状态分流（iOS SessionPanelsView.swift:1122 `.background(isRunning ?
            // blueDim.opacity(0.5) : bgInput.opacity(0.5))`）。此处曾无状态判断**全部铺蓝**，
            // 且把 SwiftUI 的「view opacity 相乘」直译成 Compose 的 `copy(alpha=)` ——
            // 后者是**替换**而非相乘：blueDim 自带 10% 被改写成 50%，色块浓了 10 倍，
            // 真机上读作一排亮蓝砖块。故显式乘回 dim 自身 alpha（10% × 50% ≈ 5%）。
            .background(
                if (work.isRunning) {
                    ZhupiBlueDim.copy(alpha = ZhupiBlueDim.alpha * ZhupiAlpha.half)
                } else {
                    ZhupiBgInput.copy(alpha = ZhupiAlpha.half)
                },
            )
            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Text(text = "◷", fontSize = 11.sp, color = if (work.isRunning) ZhupiBlue else ZhupiText3)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = work.title ?: work.workId,
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                color = ZhupiText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // blocked = 桌面忙等（上游 backgroundWorkSummarySchema.blocked）
                if (work.blocked) {
                    Text(
                        text = stringResource(R.string.works_blocked),
                        style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                        color = ZhupiOrange,
                    )
                }
                Text(
                    text = if (work.parked) {
                        stringResource(R.string.subagent_status_parked)
                    } else {
                        work.statusText
                    },
                    style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                    color = ZhupiText3,
                )
                worksDurationParts(work)?.let { parts ->
                    Text(
                        text = "· " + worksDurationText(parts),
                        style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                        color = ZhupiText3,
                    )
                }
            }
        }
        // G27：查看输出（web background-bash-open 移动端化为行内钮；仅 bash 族有
        // 输出面——kind 闭集 bash|subagent|workflow；回调缺席（演示态）不渲染）
        if (onBashOutput != null && (work.kind == "bash" || work.kind == null)) {
            WorkRowButton(
                label = stringResource(R.string.works_act_output),
                onClick = { onBashOutput(work.workId) },
                modifier = Modifier.testTag("05-works-act-output-${work.workId}"),
            )
        }
        if (work.resumable) {
            WorkRowButton(label = stringResource(R.string.works_act_resume)) { onResume(work.workId, work.title) }
        }
        if (work.cancellable) {
            WorkRowButton(label = stringResource(R.string.works_act_cancel)) { onCancel(work.workId) }
        }
    }
}

/** G27 后台 bash 输出 sheet 内容（status=="running" 时 1s 轮询；output ≤8KB 快照式）。 */
@Composable
private fun BackgroundBashOutputSheetContent(
    workId: String,
    fetch: suspend (String) -> BackgroundBashOutputInfo?,
    onDismiss: () -> Unit,
) {
    var info by remember(workId) { mutableStateOf<BackgroundBashOutputInfo?>(null) }
    var errorText by remember(workId) { mutableStateOf<String?>(null) }
    // 展示期解析（LaunchedEffect 协程不能调 stringResource）
    val readFailedText = stringResource(R.string.works_output_read_failed)
    LaunchedEffect(workId) {
        while (true) {
            val fetched = fetch(workId)
            if (fetched != null) {
                info = fetched
                errorText = null
                // 非 output / 非 running：终态或不可用，停止轮询
                if (fetched.kind != "output" || fetched.status != "running") break
            } else {
                errorText = readFailedText
                break
            }
            kotlinx.coroutines.delay(1000)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ZhupiSpacing.lg)
            .padding(bottom = ZhupiSpacing.lg)
            .testTag("05-bash-output-sheet"),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Text(
            text = stringResource(R.string.works_output_title),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = ZhupiText,
        )
        val current = info
        if (current != null) {
            current.status?.let { status ->
                Text(
                    text = status,
                    style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace),
                    color = if (status == "running") ZhupiBlue else ZhupiText3,
                )
            }
            if (current.kind != "output") {
                Text(
                    text = if (current.kind == "unsupported") {
                        stringResource(R.string.works_output_unsupported)
                    } else {
                        stringResource(R.string.works_output_unavailable)
                    },
                    fontSize = 12.sp,
                    color = ZhupiText3,
                )
            } else {
                val output = current.output
                if (!output.isNullOrEmpty()) {
                    // U9：补加 verticalScroll + 限高，8KB 输出完整可读
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .background(ZhupiBgCode, ZhupiRadius.small)
                            .verticalScroll(rememberScrollState())
                            .padding(ZhupiSpacing.sm),
                    ) {
                        Text(
                            text = output,
                            style = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace),
                            color = ZhupiText,
                        )
                    }
                } else {
                    Text(text = stringResource(R.string.works_output_empty), fontSize = 12.sp, color = ZhupiText3)
                }
            }
            if (current.truncated) {
                Text(
                    text = stringResource(R.string.works_output_truncated),
                    fontSize = 11.sp,
                    color = ZhupiOrange,
                )
            }
            current.outputPath?.takeIf { it.isNotEmpty() }?.let { path ->
                Text(
                    text = path,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = ZhupiText3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else if (errorText != null) {
            Text(text = errorText!!, fontSize = 12.sp, color = ZhupiRed)
        } else {
            CircularProgressIndicator(modifier = Modifier.testTag("05-bash-output-loading"))
        }
    }
}

/** 时长档位（纯数据；小时/分/秒各自独立，0 表示该段缺席——上屏文案走资源模板）。 */
data class DurationParts(val hours: Int = 0, val minutes: Int = 0, val seconds: Int = 0)

/** 上屏解析：works 行时长（iOS '%lld 分' / '%lldh %lldm' 同源；秒段短于 1 分直读秒）。 */
@Composable
internal fun worksDurationText(parts: DurationParts): String = when {
    parts.hours > 0 -> stringResource(R.string.wf_duration_hm, parts.hours, parts.minutes)
    parts.minutes > 0 -> stringResource(R.string.wf_duration_m, parts.minutes)
    else -> stringResource(R.string.wf_duration_s, parts.seconds)
}

/** 上屏解析：完成卡时长（「N 分钟」/「N 小时 M 分钟」桌面同款；en 与 iOS %lldh %lldm 同源）。 */
@Composable
internal fun completionDurationText(parts: DurationParts): String = when {
    parts.hours > 0 -> stringResource(R.string.wf_duration_hm_full, parts.hours, parts.minutes)
    else -> stringResource(R.string.wf_duration_min, parts.minutes)
}

/** 行状态时长档位：已运行/耗时（startedAt/endedAt；运行中=至今，已结束=跨度）（iOS :1021-1030）。 */
fun worksDurationParts(work: BackgroundWorkSummary, nowMs: Long = System.currentTimeMillis()): DurationParts? {
    val startedAt = work.startedAt ?: return null
    val endMs = work.endedAt ?: nowMs
    val seconds = ((endMs - startedAt) / 1000.0).toInt()
    if (seconds < 0) return null
    if (seconds < 60) return DurationParts(seconds = seconds)
    val minutes = seconds / 60
    if (minutes < 60) return DurationParts(minutes = minutes)
    return DurationParts(hours = minutes / 60, minutes = minutes % 60)
}

@Composable
private fun WorkRowButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Text(
        text = label,
        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
        color = ZhupiText2,
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(ZhupiBgInput)
            .clickable(onClick = onClick)
            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xxs),
    )
}

// MARK: side 子代理面板（运行中子代理实例；行点击 → 只读转录下钻）

@Composable
fun SubagentsPanelView(
    subagents: List<SubagentSessionSummary>,
    onOpen: (SubagentSessionSummary) -> Unit,
    onStop: ((SubagentSessionSummary) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("05-panel-subagents"),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
    ) {
        subagents.forEach { sub ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ZhupiRadius.small)
                    .background(ZhupiBlueDim.copy(alpha = ZhupiBlueDim.alpha * ZhupiAlpha.half))
                    .clickable { onOpen(sub) }
                    .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                    .testTag("05-subagents-row-${sub.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                Text(
                    text = "⌗",
                    fontSize = 11.sp,
                    color = if (sub.status == WorkflowStepStatus.running) ZhupiBlue else ZhupiText3,
                )
                Text(
                    text = sub.name ?: sub.agentType ?: stringResource(R.string.wf_actor_default),
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    color = ZhupiText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                sub.agentType?.takeIf { it.isNotEmpty() }?.let {
                    Text(
                        text = it,
                        style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                        color = ZhupiText3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(text = "▸", fontSize = 10.sp, color = ZhupiText3)
                when {
                    sub.parked -> Text(
                        text = stringResource(R.string.subagent_status_parked),
                        style = TextStyle(fontSize = 10.sp),
                        color = ZhupiText3,
                    )
                    sub.status == WorkflowStepStatus.running -> PanelSpinner(size = 11.dp, color = ZhupiBlue)
                    sub.status == WorkflowStepStatus.failed -> Text(text = "✕", fontSize = 12.sp, color = ZhupiRed)
                    else -> Text(text = "✓", fontSize = 12.sp, color = ZhupiAccent)
                }
                if (onStop != null && sub.status == WorkflowStepStatus.running &&
                    !sub.stopTaskId.isNullOrEmpty() && !sub.stopExecutionId.isNullOrEmpty()
                ) {
                    Text(
                        text = stringResource(R.string.subagent_stop),
                        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                        color = ZhupiRed,
                        modifier = Modifier
                            .clip(ZhupiRadius.small)
                            .background(ZhupiRedDim)
                            .clickable { onStop(sub) }
                            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.tiny)
                            .testTag("05-subagents-stop-${sub.id}"),
                    )
                }
            }
        }
    }
}

// MARK: 子代理只读转录 sheet（actor 行下钻；G-021 actorTranscript 只读拉一页）

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActorTranscriptSheet(
    title: String?,
    isLoading: Boolean,
    messages: List<ChatMessage>,
    onClose: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onClose, containerColor = ZhupiBgElevated) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.lg)
                .padding(bottom = ZhupiSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title ?: stringResource(R.string.wf_actor_default),
                    style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                    color = ZhupiText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.action_close),
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    color = ZhupiText2,
                    modifier = Modifier
                        .clickable(onClick = onClose)
                        .padding(ZhupiSpacing.sm),
                )
            }
            if (isLoading) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = ZhupiSpacing.xl),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PanelSpinner(size = 18.dp, color = ZhupiAccent)
                    Spacer(Modifier.width(ZhupiSpacing.sm))
                    Text(
                        text = stringResource(R.string.transcript_loading),
                        style = TextStyle(fontSize = 13.sp),
                        color = ZhupiText3,
                    )
                }
            } else if (messages.isEmpty()) {
                Text(
                    text = stringResource(R.string.transcript_empty),
                    style = TextStyle(fontSize = 13.sp),
                    color = ZhupiText3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = ZhupiSpacing.xl),
                    textAlign = TextAlign.Center,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    items(messages, key = { it.id }) { message ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgInput)
                                .padding(ZhupiSpacing.md),
                        ) {
                            Text(
                                text = if (message.role == MessageRole.user) {
                                    stringResource(R.string.transcript_role_user)
                                } else {
                                    stringResource(R.string.transcript_role_agent)
                                },
                                style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                                color = if (message.role == MessageRole.user) ZhupiAccent else ZhupiText3,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = message.text,
                                style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
                                color = ZhupiText,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LatestChangesCapsule(
    changes: TurnFileChanges,
    onClick: (() -> Unit)?,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .pressableScale(interactionSource)
            .clip(RoundedCornerShape(999.dp))
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorderStrong, RoundedCornerShape(999.dp))
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs)
            .testTag("05-latest-changes-capsule"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
    ) {
        Text(
            text = pluralStringResource(R.plurals.changes_files_count_fmt_pl, changes.files, changes.files),
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            color = ZhupiText2,
        )
        if (changes.reverted) {
            Text(
                text = stringResource(R.string.changes_reverted_badge),
                style = TextStyle(fontSize = 10.sp),
                color = ZhupiText3,
            )
        } else if (changes.discontinuous) {
            Text(
                text = stringResource(R.string.change_summary_separate_edits),
                style = TextStyle(fontSize = 10.sp),
                color = ZhupiText3,
            )
        } else {
            if (changes.additions > 0) {
                Text(
                    text = "+${changes.additions}",
                    style = TextStyle(
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = ZhupiGreen,
                )
            }
            if (changes.deletions > 0) {
                Text(
                    text = "-${changes.deletions}",
                    style = TextStyle(
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = ZhupiRed,
                )
            }
        }
    }
}
