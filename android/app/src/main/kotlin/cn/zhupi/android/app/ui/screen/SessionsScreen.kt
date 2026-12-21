package cn.zhupi.android.app.ui.screen

import android.content.Context
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.LocalAppSettings
import cn.zhupi.android.app.ui.chat.NewSessionHandoff
import cn.zhupi.android.app.ui.chat.NewSessionHandoffBox
import cn.zhupi.android.app.ui.chat.StagedNewAttachment
import cn.zhupi.android.app.ui.common.HumanErrorBanner
import cn.zhupi.android.app.ui.common.HumanErrorTranslator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import cn.zhupi.android.app.ui.components.ZhupiEmptyState
import cn.zhupi.android.app.ui.components.ZhupiInlineNotice
import cn.zhupi.android.app.ui.components.ZhupiPullRefreshBox
import cn.zhupi.android.app.ui.components.ZhupiSearchField
import cn.zhupi.android.app.ui.chat.ChatViewModel
import cn.zhupi.android.app.ui.chat.ModelOptionSection
import cn.zhupi.android.app.ui.chat.ModelRefetchRow
import cn.zhupi.android.app.ui.chat.SessionWorkflowTrackView
import cn.zhupi.android.app.ui.chat.ThoughtOptionSection
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgElevated
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBlue
import cn.zhupi.android.app.ui.theme.ZhupiBorderStrong
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiOrange
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ctaPress
import cn.zhupi.android.app.ui.theme.ZhupiSeal
import cn.zhupi.android.app.ui.theme.pressableScale
import cn.zhupi.android.app.ui.theme.ZhupiOnSeal
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiFont
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.connection.TaskGroupStructure
import cn.zhupi.android.connection.readTaskGroups
import cn.zhupi.android.connection.saveTaskGroup
import cn.zhupi.android.connection.createTaskGroup
import cn.zhupi.android.connection.deleteTaskGroup
import cn.zhupi.android.connection.pinTaskGroupToTop
import cn.zhupi.android.connection.moveTaskGroupUpOne
import cn.zhupi.android.connection.groupPredecessorKey
import cn.zhupi.android.protocol.Conversation
import cn.zhupi.android.protocol.ExecutorKind
import cn.zhupi.android.store.ConversationEvent
import cn.zhupi.android.store.ConversationStore
import cn.zhupi.android.store.ModelSelectionInfo
import cn.zhupi.android.store.NewSessionModelSelection
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.launch

/** 来源过滤档（iOS SourceFilter :68-81 同构；cloud 档 H7/L-4 隐藏不定义）。 */
private enum class SourceFilter(val raw: String) { ALL("all"), MAC("mac") }

/** 来源过滤持久化（iOS UserDefaults 同词面键）。 */
private const val SOURCE_FILTER_PREFS = "biuz_list_prefs"
private const val SOURCE_FILTER_KEY = "list.sourceFilter.v1"
private const val VIEW_MODE_KEY = "list.viewMode.v1"

/**
 * 会话列表投影的**进程内缓存**（跨 composable 重建存活）。
 */
object ConversationListCache {
    /** 上次会话列表投影 */
    @Volatile
    var conversations: List<Conversation> = emptyList()

    /** 该投影所属的装配世代（epoch）——换源后旧投影作废 */
    @Volatile
    var epoch: Int = -1

    @Volatile
    var lastLoadedAtMs: Long = 0L

    @Volatile
    var taskGroups: cn.zhupi.android.connection.TaskGroupStructure? = null

    @Volatile
    var taskGroupsEpoch: Int = -1

    @Volatile
    var collapsedProjects: Set<String> = emptySet()

    @Volatile
    var collapsedTaskGroups: Set<String> = emptySet()

    /** 按世代取投影：世代不符返回空（跨工作区不得残留） */
    fun forEpoch(epoch: Int): List<Conversation> =
        if (this.epoch == epoch) conversations else emptyList()

    fun isFresh(epoch: Int, maxAgeMs: Long = 45_000L): Boolean =
        this.epoch == epoch && conversations.isNotEmpty() &&
            (System.currentTimeMillis() - lastLoadedAtMs) < maxAgeMs

    fun taskGroupsForEpoch(epoch: Int): cn.zhupi.android.connection.TaskGroupStructure? =
        if (this.taskGroupsEpoch == epoch) taskGroups else null

    /** 换工作区/断连时清空 */
    fun clear() {
        conversations = emptyList()
        epoch = -1
        lastLoadedAtMs = 0L
        taskGroups = null
        taskGroupsEpoch = -1
        collapsedProjects = emptySet()
        collapsedTaskGroups = emptySet()
    }
}

