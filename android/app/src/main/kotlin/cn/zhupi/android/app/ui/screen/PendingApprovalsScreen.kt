package cn.zhupi.android.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.chat.ChatViewModel
import cn.zhupi.android.app.ui.chat.InteractionActions
import cn.zhupi.android.app.ui.chat.InteractionCard
import cn.zhupi.android.app.ui.chat.SealStamp
import cn.zhupi.android.app.ui.chat.freeTextAnswer
import cn.zhupi.android.app.ui.chat.optionAnswer
import cn.zhupi.android.app.ui.chat.permissionAnswerWithFeedback
import cn.zhupi.android.app.ui.chat.planAnswer
import cn.zhupi.android.app.ui.components.ZhupiCenteredState
import cn.zhupi.android.app.ui.components.ZhupiEmptyState
import cn.zhupi.android.app.ui.components.ZhupiPullRefreshBox
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiOnSeal
import cn.zhupi.android.app.ui.theme.ZhupiOrange
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSeal
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.protocol.CommandAck
import cn.zhupi.android.protocol.Conversation
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.protocol.RemotePendingInteraction
import cn.zhupi.android.store.ConversationEvent
import cn.zhupi.android.store.ConversationStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * R2 待批收件箱（2026-11-25 Android↔iOS 一致性收敛轮 D13/D14；iOS
 * PendingApprovalsView.swift 全量对位）：摘要行手风琴展开后**内联渲染决议卡**。
 *
 * 订阅纪律（iOS test15 血泪教训移植，Android 必须保持同构）：
 * - **挂载零订阅**——摘要层 = sessions-index 只读快照 3s 轻轮询（无会话订阅）；
 * - **展开才订阅**——行点开 = [ApprovalSessionHolder.start]（唯一订阅入口，
 *   store.messages(in:) 幂等触发 subscribeConversationV4 + pendingInteractions 投影）；
 * - **收起即退订**——collapse 调 [ApprovalSessionHolder.stop]（store.closeConversation
 *   keep-warm 30s 由 store 自管，窗口内重开展开 = 缓存命中）；单开手风琴（展开新的
 *   收起旧的，屏面与订阅成本都有界，iOS :262 expandedID 单值同构）；
 * - 慢加载看门狗 6s 置 loadSlow（订阅本身不取消——到货仍会刷新，iOS :54-59 同构）；
 * - **>8 上限**（iOS inlineLimit :266 同数）：前 8 行可展开内联，超限行退化为摘要行
 *   （点按直接跳会话处理——iOS summaryRow :448-475 同构，无卡不做假按钮）；
 * - 摘要刷新后差量对齐：掉出列表/超上限的展开态收起（订阅不悬挂，iOS syncModels
 *   :520-528 同构）；离页 teardown 全部展开态（iOS onDisappear :315 同构）。
 *
 * 决议卡 = 会话页同一套组件（InteractionCard 族 + InteractionActions）与同一决议
 * 链路（store.resolveInteractionRaw 唯一出口）与落印停驻（SealStamp + StampHold
 * 700ms——ChatViewModel.beginStampHold 同构；失败不落印 U-5）。
 * D13a（2026-11-25）snooze 补齐（iOS ApprovalSessionModel.snoozeInteraction :180-204
 * 同构）：权限卡「稍后处理」第三动作（snoozeInteractionAutoResolution {interactionId}；
 * 命令本体未取证、payload 键照 resolveInteraction 先例）——成功依赖桌面回流撤卡
 * （>1s 未至本地遮罩兜底），旧桌面 unknown 回执降级为「关闭」纯本地收起；hint 在
 * 展开区间一行反馈（成功 3s 自动清除，失败常驻 §5-12）。
 */
/// 展开上限（超出者仅摘要行 + 跳会话处理；订阅成本有界——iOS PendingApprovalsView
/// .inlineLimit :266 同数）
private const val APPROVALS_INLINE_LIMIT = 8

/// 慢加载看门狗（订阅超时/失败的兜底出口——iOS start() :54-59 6s 同值）
private const val APPROVALS_SLOW_LOAD_MS = 6_000L