/**
 * 会话列表（Tab2 根同位）：Store 装配面消费屏。
 * 数据源 = [AppSession.storeSurface]（连接态 sessions-index 订阅直供；未连接/失败态
 * Empty 三件如实空读）。观察流以装配世代 [cn.zhupi.android.connection.StoreSurface.epoch]
 * 为 key 重建——Store 换源即重绑，防永久抱空 store 实例（红线）。
 *
 * 呈现（交接裁决）：
 * - LazyColumn 分组「置顶 → 今天 → 昨天 → 更早」（组织态读 membership——isPinned 由
 *   Store 层本地 override → tasks-index membership → 行字段三源 join 定案，UI 直读）；
 * - 行 = 标题首字符圆徽（会话 icon 裁决：icon 用标题首字符）+ 标题 + 摘要 + 时间；
 * - 行级指示（桌面侧栏逐字 parity）：isRunning 双源合成转圈（蓝）+「等待确认」标（橙，
 *   pendingApprovalCount>0）；归档行由 Store 投影滤除；
 * - 未连接空态如实：未连接桌面端 / 连接后同步桌面端的会话与消息 / 连接桌面端。
 * 读面失败三态呈现：last-good 列表与失败文案共存，不折叠成空态（工程纪律 §5-12）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionsScreen(
    session: AppSession,
    onOpenChat: (String) -> Unit,
    onBackToConnect: () -> Unit,
    onOpenDevices: () -> Unit = {},
    onOpenPendingApprovals: () -> Unit = {},
    /** P-06：首页直通全局搜索（会话 + 文件） */
    onOpenCommandCenter: (() -> Unit)? = null,
    /** P-06：工作区快捷入口「文件」 */
    onOpenFiles: (() -> Unit)? = null,
    /** P-06：工作区快捷入口「更改」（Git Diff） */
    onOpenChanges: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val mode by session.mode.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var showNewSheet by remember { mutableStateOf(false) }
    // 行级动作（归档/标记未读）失败文案：常驻错误行，不静默吞（§5-12）
    var rowActionError by remember(surface.epoch) { mutableStateOf<String?>(null) }
    // A4 下拉刷新（iOS .refreshable :334 同位）：重拉 conversations()（订阅重放/兜底
    // 由 Store 内部保证）+ 归档区展开态随拉刷新
    var listRefreshing by remember(surface.epoch) { mutableStateOf(false) }
    // A1 已归档分区（iOS ConversationListView.swift:607-690 同构；连接态专属
    // supportsArchiveSection = store.isReadOnly，Android 判 Connected——Empty Store
    // 归档读面恒空，演示态归档行即刻消失语义一致）
    var showArchived by rememberSaveable(surface.epoch) { mutableStateOf(false) }
    var archivedLoading by remember(surface.epoch) { mutableStateOf(false) }
    var archivedRows by remember(surface.epoch) { mutableStateOf<List<Conversation>>(emptyList()) }
    var deleteAllOpen by remember { mutableStateOf(false) }
    var deletingAll by remember { mutableStateOf(false) }
    var deleteAllResult by remember { mutableStateOf<String?>(null) }
    // A3 长按菜单扩项（iOS contextMenu :1129-1156）：重命名（呈现期捕获目标 §5-15）、
    // 清理失败任务（确认弹层）；复制 ID 走剪贴板无确认面
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    var renameText by remember { mutableStateOf("") }
    var cleanupTarget by remember { mutableStateOf<Conversation?>(null) }
    var moveGroupTarget by remember { mutableStateOf<Conversation?>(null) }
    var moveGroupName by remember { mutableStateOf("") }
    var collapsedTaskGroups by remember(surface.epoch) {
        mutableStateOf(
            if (ConversationListCache.epoch == surface.epoch) ConversationListCache.collapsedTaskGroups else emptySet(),
        )
    }
    var createGroupOpen by remember { mutableStateOf(false) }
    var createGroupTitle by remember { mutableStateOf("") }
    var renameGroupTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var renameGroupTitle by remember { mutableStateOf("") }
    var ungroupTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var groupMenuOpenForId by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    val appContext = LocalContext.current
    val rowFailedGenericText = stringResource(R.string.row_action_failed)

    // Store 换源重绑：列表态/失败文案均以 epoch 为 key（实例级重建，防抱旧 Store）
    var conversations by remember(surface.epoch) {
        // 进程内上次投影直出（用户 2026-11-29「左右切换 tab 不应该重新加载会话（返回也是，
        // 不要出现重新加载会话），就算我切换 tab 也应该在后台更新」）：
        // tab 切换 / 详情返回会重建本 composable，`remember` 全丢 → rows 空 → 必闪
        // 「正在同步会话」。`ConversationListCache` 跨重组存活（仅展示层加速，
        // 真值仍以 store 投影为准，见下方 collect）。
        //
        // epoch 变化 = 换工作区/重连：**不读缓存**（旧区列表不得跨区残留），
        // 由下方 LaunchedEffect 清空后重新拉取。
        mutableStateOf(ConversationListCache.forEpoch(surface.epoch))
    }
    var loadFailure by remember(surface.epoch) { mutableStateOf<String?>(null) }
    // P-023 订阅看门狗：桌面 v4 握手超时（helloConversationV4 RPC 超时）时连接层只「降级继续」，
    // 列表会永久停在「正在同步」且无错误行/无重试入口。15s 无首屏 → 如实报错并给重试。
    var subscribeWatchdog by remember(surface.epoch) { mutableStateOf<String?>(null) }
    LaunchedEffect(surface.epoch) {
        val hadFreshCache = ConversationListCache.isFresh(surface.epoch)
        if (!hadFreshCache) {
            val refreshWork = suspend {
                val loaded = surface.conversation.conversations()
                conversations = loaded
                ConversationListCache.epoch = surface.epoch
                ConversationListCache.conversations = loaded
                ConversationListCache.lastLoadedAtMs = System.currentTimeMillis()
                loadFailure = surface.sessionsIndex?.conversationsLoadFailure
            }
            if (conversations.isEmpty()) {
                refreshWork()
            } else {
                // 已有同 epoch 缓存，后台静默对齐，不阻断事件流挂载
                launch { runCatching { refreshWork() } }
            }
        }
        surface.conversation.observeConversations().collect { event ->
            when (event) {
                is ConversationEvent.ConversationsReplaced -> {
                    conversations = event.conversations
                    ConversationListCache.epoch = surface.epoch
                    ConversationListCache.conversations = event.conversations
                    ConversationListCache.lastLoadedAtMs = System.currentTimeMillis()
                }
                is ConversationEvent.ConversationUpdated -> {
                    conversations = conversations.map { row ->
                        if (row.id == event.conversation.id) event.conversation else row
                    }
                    ConversationListCache.epoch = surface.epoch
                    ConversationListCache.conversations = conversations
                }
                else -> Unit
            }
        }
    }
    // 看门狗：连接态且一直没有首屏、也没有既有失败文案 → 超时上屏（可重试）
    // 文案在 Composable 作用域先解析（LaunchedEffect 协程内不可调 stringResource）
    val watchdogMessage = stringResource(R.string.sess_watchdog_retry)
    LaunchedEffect(surface.epoch, conversations.size, loadFailure, mode) {
        if (mode !is AppSession.Mode.Connected) return@LaunchedEffect
        if (conversations.isNotEmpty() || loadFailure != null) {
            subscribeWatchdog = null
            return@LaunchedEffect
        }
        delay(15_000)
        if (conversations.isEmpty() && loadFailure == null) {
            subscribeWatchdog = watchdogMessage
        }
    }
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    /** 下拉刷新公共体（iOS .refreshable 同语义）：会话首屏 + 失败文案 + 归档展开态。 */
    fun refreshSessionList() {
        scope.launch {
            listRefreshing = true
            conversations = runCatching {
                surface.conversation.conversations()
            }.getOrDefault(conversations)
            loadFailure = surface.sessionsIndex?.conversationsLoadFailure
            if (showArchived) {
                archivedRows = runCatching {
                    surface.conversation.archivedConversations()
                }.getOrDefault(archivedRows)
            }
            listRefreshing = false
        }
    }

    /** 归档分区入口行点按（iOS :663-673：翻面 + 展开时只读拉取一次）。 */
    fun toggleArchived() {
        scope.launch {
            showArchived = !showArchived
            if (showArchived) {
                archivedLoading = true
                archivedRows = runCatching {
                    surface.conversation.archivedConversations()
                }.getOrDefault(emptyList())
                archivedLoading = false
            }
        }
    }
    // 分组边界（今天 00:00 / 昨天 00:00；组合期计算一次，长驻列表跨天偏差可接受）
    val dayBounds = remember {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val todayStart = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, -1)
        todayStart to cal.timeInMillis
    }

    // 列表视图四档（持久化到 biuz_list_prefs，跨页面重建/重启保持——web ProjectSidebarListHeader 同口径）
    var viewMode by remember {
        val prefs = appContext.getSharedPreferences(SOURCE_FILTER_PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(VIEW_MODE_KEY, null)
        mutableStateOf(
            ListViewMode.entries.firstOrNull { it.name.equals(saved, ignoreCase = true) }
                ?: ListViewMode.PROJECTS,
        )
    }
    var showViewMenu by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    // A2 来源过滤（iOS ConversationListView.swift:68-100 SourceFilter 同构）：
    // 持久化同词面键 list.sourceFilter.v1；cloud 档 H7/L-4 隐藏不定义（恢复条件：
    // cloud 会话源接入，届时补 CLOUD("cloud") 档位与置灰渲染）
    var sourceFilter by remember {
        val prefs = appContext.getSharedPreferences(
            SOURCE_FILTER_PREFS, Context.MODE_PRIVATE,
        )
        mutableStateOf(
            if (prefs.getString(SOURCE_FILTER_KEY, null) == SourceFilter.MAC.raw) {
                SourceFilter.MAC
            } else {
                SourceFilter.ALL
            },
        )
    }
    // iOS hasMultipleSources :133-140 同构：≥2 种**非空**来源才渲染 chips——
    // source 是可空（null=未知），Set 直算会把未知算一类误显，必须先排空
    val hasMultipleSources = conversations
        .mapNotNull { it.source?.takeIf { s -> s.isNotEmpty() } }
        .toSet()
        .size > 1
    // LazyColumn key 需唯一非空：空 id 行（未连接态 Empty Store 防御位）不入列。
    // 本地搜索过滤（iOS ConversationListView.filtered :142-159 同构：标题/摘要包含
    // 匹配；服务端全文命中走「统一搜索」CommandCenter，此框与 iOS SearchField 同为
    // 本地即时过滤口径）。
    val rows = conversations
        .filter { it.id.isNotEmpty() }
        .filter { sourceFilter == SourceFilter.ALL || it.source == "mac" }
        .filter {
            searchQuery.isBlank() ||
                it.title.contains(searchQuery, ignoreCase = true) ||
                it.summary.contains(searchQuery, ignoreCase = true)
        }
    // 来源过滤后为空（iOS isSourceFilteredEmpty :203-205：仅非「全部」档可能；
    // 给可行动提示而非静默空白）
    val sourceFilteredEmpty = sourceFilter != SourceFilter.ALL &&
        rows.isEmpty() && conversations.isNotEmpty()
    val pinnedTitle = stringResource(R.string.group_pinned)
    // P-013 按分组视图 task-groups 数据（viewMode 切 GROUPED 时加载，同 epoch 复用缓存）
    var taskGroups by remember(surface.epoch) {
        mutableStateOf(ConversationListCache.taskGroupsForEpoch(surface.epoch))
    }
    var taskGroupsLoading by remember { mutableStateOf(false) }
    var taskGroupsError by remember { mutableStateOf<String?>(null) }
    var taskGroupsReloadTick by remember { mutableStateOf(0) }
    val ungroupedTitle = stringResource(R.string.sessions_section_tasks)
    val timelineTitle = stringResource(R.string.sessions_view_timeline)
    val unreadTitle = stringResource(R.string.sessions_view_unread_label)
    val unreadEmpty = stringResource(R.string.sessions_unread_empty)
    // P-013：切 GROUPED 视图时拉 task-groups.read（支持 U-11 一键重试）
    LaunchedEffect(viewMode, surface.conversation, taskGroups, taskGroupsReloadTick) {
        if (viewMode == ListViewMode.GROUPED && taskGroups == null) {
            taskGroupsLoading = true
            taskGroupsError = null
            try {
                val ws = session.storeSurface.value.workspace
                val fetched = session.readTaskGroups(ws?.path, ws?.workspaceIdentity)
                taskGroups = fetched
                ConversationListCache.taskGroups = fetched
                ConversationListCache.taskGroupsEpoch = surface.epoch
            } catch (e: Exception) {
                taskGroupsError = e.message ?: e::class.simpleName
            } finally {
                taskGroupsLoading = false
            }
        }
    }

    // G34 置顶翻页（web taskList.showMore/showLess 同语义）
    var showAllPinned by rememberSaveable { mutableStateOf(false) }
    val sections = remember(rows, viewMode, pinnedTitle, ungroupedTitle, timelineTitle, unreadTitle, unreadEmpty, taskGroups, showAllPinned) {
        when (viewMode) {
            ListViewMode.PROJECTS -> projectSections(rows, pinnedTitle, ungroupedTitle)
            ListViewMode.TIMELINE -> timelineSections(
                rows, pinnedTitle, timelineTitle,
                pinnedLimit = if (showAllPinned) null else PINNED_PAGE_SIZE,
            )
            ListViewMode.UNREAD -> unreadSections(rows, pinnedTitle, unreadTitle, unreadEmpty)
            ListViewMode.GROUPED -> {
                val tg = taskGroups
                if (tg != null) {
                    taskGroupSections(rows, tg.groups, tg.members, ungroupedTitle, order = tg.order)
                } else {
                    emptyList()
                }
            }
        }
    }

    // 项目视图两级看板（F5：应用 20 条置顶上限 + 显示更多/收起）：置顶 → 项目节点（可折叠）→ 任务
    val pinnedTotalCount = remember(rows) { rows.count { it.isPinned } }
    val board = remember(rows, showAllPinned) {
        projectBoard(rows, pinnedLimit = if (showAllPinned) null else PINNED_PAGE_SIZE)
    }
    val projectsTitle = stringResource(R.string.sessions_section_projects)
    // 折叠态（键 = 归属目录全路径）：跨返回恢复
    var collapsedProjects by remember(surface.epoch) {
        mutableStateOf(
            if (ConversationListCache.epoch == surface.epoch) ConversationListCache.collapsedProjects else emptySet(),
        )
    }
    var archivedUndoTarget by remember(surface.epoch) { mutableStateOf<Conversation?>(null) }
    LaunchedEffect(archivedUndoTarget?.id) {
        if (archivedUndoTarget != null) {
            kotlinx.coroutines.delay(4_000)
            archivedUndoTarget = null
        }
    }
    val onArchiveRow: (Conversation) -> Unit = { conversation ->
        scope.launch {
            rowActionError = null
            // setArchived 失败不抛（store 设计：回滚 + lastArchiveFailureText 契约）
            runCatching { surface.conversation.setArchived(true, conversation.id) }
            val failure = surface.conversation.lastArchiveFailureText()
            if (failure.isNotEmpty()) {
                rowActionError = failure
            } else {
                archivedUndoTarget = conversation
            }
            conversations = runCatching {
                surface.conversation.conversations()
            }.getOrDefault(conversations)
        }
    }
    val onMarkUnreadRow: (Conversation) -> Unit = { conversation ->
        scope.launch {
            rowActionError = null
            runCatching { surface.conversation.markUnread(conversation.id) }
            // store 设计：写面失败不抛、记 lastTaskWriteFailureText——必须显式回读
            // 上屏（exceptionOrNull 恒 null，原实现读不到真实拒因 §5-12）
            val failure = surface.conversation.lastTaskWriteFailureText()
            if (failure.isNotEmpty()) {
                rowActionError = failure
            } else {
                conversations = runCatching {
                    surface.conversation.conversations()
                }.getOrDefault(conversations)
            }
        }
    }
    // A3 长按菜单扩项（iOS contextMenu :1129-1156 词面/语义逐字对位）
    val onRenameRow: (Conversation) -> Unit = { conversation ->
        // 呈现期捕获（§5-15）：目标与初值入 dialog 态，确认回调只消费快照
        renameText = conversation.title
        renameTarget = conversation
    }
    val onCopyIdRow: (Conversation) -> Unit = { conversation ->
        clipboard.setText(AnnotatedString(conversation.id))
    }
    // 失败任务「清理」（iOS :1160-1168：isFailed 才渲染；deleteTask RPC 已补实现）
    val onCleanupRow: (Conversation) -> Unit = { conversation ->
        cleanupTarget = conversation
    }
    val rowGenericFailLabel = stringResource(R.string.row_action_failed)
    val onForkRow: (Conversation) -> Unit = { conversation ->
        scope.launch {
            rowActionError = null
            val newId = runCatching { surface.conversation.forkConversation(conversation.id) }.getOrNull()
            if (!newId.isNullOrEmpty()) {
                conversations = runCatching {
                    surface.conversation.conversations()
                }.getOrDefault(conversations)
                onOpenChat(newId)
            } else {
                val failure = surface.conversation.lastTaskWriteFailureText()
                rowActionError = failure.ifEmpty { rowGenericFailLabel }
            }
        }
    }
    val onMoveToGroupRow: (Conversation) -> Unit = { conversation ->
        moveGroupName = ""
        moveGroupTarget = conversation
    }
    // 归档分区行点按 = 取消归档（iOS archivedRow :1227-1230 同语义）
    val onUnarchiveRow: (Conversation) -> Unit = { conversation ->
        scope.launch {
            rowActionError = null
            runCatching { surface.conversation.setArchived(false, conversation.id) }
            val failure = surface.conversation.lastArchiveFailureText()
            if (failure.isNotEmpty()) rowActionError = failure
            archivedRows = archivedRows.filter { it.id != conversation.id }
            conversations = runCatching {
                surface.conversation.conversations()
            }.getOrDefault(conversations)
        }
    }
    val renderConversationRow: @Composable (Conversation, Boolean) -> Unit = { conversation, indented ->
        Box(modifier = if (indented) Modifier.padding(start = ZhupiSpacing.lg) else Modifier) {
            SessionRow(
                conversation = conversation,
                timeLabel = conversationRowTimeLabel(
                    updatedAtMs = conversation.updatedAt,
                    todayStartMs = dayBounds.first,
                    yesterdayStartMs = dayBounds.second,
                    timeFormat = timeFormat,
                    yesterdayLabel = stringResource(R.string.group_yesterday),
                    earlierPattern = stringResource(R.string.row_time_earlier_pattern),
                ),
                onOpen = { onOpenChat(conversation.id) },
                onArchive = { onArchiveRow(conversation) },
                onMarkUnread = { onMarkUnreadRow(conversation) },
                onRename = { onRenameRow(conversation) },
                onCopyId = { onCopyIdRow(conversation) },
                onCleanup = if (conversation.isFailed) {
                    { onCleanupRow(conversation) }
                } else {
                    null
                },
                onFork = { onForkRow(conversation) },
                onMoveToGroup = { onMoveToGroupRow(conversation) },
                onSnoozeCountdown = {
                    conversation.pendingInteractionId?.let { interactionId ->
                        scope.launch {
                            runCatching {
                                surface.conversation.snoozeInteractionAutoResolution(
                                    conversation.id, interactionId,
                                )
                            }
                        }
                    }
                },
            )
        }
    }

    // A1 归档分区共享内容（iOS ConversationListView.swift:607-690 同构；三个视图
    // 分支的 LazyColumn 尾各挂一份，与 iOS 单 List 尾同位）
    val listConnected = mode is AppSession.Mode.Connected
    val archivedSectionContent: @Composable () -> Unit = {
        ArchivedSection(
            showArchived = showArchived,
            loading = archivedLoading,
            rows = archivedRows,
            deletingAll = deletingAll,
            deleteAllResult = deleteAllResult,
            query = searchQuery,
            onToggle = { toggleArchived() },
            onOpen = { conv -> onOpenChat(conv.id) },
            onUnarchive = onUnarchiveRow,
            onDeleteAllRequest = { deleteAllOpen = true },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(cn.zhupi.android.app.ui.theme.ZhupiBg)
            .statusBarsPadding()
            .padding(horizontal = ZhupiSpacing.lg),
    ) {
            Spacer(Modifier.height(ZhupiSpacing.lg))
            // G39 工作区切换（web main.tsx:1603-1613 switchWorkspace 桥重建移动对位；
            // iOS P3-10 工作区切换器同构）：设备行下挂工作区胶囊行，点开枚举
            // conversationStore.allWorkspaces 选切（AppSession.switchWorkspace 桥重建）
            var workspaceSwitchOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
            var workspaceSwitching by remember { androidx.compose.runtime.mutableStateOf(false) }
            var workspaceSwitchError by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
            val currentWorkspace = surface.workspace
            val allWorkspaces = remember(surface.epoch) {
                (surface.conversation as? cn.zhupi.android.store.RemoteConversationStore)?.allWorkspaces.orEmpty()
            }
            // 设备切换行（对齐 web home 顶部 `aria-label=切换设备`）：图标 + 设备名 + 展开箭头
            val serverName = when (val m = mode) {
                is AppSession.Mode.Connected -> m.server.name ?: m.server.host
                is AppSession.Mode.Disconnected -> m.server.name ?: m.server.host
                is AppSession.Mode.ConnectFailed -> m.server.name ?: m.server.host
                else -> null
            }
            // R1 收敛（2026-11-25 Android↔iOS 一致性轮）：顶栏对齐 iOS identityRow
            // （ConversationListView.swift:369-403）——设备 + 工作区胶囊**同一行**
            // （原两行堆叠把同一台电脑信息拆两处打印），新建入口收敛为行尾 ✎ 图标
            // （iOS toolbar 04-act-new :233-243 同位；R1 裁决「新建入口唯一」，
            // 原「新建任务」整行撤除）。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ZhupiSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 设备段（点按进设备列表，≥ 44dp 热区）：LaptopMac + 设备名 14sp medium + UnfoldMore
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .sizeIn(minHeight = 44.dp)
                        .clip(ZhupiRadius.medium)
                        .clickable(onClick = onOpenDevices)
                        .padding(vertical = ZhupiSpacing.xs)
                        .testTag("04-device-row"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HeartbeatOnlineDot(isOnline = mode is AppSession.Mode.Connected)
                    Spacer(Modifier.size(ZhupiSpacing.xs))
                    Icon(
                        imageVector = Icons.Outlined.LaptopMac,
                        contentDescription = null,
                        tint = ZhupiText2,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.size(ZhupiSpacing.sm))
                    Text(
                        text = serverName ?: stringResource(R.string.sessions_no_device),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = ZhupiText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = Icons.Outlined.UnfoldMore,
                        contentDescription = null,
                        tint = ZhupiText3,
                        modifier = Modifier.size(14.dp),
                    )
                }
                // 工作区胶囊（≥ 44dp 热区）
                if (mode is AppSession.Mode.Connected && currentWorkspace != null) {
                    Spacer(Modifier.size(ZhupiSpacing.xs))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                            .clickable(enabled = !workspaceSwitching) { workspaceSwitchOpen = true }
                            .testTag("04-workspace-chip"),
                    ) {
                        Row(
                            modifier = Modifier
                                .height(32.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(ZhupiBgInput)
                                .padding(horizontal = ZhupiSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Folder,
                                contentDescription = null,
                                tint = ZhupiText2,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.size(ZhupiSpacing.xs))
                            Text(
                                text = currentWorkspace?.path?.split("/")?.lastOrNull { it.isNotEmpty() }
                                    ?: currentWorkspace?.path
                                    ?: "",
                                fontSize = 12.sp,
                                color = ZhupiText2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 120.dp),
                            )
                            Spacer(Modifier.size(ZhupiSpacing.xxs))
                            if (workspaceSwitching) {
                                Text(
                                    text = stringResource(R.string.sess_switching),
                                    fontSize = 10.sp,
                                    color = ZhupiText3,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.UnfoldMore,
                                    contentDescription = null,
                                    tint = ZhupiText3,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.size(ZhupiSpacing.xs))
                // 新建会话（44dp 热区，Icons.Outlined.EditNote）
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(CircleShape)
                        .clickable { showNewSheet = true }
                        .testTag("04-act-new"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.EditNote,
                        contentDescription = stringResource(R.string.new_session_title),
                        tint = ZhupiText,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            // G39 工作区切换弹层（AlertDialog 枚举全工作区；当前项勾标；跨工作区
            // 归属面不同——切换 = 桥重建 + Store 重装配，G52 已让缓存随迁）
            if (workspaceSwitchOpen) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { workspaceSwitchOpen = false },
                    title = { Text(stringResource(R.string.sess_ws_switch_title)) },
                    text = {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                        ) {
                            if (allWorkspaces.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.sess_ws_switch_empty),
                                    fontSize = 12.sp,
                                    color = ZhupiText3,
                                )
                            }
                            allWorkspaces.forEach { ws ->
                                val isCurrent = ws.path == currentWorkspace?.path
                                Text(
                                    text = (if (isCurrent) "✓ " else "") + ws.path +
                                        (if (ws.workspaceIdentity != null) "  ·identity" else ""),
                                    fontSize = 13.sp,
                                    color = if (isCurrent) ZhupiAccent else ZhupiText,
                                    maxLines = 1,
                                    overflow = TextOverflow.MiddleEllipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 44.dp)
                                        .clip(ZhupiRadius.small)
                                        .clickable(enabled = !workspaceSwitching && !isCurrent) {
                                            workspaceSwitching = true
                                            workspaceSwitchError = null
                                            scope.launch {
                                                val failure = session.switchWorkspace(
                                                    cn.zhupi.android.connection.ServerWorkspaceInfo(
                                                        path = ws.path,
                                                        label = ws.label,
                                                        workspaceIdentity = ws.workspaceIdentity,
                                                    ),
                                                )
                                                workspaceSwitching = false
                                                if (failure != null) {
                                                    workspaceSwitchError = failure
                                                } else {
                                                    workspaceSwitchOpen = false
                                                }
                                            }
                                        }
                                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.sm)
                                        .testTag("04-workspace-opt-${ws.path}"),
                                )
                            }
                            workspaceSwitchError?.let {
                                Text(text = it, fontSize = 11.sp, color = ZhupiRed)
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = {
                        androidx.compose.material3.TextButton(
                            onClick = { workspaceSwitchOpen = false },
                        ) { Text(stringResource(R.string.action_close)) }
                    },
                )
            }
            // 搜索行（iOS ConversationListView.swift:423-429 同构：SearchField + 视图
            // 菜单**同区**——查找与组织归一处；原「任务列表」标题为 web 侧栏遗留标签，
            // iOS 2026-11-25 UIUX 审查已撤，Android 随同撤除。待批入口也不再在列表内
            // 成行——iOS 由底栏待批 tab（朱磦角标）承载，Android 同构）
            archivedUndoTarget?.let { target ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = ZhupiSpacing.sm)
                        .clip(ZhupiRadius.medium)
                        .background(ZhupiBgElevated)
                        .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs)
                        .testTag("04-archive-undo-toast"),
                ) {
                    Text(
                        text = stringResource(R.string.archive_undo_named_fmt, target.displayTitle),
                        fontSize = 12.sp,
                        color = ZhupiText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .heightIn(min = 36.dp)
                            .clickable {
                                archivedUndoTarget = null
                                onUnarchiveRow(target)
                            }
                            .padding(horizontal = ZhupiSpacing.sm)
                            .testTag("04-archive-undo-btn"),
                    ) {
                        Text(
                            text = stringResource(R.string.action_undo),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiSeal,
                        )
                    }
                }
            }
            // P-06：搜索与工作区快捷入口（点击顶部搜索直达全局搜索「会话 + 文件」，并列提供轻量「文件」「更改」直通入口 + 视图菜单）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = ZhupiSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
            ) {
                if (onOpenCommandCenter != null) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(ZhupiBgInput)
                            .clickable(onClick = onOpenCommandCenter)
                            .padding(horizontal = ZhupiSpacing.md)
                            .testTag("04-search"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = ZhupiText3,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.home_global_search_placeholder),
                            fontSize = 13.sp,
                            color = ZhupiText3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    ZhupiSearchField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = stringResource(R.string.sessions_search_hint),
                        inputTag = "04-search",
                        clearTag = "04-search-clear",
                        modifier = Modifier.weight(1f),
                    )
                }
                if (onOpenFiles != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                            .clickable(onClick = onOpenFiles)
                            .testTag("04-act-files"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(32.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(ZhupiBgInput)
                                .padding(horizontal = ZhupiSpacing.sm),
                        ) {
                            Text(
                                text = stringResource(R.string.home_quick_files),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = ZhupiText2,
                            )
                        }
                    }
                }
                if (onOpenChanges != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                            .clickable(onClick = onOpenChanges)
                            .testTag("04-act-changes"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(32.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(ZhupiBgInput)
                                .padding(horizontal = ZhupiSpacing.sm),
                        ) {
                            Text(
                                text = stringResource(R.string.home_quick_changes),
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
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(ZhupiBgInput)
                            .clickable { showViewMenu = true }
                            .testTag("04-view-menu"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FilterList,
                            contentDescription = null,
                            tint = ZhupiText2,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    DropdownMenu(expanded = showViewMenu, onDismissRequest = { showViewMenu = false }) {
                        listOf(
                            ListViewMode.PROJECTS to R.string.sessions_view_projects,
                            ListViewMode.GROUPED to R.string.sessions_view_grouped,
                            ListViewMode.TIMELINE to R.string.sessions_view_timeline,
                            ListViewMode.UNREAD to R.string.sessions_view_unread,
                        ).forEach { (target, labelRes) ->
                            DropdownMenuItem(
                                text = { Text(stringResource(labelRes)) },
                                // 当前视图打勾（iOS 同位「✓ By project」）；未选项留等宽空位保持标签对齐
                                // （2026-12-20 Android 小屏走查：四项无一有选中标记，当前排序不可见）
                                leadingIcon = {
                                    if (viewMode == target) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = ZhupiText,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                },
                                onClick = {
                                    viewMode = target
                                    appContext
                                        .getSharedPreferences(SOURCE_FILTER_PREFS, Context.MODE_PRIVATE)
                                        .edit()
                                        .putString(VIEW_MODE_KEY, target.name)
                                        .apply()
                                    showViewMenu = false
                                },
                            )
                        }
                    }
                }
            }
            // A2 来源 chips（iOS sourceChips :734-770 同构）：≥2 种非空来源才渲染
            // （单源不渲染 = 2026-11-25 UIUX 审查 A3 裁决「全部/我的 Mac 内容恒等
            // = 纯噪」；cloud 源接入即恢复可见）。选中 = 墨实底胶囊（iOS T.accent 同位）
            if (hasMultipleSources) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = ZhupiSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    listOf(
                        SourceFilter.ALL to R.string.sessions_source_all,
                        SourceFilter.MAC to R.string.sessions_source_mac,
                    ).forEach { (filter, labelRes) ->
                        val selected = sourceFilter == filter
                        Box(
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (selected) ZhupiAccent else ZhupiBgInput)
                                .clickable {
                                    if (sourceFilter != filter) {
                                        sourceFilter = filter
                                        appContext
                                            .getSharedPreferences(SOURCE_FILTER_PREFS, Context.MODE_PRIVATE)
                                            .edit()
                                            .putString(SOURCE_FILTER_KEY, filter.raw)
                                            .apply()
                                    }
                                }
                                .padding(horizontal = ZhupiSpacing.md)
                                .testTag("04-chip-source-${filter.raw}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(labelRes),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (selected) ZhupiOnAccent else ZhupiText2,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(ZhupiSpacing.md))

            when (val m = mode) {
                is AppSession.Mode.Disconnected -> {
                    // 橙横幅：断线保留快照（列表继续显示断线前数据），重连同入口
                    Text(
                        text = stringResource(R.string.connect_disconnected_banner),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                    Button(
                        onClick = { scope.launch { session.connect(m.server) } },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                    ) {
                        Text(stringResource(R.string.connect_reconnect))
                    }
                    Spacer(Modifier.height(ZhupiSpacing.md))
                }

                is AppSession.Mode.ConnectFailed -> {
                    // 红横幅：失败态空数据如实（重连入口同页；详细对照见连接页失败卡）
                    Text(
                        text = stringResource(R.string.sessions_connect_failed_fmt, stringResource(m.error.headlineRes())),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                    Button(
                        onClick = { scope.launch { session.connect(m.server) } },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                    ) {
                        Text(stringResource(R.string.connect_retry))
                    }
                    Spacer(Modifier.height(ZhupiSpacing.md))
                }

                else -> Unit
            }

            val isDeveloperMode = LocalAppSettings.current.effectiveDeveloperMode
            val isEnglishLocale = remember {
                java.util.Locale.getDefault().language.startsWith("en", ignoreCase = true)
            }
            // 读面失败三态：与 last-good 列表共存（U-11 人话翻译 + 一键重试）
            loadFailure?.let { failure ->
                val failPres = remember(failure, isDeveloperMode, isEnglishLocale) {
                    HumanErrorTranslator.translate(
                        raw = failure,
                        developerMode = isDeveloperMode,
                        isEnglish = isEnglishLocale,
                    )
                }
                HumanErrorBanner(
                    presentation = failPres,
                    onAction = { refreshSessionList() },
                    isWarning = true,
                )
                Spacer(Modifier.height(ZhupiSpacing.sm))
            }

            // 行级动作（归档/标记未读）失败（U-11 人话翻译）
            rowActionError?.let { text ->
                val rowPres = remember(text, isDeveloperMode, isEnglishLocale) {
                    HumanErrorTranslator.translate(
                        raw = text,
                        developerMode = isDeveloperMode,
                        isEnglish = isEnglishLocale,
                    )
                }
                HumanErrorBanner(
                    presentation = rowPres,
                    onDismiss = { rowActionError = null },
                    isWarning = true,
                    bannerTag = "04-row-action-error",
                )
                Spacer(Modifier.height(ZhupiSpacing.sm))
            }

            // P-023：看门狗超时行（常驻，点按重新订阅；首屏到达即清）
            subscribeWatchdog?.let { text ->
                ZhupiInlineNotice(
                    message = text,
                    tag = "04-subscribe-watchdog",
                    onRetry = {
                        subscribeWatchdog = null
                        scope.launch { conversations = surface.conversation.conversations() }
                    },
                )
                Spacer(Modifier.height(ZhupiSpacing.sm))
            }

            when {
                // 未连接空态（未连接桌面端 / 连接后同步… / 连接桌面端 CTA）
                rows.isEmpty() && (mode is AppSession.Mode.Demo || mode is AppSession.Mode.ConnectFailed) -> {
                    NotConnectedEmpty(
                        onConnect = onBackToConnect,
                        modifier = Modifier.weight(1f),
                    )
                }

                // A2 来源过滤为空（iOS :452-466 同位）：可行动提示而非静默空白，
                // 也不落入首屏 spinner 误报「正在同步」
                sourceFilteredEmpty -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(top = ZhupiSpacing.offsetXl),
                    ) {
                        Text(text = "💻", fontSize = 13.sp)
                        Spacer(Modifier.height(ZhupiSpacing.xs))
                        Text(
                            text = stringResource(R.string.sessions_source_filtered_empty),
                            fontSize = 12.sp,
                            color = ZhupiText3,
                            modifier = Modifier.testTag("04-source-filtered-empty"),
                        )
                    }
                }

                // 连接态首屏：订阅快照未到 = 居中 spinner（5.9 加载态口径，无骨架屏）
                rows.isEmpty() && !sourceFilteredEmpty && loadFailure == null &&
                    subscribeWatchdog == null && mode is AppSession.Mode.Connected -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(top = ZhupiSpacing.offsetXl),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 3.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(ZhupiSpacing.sm))
                        Text(
                            text = stringResource(R.string.sessions_syncing),
                            style = MaterialTheme.typography.labelMedium,
                            color = ZhupiText3,
                        )
                    }
                }

                viewMode == ListViewMode.GROUPED -> {
                    when {
                        taskGroupsLoading -> {
                            Column(
                                modifier = Modifier.weight(1f).fillMaxWidth().padding(top = ZhupiSpacing.offsetXl),
                                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    strokeWidth = 3.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.height(ZhupiSpacing.sm))
                                Text(
                                    text = stringResource(R.string.sessions_syncing),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ZhupiText3,
                                )
                            }
                        }
                        taskGroupsError != null -> {
                            val tgPres = remember(taskGroupsError, isDeveloperMode, isEnglishLocale) {
                                HumanErrorTranslator.translate(
                                    raw = taskGroupsError,
                                    developerMode = isDeveloperMode,
                                    isEnglish = isEnglishLocale,
                                    domainHint = "task_groups",
                                )
                            }
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                HumanErrorBanner(
                                    presentation = tgPres,
                                    onAction = {
                                        taskGroupsError = null
                                        taskGroups = null
                                        taskGroupsReloadTick++
                                    },
                                    isWarning = true,
                                    bannerTag = "04-view-grouped-error",
                                    actionTag = "04-view-grouped-retry",
                                )
                            }
                        }
                        sections.isEmpty() -> {
                            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                Text(
                                    text = stringResource(R.string.sess_group_create),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = ZhupiSeal,
                                    modifier = Modifier
                                        .clip(ZhupiRadius.small)
                                        .clickable {
                                            createGroupTitle = ""
                                            createGroupOpen = true
                                        }
                                        .padding(vertical = ZhupiSpacing.sm)
                                        .testTag("04-group-create"),
                                )
                                Text(
                                    text = stringResource(R.string.sessions_view_grouped_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ZhupiText3,
                                    modifier = Modifier
                                        .testTag("04-view-grouped-empty"),
                                )
                            }
                        }
                        else -> ZhupiPullRefreshBox(
                            // A4 下拉刷新（iOS .refreshable :334 同位；conversation() 重放
                            // 订阅/兜底由 Store 内部保证）
                            isRefreshing = listRefreshing,
                            onRefresh = { refreshSessionList() },
                            modifier = Modifier.weight(1f),
                        ) {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                item(key = "group-create-row") {
                                    Text(
                                        text = stringResource(R.string.sess_group_create),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = ZhupiSeal,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(ZhupiRadius.small)
                                            .clickable {
                                                createGroupTitle = ""
                                                createGroupOpen = true
                                            }
                                            .padding(vertical = ZhupiSpacing.sm)
                                            .testTag("04-group-create"),
                                    )
                                }
                                sections.forEach { section ->
                                    // F5：按 groupId 精确反查组元数据（杜绝重名分组错改他人）
                                    val groupEntry = section.groupId?.let { gid ->
                                        taskGroups?.groups?.firstOrNull { it.id == gid }
                                    }
                                    val entryId = groupEntry?.id
                                    val groupCollapsed = entryId != null && entryId in collapsedTaskGroups
                                    item(key = "header-${section.groupId ?: "ungrouped"}") {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable(enabled = entryId != null) {
                                                    if (entryId != null) {
                                                        collapsedTaskGroups = if (groupCollapsed) {
                                                            collapsedTaskGroups - entryId
                                                        } else {
                                                            collapsedTaskGroups + entryId
                                                        }
                                                        ConversationListCache.collapsedTaskGroups = collapsedTaskGroups
                                                    }
                                                }
                                                .padding(vertical = ZhupiSpacing.xs)
                                                .testTag("04-group-color-header"),
                                        ) {
                                            groupEntry?.color?.takeIf { it.isNotEmpty() }?.let { color ->
                                                androidx.compose.foundation.Canvas(
                                                    modifier = Modifier.size(8.dp),
                                                ) {
                                                    drawCircle(
                                                        color = taskGroupColorValue(color),
                                                    )
                                                }
                                                Spacer(Modifier.size(ZhupiSpacing.xs))
                                            }
                                            Text(
                                                text = section.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = ZhupiText2,
                                            )
                                            if (entryId != null) {
                                                Spacer(Modifier.size(ZhupiSpacing.xs))
                                                Text(
                                                    text = if (groupCollapsed) "▸" else "▾",
                                                    fontSize = 12.sp,
                                                    color = ZhupiText3,
                                                )
                                            }
                                            Spacer(Modifier.weight(1f))
                                            val structure = taskGroups
                                            val predecessorKey = if (entryId != null && structure != null) {
                                                structure.groupPredecessorKey(entryId)
                                            } else null
                                            if (groupEntry != null && entryId != null) {
                                                Box {
                                                    Text(
                                                        text = "⋯",
                                                        fontSize = 14.sp,
                                                        color = ZhupiText3,
                                                        modifier = Modifier
                                                            .clickable { groupMenuOpenForId = entryId }
                                                            .padding(horizontal = ZhupiSpacing.xs)
                                                            .testTag("04-group-color-menu"),
                                                    )
                                                    DropdownMenu(
                                                        expanded = groupMenuOpenForId == entryId,
                                                        onDismissRequest = { groupMenuOpenForId = null },
                                                    ) {
                                                        DropdownMenuItem(
                                                            text = { Text(stringResource(R.string.sess_group_menu_color)) },
                                                            onClick = {
                                                                groupMenuOpenForId = null
                                                                scope.launch {
                                                                    rowActionError = null
                                                                    val res = runCatching {
                                                                        val wsTarget = session.storeSurface.value.workspace
                                                                        session.saveTaskGroup(
                                                                            wsTarget?.path, wsTarget?.workspaceIdentity,
                                                                            id = entryId,
                                                                            color = nextGroupColor(groupEntry.color),
                                                                        )
                                                                    }
                                                                    if (res.isFailure) {
                                                                        rowActionError = res.exceptionOrNull()?.message ?: rowFailedGenericText
                                                                    } else {
                                                                        ConversationListCache.taskGroups = null
                                                                        taskGroups = null
                                                                    }
                                                                }
                                                            },
                                                        )
                                                        DropdownMenuItem(
                                                            text = { Text(stringResource(R.string.sess_group_rename)) },
                                                            onClick = {
                                                                groupMenuOpenForId = null
                                                                renameGroupTitle = groupEntry.title
                                                                renameGroupTarget = entryId to groupEntry.title
                                                            },
                                                        )
                                                        DropdownMenuItem(
                                                            text = { Text(stringResource(R.string.sess_group_pin_top)) },
                                                            onClick = {
                                                                groupMenuOpenForId = null
                                                                scope.launch {
                                                                    rowActionError = null
                                                                    val res = runCatching {
                                                                        val wsTarget = session.storeSurface.value.workspace
                                                                        session.pinTaskGroupToTop(
                                                                            wsTarget?.path, wsTarget?.workspaceIdentity,
                                                                            groupId = entryId,
                                                                        )
                                                                    }
                                                                    if (res.isFailure) {
                                                                        rowActionError = res.exceptionOrNull()?.message ?: rowFailedGenericText
                                                                    } else {
                                                                        ConversationListCache.taskGroups = null
                                                                        taskGroups = null
                                                                    }
                                                                }
                                                            },
                                                        )
                                                        if (predecessorKey != null) {
                                                            DropdownMenuItem(
                                                                text = { Text(stringResource(R.string.sess_group_move_up)) },
                                                                onClick = {
                                                                    groupMenuOpenForId = null
                                                                    scope.launch {
                                                                        rowActionError = null
                                                                        val res = runCatching {
                                                                            val wsTarget = session.storeSurface.value.workspace
                                                                            session.moveTaskGroupUpOne(
                                                                                wsTarget?.path, wsTarget?.workspaceIdentity,
                                                                                groupId = entryId,
                                                                                beforeGroupKey = predecessorKey,
                                                                            )
                                                                        }
                                                                        if (res.isFailure) {
                                                                            rowActionError = res.exceptionOrNull()?.message ?: rowFailedGenericText
                                                                        } else {
                                                                            ConversationListCache.taskGroups = null
                                                                            taskGroups = null
                                                                        }
                                                                    }
                                                                },
                                                                modifier = Modifier.testTag("04-group-move-up"),
                                                            )
                                                        }
                                                        DropdownMenuItem(
                                                            text = { Text(stringResource(R.string.sess_group_ungroup), color = ZhupiRed) },
                                                            onClick = {
                                                                groupMenuOpenForId = null
                                                                ungroupTarget = entryId to groupEntry.title
                                                            },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if (!groupCollapsed) {
                                        if (section.rows.isEmpty()) {
                                            item(key = "empty-group-${section.groupId ?: section.title}") {
                                                Text(
                                                    text = stringResource(R.string.sess_group_no_chats),
                                                    fontSize = 12.sp,
                                                    color = ZhupiText3,
                                                    modifier = Modifier.padding(
                                                        horizontal = ZhupiSpacing.sm,
                                                        vertical = ZhupiSpacing.xs,
                                                    ),
                                                )
                                            }
                                        }
                                    items(section.rows, key = { it.id }) { conversation ->
                                        SessionRow(
                                            conversation = conversation,
                                            timeLabel = conversationRowTimeLabel(
                                                updatedAtMs = conversation.updatedAt,
                                                todayStartMs = dayBounds.first,
                                                yesterdayStartMs = dayBounds.second,
                                                timeFormat = timeFormat,
                                                yesterdayLabel = stringResource(R.string.group_yesterday),
                                                earlierPattern = stringResource(R.string.row_time_earlier_pattern),
                                            ),
                                            onOpen = { onOpenChat(conversation.id) },
                                            onArchive = { onArchiveRow(conversation) },
                                            onMarkUnread = { onMarkUnreadRow(conversation) },
                                            onRename = { onRenameRow(conversation) },
                                            onCopyId = { onCopyIdRow(conversation) },
                                            onCleanup = if (conversation.isFailed) {
                                                { onCleanupRow(conversation) }
                                            } else {
                                                null
                                            },
                                            onFork = { onForkRow(conversation) },
                                            onMoveToGroup = { onMoveToGroupRow(conversation) },
                                            // G33 徽标点按暂停（其余视图分支同款——R5 复检补齐：
                                            // GROUPED 分支此前漏接，分组视图徽标退化为纯指示）
                                            onSnoozeCountdown = {
                                                conversation.pendingInteractionId?.let { interactionId ->
                                                    scope.launch {
                                                        runCatching {
                                                            surface.conversation.snoozeInteractionAutoResolution(
                                                                conversation.id, interactionId,
                                                            )
                                                        }
                                                    }
                                                }
                                            },
                                        )
                                    }
                                    }
                                }
                                if (listConnected) {
                                    item(key = "archived") { archivedSectionContent() }
                                }
                                item { Spacer(Modifier.height(ZhupiSpacing.sm)) }
                            }
                        }
                    }
                }

                else -> {
                    if (viewMode == ListViewMode.PROJECTS) {
                        // 两级看板（web Projects / Tasks 同构）：置顶 → 项目节点（可折叠）→ 任务
                        ZhupiPullRefreshBox(
                            isRefreshing = listRefreshing,
                            onRefresh = { refreshSessionList() },
                            modifier = Modifier.weight(1f),
                        ) {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            if (board.pinned.isNotEmpty()) {
                                item(key = "hdr-pinned") { SessionSectionHeader(pinnedTitle) }
                                items(board.pinned, key = { it.id }) { conversation ->
                                    renderConversationRow(conversation, false)
                                }
                                // F5：置顶溢出「显示更多/收起」紧跟置顶区下方，总置顶 > 20 即保留收起入口
                                if (pinnedTotalCount > PINNED_PAGE_SIZE) {
                                    item(key = "pinned-more-projects") {
                                        Text(
                                            text = if (showAllPinned) stringResource(R.string.sess_pinned_collapse)
                                            else stringResource(R.string.sess_pinned_more_fmt, (pinnedTotalCount - board.pinned.size).coerceAtLeast(0)),
                                            fontSize = 13.sp,
                                            color = ZhupiText3,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { showAllPinned = !showAllPinned }
                                                .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.sm)
                                                .testTag("04-act-pinned-more"),
                                        )
                                    }
                                }
                            }
                            if (board.projects.isNotEmpty()) {
                                board.projects.forEachIndexed { index, group ->
                                    val expanded = group.key !in collapsedProjects
                                    if (index > 0) item(key = "proj-gap-${group.key}") {
                                        Spacer(Modifier.height(ZhupiSpacing.sm))
                                    }
                                    item(key = "proj-${group.key}") {
                                        ProjectNodeRow(
                                            group = group,
                                            expanded = expanded,
                                            onToggle = {
                                                collapsedProjects =
                                                    if (expanded) collapsedProjects + group.key
                                                    else collapsedProjects - group.key
                                                ConversationListCache.collapsedProjects = collapsedProjects
                                            },
                                        )
                                    }
                                    if (expanded) {
                                        items(group.rows, key = { it.id }) { conversation ->
                                            renderConversationRow(conversation, false)
                                        }
                                    }
                                }
                            }
                            if (board.tasks.isNotEmpty()) {
                                item(key = "hdr-tasks") { SessionSectionHeader(ungroupedTitle) }
                                items(board.tasks, key = { it.id }) { conversation ->
                                    renderConversationRow(conversation, false)
                                }
                            }
                            if (listConnected) {
                                item(key = "archived") { archivedSectionContent() }
                            }
                            item { Spacer(Modifier.height(ZhupiSpacing.sm)) }
                        }
                        }
                    } else {
                        ZhupiPullRefreshBox(
                            isRefreshing = listRefreshing,
                            onRefresh = { refreshSessionList() },
                            modifier = Modifier.weight(1f),
                        ) {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            sections.forEach { section ->
                                item(key = "header-${section.title}-${section.rows.firstOrNull()?.id ?: ""}") {
                                    SessionSectionHeader(section.title)
                                }
                                items(section.rows, key = { it.id }) { conversation ->
                                    renderConversationRow(conversation, false)
                                }
                                // F5：置顶「显示更多/收起」紧跟「已置顶」分区末尾（不再沉到整个列表最底端）
                                if (section.title == pinnedTitle &&
                                    viewMode == ListViewMode.TIMELINE &&
                                    pinnedTotalCount > PINNED_PAGE_SIZE
                                ) {
                                    item(key = "pinned-more") {
                                        Text(
                                            text = if (showAllPinned) stringResource(R.string.sess_pinned_collapse)
                                            else stringResource(R.string.sess_pinned_more_fmt, (pinnedTotalCount - section.rows.size).coerceAtLeast(0)),
                                            fontSize = 13.sp,
                                            color = ZhupiText3,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { showAllPinned = !showAllPinned }
                                                .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.sm)
                                                .testTag("04-act-pinned-more"),
                                        )
                                    }
                                }
                            }
                            if (listConnected) {
                                item(key = "archived") { archivedSectionContent() }
                            }
                            item { Spacer(Modifier.height(ZhupiSpacing.sm)) }
                        }
                        }
                    }
                }
            }

            // R4 D6：「工具」组撤除（iOS 会话列表无工具组）——统一搜索/文件收敛进
            // chat ⋯ 菜单（ChatScreen D21 对位扩项），设置由底栏设置 tab 承载；
            // CommandCenter/FILES 路由保留（⋯ 承载）
        Spacer(Modifier.height(ZhupiSpacing.lg))
    }

    // 新建会话 sheet（工作区/模型/思考/附件/@提及//斜杠命令；创建成功导航进会话）
    if (showNewSheet) {
        NewConversationSheet(
            session = session,
            store = surface.conversation,
            conversations = conversations,
            onDismiss = { showNewSheet = false },
            onCreated = { conversation ->
                showNewSheet = false
                onOpenChat(conversation.id)
            },
        )
    }

    // A3 重命名弹层（iOS alert :281-294 同构：呈现期捕获目标——确认回调只消费
    // renameText 快照 §5-15；失败拒因上屏 §5-12）
    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.chat_rename_title)) },
            text = {
                BasicTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    textStyle = TextStyle(fontSize = 14.sp, color = ZhupiText),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.small)
                        .background(ZhupiBgInput)
                        .padding(ZhupiSpacing.sm)
                        .testTag("04-rename-field"),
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
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val newName = renameText.trim()
                    renameTarget = null
                    if (newName.isNotEmpty()) {
                        scope.launch {
                            rowActionError = null
                            runCatching {
                                surface.conversation.renameConversation(newName, target.id)
                            }
                            val failure = surface.conversation.lastTaskWriteFailureText()
                            if (failure.isNotEmpty()) rowActionError = failure
                            conversations = runCatching {
                                surface.conversation.conversations()
                            }.getOrDefault(conversations)
                        }
                    }
                }) { Text(stringResource(R.string.chat_rename_save)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { renameTarget = null }) {
                    Text(stringResource(R.string.chat_rename_cancel))
                }
            },
        )
    }

    // A3 清理失败任务确认（iOS confirmationDialog :304-318 同构：取消/清理；
    // deleteTask RPC 行归属统一寻址，失败拒因上屏）
    cleanupTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { cleanupTarget = null },
            title = { Text(stringResource(R.string.row_action_cleanup)) },
            text = { Text(stringResource(R.string.row_action_cleanup_confirm_title, target.title)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    cleanupTarget = null
                    scope.launch {
                        rowActionError = null
                        val ok = runCatching {
                            surface.conversation.deleteTask(target.id)
                        }.getOrDefault(false)
                        if (!ok) {
                            val failure = surface.conversation.lastTaskWriteFailureText()
                            rowActionError = failure.ifEmpty { rowFailedGenericText }
                        } else {
                            conversations = runCatching {
                                surface.conversation.conversations()
                            }.getOrDefault(conversations)
                        }
                    }
                }) {
                    Text(
                        text = stringResource(R.string.row_action_cleanup),
                        color = ZhupiRed,
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { cleanupTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    // A1 全部删除确认（iOS confirmationDialog :693-719 同构：呈现期捕获计数；
    // deleteArchivedTasks 批量 RPC——逐行 deleteTask 对已归档行报 sessionNotFound
    // 是假失败根因（AGENTS 第三波教训）；删除后重拉归档列表）
    if (deleteAllOpen) {
        val visibleArchived = if (searchQuery.isBlank()) archivedRows
        else archivedRows.filter { it.title.contains(searchQuery, ignoreCase = true) }
        // 协程内不可调 stringResource（@Composable）——通用文案组合期取，带参文案
        // 用 appContext.getString（同一词表）
        val deleteFailedText = stringResource(R.string.archives_delete_failed)
        AlertDialog(
            onDismissRequest = { deleteAllOpen = false },
            title = { Text(stringResource(R.string.sessions_archived_delete_confirm_title)) },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    enabled = !deletingAll,
                    onClick = {
                        deleteAllOpen = false
                        scope.launch {
                            deletingAll = true
                            deleteAllResult = null
                            val snapshot = visibleArchived
                            val result = runCatching {
                                surface.conversation.deleteArchivedTasks(snapshot.map { it.id })
                            }.getOrNull()
                            deletingAll = false
                            deleteAllResult = when {
                                result == null -> deleteFailedText
                                result.failedTaskIds.isNotEmpty() -> appContext.getString(
                                    R.string.sessions_archived_delete_done_fmt,
                                    result.deletedTaskIds.size,
                                    result.failedTaskIds.size,
                                    result.skippedTaskIds.size,
                                )
                                result.deletedTaskIds.isNotEmpty() -> appContext.getString(
                                    R.string.sessions_archived_deleted_fmt,
                                    result.deletedTaskIds.size,
                                )
                                else -> appContext.getString(R.string.sessions_archived_nothing)
                            }
                            if (result?.deletedTaskIds?.isNotEmpty() == true) {
                                archivedRows = runCatching {
                                    surface.conversation.archivedConversations()
                                }.getOrDefault(archivedRows)
                            }
                        }
                    },
                ) {
                    Text(
                        text = stringResource(
                            R.string.sessions_archived_delete_confirm_btn,
                            visibleArchived.size,
                        ),
                        color = ZhupiRed,
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { deleteAllOpen = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    // G-017 移入分组弹层
    moveGroupTarget?.let { target ->
        val existingTitles = taskGroups?.groups?.map { it.title }.orEmpty()
        AlertDialog(
            onDismissRequest = { moveGroupTarget = null },
            title = { Text(stringResource(R.string.sess_move_group_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
                    if (existingTitles.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                        ) {
                            existingTitles.forEach { gTitle ->
                                Text(
                                    text = gTitle,
                                    fontSize = 12.sp,
                                    color = ZhupiText2,
                                    modifier = Modifier
                                        .clip(ZhupiRadius.small)
                                        .background(ZhupiBgInput)
                                        .clickable { moveGroupName = gTitle }
                                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs),
                                )
                            }
                        }
                    }
                    BasicTextField(
                        value = moveGroupName,
                        onValueChange = { moveGroupName = it },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 14.sp, color = ZhupiText),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ZhupiRadius.small)
                            .background(ZhupiBgInput)
                            .padding(ZhupiSpacing.sm),
                        decorationBox = { inner ->
                            if (moveGroupName.isEmpty()) {
                                Text(stringResource(R.string.sess_move_group_hint), fontSize = 13.sp, color = ZhupiText3)
                            }
                            inner()
                        },
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val gName = moveGroupName.trim()
                    moveGroupTarget = null
                    if (gName.isNotEmpty()) {
                        scope.launch {
                            rowActionError = null
                            val failure = runCatching {
                                surface.conversation.moveConversationToGroup(target.id, gName)
                            }.getOrElse { it.message ?: rowFailedGenericText }
                            if (failure != null) rowActionError = failure else {
                                ConversationListCache.taskGroups = null
                                taskGroups = null
                            }
                        }
                    }
                }) { Text(stringResource(R.string.sess_act_move)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { moveGroupTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    // 新建分组
    if (createGroupOpen) {
        AlertDialog(
            onDismissRequest = { createGroupOpen = false },
            title = { Text(stringResource(R.string.sess_group_create_title)) },
            text = {
                BasicTextField(
                    value = createGroupTitle,
                    onValueChange = { createGroupTitle = it },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = ZhupiText),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.small)
                        .background(ZhupiBgInput)
                        .padding(ZhupiSpacing.sm),
                    decorationBox = { inner ->
                        if (createGroupTitle.isEmpty()) {
                            Text(stringResource(R.string.sess_group_name), fontSize = 13.sp, color = ZhupiText3)
                        }
                        inner()
                    },
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val gTitle = createGroupTitle.trim()
                    createGroupOpen = false
                    if (gTitle.isNotEmpty()) {
                        scope.launch {
                            rowActionError = null
                            val wsTarget = session.storeSurface.value.workspace
                            val res = runCatching {
                                session.createTaskGroup(wsTarget?.path, wsTarget?.workspaceIdentity, gTitle)
                            }
                            if (res.isFailure) {
                                rowActionError = res.exceptionOrNull()?.message ?: rowFailedGenericText
                            } else {
                                ConversationListCache.taskGroups = null
                                taskGroups = null
                            }
                        }
                    }
                }) { Text(stringResource(R.string.sess_act_create)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { createGroupOpen = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    // 重命名分组
    renameGroupTarget?.let { (groupId, _) ->
        AlertDialog(
            onDismissRequest = { renameGroupTarget = null },
            title = { Text(stringResource(R.string.sess_group_rename)) },
            text = {
                BasicTextField(
                    value = renameGroupTitle,
                    onValueChange = { renameGroupTitle = it },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = ZhupiText),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.small)
                        .background(ZhupiBgInput)
                        .padding(ZhupiSpacing.sm),
                    decorationBox = { inner ->
                        if (renameGroupTitle.isEmpty()) {
                            Text(stringResource(R.string.sess_group_name), fontSize = 13.sp, color = ZhupiText3)
                        }
                        inner()
                    },
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val nextTitle = renameGroupTitle.trim()
                    renameGroupTarget = null
                    if (nextTitle.isNotEmpty()) {
                        scope.launch {
                            rowActionError = null
                            val wsTarget = session.storeSurface.value.workspace
                            val res = runCatching {
                                session.saveTaskGroup(
                                    wsTarget?.path, wsTarget?.workspaceIdentity,
                                    id = groupId,
                                    title = nextTitle,
                                )
                            }
                            if (res.isFailure) {
                                rowActionError = res.exceptionOrNull()?.message ?: rowFailedGenericText
                            } else {
                                ConversationListCache.taskGroups = null
                                taskGroups = null
                            }
                        }
                    }
                }) { Text(stringResource(R.string.chat_rename_save)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { renameGroupTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    // 解散分组确认
    ungroupTarget?.let { (groupId, groupTitle) ->
        AlertDialog(
            onDismissRequest = { ungroupTarget = null },
            title = { Text(stringResource(R.string.sess_ungroup_title_fmt, groupTitle)) },
            text = { Text(stringResource(R.string.sess_ungroup_message)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    ungroupTarget = null
                    scope.launch {
                        rowActionError = null
                        val res = runCatching { session.deleteTaskGroup(groupId) }
                        if (res.isFailure) {
                            rowActionError = res.exceptionOrNull()?.message ?: rowFailedGenericText
                        } else {
                            taskGroups = null
                        }
                    }
                }) { Text(stringResource(R.string.sess_group_ungroup), color = ZhupiRed) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { ungroupTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

/**
 * 新建会话 sheet（iOS NewConversationSheet 连接态直译的 Kotlin 对位）：
 * 标题输入 + 模型/思考会话前选择（getView 词表 + 复合键勾选跟随点选 + 空清单
 * 「重新获取」）+ **提交门**——用户明确做过选择但解析不出完整 provider 映射
 * （getView 失败/行键失效）时弹「用默认模型继续」确认，禁静默裸发（「选了等于
 * 没选：桌面按默认开跑、用户侧零反馈」根因）；纯未选择直通桌面默认不拦。
 * 创建失败如实上屏（空 id + lastCreateFailureText 原文，禁假成功导航）。
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class) // ExperimentalLayoutApi：新建会话上下文胶囊 FlowRow（A-D16 自动换行）
@Composable
private fun NewConversationSheet(
    session: AppSession,
    store: ConversationStore,
    conversations: List<Conversation>,
    onDismiss: () -> Unit,
    onCreated: (Conversation) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val activeWorkspace = surface.workspace?.path
    val allWorkspaces = (store as? cn.zhupi.android.store.RemoteConversationStore)?.allWorkspaces.orEmpty()
    val workspaceOptions = remember(surface.epoch, conversations, activeWorkspace) {
        val seen = LinkedHashMap<String, String>()
        activeWorkspace?.takeIf { it.isNotEmpty() }?.let { p ->
            seen[p] = surface.workspace?.label?.takeIf { it.isNotEmpty() }
                ?: p.split("/").lastOrNull { it.isNotEmpty() } ?: p
        }
        allWorkspaces.forEach { ws ->
            if (ws.path.isNotEmpty() && !seen.containsKey(ws.path)) {
                seen[ws.path] = ws.label?.takeIf { it.isNotEmpty() }
                    ?: ws.path.split("/").lastOrNull { it.isNotEmpty() } ?: ws.path
            }
        }
        conversations.forEach { conv ->
            val dir = conv.directory
            if (dir.isNotEmpty() && !seen.containsKey(dir)) {
                seen[dir] = dir.split("/").lastOrNull { it.isNotEmpty() } ?: dir
            }
        }
        seen.map { it.key to it.value }
    }
    var selectedWorkspacePath by remember { mutableStateOf(activeWorkspace ?: workspaceOptions.firstOrNull()?.first ?: "") }
    var showWorkspacePicker by remember { mutableStateOf(false) }
    var mentionOpen by remember { mutableStateOf(false) }
    var stagedFiles by remember { mutableStateOf<List<StagedNewAttachment>>(emptyList()) }
    var stagingHint by remember { mutableStateOf<String?>(null) }
    var configSlashCommands by remember {
        mutableStateOf<List<cn.zhupi.android.store.WorkspaceConfigInfo.SlashCommand>>(emptyList())
    }
    var savedWorkflows by remember {
        mutableStateOf<List<cn.zhupi.android.store.SavedWorkflowSummary>>(emptyList())
    }
    var launchingSavedWorkflow by remember { mutableStateOf<String?>(null) }
    var title by remember { mutableStateOf("") }
    var modelInfo by remember { mutableStateOf<ModelSelectionInfo?>(null) }
    var modelLoadFailed by remember { mutableStateOf(false) }
    // 行键「套餐|模型」（provider 复合解析；null = 未显式点选，勾跟随桌面绑定预勾）
    var selectedModelRowKey by remember { mutableStateOf<String?>(null) }
    var selectedModel by remember { mutableStateOf<String?>(null) }
    var selectedThought by remember { mutableStateOf<String?>(null) }
    var thoughtOptions by remember { mutableStateOf<List<String>>(emptyList()) }
    var showGateConfirm by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    /** 创建失败详情（null = 无在案失败；空串 = 未连接泛因；非空 = lastCreateFailureText 原文）。 */
    var createFailureDetail by remember { mutableStateOf<String?>(null) }

    suspend fun stagePickedUri(uri: android.net.Uri) {
        if (stagedFiles.size >= 10) {
            stagingHint = context.getString(R.string.sess_attach_max)
            return
        }
        val data = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        }
        if (data == null || data.isEmpty()) {
            stagingHint = context.getString(R.string.attach_read_fail)
            return
        }
        if (data.size > 20 * 1024 * 1024) {
            stagingHint = context.getString(R.string.sess_attach_too_large)
            return
        }
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "application/octet-stream"
        val displayName = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "file_${System.currentTimeMillis()}"
        stagingHint = null
        stagedFiles = stagedFiles + StagedNewAttachment(name = displayName, mediaType = mime, data = data)
    }

    val pickVisualMedia = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10),
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch { uris.forEach { stagePickedUri(it) } }
        }
    }
    val pickDocuments = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch { uris.forEach { stagePickedUri(it) } }
        }
    }

    suspend fun reloadModelInfo() {
        configSlashCommands = runCatching { store.workspaceConfig()?.slashCommands.orEmpty() }.getOrDefault(emptyList())
        savedWorkflows = runCatching { store.savedWorkflows() }.getOrDefault(emptyList())
        val info = store.modelSelectionView()
        modelInfo = info
        modelLoadFailed = info?.hasSelectableModels != true
        if (selectedModel == null) {
            selectedModel = info?.activeModel ?: info?.models?.firstOrNull()
        }
        if (selectedThought == null && thoughtOptions.isEmpty()) {
            val model = selectedModel
            thoughtOptions = if (model != null) store.thoughtLevels(model) else emptyList()
            // 未显式选择时回填桌面端当前档（仅当该档位在词表内——iOS :1051-1055）
            val active = info?.activeThoughtLevel
            if (selectedThought == null && active != null && thoughtOptions.contains(active)) {
                selectedThought = active
            }
        }
    }

    /**
     * 实际创建（`selection` 为确认弹层「用默认继续」时的 null 直通；iOS performSubmit
     * :285-331 连接态常规路径同构）。失败如实透出（真实拒收原因优先——上游 schema
     * strict，载荷任一键不合形即整条拒收；空 id 禁假成功导航）。
     */
    suspend fun performSubmit(selection: NewSessionModelSelection?) {
        if (submitting) return
        submitting = true
        try {
            // 空描述 + 已选模型 = **模型无处可带**：createSession 的 firstInput.modelSelection
            // 只在有文本时下发（空 firstInput 会让桌面开空轮）。iOS 早用交接箱修过
            // （NewConversationSheet.swift:316-325 / AGENTS v1.21），Android 此前未移植——
            // 实测「选 ccgithub/deepseek 建会话 → 会话回落 GLM-5.4」即此。改为 draft 创建
            // 并把选择交给会话页，随首条 sendText.modelSelection 下发。
            val trimmedTitle = title.trim()
            val hasStagedOrSlash = stagedFiles.isNotEmpty() || ChatViewModel.parseSlashIntent(trimmedTitle) != null
            val handoffNeeded = hasStagedOrSlash || (trimmedTitle.isEmpty() && selection != null)
            val conversation = store.createConversation(
                title = if (hasStagedOrSlash) "" else trimmedTitle,
                directory = selectedWorkspacePath,
                executor = ExecutorKind.cloudSandbox,
                // 交接路径下 createSession 不带选择（空 firstInput 无通道）
                modelSelection = if (handoffNeeded) null else selection,
            )
            if (conversation.id.isNotEmpty()) {
                createFailureDetail = null
                if (handoffNeeded) {
                    NewSessionHandoffBox.deposit(
                        NewSessionHandoff(
                            draftText = if (hasStagedOrSlash) trimmedTitle else "",
                            attachments = stagedFiles,
                            modelSelection = selection,
                        ),
                        forSessionId = conversation.id,
                    )
                }
                onCreated(conversation)
            } else {
                // 拒因原文透传（空串 = 无在案拒因 → 渲染层用未连接泛因文案）
                createFailureDetail = store.lastCreateFailureText()
            }
        } finally {
            submitting = false
        }
    }

    LaunchedEffect(store) { reloadModelInfo() }

    var settingsExpanded by remember { mutableStateOf(false) }

    // 2026-12-20 模拟器走查：键盘弹出时 sheet 停在半展开态，底部固定的「开始任务」
    // 主按钮被键盘整块盖住（用户得先收键盘才能开始）。跳过半展开态——sheet 恒全展开：
    // 无键盘时观感不变（内容不足半屏即贴底），键盘弹出时整个 sheet 升到键盘上方，
    // 内容区（weight + verticalScroll）自行收缩、主按钮恒可见。
    val newSessionSheetState = androidx.compose.material3.rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = newSessionSheetState,
        containerColor = ZhupiBgElevated,
    ) {
        val selectedLabel = workspaceOptions.firstOrNull { it.first == selectedWorkspacePath }?.second
            ?: selectedWorkspacePath.ifEmpty { stringResource(R.string.new_session_default_workspace) }
        val activeModelLabel = selectedModel
            ?: modelInfo?.activeModel
            ?: stringResource(R.string.new_session_default_model)
        val activeThoughtLabel = selectedThought
            ?: modelInfo?.activeThoughtLevel
            ?: stringResource(R.string.new_session_default_thought)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // 粘性顶栏（iOS NewConversationSheet 同构：左侧标题「新建会话」+ 右侧「取消」）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.new_session_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = ZhupiText,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.action_cancel),
                    fontSize = 14.sp,
                    color = ZhupiText3,
                    modifier = Modifier
                        .clip(ZhupiRadius.small)
                        .clickable { onDismiss() }
                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs),
                )
            }
            HorizontalDivider(color = ZhupiBorder)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.md),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.md),
            ) {
                // 顶部上下文胶囊（工作区 + 模型 + 设置折叠开关）
                // A-D16（2026-12-20 第 10 轮英文小屏）：原为横滚 Row + 模型胶囊文字硬上限 160dp——
                // 「Default model · Default thin…」被省略号截断，而行本可横滑、上限让横滑失去意义。
                // 改自动换行流式排布：装得下仍是一行（逐像素同前），装不下时模型胶囊整体换到下一行，
                // 标签完整可见；上限只留给超长模型名（数据相关）兜底省略。
                androidx.compose.foundation.layout.FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                ) {
                    if (workspaceOptions.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(ZhupiBgInput)
                                .clickable { showWorkspacePicker = true }
                                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.tiny)
                                .testTag("04-new-workspace-picker"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Folder,
                                contentDescription = null,
                                tint = ZhupiText2,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = selectedLabel,
                                fontSize = 12.sp,
                                color = ZhupiText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 140.dp),
                            )
                            Icon(
                                imageVector = Icons.Outlined.KeyboardArrowDown,
                                contentDescription = null,
                                tint = ZhupiText3,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(ZhupiBgInput)
                            .clickable { settingsExpanded = !settingsExpanded }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.tiny),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = null,
                            tint = ZhupiText2,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "$activeModelLabel · $activeThoughtLabel",
                            fontSize = 12.sp,
                            color = ZhupiText2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 260.dp),
                        )
                    }
                }

                // P-10：已保存工作流一键启动（createSession → startSavedWorkflow）
                if (savedWorkflows.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                    ) {
                        Text(
                            text = stringResource(R.string.saved_workflows_section),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiText3,
                        )
                        savedWorkflows.forEach { wf ->
                            val isThisLaunching = launchingSavedWorkflow == "${wf.scope}:${wf.name}"
                            val scopeText = if (wf.scope == "global") {
                                stringResource(R.string.saved_workflows_scope_global)
                            } else {
                                stringResource(R.string.saved_workflows_scope_project)
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .sizeIn(minHeight = 44.dp)
                                    .clip(ZhupiRadius.medium)
                                    .background(ZhupiBgCard)
                                    .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                                    .clickable(enabled = !submitting && launchingSavedWorkflow == null) {
                                        val wfKey = "${wf.scope}:${wf.name}"
                                        launchingSavedWorkflow = wfKey
                                        createFailureDetail = null
                                        scope.launch {
                                            try {
                                                val ack = store.startSavedWorkflow(
                                                    conversationId = null,
                                                    name = wf.name,
                                                    scope = wf.scope,
                                                    args = null,
                                                )
                                                val cmdAck = cn.zhupi.android.protocol.CommandAck(ack)
                                                if (ack == null || cmdAck.isFailure) {
                                                    createFailureDetail = cmdAck.failureText ?: ""
                                                } else {
                                                    val createdId = ack["sessionId"]?.stringValue
                                                        ?: ack["result"]?.objectValue?.get("sessionId")?.stringValue
                                                    if (!createdId.isNullOrEmpty()) {
                                                        onCreated(
                                                            Conversation(
                                                                id = createdId,
                                                                title = wf.name,
                                                                summary = "",
                                                                directory = selectedWorkspacePath,
                                                                updatedAt = System.currentTimeMillis(),
                                                            ),
                                                        )
                                                    } else {
                                                        createFailureDetail = "missing sessionId"
                                                    }
                                                }
                                            } finally {
                                                launchingSavedWorkflow = null
                                            }
                                        }
                                    }
                                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs)
                                    .testTag("04-new-saved-wf-${wf.name}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                            ) {
                                if (isThisLaunching) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = ZhupiSeal,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.PlayArrow,
                                        contentDescription = null,
                                        tint = ZhupiSeal,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = wf.name,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ZhupiText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (wf.description.isNotBlank()) {
                                        Text(
                                            text = wf.description,
                                            fontSize = 11.sp,
                                            color = ZhupiText3,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Text(
                                    text = scopeText,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = ZhupiText3,
                                )
                            }
                        }
                    }
                }

                // 无描边大输入槽（iOS NewConversationSheet 同构：ZhupiRadius.large + ZhupiBgInput + 88dp 高）
                BasicTextField(
                    value = title,
                    onValueChange = { title = it },
                    textStyle = TextStyle(fontSize = 15.sp, color = ZhupiText, lineHeight = 20.sp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 88.dp)
                        .clip(ZhupiRadius.large)
                        .background(ZhupiBgInput)
                        .padding(ZhupiSpacing.md),
                    maxLines = 6,
                    decorationBox = { inner ->
                        if (title.isEmpty()) {
                            Text(
                                text = stringResource(R.string.new_session_input_hint),
                                style = TextStyle(fontSize = 15.sp),
                                color = ZhupiText3,
                            )
                        }
                        inner()
                    },
                )

                // / 斜杠命令候选
                val trigger = remember(title) { ChatViewModel.parseComposerTrigger(title) }
                if (trigger?.first == '/') {
                    val prefix = trigger.second.lowercase()
                    val builtins = listOf(
                        "goal" to stringResource(R.string.slash_desc_goal),
                        "plan" to stringResource(R.string.slash_desc_plan),
                        "compact" to stringResource(R.string.slash_desc_compact),
                    )
                    val mergedSlash = remember(configSlashCommands) {
                        buildList {
                            addAll(builtins)
                            configSlashCommands.forEach { cmd ->
                                if (none { it.first == cmd.name }) add(cmd.name to cmd.description)
                            }
                        }
                    }.filter { prefix.isEmpty() || it.first.lowercase().startsWith(prefix) }
                    if (mergedSlash.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ZhupiRadius.medium)
                                .background(ZhupiBgCard)
                                .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium),
                        ) {
                            mergedSlash.take(6).forEach { (cmdName, cmdDesc) ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { title = "/$cmdName " }
                                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "/$cmdName",
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = ZhupiAccent,
                                    )
                                    Spacer(Modifier.size(ZhupiSpacing.sm))
                                    Text(
                                        text = cmdDesc,
                                        fontSize = 12.sp,
                                        color = ZhupiText3,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                // @ 引用与附件胶囊栏
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(ZhupiBgInput)
                            .clickable { mentionOpen = true }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.tiny)
                            .testTag("04-new-mention"),
                    ) {
                        Text(text = stringResource(R.string.new_session_attach_mention), fontSize = 12.sp, color = ZhupiText2)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(ZhupiBgInput)
                            .clickable {
                                pickVisualMedia.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                                )
                            }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.tiny),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PermMedia,
                            contentDescription = null,
                            tint = ZhupiText2,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(text = stringResource(R.string.new_session_attach_photo), fontSize = 12.sp, color = ZhupiText2)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(ZhupiBgInput)
                            .clickable { pickDocuments.launch(arrayOf("*/*")) }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.tiny),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AttachFile,
                            contentDescription = null,
                            tint = ZhupiText2,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(text = stringResource(R.string.attach_source_files), fontSize = 12.sp, color = ZhupiText2)
                    }
                }
                if (stagedFiles.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                    ) {
                        stagedFiles.forEachIndexed { idx, att ->
                            Row(
                                modifier = Modifier
                                    .clip(ZhupiRadius.small)
                                    .background(ZhupiBgCard)
                                    .border(1.dp, ZhupiBorderStrong, ZhupiRadius.small)
                                    .padding(start = ZhupiSpacing.sm),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = att.name,
                                    fontSize = 11.sp,
                                    color = ZhupiText2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 120.dp),
                                )
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                                        .clip(ZhupiRadius.small)
                                        .clickable {
                                            stagedFiles = stagedFiles.toMutableList().apply { removeAt(idx) }
                                        }
                                        .testTag("04-new-att-remove-$idx"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = stringResource(R.string.action_close),
                                        tint = ZhupiText3,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                stagingHint?.let { err ->
                    Text(text = err, fontSize = 11.sp, color = ZhupiRed)
                }

                // 三行配置卡（工作区 / 模型 / 思考强度；默认折叠或点胶囊展开）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.large)
                        .background(ZhupiBgCard)
                        .border(1.dp, ZhupiBorder, ZhupiRadius.large),
                ) {
                    if (workspaceOptions.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showWorkspacePicker = true }
                                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md),
                        ) {
                            Text(
                                text = stringResource(R.string.new_session_row_workspace),
                                fontSize = 13.sp,
                                color = ZhupiText2,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = selectedLabel,
                                fontSize = 13.sp,
                                color = ZhupiText3,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 180.dp),
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = ZhupiText3,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        HorizontalDivider(color = ZhupiBorder, modifier = Modifier.padding(start = ZhupiSpacing.md))
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { settingsExpanded = !settingsExpanded }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md),
                    ) {
                        Text(
                            text = stringResource(R.string.new_session_model_label),
                            fontSize = 13.sp,
                            color = ZhupiText2,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = activeModelLabel,
                            fontSize = 13.sp,
                            color = ZhupiText3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 180.dp),
                        )
                        Icon(
                            imageVector = if (settingsExpanded) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = ZhupiText3,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    HorizontalDivider(color = ZhupiBorder, modifier = Modifier.padding(start = ZhupiSpacing.md))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { settingsExpanded = !settingsExpanded }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md),
                    ) {
                        Text(
                            text = stringResource(R.string.new_session_thought_label),
                            fontSize = 13.sp,
                            color = ZhupiText2,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = activeThoughtLabel,
                            fontSize = 13.sp,
                            color = ZhupiText3,
                        )
                        Icon(
                            imageVector = if (settingsExpanded) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = ZhupiText3,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                if (settingsExpanded) {
                    val info = modelInfo
                    if (info == null || !info.hasSelectableModels) {
                        ModelRefetchRow(
                            onRefetch = { scope.launch { reloadModelInfo() } },
                        )
                        if (modelLoadFailed) {
                            Text(
                                text = stringResource(R.string.new_session_model_load_failed),
                                style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
                                color = ZhupiOrange,
                            )
                        }
                    } else {
                        ModelOptionSection(
                            info = info,
                            pickedRowKey = selectedModelRowKey,
                            onPickModel = { rowKey ->
                                selectedModelRowKey = rowKey
                                selectedModel = info.modelLabelForRowKey(rowKey)
                                selectedThought = null
                                scope.launch {
                                    thoughtOptions = store.thoughtLevels(selectedModel ?: "")
                                }
                            },
                        )
                    }
                    ThoughtOptionSection(
                        levels = thoughtOptions.takeIf { it.isNotEmpty() }
                            ?: info?.thoughtLevels?.takeIf { it.isNotEmpty() }
                            ?: ChatViewModel.FALLBACK_THOUGHT_LEVELS,
                        pickedLevel = selectedThought,
                        activeLevel = info?.activeThoughtLevel,
                        onPickThought = { selectedThought = it },
                    )
                    if (info?.modelProviders?.isEmpty() != false) {
                        Text(
                            text = stringResource(R.string.new_session_thought_footer),
                            style = TextStyle(fontSize = 11.sp),
                            color = ZhupiText3,
                        )
                    }
                }

                createFailureDetail?.let { detail ->
                    Text(
                        text = if (detail.isEmpty()) {
                            stringResource(R.string.new_session_create_fail_generic)
                        } else {
                            stringResource(R.string.new_session_create_fail, detail)
                        },
                        style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
                        color = ZhupiRed,
                    )
                }
            }

            // 固定底栏：主 CTA「开始任务」（iOS NewConversationSheet 同构：ZhupiAccent）
            HorizontalDivider(color = ZhupiBorder)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ZhupiBgElevated)
                    .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.md),
            ) {
                val submitInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .ctaPress(submitInteraction)
                        .clip(ZhupiRadius.medium)
                        .background(if (!submitting) ZhupiAccent else ZhupiBgInput)
                        .clickable(
                            interactionSource = submitInteraction,
                            indication = null,
                            enabled = !submitting,
                        ) {
                            val selection = ChatViewModel.resolveNewSessionSelection(
                                info = modelInfo,
                                selection = ChatViewModel.NewSessionDraftSelection(
                                    selectedModelRowKey = selectedModelRowKey,
                                    selectedModel = selectedModel,
                                    selectedThought = selectedThought,
                                ),
                            )
                            if (ChatViewModel.submitGateBlocked(
                                    rowKey = selectedModelRowKey,
                                    thought = selectedThought,
                                    resolved = selection,
                                )
                            ) {
                                showGateConfirm = true
                            } else {
                                scope.launch { performSubmit(selection) }
                            }
                        }
                        .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.md),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (submitting) {
                            stringResource(R.string.new_session_submitting)
                        } else {
                            stringResource(R.string.new_session_submit)
                        },
                        style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                        color = if (!submitting) ZhupiOnAccent else ZhupiText3,
                    )
                }
            }
        }
    }

    // 提交门确认弹层（「用默认模型继续」是显式选择，不是静默丢弃）
    if (showGateConfirm) {
        AlertDialog(
            onDismissRequest = { showGateConfirm = false },
            title = { Text(stringResource(R.string.new_session_gate_title)) },
            text = { Text(stringResource(R.string.new_session_gate_message)) },
            confirmButton = {
                Text(
                    text = stringResource(R.string.new_session_gate_confirm),
                    color = ZhupiAccent,
                    modifier = Modifier
                        .clickable {
                            showGateConfirm = false
                            // 默认模型直通：selection = nil 显式下发
                            scope.launch { performSubmit(selection = null) }
                        }
                        .padding(ZhupiSpacing.sm),
                )
            },
            dismissButton = {
                Text(
                    text = stringResource(R.string.action_cancel),
                    color = ZhupiText2,
                    modifier = Modifier
                        .clickable { showGateConfirm = false }
                        .padding(ZhupiSpacing.sm),
                )
            },
        )
    }

    if (showWorkspacePicker) {
        ModalBottomSheet(
            onDismissRequest = { showWorkspacePicker = false },
            containerColor = ZhupiBgElevated,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(bottom = ZhupiSpacing.xl),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.sess_pick_workspace),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = ZhupiText,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                ) {
                    workspaceOptions.forEach { (path, label) ->
                        val picked = path == selectedWorkspacePath
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .clip(ZhupiRadius.small)
                                .clickable {
                                    selectedWorkspacePath = path
                                    showWorkspacePicker = false
                                }
                                .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = label,
                                fontSize = 14.sp,
                                color = if (picked) ZhupiAccent else ZhupiText,
                                fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.MiddleEllipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (picked) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = ZhupiAccent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (mentionOpen) {
        Dialog(
            onDismissRequest = { mentionOpen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            MentionPickerScreen(
                session = session,
                onBack = { mentionOpen = false },
                onPick = { node ->
                    mentionOpen = false
                    val token = ChatViewModel.buildFileMentionMarkdown(
                        path = node.path,
                        label = node.name,
                        isDirectory = node.isDirectory,
                        workspaceRoot = session.storeSurface.value.workspace?.path,
                    )
                    if (!title.contains(token)) {
                        title = ChatViewModel.appendMentionToken(title, token)
                    }
                },
                onPickPlugin = { plugin ->
                    mentionOpen = false
                    val token = "[@${plugin.name}](plugin://${plugin.pluginId}) "
                    if (!title.contains(token)) {
                        title = if (title.isEmpty() || title.endsWith(" ")) "$title$token" else "$title $token"
                    }
                },
            )
        }
    }
}


// MARK: - 会话行（严格对齐 web home 行：图钉 + 标题 + 时间 + 工作流迷你轨道）
//
// 2026-11-08 用户裁决：移除首字符圆徽、运行转圈、摘要、等待确认胶囊 —— 行只保留
// 图钉/标题/时间/轨道四项。web 侧运行态由轨道点表达（`.capture/sync/.../compare-report.md`）。

// APP-DIFF[D007] business: 任务行信息密度按用户裁决「严格对齐 web」——仅图钉 + 14sp 单行
// 标题 + 12sp 时间 + 工作流迷你轨道；首字头像/状态胶囊/预览摘要/agents working 不实现
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SessionRow(
    conversation: Conversation,
    timeLabel: String,
    onOpen: () -> Unit,
    onArchive: (() -> Unit)? = null,
    onMarkUnread: (() -> Unit)? = null,
    /** A3 长按菜单扩项（iOS contextMenu :1129-1156）：重命名/复制 ID/清理失败任务 */
    onRename: (() -> Unit)? = null,
    onCopyId: (() -> Unit)? = null,
    onCleanup: (() -> Unit)? = null,
    onFork: (() -> Unit)? = null,
    onMoveToGroup: (() -> Unit)? = null,
    /** G33 徽标点按回调（null = 不可暂停——徽标退化为纯指示） */
    onSnoozeCountdown: (() -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    // 会话行 = 报告 §4.4 第 3 类（行）：按压实，无触觉
    val rowInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .pressableScale(rowInteraction)
            // APP-DIFF[D006] platform: web 靠 hover 显现行内文件/归档按钮；触屏无 hover，
            // 长按 combinedClickable 弹菜单（行内双按钮会挤压标题宽度）
            .combinedClickable(
                onClick = onOpen,
                onLongClick = {
                    if (onArchive != null || onMarkUnread != null ||
                        onRename != null || onCopyId != null || onCleanup != null ||
                        onFork != null || onMoveToGroup != null
                    ) {
                        menuOpen = true
                    }
                },
            )
            // U-07：单行会话项保证 ≥ 52dp 触控高度
            .padding(vertical = ZhupiSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 置顶标记占**固定 14dp 槽**并居中（2026-11-24 排版修复）：原实现用 10sp 文字
        // 自带行高 + 4dp 尾距，emoji 的固有升降部把 📌 顶得比标题高半个字，并与右侧
        // 指示槽（转圈/红点/蓝点）挤在一起——真机上读作「📌 和转圈叠住了」。
        if (conversation.isPinned) {
            Box(
                modifier = Modifier
                    .size(width = 14.dp, height = 18.dp)
                    .padding(end = ZhupiSpacing.xxs),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.PushPin,
                    contentDescription = null,
                    tint = ZhupiText3,
                    modifier = Modifier.size(12.dp),
                )
            }
            Spacer(Modifier.size(ZhupiSpacing.tiny))
        }
        // 行前置指示槽（web 权威口径：`deriveTaskLeadingIndicator`
        // taskListItemPresentation.ts:24-51——error 红点 > unread 蓝点 > running 转圈 >
        // 无；三态互斥，同一时刻只出一个）。此前该槽整体缺失，isRunning 只参与排序，
        // 用户所见「进行中的项目/会话不转圈」即此。
        SessionRowLeadingIndicator(
            conversation = conversation,
            modifier = Modifier.padding(end = ZhupiSpacing.sm, top = ZhupiSpacing.xxs),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 标题占满「尾随元素之外」的全部余宽后才省略（2026-12-20 Android 小屏走查
                // A-D3）：原 `Text(weight(1f, fill = false)) + Spacer(weight(1f))` 两枚等权——
                // Row 把余宽对半分给标题与占位，标题最长只有余宽的一半（360dp 上 9 个汉字即
                // 省略，右侧却空着 137dp）。单个 fill 权重 Box 承载标题：尾随元素先量、
                // Box 吃掉全部余宽，标题只有真放不下才省略，时间仍右对齐（iOS 同宽口径）。
                Box(modifier = Modifier.weight(1f)) {
                    Text(
                        text = conversation.displayTitle,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // G33 行内待批徽标（web TaskInteractionBadge 移动端同构；D007 行密度
                // 裁决不覆盖它——web 行本身就有该徽标，属对齐而非新增）
                val badgeKind = conversation.pendingInteractionKind
                if (badgeKind == "permission" || badgeKind == "userInput") {
                    if (conversation.pendingApprovalCount > 0) {
                        val snoozable = badgeKind == "userInput" &&
                            onSnoozeCountdown != null &&
                            conversation.pendingInteractionSnoozedAt == null
                        PendingInteractionBadge(
                            kind = badgeKind,
                            deadlineMs = conversation.pendingInteractionDeadline,
                            visibleAtMs = conversation.pendingInteractionVisibleAt,
                            // F5：仅 userInput 提问倒计时支持 snooze，permission 不可暂停
                            canSnooze = snoozable,
                            onSnooze = if (snoozable) onSnoozeCountdown else null,
                        )
                        Spacer(Modifier.size(ZhupiSpacing.xs))
                    }
                }
                // G40 行元数据身份：vector clock / bedtime icon
                if (conversation.isCronTask || conversation.isOffPeakTask) {
                    Icon(
                        imageVector = if (conversation.isCronTask) Icons.Outlined.Schedule else Icons.Outlined.Bedtime,
                        contentDescription = null,
                        tint = ZhupiText3,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(Modifier.size(ZhupiSpacing.xs))
                }
                // G40 残面：worktree `<仓> · <桶>` 标签（web worktreeLabel.ts 同构——
                // 切分隔符取末段/次末段；段数不足两段不显示）+ 远端设备名（仅显
                // serverDisplayName，UUID 禁上屏——taskSourceAttribution.ts:19-24 同规）
                conversation.worktreeRoot?.takeIf { it.isNotEmpty() }?.let { root ->
                    val segments = root.split("/", "\\").filter { it.isNotEmpty() }
                    if (segments.size >= 2) {
                        Text(
                            text = "${segments.last()} · ${segments[segments.size - 2]}",
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = ZhupiText3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("04-worktree-label"),
                        )
                        Spacer(Modifier.size(ZhupiSpacing.xs))
                    }
                }
                conversation.serverDisplayName?.trim()?.takeIf { it.isNotEmpty() }?.let { device ->
                    Text(
                        text = device,
                        fontSize = 10.sp,
                        color = ZhupiText3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("04-device-label"),
                    )
                    Spacer(Modifier.size(ZhupiSpacing.xs))
                }
                if (timeLabel.isNotEmpty()) {
                    Text(
                        text = timeLabel,
                        fontSize = 12.sp,
                        color = ZhupiText2,
                    )
                }
            }
            val activity = conversation.workflowActivity
            if (activity != null && activity.liveRuns.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                SessionWorkflowTrackView(activity = activity)
            }
        }
    }
    // 长按行菜单（iOS contextMenu :1129-1156 词面/顺序逐字对位）：重命名 / 标记未读 /
    // 复制会话 ID / 清理（isFailed 才渲染）/ 归档；「移入分组」iOS 有
    // moveConversationToGroup（task-groups move），Android store 无对应 RPC——
    // 如实不渲染不造假（差异登记 R4 报告）
    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
        onRename?.let { rename ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_menu_rename)) },
                onClick = {
                    menuOpen = false
                    rename()
                },
                modifier = Modifier.testTag("04-ctx-rename-${conversation.id}"),
            )
        }
        onMarkUnread?.let { markUnread ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.row_action_mark_unread)) },
                onClick = {
                    menuOpen = false
                    markUnread()
                },
                modifier = Modifier.testTag("04-ctx-unread-${conversation.id}"),
            )
        }
        onCopyId?.let { copyId ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.row_action_copy_id)) },
                onClick = {
                    menuOpen = false
                    copyId()
                },
                modifier = Modifier.testTag("04-ctx-copyid-${conversation.id}"),
            )
        }
        onFork?.let { fork ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.sess_fork)) },
                onClick = {
                    menuOpen = false
                    fork()
                },
                modifier = Modifier.testTag("04-ctx-fork-${conversation.id}"),
            )
        }
        onMoveToGroup?.let { moveToGroup ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.sess_move_group_menu)) },
                onClick = {
                    menuOpen = false
                    moveToGroup()
                },
                modifier = Modifier.testTag("04-ctx-move-group-${conversation.id}"),
            )
        }
        if (conversation.isFailed) {
            onCleanup?.let { cleanup ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.row_action_cleanup), color = ZhupiRed) },
                    onClick = {
                        menuOpen = false
                        cleanup()
                    },
                    modifier = Modifier.testTag("04-ctx-cleanup-${conversation.id}"),
                )
            }
        }
        onArchive?.let { archive ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.row_action_archive)) },
                onClick = {
                    menuOpen = false
                    archive()
                },
            )
        }
    }
    }
}