/**
 * U-05：进入待批页时的自动展开与后台预热规划（最多并发订阅 2 个会话：默认展开第 1 条 + 后台预热第 2 条）。
 */
fun planPendingApprovalSubscriptions(
    inlineIds: List<String>,
    currentExpandedId: String?,
    userCollapsedAll: Boolean = false,
): Pair<String?, String?> {
    if (inlineIds.isEmpty()) return null to null
    val activeExpanded = when {
        currentExpandedId != null && currentExpandedId in inlineIds -> currentExpandedId
        userCollapsedAll -> null
        else -> inlineIds.first()
    }
    val activeIdx = if (activeExpanded != null) inlineIds.indexOf(activeExpanded) else -1
    val prewarm = when {
        inlineIds.size < 2 -> null
        activeIdx >= 0 -> inlineIds.getOrNull(activeIdx + 1)
            ?: inlineIds.firstOrNull { it != activeExpanded }
        else -> null
    }
    return activeExpanded to prewarm
}

/**
 * U-05：当前展开会话盖章并完成 700ms 停驻后，自动流转到下一条剩余待批会话 ID。
 */
fun resolveNextPendingSessionId(
    inlineIds: List<String>,
    completedSessionId: String,
): String? {
    if (inlineIds.isEmpty()) return null
    val idx = inlineIds.indexOf(completedSessionId)
    val remaining = inlineIds.filter { it != completedSessionId }
    if (remaining.isEmpty()) return null
    return if (idx >= 0 && idx < inlineIds.lastIndex) {
        inlineIds[idx + 1]
    } else {
        remaining.first()
    }
}