// MARK: - 行前置指示槽（web deriveTaskLeadingIndicator 同构）

/**
 * 会话行前置指示（16dp 固定槽，三态互斥）——web 权威口径逐条移植：
 * `packages/ui/src/lib/taskListItemPresentation.ts:24-51`
 * - ① `phase === "error"` → 红点（失败）；
 * - ② unreadAt 在场 → 蓝点（未读；tasks-index membership 字段，Android 对应
 *   [Conversation.unreadCount] 的本地置位/待交互数）；
 * - ③ `phase ∈ {prewarming, running}` → 转圈（**只认 sessions-index 实时 phase**，
 *   持久化 status=running 不算——web 注释 line 48-50：历史行不得永远转圈）；
 * - ④ 其余 → 无（**不画占位圆点**，web line 662 注释「无状态只保留对齐槽」）。
 *
 * Android 侧 [Conversation.isRunning] 是「phase 活性 ∪ taskStatus=running 且非终态」
 * 双源合成（[cn.zhupi.android.store.SessionMergeTable.toConversations]），第 ③ 档因此
 * 比 web 略宽：跨工作区行只携 taskStatus 无 phase，只认 phase 时全库运行行恒不转
 * （2026-10-09 v1.32 报障根因）。第 ① 档 [Conversation.isFailed] 同源宽容词表。
 */