private fun filterPendingConversations(
    source: List<Conversation>,
    completedLocallyIds: Set<String> = emptySet(),
): List<Conversation> =
    source
        .filter { it.pendingApprovalCount > 0 && !it.isArchived && it.id !in completedLocallyIds }
        .sortedByDescending { it.updatedAt }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PendingApprovalsScreen(
    session: AppSession,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit,
) {
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val mode by session.mode.collectAsStateWithLifecycle()
    val connected = mode is AppSession.Mode.Connected

    var completedLocallyIds by remember(surface.epoch, connected) {
        mutableStateOf(emptySet<String>())
    }
    var rawConversations by remember(surface.epoch, connected) {
        val seed = if (connected) ConversationListCache.forEpoch(surface.epoch) else emptyList()
        mutableStateOf(seed)
    }
    val rows = remember(rawConversations, completedLocallyIds) {
        filterPendingConversations(rawConversations, completedLocallyIds)
    }
    // 首屏同步态：ConversationListCache 已有同 epoch 快照时零加载闪烁
    var isSyncing by remember(surface.epoch, connected) {
        mutableStateOf(connected && ConversationListCache.epoch != surface.epoch)
    }
    var isRefreshing by remember { mutableStateOf(false) }

    // U-05：响应式观察会话列表事件流（彻底移除 3s 轮询）
    LaunchedEffect(connected, surface.epoch) {
        if (!connected) {
            rawConversations = emptyList()
            completedLocallyIds = emptySet()
            isSyncing = false
            return@LaunchedEffect
        }
        fun applyIncomingSnapshot(incoming: List<Conversation>) {
            rawConversations = incoming
            // 若某已完成会话在服务端产生了新的待批项或已归零，释放本地临时遮罩由权威快照接管
            completedLocallyIds = completedLocallyIds.filterTo(HashSet()) { id ->
                incoming.any { it.id == id && it.pendingApprovalCount > 0 }
            }
            isSyncing = false
        }

        val initial = runCatching {
            val fromIdx = surface.sessionsIndex?.currentConversations().orEmpty()
            fromIdx.ifEmpty { surface.conversation.conversations() }
        }.getOrDefault(emptyList())
        applyIncomingSnapshot(initial)

        launch {
            surface.conversation.observeConversations().collect { event ->
                when (event) {
                    is ConversationEvent.ConversationsReplaced -> applyIncomingSnapshot(event.conversations)
                    is ConversationEvent.ConversationUpdated -> {
                        val updated = event.conversation
                        val next = rawConversations.toMutableList()
                        val existingIdx = next.indexOfFirst { it.id == updated.id }
                        if (existingIdx >= 0) next[existingIdx] = updated else next.add(updated)
                        if (updated.pendingApprovalCount <= 0) {
                            completedLocallyIds = completedLocallyIds - updated.id
                        }
                        rawConversations = next
                    }
                    else -> Unit
                }
            }
        }
        surface.sessionsIndex?.let { indexStore ->
            launch {
                runCatching { indexStore.ensureSubscribed() }
                indexStore.observeConversations().collect { event ->
                    when (event) {
                        is ConversationEvent.ConversationsReplaced -> applyIncomingSnapshot(event.conversations)
                        is ConversationEvent.ConversationUpdated -> {
                            val updated = event.conversation
                            val next = rawConversations.toMutableList()
                            val existingIdx = next.indexOfFirst { it.id == updated.id }
                            if (existingIdx >= 0) next[existingIdx] = updated else next.add(updated)
                            rawConversations = next
                        }
                        else -> Unit
                    }
                }
            }
        }
    }

    // 手风琴状态 + 最多 2 路并发订阅（展开第 1 条 + 后台预热第 2 条）
    var expandedId by remember(surface.epoch) { mutableStateOf<String?>(null) }
    var userCollapsedAll by remember(surface.epoch) { mutableStateOf(false) }
    val holders = remember { mutableStateMapOf<String, ApprovalSessionHolder>() }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    // 展示期解析（ensureHolderStarted 是普通局部函数不能调 stringResource，闭包捕获）
    val rejectedFallbackText = stringResource(R.string.approval_desktop_rejected)

    fun ensureHolderStarted(id: String) {
        val existing = holders[id]
        if (existing != null) {
            existing.start()
            return
        }
        val holder = ApprovalSessionHolder(
            scope = scope,
            store = surface.conversation,
            conversationId = id,
            rejectedFallbackText = rejectedFallbackText,
            onAllResolved = { resolvedSessionId ->
                val currentInlineIds = rows.take(APPROVALS_INLINE_LIMIT).map { it.id }
                val nextId = resolveNextPendingSessionId(currentInlineIds, resolvedSessionId)
                completedLocallyIds = completedLocallyIds + resolvedSessionId
                holders.remove(resolvedSessionId)?.stop()
                userCollapsedAll = false
                expandedId = nextId
                if (nextId != null) {
                    val remainingIds = currentInlineIds.filter { it != resolvedSessionId }
                    val nextIdx = remainingIds.indexOf(nextId)
                    if (nextIdx >= 0) {
                        scope.launch {
                            runCatching { listState.animateScrollToItem(nextIdx) }
                        }
                    }
                }
            },
        )
        holders[id] = holder
        holder.start()
    }

    fun syncSubscriptions(inlineIds: List<String>, targetExpanded: String?, userCollapsed: Boolean) {
        val (plannedExpanded, plannedPrewarm) = planPendingApprovalSubscriptions(
            inlineIds = inlineIds,
            currentExpandedId = targetExpanded,
            userCollapsedAll = userCollapsed,
        )
        if (expandedId != plannedExpanded) {
            expandedId = plannedExpanded
        }
        val wantedSubscribed = setOfNotNull(plannedExpanded, plannedPrewarm)
        for (id in holders.keys.toList()) {
            if (id !in wantedSubscribed) {
                holders.remove(id)?.stop()
            }
        }
        wantedSubscribed.forEach { ensureHolderStarted(it) }
    }

    LaunchedEffect(rows, expandedId, userCollapsedAll) {
        val inlineIds = rows.take(APPROVALS_INLINE_LIMIT).map { it.id }
        if (inlineIds.isEmpty()) userCollapsedAll = false
        syncSubscriptions(inlineIds, expandedId, userCollapsedAll)
    }

    // 离页 teardown（订阅全退、展开全收）
    DisposableEffect(Unit) {
        onDispose {
            for (holder in holders.values.toList()) holder.stop()
            holders.clear()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ZhupiBg)
            .statusBarsPadding(),
    ) {
        // 顶栏（iOS PendingApprovalsView 同构：居中标题「待批」+ 右侧计数胶囊）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = ZhupiSpacing.lg),
        ) {
            Text(
                text = stringResource(R.string.pending_tab_title),
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = ZhupiText,
                modifier = Modifier.align(Alignment.Center),
            )
            if (rows.isNotEmpty()) {
                // 计数胶囊：朱磦实底 + 纸字 + 等宽（印色只给「要你落笔」的位置）
                Text(
                    text = rows.size.toString(),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = ZhupiOnSeal,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .background(ZhupiSeal, RoundedCornerShape(999.dp))
                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xxs)
                        .testTag("11-pending-summary"),
                )
            }
        }

        when {
            !connected -> {
                Text(
                    text = stringResource(R.string.pending_not_connected),
                    fontSize = 13.sp,
                    color = ZhupiText3,
                    modifier = Modifier
                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.lg)
                        .testTag("11-pending-not-connected"),
                )
            }

            isSyncing -> {
                // 同步态（iOS CenterLoadingView「正在同步待批操作…」:271 同构）
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("09-loading-center"),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 3.dp,
                        color = ZhupiSeal,
                    )
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                    Text(
                        text = stringResource(R.string.pending_syncing),
                        fontSize = 12.sp,
                        color = ZhupiText3,
                    )
                }
            }

            else -> ZhupiPullRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = {
                    scope.launch {
                        isRefreshing = true
                        val fresh = runCatching { surface.conversation.conversations() }
                            .getOrElse { surface.sessionsIndex?.currentConversations().orEmpty() }
                        rawConversations = fresh
                        completedLocallyIds = emptySet()
                        isRefreshing = false
                    }
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                if (rows.isEmpty()) {
                    // 空态（置于可垂直滚动容器以支持下拉刷新；iOS EmptyStateView 同构）
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        ZhupiEmptyState(
                            title = stringResource(R.string.pending_empty_title),
                            hint = stringResource(R.string.pending_empty_detail),
                            icon = Icons.Outlined.Verified,
                            iconTint = ZhupiSeal,
                            tag = "09-approvals-empty",
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = ZhupiSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    ) {
                        itemsIndexed(rows, key = { _, item -> item.id }) { index, conversation ->
                            if (index < APPROVALS_INLINE_LIMIT) {
                                ApprovalAccordionSection(
                                    conversation = conversation,
                                    isExpanded = expandedId == conversation.id,
                                    holder = holders[conversation.id],
                                    onToggle = {
                                        val id = conversation.id
                                        val inlineIds = rows.take(APPROVALS_INLINE_LIMIT).map { it.id }
                                        if (expandedId == id) {
                                            userCollapsedAll = true
                                            syncSubscriptions(inlineIds, null, userCollapsed = true)
                                        } else {
                                            userCollapsedAll = false
                                            syncSubscriptions(inlineIds, id, userCollapsed = false)
                                            scope.launch {
                                                runCatching { listState.animateScrollToItem(index) }
                                            }
                                        }
                                    },
                                    onOpenChat = onOpenChat,
                                )
                            } else {
                                PendingSummaryRow(conversation = conversation, onOpenChat = onOpenChat)
                            }
                        }
                        item {
                            Spacer(Modifier.height(ZhupiSpacing.lg))
                        }
                    }
                }
            }
        }
    }
}