@Composable
private fun SessionRowLeadingIndicator(
    conversation: Conversation,
    modifier: Modifier = Modifier,
) {
    // 无状态也占槽（web 保留对齐槽；缺槽会让标题横向抖动）
    Box(
        modifier = modifier.size(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            conversation.isFailed -> Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(ZhupiRed, CircleShape)
                    .testTag("04-row-indicator-error"),
            )

            conversation.unreadCount > 0 -> Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(ZhupiBlue, CircleShape)
                    .testTag("04-row-indicator-unread"),
            )

            conversation.isRunning -> CircularProgressIndicator(
                modifier = Modifier
                    .size(14.dp)
                    .testTag("04-row-indicator-running"),
                strokeWidth = 2.dp,
                color = ZhupiText3,
            )
        }
    }
}

// MARK: - 未连接空态（统一骨架：icon 位 + 结论 + 解释 + 唯一主 CTA）
@Composable
private fun NotConnectedEmpty(
    onConnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ZhupiEmptyState(
        title = stringResource(R.string.state_not_connected),
        hint = stringResource(R.string.sessions_not_connected_detail),
        icon = Icons.Outlined.LaptopMac,
        modifier = modifier,
        action = {
            Button(
                onClick = onConnect,
                modifier = Modifier.height(44.dp),
                shape = ZhupiRadius.medium,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ZhupiAccent,
                    contentColor = ZhupiOnAccent,
                ),
            ) {
                Text(stringResource(R.string.action_connect_desktop))
            }
        },
    )
}