/** 手风琴段：头行（展开/收起开关）+ 展开时的载入行与决议卡（iOS :336-369 同构）。 */
@Composable
private fun ApprovalAccordionSection(
    conversation: cn.zhupi.android.protocol.Conversation,
    isExpanded: Boolean,
    holder: ApprovalSessionHolder?,
    onToggle: () -> Unit,
    onOpenChat: (String) -> Unit,
) {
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
                .heightIn(min = 48.dp)
                .clickable { onToggle() }
                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                .testTag("09-approvals-row-${conversation.id}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            Icon(
                imageVector = Icons.Outlined.Verified,
                contentDescription = null,
                tint = ZhupiSeal,
                modifier = Modifier.size(16.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = conversation.displayTitle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ZhupiText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(ZhupiSpacing.xxs))
                Text(
                    // 副行（iOS expandSubtitle :371-379 同构：展开态「收起明细」，
                    // 其余「N 项待确认 · 点开处理」/「点开处理」二分）
                    text = if (isExpanded) {
                        stringResource(R.string.pending_expand_collapse)
                    } else if (conversation.pendingApprovalCount > 0) {
                        stringResource(R.string.pending_row_subtitle_fmt, conversation.pendingApprovalCount)
                    } else {
                        stringResource(R.string.pending_row_subtitle_open)
                    },
                    fontSize = 11.sp,
                    color = ZhupiText3,
                )
            }
            // 「在会话中查看」出口**展开态恒显**（用户裁决 2026-11-26「没有入口跳到具体会话」）。
            // 放头行尾侧而不单占一行——与 iOS 2026-12-19 走查修复同构：独占一行时按 44dp
            // 热区撑高，卡少时头行与决议卡之间空出一大截；多卡时要滚到卡底才看得到出口。
            if (isExpanded) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable { onOpenChat(conversation.id) }
                        .testTag("09-approvals-open-chat-${conversation.id}"),
                ) {
                    Text(
                        text = stringResource(R.string.pending_open_in_chat),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ZhupiSeal,
                        maxLines = 1,
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = ZhupiText3,
                // 展开态右转 90°（iOS rotationEffect :357-359 同构）
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer {
                        rotationZ = if (isExpanded) 90f else 0f
                    },
            )
        }
        if (isExpanded && holder != null) {
            HorizontalDivider(thickness = 1.dp, color = ZhupiBorder)
            ExpandedCards(
                holder = holder,
                conversationId = conversation.id,
            )
        }
    }
}