/** 分组标题渲染（kind → 资源；zh 参考词面在 ConversationGrouping，禁按 label 匹配）。 */
@Composable
internal fun sectionKindLabel(kind: SectionKind): String = when (kind) {
    SectionKind.PINNED -> stringResource(R.string.group_pinned)
    SectionKind.TODAY -> stringResource(R.string.group_today)
    SectionKind.YESTERDAY -> stringResource(R.string.group_yesterday)
    SectionKind.EARLIER -> stringResource(R.string.group_earlier)
}

// MARK: - A1 已归档分区（iOS ConversationListView.swift:607-690 同构；连接态才挂载）

/**
 * 「已归档会话」折叠分区：入口行（chevron 翻面）+ 展开态（loading / 空态 / 归档行
 * 列表 + 「全部删除（N）」红行 + 结果行）。删除走 [ConversationStore.deleteArchivedTasks]
 * 批量 RPC（逐行 deleteTask 对已归档行报 sessionNotFound 是假失败——AGENTS 第三波）。
 */
@Composable
private fun ArchivedSection(
    showArchived: Boolean,
    loading: Boolean,
    rows: List<Conversation>,
    deletingAll: Boolean,
    deleteAllResult: String?,
    query: String,
    onToggle: () -> Unit,
    onOpen: (Conversation) -> Unit,
    onUnarchive: (Conversation) -> Unit,
    onDeleteAllRequest: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        // 入口行（iOS :672-692：chevron + 已归档会话/收起已归档）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(ZhupiRadius.small)
                .clickable(onClick = onToggle)
                .testTag("04-act-archived"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (showArchived) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.size(ZhupiSpacing.xs))
            Text(
                text = stringResource(
                    if (showArchived) R.string.sessions_archived_collapse
                    else R.string.sessions_archived_title,
                ),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = ZhupiText2,
            )
        }
        if (showArchived) {
            when {
                loading -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .testTag("04-archived-loading"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = ZhupiText3)
                        Spacer(Modifier.size(ZhupiSpacing.xs))
                        Text(
                            text = stringResource(R.string.sessions_archived_loading),
                            fontSize = 12.sp,
                            color = ZhupiText3,
                        )
                    }
                }
                rows.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.sessions_archived_empty),
                        fontSize = 12.sp,
                        color = ZhupiText3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .testTag("04-archived-empty"),
                    )
                }
                else -> {
                    // 查询态与主列表同口径过滤（iOS archived :120-127）
                    val visibleRows = if (query.isBlank()) rows
                    else rows.filter { it.title.contains(query, ignoreCase = true) }
                    visibleRows.forEach { conversation ->
                        ArchivedRow(
                            conversation = conversation,
                            onOpen = { onOpen(conversation) },
                            onUnarchive = { onUnarchive(conversation) },
                        )
                    }
                    // 全部删除（N）红行 + 结果行（iOS :634-659；写面失败结果行如实透出）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .clickable(enabled = !deletingAll) { onDeleteAllRequest() }
                            .testTag("04-act-archived-delete-all"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = "🗑", fontSize = 11.sp)
                        Spacer(Modifier.size(ZhupiSpacing.xs))
                        if (deletingAll) {
                            Text(
                                text = stringResource(R.string.sessions_archived_deleting),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ZhupiRed,
                            )
                        } else {
                            Text(
                                text = stringResource(
                                    R.string.sessions_archived_delete_all_fmt,
                                    visibleRows.size,
                                ),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ZhupiRed,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        deleteAllResult?.let { result ->
                            Text(
                                text = result,
                                fontSize = 11.sp,
                                color = ZhupiRed,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(2f),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** U-12 归档行：单击只读打开会话查阅历史；右侧独立「恢复」按钮取消归档（防单击误恢复）。 */
@Composable
private fun ArchivedRow(
    conversation: Conversation,
    onOpen: () -> Unit,
    onUnarchive: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = ZhupiSpacing.xxs)
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard.copy(alpha = ZhupiAlpha.dense))
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .clickable(onClick = onOpen)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
            .testTag("04-archivedrow-${conversation.id}"),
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
                text = conversation.displayTitle,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiText2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.sessions_archived_view_hint),
                fontSize = 11.sp,
                color = ZhupiText3,
            )
        }
        Spacer(Modifier.size(ZhupiSpacing.sm))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 36.dp)
                .clip(ZhupiRadius.small)
                .background(ZhupiBgInput)
                .border(1.dp, ZhupiBorder, ZhupiRadius.small)
                .clickable(onClick = onUnarchive)
                .padding(horizontal = ZhupiSpacing.sm)
                .testTag("04-archact-restore-${conversation.id}"),
        ) {
            Text(
                text = stringResource(R.string.action_restore),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiAccent,
            )
        }
    }
}

/** 分区标题（置顶 / 项目 / 任务 / 最近更新 / 未读 共用版式）。 */
@Composable
private fun SessionSectionHeader(title: String) {
    // 左缘 = 0（页边距 16dp 即基线）：区头必须与行的**前置槽**同左缘。
    // 原 start=md(12dp) 让区头比 📌/转圈槽右移 12dp（真机实测 88px vs 56px，差值
    // 恰为一档缩进）；缩进不在 8/12/16 三档节奏里，故收敛时归零。
    Text(
        text = title,
        fontSize = ZhupiFont.body.sp,
        fontWeight = FontWeight.Medium,
        color = ZhupiText3,
        modifier = Modifier.padding(top = ZhupiSpacing.lg, bottom = ZhupiSpacing.sm),
    )
}

/**
 * 项目节点行（web `ProjectNodeContent` 最简同构）：文件夹图标 + 项目名 + 运行中/
 * 未读汇总 + 展开箭头；整行点按折叠/展开（折叠态由调用方 rememberSaveable 持有）。
 */
@Composable
private fun ProjectNodeRow(
    group: ProjectGroup,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.small)
            .clickable(onClick = onToggle)
            .padding(vertical = ZhupiSpacing.sm)
            .testTag("04-project-node"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Folder,
            contentDescription = null,
            tint = ZhupiText2,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.size(ZhupiSpacing.sm))
        Text(
            text = group.title,
            fontSize = 14.sp,
            color = ZhupiText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "${group.rows.size}",
            fontSize = 11.sp,
            color = ZhupiText3,
        )
        Spacer(Modifier.size(ZhupiSpacing.tiny))
        if (group.runningCount > 0) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(ZhupiSeal, CircleShape),
            )
            Spacer(Modifier.size(ZhupiSpacing.tiny))
        }
        if (!expanded && group.unreadCount > 0) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(ZhupiBlue, CircleShape)
                    .testTag("04-project-unread-dot"),
            )
            Spacer(Modifier.size(ZhupiSpacing.tiny))
        }
        Icon(
            imageVector = if (expanded) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = ZhupiText3,
            modifier = Modifier.size(16.dp),
        )
    }
}