/** 展开态：载入行（慢加载出口常显）→ 决议卡族 + 落印（iOS expandedCards :383-445 同构）。 */
@Composable
private fun ExpandedCards(
    holder: ApprovalSessionHolder,
    conversationId: String,
) {
    // 决议卡应答（会话页 ChatScreen 同一套 InteractionActions 形状；决议经 holder
    // 下发 store 唯一出口，失败/未知态由卡内错误行如实呈现不撤卡）
    val actions = remember(holder) {
        InteractionActions(
            onPermissionOption = { interaction, optionId, feedback ->
                holder.resolve(interaction, permissionAnswerWithFeedback(optionId, feedback))
            },
            onPlanAction = { interaction, action, feedback ->
                holder.resolve(
                    interaction,
                    planAnswer(action, feedback, interaction.questions.firstOrNull()?.question),
                )
            },
            onQuestionFreeText = { interaction, text ->
                holder.resolve(interaction, freeTextAnswer(text))
            },
            onQuestionOption = { interaction, option ->
                holder.resolve(interaction, optionAnswer(option.id))
            },
            onQuestionAnswer = { interaction, answer ->
                holder.resolve(interaction, answer)
            },
            onHookTrust = { interaction, itemIds ->
                holder.respondHookReview(interaction, itemIds)
            },
            onSnooze = { interaction ->
                holder.snoozeInteraction(interaction)
            },
            isSnoozeUnsupported = { holder.snoozeUnsupported },
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // 展开区留边（用户实机截图：InteractionCard 贴满白色容器边缘）——内容整体
            // 内缩：水平 ZhupiSpacing.md + 容器底部留白；多卡间垂直 spacedBy(ZhupiSpacing.xs)
            .padding(
                top = ZhupiSpacing.xs,
                start = ZhupiSpacing.md,
                end = ZhupiSpacing.md,
                bottom = ZhupiSpacing.sm,
            ),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
    ) {
        if (holder.isLoading) {
            // 载入行：spinner + 文案（慢加载换行）。摘要行与展开区其余内容不被整段
            // 塌成 spinner——载入只是展开区里的一行，投影到货即时换卡（快照对账链
            // 见 messages/observeConversations 挂载次序修复）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ZhupiSpacing.tiny)
                    .testTag("09-approvals-loading-${holder.conversationId}"),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 2.dp,
                    color = ZhupiText3,
                )
                Text(
                    text = stringResource(
                        if (holder.loadSlow) R.string.pending_loading_slow else R.string.pending_loading,
                    ),
                    fontSize = 12.sp,
                    color = ZhupiText3,
                )
            }
        }
        holder.interactions.forEach { interaction ->
            androidx.compose.runtime.key(interaction.id) {
                val hold = holder.stampHolds[interaction.id]
                // V-09 & V-12：待批收件箱内嵌去二重外框（embedded=true）、拒绝态标题划除、右侧落款印区（CenterEnd）
                Box(modifier = Modifier.fillMaxWidth()) {
                    // 不套定高（2026-12-20 双端同步，iOS 同日根修）：此前 heightIn(max = 320.dp)
                    // 把卡面 Column 压到 320dp——提问卡 / 带快捷短语条与反馈输入行的权限卡更高，
                    // 超出部分被外层会话卡圆角裁掉，底部「拒绝 / 批准执行」只剩一条边。
                    // 收件箱本身是滚动列表，卡片按自然高度展开。
                    InteractionCard(
                        interaction = interaction,
                        actions = actions,
                        embedded = true,
                        isRejected = hold?.approved == false,
                    )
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
        // D13a「稍后处理」反馈行（卡外存活——卡片可能随即被回流撤下；成功 3s 自动
        // 清除/失败常驻 §5-12。iOS :436-443 「09-approval-snooze-hint-<id>」同构）
        holder.snoozeHint?.let { hint ->
            Text(
                text = when (hint) {
                    ChatViewModel.SnoozeHint.Accepted ->
                        stringResource(R.string.chat_snooze_hint_accepted)
                    is ChatViewModel.SnoozeHint.Failed -> {
                        val failure = hint.failure
                        stringResource(
                            R.string.chat_snooze_hint_failed,
                            when (failure) {
                                is ChatViewModel.InteractionFailure.Rejected -> failure.text
                                ChatViewModel.InteractionFailure.Undelivered ->
                                    stringResource(R.string.chat_decision_undelivered)
                                ChatViewModel.InteractionFailure.UnknownState ->
                                    stringResource(R.string.chat_decision_unknown)
                            },
                        )
                    }
                },
                fontSize = 11.sp,
                color = ZhupiOrange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = ZhupiSpacing.xs)
                    .testTag("09-approval-snooze-hint-$conversationId"),
            )
        }
    }
}

/** 摘要行（>8 名次或不可展开；iOS summaryRow :448-475 同构）。 */
@Composable
private fun PendingSummaryRow(
    conversation: cn.zhupi.android.protocol.Conversation,
    onOpenChat: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .clickable { onOpenChat(conversation.id) }
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
            .testTag("09-approvals-open-${conversation.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Icon(
            imageVector = Icons.Outlined.Verified,
            contentDescription = null,
            tint = ZhupiSeal,
            modifier = Modifier.size(16.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = conversation.displayTitle,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(ZhupiSpacing.xxs))
            Text(
                text = stringResource(R.string.pending_summary_overflow),
                fontSize = 11.sp,
                color = ZhupiText3,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = ZhupiText3,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * 单个待批会话的内联决议持有器（iOS ApprovalSessionModel :21-245 同构）：与
 * ChatViewModel 决议族同构（store 调用是唯一出口；U-5 失败口径/落印停驻一致）。
 * 不含消息流/面板/composer 面——待批页只消费 pendingInteractions 投影。
 *
 * 生命周期：[start] = 唯一订阅入口（messages 幂等触发 subscribe + 投影观察循环）；
 * [stop] = 取消观察 + closeConversation（keep-warm 30s 窗口内重开展开 = 缓存命中）。
 */
internal class ApprovalSessionHolder(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val store: ConversationStore,
    val conversationId: String,
    private val onAllResolved: ((String) -> Unit)? = null,
    /** 拒因兜底文案（调用方 Composable 经 stringResource 预解析传入——suspend 方法不能调 stringResource） */
    private val rejectedFallbackText: String,
) {
    var isLoading by mutableStateOf(true)
        private set

    /** 慢加载标记：订阅超时/失败兜底（6s 看门狗置位；订阅本身不取消——到货仍刷新）。 */
    var loadSlow by mutableStateOf(false)
        private set

    /** 待处理交互投影（停驻顶住 + 增量刷新——ChatViewModel 口径同构）。 */
    var interactions by mutableStateOf<List<RemotePendingInteraction>>(emptyList())
        private set

    /** 盖章停驻（ChatViewModel.StampHold 复用；id 键控）。 */
    var stampHolds by mutableStateOf<Map<String, ChatViewModel.StampHold>>(emptyMap())
        private set

    /**
     * 本地决议遮罩（真机反馈 2026-11-26「批准/拒绝后不消失」根修）：权威成功即入账，
     * 投影回流不依赖——store 投影延迟/订阅窗内未回流时，refreshInteractions 仍按本集
     * 过滤撤卡（ChatViewModel.decidedInteractionIds :1783-1790 同构语义）。
     */
    private val resolvedLocally = HashSet<String>()

    /** 旧桌面无 snooze 命令（回执 unknown 宽容判定）→ 卡上暂停倒计时降级禁用。 */
    var snoozeUnsupported by mutableStateOf(false)
        private set

    /** 提问卡暂停倒计时反馈（成功 3s 自动清除，失败常驻 §5-12）。 */
    var snoozeHint by mutableStateOf<ChatViewModel.SnoozeHint?>(null)
        private set

    private var snoozeHintJob: Job? = null

    private var observeJob: Job? = null

    /** 展开该会话（唯一订阅入口）：messages 幂等触发订阅并保持投影刷新。 */
    fun start() {
        if (observeJob != null) return
        observeJob = scope.launch {
            // 慢加载看门狗：6s 未取到投影就置 loadSlow（iOS :54-59 同构）
            val watchdog = launch {
                delay(APPROVALS_SLOW_LOAD_MS)
                if (isLoading) loadSlow = true
            }
            // 缓存投影先行（真机反馈 2026-11-26「审批卡详情加载慢」①）：keep-warm
            // 窗口内重开展开，pendingInteractions 投影还在 store 内存——立即出卡不等
            // messages 订阅往返
            refreshInteractions()
            if (interactions.isNotEmpty()) {
                isLoading = false
                loadSlow = false
            }
            // 事件循环先挂载（真机反馈「重进会话缺追加消息」同根因③）：store 事件流
            // 无 replay（DROP_OLDEST）——重新订阅的快照合并事件落在 collect 挂载前会被
            // 静默丢弃；先挂收集器再读，挂载前的合并由下面的全量重读兜住
            val eventsJob = launch {
                store.observeConversations().collect {
                    refreshInteractions()
                }
            }
            runCatching { store.messages(conversationId) }
            watchdog.cancel()
            refreshInteractions()
            isLoading = false
            loadSlow = false
            eventsJob.join()
        }
    }

    /** 收起该会话：取消观察 + 关闭订阅（keep-warm 30s 窗口内重开展开 = 缓存命中）。 */
    fun stop() {
        observeJob?.cancel()
        observeJob = null
        scope.launch { runCatching { store.closeConversation(conversationId) } }
    }

    /** 待处理交互投影刷新（停驻顶住——iOS :98-107 同构）。 */
    private suspend fun refreshInteractions() {
        val all = runCatching { store.pendingInteractionList(conversationId) }
            .getOrDefault(emptyList())
            .filter { it.id !in resolvedLocally }
        val held = stampHolds.values.map { it.interaction }
            .filter { hold -> all.none { it.id == hold.id } }
        val merged = all + held
        if (merged != interactions) interactions = merged
    }

    /**
     * 交互应答（A-3 对象分形由调用方构造）。权威成功 → 落印停驻并排期满摘除
     * （失败/未知态不落印 U-5——iOS beginStampIfAuthoritative :111-123 同构）。
     */
    suspend fun resolve(
        interaction: RemotePendingInteraction,
        answer: JSONValue,
    ): ChatViewModel.InteractionFailure? {
        val ack = runCatching {
            store.resolveInteractionRaw(
                conversationId = conversationId,
                interactionId = interaction.id,
                answer = answer,
            )
        }.getOrNull()
        val commandAck = CommandAck(ack)
        val failure = when {
            ack == null -> ChatViewModel.InteractionFailure.Undelivered
            commandAck.isFailure -> ChatViewModel.InteractionFailure.Rejected(
                commandAck.failureText ?: rejectedFallbackText,
            )
            commandAck.isAuthoritativeSuccess -> {
                resolvedLocally.add(interaction.id)
                beginStampHold(interaction, approved = ChatViewModel.stampAnswerApproved(answer))
                null
            }
            else -> ChatViewModel.InteractionFailure.UnknownState
        }
        refreshInteractions()
        return failure
    }

    /** workspace hook 信任审核应答（reviewItemId 列表逐字回传；信任 = 朱印「照办」）。 */
    suspend fun respondHookReview(
        interaction: RemotePendingInteraction,
        reviewItemIds: List<String>,
    ): ChatViewModel.InteractionFailure? {
        val ack = runCatching {
            store.respondWorkspaceHookReview(conversationId, reviewItemIds)
        }.getOrNull()
        val commandAck = CommandAck(ack)
        val failure = when {
            ack == null -> ChatViewModel.InteractionFailure.Undelivered
            commandAck.isFailure -> ChatViewModel.InteractionFailure.Rejected(
                commandAck.failureText ?: rejectedFallbackText,
            )
            commandAck.isAuthoritativeSuccess -> {
                resolvedLocally.add(interaction.id)
                beginStampHold(interaction, approved = true)
                null
            }
            else -> ChatViewModel.InteractionFailure.UnknownState
        }
        refreshInteractions()
        return failure
    }

    /**
     * 落印 + 停驻 700ms → 期满摘除（ChatViewModel.beginStampHold :1659-1667 同构；
     * 去重：首印定案，duplicate 不重置）。停驻期挂起的卡在 [refreshInteractions] 顶住。
     */
    private fun beginStampHold(interaction: RemotePendingInteraction, approved: Boolean) {
        if (stampHolds.containsKey(interaction.id)) return
        stampHolds = stampHolds + (interaction.id to ChatViewModel.StampHold(interaction, approved))
        scope.launch {
            delay(700)
            stampHolds = stampHolds - interaction.id
            refreshInteractions()
            // U-05：本会话所有待批项均已盖章并完成 700ms 停驻后，自动流转展开下一条待批会话
            if (stampHolds.isEmpty() && interactions.isEmpty()) {
                onAllResolved?.invoke(conversationId)
            }
        }
    }

    // MARK: D13a「稍后处理」（ChatViewModel.snoozeInteraction 同构；iOS
    // ApprovalSessionModel.snoozeInteraction :180-204 同源）

    /**
     * 暂停提问卡 5 分钟自动提交倒计时（仅对 userInput 生效，绝不本地隐藏卡片）。
     */
    suspend fun snoozeInteraction(interaction: RemotePendingInteraction): ChatViewModel.InteractionFailure? {
        if (!interaction.isUserInput) return null
        val ack = runCatching {
            store.snoozeInteractionAutoResolution(
                conversationId = conversationId,
                interactionId = interaction.id,
            )
        }.getOrNull()
        val commandAck = CommandAck(ack)
        val failure = when {
            ack == null -> ChatViewModel.InteractionFailure.Undelivered
            commandAck.isFailure -> {
                val reason = (commandAck.reasonCode ?: "") + " " + (commandAck.failureText ?: "")
                if (reason.lowercase().contains("unknown")) snoozeUnsupported = true
                ChatViewModel.InteractionFailure.Rejected(commandAck.failureText ?: rejectedFallbackText)
            }
            commandAck.isAuthoritativeSuccess -> null
            else -> ChatViewModel.InteractionFailure.UnknownState
        }
        showSnoozeHint(
            if (failure == null) ChatViewModel.SnoozeHint.Accepted
            else ChatViewModel.SnoozeHint.Failed(failure),
        )
        refreshInteractions()
        return failure
    }

    private fun showSnoozeHint(hint: ChatViewModel.SnoozeHint) {
        snoozeHintJob?.cancel()
        snoozeHintJob = null
        snoozeHint = hint
        if (hint !is ChatViewModel.SnoozeHint.Accepted) return
        snoozeHintJob = scope.launch {
            delay(3_000)
            if (snoozeHint === hint) snoozeHint = null
        }
    }
}