// MARK: - G33 行内待批徽标（web TaskInteractionBadge.tsx 移动端同构，2026-11-25 与 iOS 同步）
//
// permission → 静态「待批」徽标不可暂停；userInput → 倒计时环 + 点按暂停
// （snoozeInteractionAutoResolution；首次有效操作永久暂停，重复/迟到幂等 noop）。
// 进度 = (deadline-now)/(deadline-visible)（web :44-58）；snoozed/静默期不画环。

@Composable
internal fun PendingInteractionBadge(
    kind: String,
    deadlineMs: Long?,
    visibleAtMs: Long?,
    canSnooze: Boolean,
    onSnooze: (() -> Unit)?,
) {
    // U-06：取消会话行内 18dp 微型徽标独立点击拦截，确保点按会话行任意位置都能稳定打开会话
    val tint = if (kind == "permission") ZhupiOrange else ZhupiSeal
    val label = stringResource(
        if (kind == "permission") R.string.row_badge_pending else R.string.row_badge_question,
    )
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tint.copy(alpha = ZhupiAlpha.faint))
            .padding(horizontal = ZhupiSpacing.xs, vertical = ZhupiSpacing.xxs)
            .testTag("04-badge-pending-$kind"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            // 每秒重算（行本体不随秒重渲——进度环自持时钟）；snoozed/静默期（canSnooze
            // = false）不画环——web :44-58 同口径
            if (deadlineMs != null && visibleAtMs != null && canSnooze) {
                val nowState = remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(Unit) {
                    while (true) {
                        nowState.longValue = System.currentTimeMillis()
                        kotlinx.coroutines.delay(1000)
                    }
                }
                val span = deadlineMs - visibleAtMs
                if (span > 0) {
                    val nowMs = nowState.longValue
                    if (nowMs >= visibleAtMs) {
                        val progress = ((deadlineMs - nowMs).toDouble() / span).coerceIn(0.0, 1.0)
                        androidx.compose.foundation.Canvas(modifier = Modifier.size(11.dp)) {
                            drawCircle(color = ZhupiBorder, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx()))
                            drawArc(
                                color = tint,
                                startAngle = -90f,
                                sweepAngle = (360f * progress).toFloat(),
                                useCenter = false,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
                            )
                        }
                    }
                }
            }
            Text(text = label, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = tint)
        }
    }
}


// MARK: - G36 分组组色（web TASK_GROUP_COLORS 逐字词表；2026-11-25 与 iOS 同步）

/** 色词表顺序（web grouped/types.ts:12-20 TASK_GROUP_COLORS）。 */
private val TASK_GROUP_COLOR_CYCLE = listOf("gray", "red", "orange", "yellow", "green", "blue", "purple")

/** 点按循环下一色（当前色缺席 = 从 gray 起）。 */
internal fun nextGroupColor(current: String?): String {
    val index = TASK_GROUP_COLOR_CYCLE.indexOf(current)
    return TASK_GROUP_COLOR_CYCLE[(index + 1).mod(TASK_GROUP_COLOR_CYCLE.size)]
}

/** 色词 → 渲染色（web TASK_GROUP_COLOR_CLASS 移动端近似映射）。 */
internal fun taskGroupColorValue(raw: String): androidx.compose.ui.graphics.Color = when (raw) {
    "red" -> androidx.compose.ui.graphics.Color(0xFFDC2626)
    "orange" -> androidx.compose.ui.graphics.Color(0xFFEA580C)
    "yellow" -> androidx.compose.ui.graphics.Color(0xFFCA8A04)
    "green" -> androidx.compose.ui.graphics.Color(0xFF16A34A)
    "blue" -> androidx.compose.ui.graphics.Color(0xFF2563EB)
    "purple" -> androidx.compose.ui.graphics.Color(0xFF9333EA)
    else -> androidx.compose.ui.graphics.Color(0xFF71717A)
}
