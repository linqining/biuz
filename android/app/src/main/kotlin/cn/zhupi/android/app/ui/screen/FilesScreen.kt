package cn.zhupi.android.app.ui.screen

// 文件页（Diff 审查根 + 目录树/预览；iOS DiffReviewView.swift + FileTreeView.swift
// 直译的对位）。职责边界（本任务清单）：
// - Diff 只读渲染（hunk/add/del/ctx 四类着色；只读——文件内容桌面代管，移动端零写入面）；
// - 逐文件批准 = git.stagePaths / 拒绝 = git.unstagePaths（可逆；破坏性 discardPaths 不接，
//   AGENTS §6 git 写族裁决）；全部批准 = 未决文件一次性 stagePaths 批量（一次 RPC）；
// - **破坏性入口 HIDDEN 非删除**（H3 标记待取证）：检查点入口/恢复（git-checkpoint 三方法
//   web bundle 0 命中 + 协议文档零实证条目——iOS FileTreeView :20-22/:168/:294-317 同款
//   HIDDEN 注释保留占位，真机取证立条后随入口一并恢复）。
//
// 读面三态纪律（§5-12）：加载/错误/空三态可区分；空结果 + Store 失败信号 = 读取失败
// 保留旧列表（last-good 与失败横幅共存），列表任何时刻不得无提示变空。写面失败如实
// 上屏（服务端 reason 原文），点按清除、下次动作亦自动清除。
//
// 数据源 = [AppSession.storeSurface]（file/task/conversation 三 Store 面 + workspace 路径）；
// store 换源以 epoch 为 key 重拉（iOS .task(id: ObjectIdentifier(store)) 同语义）。

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Commit
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.LocalAppSettings
import cn.zhupi.android.app.ui.chat.ChatViewModel
import cn.zhupi.android.app.ui.chat.MarkdownText
import cn.zhupi.android.app.ui.chat.byteText
import cn.zhupi.android.app.ui.common.HumanErrorBanner
import cn.zhupi.android.app.ui.common.HumanErrorTranslator
import cn.zhupi.android.app.ui.components.ZhupiSearchField
import cn.zhupi.android.app.ui.components.ZhupiSegmentedPicker
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiSeal
import cn.zhupi.android.app.ui.theme.ZhupiOnSeal
import cn.zhupi.android.app.ui.theme.ctaPress
import cn.zhupi.android.app.ui.theme.pressableScale
import cn.zhupi.android.app.ui.theme.ZhupiAdd
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgCode
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBlue
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiBorderStrong
import cn.zhupi.android.app.ui.theme.ZhupiDel
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiOrange
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.protocol.DiffFile
import cn.zhupi.android.protocol.DiffLine
import cn.zhupi.android.protocol.DiffLineKind
import cn.zhupi.android.protocol.FileNode
import cn.zhupi.android.protocol.CodePreviewSettings
import cn.zhupi.android.store.CommitGraphSnapshot
import cn.zhupi.android.store.FileStore
import cn.zhupi.android.store.GitIdentityInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Diff 审查数据源分段（named gap 补全：staged 维度 + 会话维度；演示态不显示分段）。 */
enum class DiffSource(val id: String) {
    WorkspaceUnstaged("unstaged"),
    WorkspaceStaged("staged"),
    Session("session"),
    Branch("branch"),
    ;

    val labelRes: Int
        get() = when (this) {
            WorkspaceUnstaged -> R.string.files_tab_unstaged
            WorkspaceStaged -> R.string.files_tab_staged
            Session -> R.string.files_tab_session
            Branch -> R.string.files_tab_branch
        }
}

/** P-02 Diff 卡片动作语义：彻底废除误导性的「批准/拒绝/已回退」，严格对齐 git.stagePaths / git.unstagePaths。 */
internal enum class DiffCardDecisionMode {
    /** 未暂存 / 本次会话：仅允许暂存（git.stagePaths） */
    STAGE_ONLY,

    /** 已暂存：仅允许取消暂存（git.unstagePaths，中性墨框不伪装成代码回滚） */
    UNSTAGE_ONLY,

    /** 分支对比：只读查看无暂存动作 */
    NONE,
}

internal fun diffDecisionModeFor(source: DiffSource): DiffCardDecisionMode = when (source) {
    DiffSource.WorkspaceUnstaged, DiffSource.Session -> DiffCardDecisionMode.STAGE_ONLY
    DiffSource.WorkspaceStaged -> DiffCardDecisionMode.UNSTAGE_ONLY
    DiffSource.Branch -> DiffCardDecisionMode.NONE
}

/**
 * Diff 审查（文件页根）：分段数据源 + 统计行 + 文件卡列表 + 底部「全部批准」。
 * 演示态（EmptyFileStore）不渲染分段、行为退化为单维度空读。
 * D22：[initialSource]/[initialSessionId] 供会话页 ⋯「更改」直达（iOS
 * SessionChangesSheet 同位——sessionId 显式传入，不再走「最近活跃会话」兜底）。
 */
@Composable
fun FilesScreen(
    session: AppSession,
    onBack: () -> Unit,
    onOpenTree: () -> Unit,
    modifier: Modifier = Modifier,
    initialSource: DiffSource? = null,
    initialSessionId: String? = null,
    /** P-08：从会话进入时点「@」把文件引用直接填入当前聊天输入框并返回会话 */
    onMentionToChat: ((String) -> Unit)? = null,
) {
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val fileStore = surface.file
    val conversationStore = surface.conversation
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val isDeveloperMode = LocalAppSettings.current.effectiveDeveloperMode
    val isEnglishLocale = remember {
        java.util.Locale.getDefault().language.startsWith("en", ignoreCase = true)
    }

    var source by remember { mutableStateOf(initialSource ?: DiffSource.WorkspaceUnstaged) }
    var files by remember { mutableStateOf<List<DiffFile>>(emptyList()) }
    var expanded by remember { mutableStateOf(setOf<String>()) }
    var isLoading by remember { mutableStateOf(true) }
    var deciding by remember { mutableStateOf(setOf<String>()) }
    var approvingAll by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var hasMore by remember { mutableStateOf(false) }
    var fetchLimit by remember(surface.epoch) { mutableStateOf(20) }
    var loadingMore by remember { mutableStateOf(false) }
    var filterQuery by remember { mutableStateOf("") }
    var singleFileReviewId by remember { mutableStateOf<String?>(null) }
    var repoSummary by remember(surface.epoch) { mutableStateOf<cn.zhupi.android.store.GitRepositorySummary?>(null) }
    var branchLabel by remember(surface.epoch) { mutableStateOf<String?>(null) }
    var pushConfirmOpen by remember { mutableStateOf(false) }
    var pushing by remember { mutableStateOf(false) }
    var pushMessage by remember { mutableStateOf<String?>(null) }
    // 换源/手动刷新令牌（全部批准成功后 bump 重拉列表——iOS diffReloadToken 同语义）
    var reloadTick by remember(surface.epoch) { mutableStateOf(0) }

    // 「本次会话」分段的会话 id（最近活动会话承载；conversations() 已按 updatedAt 排序——
    // iOS DiffViewModel :60-62/:104 直译。惰性解析：load 触发于 store 切换瞬间会话列表
    // 可能尚未加载，一次性解析会永久落空。D22：会话页「更改」入口显式锚定
    // initialSessionId 优先——作用域终于正确，不再有「最近活跃会话」兜底偏差）
    suspend fun sessionIdForSessionSource(): String? =
        initialSessionId ?: conversationStore.conversations().firstOrNull()?.id

    // 拉取 + 三态应用（空结果 + Store 失败信号 = 瞬时读取失败：replacesExisting 决定
    // 保留旧列表或转错误态；iOS DiffViewModel.applyFetch :84-97 直译）
    suspend fun applyFetch(target: FileStore, src: DiffSource, replacesExisting: Boolean, limit: Int = fetchLimit) {
        val fetched: List<DiffFile> = when (src) {
            DiffSource.WorkspaceUnstaged -> target.diffFiles("unstaged", limit)
            DiffSource.WorkspaceStaged ->
                if (target.isRemote) target.diffFiles("staged", limit) else emptyList()
            DiffSource.Session ->
                if (target.isRemote) {
                    val sessionId = sessionIdForSessionSource()
                    if (sessionId == null) {
                        emptyList()
                    } else {
                        val all = target.sessionDiffFiles(sessionId)
                        hasMore = all.size > limit
                        all.take(limit)
                    }
                } else {
                    emptyList()
                }
            DiffSource.Branch ->
                if (target.isRemote) target.diffFiles("branch", limit) else emptyList()
        }
        if (src != DiffSource.Session) {
            hasMore = when (src) {
                DiffSource.WorkspaceUnstaged -> target.hasMoreChanges("unstaged")
                DiffSource.WorkspaceStaged -> target.hasMoreChanges("staged")
                DiffSource.Branch -> target.hasMoreChanges("branch")
                DiffSource.Session -> false
            }
        }
        if (target.isRemote) {
            repoSummary = runCatching { target.repositorySummary() }.getOrNull()
        }
        branchLabel = if (src == DiffSource.Branch && target.isRemote) {
            runCatching { target.branchComparisonLabel() }.getOrNull()
        } else {
            null
        }
        val remoteFailure = (target as? cn.zhupi.android.store.RemoteFileStore)?.loadFailure(src.id)
        if (fetched.isEmpty() && remoteFailure != null) {
            loadError = remoteFailure
            if (replacesExisting) {
                files = emptyList()
                expanded = emptySet()
            }
            return
        }
        loadError = null
        files = fetched
    }

    LaunchedEffect(surface.epoch) {
        isLoading = true
        applyFetch(fileStore, source, replacesExisting = false)
        isLoading = false
    }
    LaunchedEffect(reloadTick) {
        if (reloadTick > 0) applyFetch(fileStore, source, replacesExisting = false)
    }

    val addedTotal = files.sumOf { it.added }
    val removedTotal = files.sumOf { it.removed }
    val decisionMode = diffDecisionModeFor(source)
    val pending = when (decisionMode) {
        DiffCardDecisionMode.STAGE_ONLY -> files.filter { !it.isApproved }
        DiffCardDecisionMode.UNSTAGE_ONLY, DiffCardDecisionMode.NONE -> emptyList()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ZhupiBg)
            .statusBarsPadding(),
    ) {
        // 顶栏：返回 + 标题 + 目录树入口
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(ZhupiRadius.small)
                    .clickable(onClick = onBack)
                    .testTag("08-act-back"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = ZhupiText,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = stringResource(R.string.files_title),
                style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                color = ZhupiText,
                modifier = Modifier.weight(1f),
            )
            if (fileStore.isRemote) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable(enabled = !pushing) {
                            scope.launch {
                                repoSummary = runCatching { fileStore.repositorySummary() }.getOrNull() ?: repoSummary
                                pushConfirmOpen = true
                            }
                        }
                        .padding(horizontal = ZhupiSpacing.sm)
                        .testTag("08-act-push"),
                ) {
                    Text(
                        text = stringResource(if (pushing) R.string.files_pushing else R.string.files_push),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = ZhupiAccent,
                    )
                }
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(ZhupiRadius.small)
                    .clickable(onClick = onOpenTree)
                    .testTag("08-act-browse"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.FolderOpen,
                    contentDescription = null,
                    tint = ZhupiText,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (fileStore.isRemote) {
            ZhupiSegmentedPicker(
                options = DiffSource.entries.map { it to stringResource(it.labelRes) },
                selected = source,
                onSelect = { candidate ->
                    scope.launch {
                        source = candidate
                        fetchLimit = 20
                        expanded = emptySet()
                        actionError = null
                        applyFetch(fileStore, candidate, replacesExisting = true, limit = 20)
                    }
                },
                tagForOption = { _, candidate -> "08-seg-source-${candidate.id}" },
                modifier = Modifier.padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xs),
            )
            if (source == DiffSource.Branch && !branchLabel.isNullOrEmpty()) {
                Text(
                    text = branchLabel ?: "",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = ZhupiText3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xxs),
                )
            }
        }
        pushMessage?.let { msg ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xs)
                    .clip(ZhupiRadius.small)
                    .background(ZhupiBgCard)
                    .border(1.dp, ZhupiBorderStrong, ZhupiRadius.small)
                    .clickable { pushMessage = null }
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = msg, fontSize = 12.sp, color = ZhupiText2, modifier = Modifier.weight(1f))
                Text(text = "✕", fontSize = 11.sp, color = ZhupiText3)
            }
        }
        if (files.isNotEmpty() || filterQuery.isNotEmpty()) {
            val previewSettings = cn.zhupi.android.app.ui.theme.CodePreviewScale.current
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .clip(ZhupiRadius.small)
                        .background(ZhupiBgInput)
                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    BasicTextField(
                        value = filterQuery,
                        onValueChange = { filterQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 13.sp, color = ZhupiText),
                        modifier = Modifier.fillMaxWidth().testTag("08-filter-input"),
                        decorationBox = { inner ->
                            if (filterQuery.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.files_filter_placeholder),
                                    fontSize = 13.sp,
                                    color = ZhupiText3,
                                )
                            }
                            inner()
                        },
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 38.dp)
                        .clip(ZhupiRadius.small)
                        .background(if (previewSettings.wrapLongLines) cn.zhupi.android.app.ui.theme.ZhupiAccentDim else ZhupiBgInput)
                        .border(1.dp, ZhupiBorder, ZhupiRadius.small)
                        .clickable {
                            cn.zhupi.android.app.ui.theme.CodePreviewScale.current =
                                previewSettings.copy(wrapLongLines = !previewSettings.wrapLongLines)
                        }
                        .padding(horizontal = ZhupiSpacing.sm)
                        .testTag("08-wrap-toggle"),
                ) {
                    Text(
                        text = stringResource(
                            if (previewSettings.wrapLongLines) R.string.code_wrap_on else R.string.code_wrap_off,
                        ),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (previewSettings.wrapLongLines) ZhupiAccent else ZhupiText2,
                    )
                }
            }
        }
        when {
            isLoading -> Text(
                text = stringResource(R.string.files_loading),
                style = TextStyle(fontSize = 13.sp),
                color = ZhupiText3,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ZhupiSpacing.offsetLg)
                    .testTag("08-loading-center"),
                textAlign = TextAlign.Center,
            )

            files.isEmpty() && loadError != null -> {
                val errPres = remember(loadError, isDeveloperMode, isEnglishLocale) {
                    HumanErrorTranslator.translate(
                        raw = loadError,
                        developerMode = isDeveloperMode,
                        isEnglish = isEnglishLocale,
                        domainHint = "git",
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(ZhupiSpacing.xl)
                        .testTag("08-load-error-state"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    Text(
                        text = stringResource(R.string.files_load_failed_title),
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                        color = ZhupiText,
                    )
                    HumanErrorBanner(
                        presentation = errPres,
                        onAction = {
                            scope.launch {
                                isLoading = true
                                applyFetch(fileStore, source, replacesExisting = false)
                                isLoading = false
                            }
                        },
                        isWarning = true,
                        actionTag = "08-act-retry-load",
                    )
                }
            }

            files.isEmpty() -> Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(ZhupiSpacing.xl)
                    .testTag("08-empty"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                Text(text = "✓", fontSize = 22.sp, color = ZhupiAccent)
                Text(
                    text = stringResource(
                        if (source == DiffSource.Session) {
                            R.string.files_empty_session
                        } else {
                            R.string.files_empty_clean
                        },
                    ),
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                    color = ZhupiText,
                )
                Text(
                    text = stringResource(
                        if (source == DiffSource.Session) {
                            R.string.files_empty_session_detail
                        } else {
                            R.string.files_empty_clean_detail
                        },
                    ),
                    style = TextStyle(fontSize = 12.sp),
                    color = ZhupiText3,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.files_browse_tree),
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                    color = ZhupiAccent,
                    modifier = Modifier
                        .clickable(onClick = onOpenTree)
                        .padding(ZhupiSpacing.sm)
                        .testTag("08-act-browse-empty"),
                )
            }

            else -> LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = ZhupiSpacing.lg,
                    vertical = ZhupiSpacing.sm,
                ),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.md),
            ) {
                item {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "+$addedTotal",
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = ZhupiAdd,
                        )
                        Text(
                            text = "-$removedTotal",
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = ZhupiDel,
                        )
                        Text(
                            text = pluralStringResource(R.plurals.files_n_files_pl, files.size, files.size),
                            style = TextStyle(fontSize = 12.sp),
                            color = ZhupiText3,
                        )
                        if (pending.isNotEmpty()) {
                            Text(
                                text = "${pending.size}",
                                style = TextStyle(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = ZhupiOrange,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(ZhupiOrange.copy(alpha = ZhupiAlpha.faint))
                                    .padding(horizontal = ZhupiSpacing.tiny, vertical = ZhupiSpacing.xxs),
                            )
                        }
                    }
                }
                // 读面失败但旧列表仍在展示（U-11 人话翻译 + 一键重试）
                loadError?.let { failure ->
                    item {
                        val loadPres = remember(failure, isDeveloperMode, isEnglishLocale) {
                            HumanErrorTranslator.translate(
                                raw = failure,
                                developerMode = isDeveloperMode,
                                isEnglish = isEnglishLocale,
                                domainHint = "git",
                            )
                        }
                        HumanErrorBanner(
                            presentation = loadPres,
                            onAction = {
                                scope.launch { applyFetch(fileStore, source, replacesExisting = false) }
                            },
                            isWarning = true,
                            bannerTag = "08-load-error-banner",
                        )
                    }
                }
                // 写面失败如实上屏（U-11 人话翻译 + 可展开详情）
                actionError?.let { error ->
                    item {
                        val actPres = remember(error, isDeveloperMode, isEnglishLocale) {
                            HumanErrorTranslator.translate(
                                raw = error,
                                developerMode = isDeveloperMode,
                                isEnglish = isEnglishLocale,
                                domainHint = "git",
                            )
                        }
                        HumanErrorBanner(
                            presentation = actPres,
                            onDismiss = { actionError = null },
                            bannerTag = "08-action-error",
                        )
                    }
                }
                val filteredFiles = if (filterQuery.isBlank()) {
                    files
                } else {
                    files.filter { it.path.contains(filterQuery.trim(), ignoreCase = true) }
                }
                items(filteredFiles, key = { it.id }) { file ->
                    DiffFileCard(
                        file = file,
                        decisionMode = decisionMode,
                        expanded = file.id in expanded,
                        deciding = file.id in deciding,
                        anyDeciding = deciding.isNotEmpty(),
                        onToggle = {
                            expanded = if (file.id in expanded) expanded - file.id else expanded + file.id
                        },
                        onStage = {
                            scope.launch {
                                deciding = deciding + file.id
                                actionError = fileStore.setFileDecision(
                                    path = file.stagePath ?: file.path,
                                    approved = true,
                                )
                                deciding = deciding - file.id
                                if (actionError == null) {
                                    applyFetch(fileStore, source, replacesExisting = false)
                                }
                            }
                        },
                        onUnstage = {
                            scope.launch {
                                deciding = deciding + file.id
                                actionError = fileStore.setFileDecision(
                                    path = file.stagePath ?: file.path,
                                    approved = false,
                                )
                                deciding = deciding - file.id
                                if (actionError == null) {
                                    applyFetch(fileStore, source, replacesExisting = false)
                                }
                            }
                        },
                        onMention = onMentionToChat?.let { handoff ->
                            {
                                val fileName = file.path.substringAfterLast('/').substringAfterLast('\\')
                                val mention = ChatViewModel.buildFileMentionMarkdown(
                                    path = file.stagePath ?: file.path,
                                    label = fileName.ifEmpty { file.path },
                                    isDirectory = false,
                                    workspaceRoot = surface.workspace?.path,
                                )
                                handoff(mention)
                            }
                        },
                        onOpenSingleFile = { singleFileReviewId = file.id },
                    )
                }
                if (hasMore) {
                    item {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .clip(ZhupiRadius.medium)
                                .background(ZhupiBgInput)
                                .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                                .clickable(enabled = !loadingMore) {
                                    scope.launch {
                                        loadingMore = true
                                        val nextLimit = fetchLimit + 20
                                        fetchLimit = nextLimit
                                        applyFetch(fileStore, source, replacesExisting = false, limit = nextLimit)
                                        loadingMore = false
                                    }
                                }
                                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                                .testTag("08-act-load-more"),
                        ) {
                            Text(
                                text = stringResource(
                                    if (loadingMore) R.string.files_card_processing else R.string.files_load_more_20,
                                ),
                                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                                color = ZhupiAccent,
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(ZhupiSpacing.lg)) }
            }
        }
        // 底部动作栏「全部暂存」（仅 Unstaged 与 Session 允许；Branch/Staged 不展示）
        val showsApproveAll = decisionMode == DiffCardDecisionMode.STAGE_ONLY
        if (!isLoading && pending.isNotEmpty() && showsApproveAll) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ZhupiBgCard),
            ) {
                HorizontalDivider(thickness = 1.dp, color = ZhupiBorder)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.sm),
                ) {
                    val approveInteraction = remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .ctaPress(approveInteraction)
                            .clip(ZhupiRadius.medium)
                            .background(if (approvingAll) ZhupiBgInput else ZhupiSeal)
                            .clickable(
                                interactionSource = approveInteraction,
                                indication = null,
                                enabled = !approvingAll,
                            ) {
                                scope.launch {
                                    approvingAll = true
                                    actionError = if (source == DiffSource.Session) {
                                        var firstErr: String? = null
                                        for (item in pending) {
                                            val err = fileStore.setFileDecision(
                                                path = item.stagePath ?: item.path,
                                                approved = true,
                                            )
                                            if (err != null && firstErr == null) firstErr = err
                                        }
                                        firstErr
                                    } else {
                                        fileStore.approveAll()
                                    }
                                    approvingAll = false
                                    if (actionError == null) reloadTick++
                                }
                            }
                            .padding(vertical = ZhupiSpacing.md)
                            .testTag("08-act-approve-all"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (approvingAll) {
                                stringResource(R.string.files_approve_all_processing)
                            } else {
                                stringResource(R.string.files_approve_all, pending.size)
                            },
                            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                            color = if (approvingAll) ZhupiText3 else ZhupiOnSeal,
                        )
                    }
                }
            }
        }
    }

    singleFileReviewId?.let { activeId ->
        val activeList = if (filterQuery.isBlank()) {
            files
        } else {
            files.filter { it.path.contains(filterQuery.trim(), ignoreCase = true) }.ifEmpty { files }
        }
        val currentIdx = activeList.indexOfFirst { it.id == activeId }.takeIf { it >= 0 } ?: 0
        val currentFile = activeList.getOrNull(currentIdx)
        if (currentFile != null) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { singleFileReviewId = null },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ZhupiBg)
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                .clickable { singleFileReviewId = null },
                        ) {
                            Text(stringResource(R.string.action_close), fontSize = 14.sp, color = ZhupiText2)
                        }
                        Text(
                            text = "${currentIdx + 1} / ${activeList.size}",
                            style = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
                            color = ZhupiText2,
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center,
                        )
                        val previewNow = cn.zhupi.android.app.ui.theme.CodePreviewScale.current
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 36.dp)
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgInput)
                                .clickable {
                                    cn.zhupi.android.app.ui.theme.CodePreviewScale.current =
                                        previewNow.copy(wrapLongLines = !previewNow.wrapLongLines)
                                }
                                .padding(horizontal = ZhupiSpacing.sm),
                        ) {
                            Text(
                                text = stringResource(
                                    if (previewNow.wrapLongLines) R.string.code_wrap_on else R.string.code_wrap_off,
                                ),
                                fontSize = 11.sp,
                                color = ZhupiAccent,
                            )
                        }
                    }
                    Text(
                        text = cn.zhupi.android.app.ui.common.PathFormatter.middleTruncate(currentFile.path, 3),
                        style = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
                        color = ZhupiText,
                        modifier = Modifier.padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xs),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xs),
                    ) {
                        DiffLineList(lines = currentFile.lines)
                    }
                    HorizontalDivider(color = ZhupiBorder)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ZhupiBgCard)
                            .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgInput)
                                .clickable(enabled = currentIdx > 0) {
                                    activeList.getOrNull(currentIdx - 1)?.let { singleFileReviewId = it.id }
                                }
                                .padding(horizontal = ZhupiSpacing.md)
                                .testTag("08-single-prev"),
                        ) {
                            Text(
                                text = stringResource(R.string.files_prev_file),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (currentIdx > 0) ZhupiText else ZhupiText3,
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgInput)
                                .clickable(enabled = currentIdx < activeList.lastIndex) {
                                    activeList.getOrNull(currentIdx + 1)?.let { singleFileReviewId = it.id }
                                }
                                .padding(horizontal = ZhupiSpacing.md)
                                .testTag("08-single-next"),
                        ) {
                            Text(
                                text = stringResource(R.string.files_next_file),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (currentIdx < activeList.lastIndex) ZhupiText else ZhupiText3,
                            )
                        }
                        if (onMentionToChat != null) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 44.dp)
                                    .clip(ZhupiRadius.small)
                                    .background(ZhupiSeal)
                                    .clickable {
                                        val fileName = currentFile.path.substringAfterLast('/').substringAfterLast('\\')
                                        val mention = ChatViewModel.buildFileMentionMarkdown(
                                            path = currentFile.stagePath ?: currentFile.path,
                                            label = fileName.ifEmpty { currentFile.path },
                                            isDirectory = false,
                                            workspaceRoot = surface.workspace?.path,
                                        )
                                        singleFileReviewId = null
                                        onMentionToChat(mention)
                                    }
                                    .padding(horizontal = ZhupiSpacing.sm)
                                    .testTag("08-single-ask-file"),
                            ) {
                                Text(
                                    text = stringResource(R.string.files_ask_about_file),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ZhupiOnSeal,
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

    if (pushConfirmOpen) {
        // 结果文案模板在 Composable 作用域先解析（回调协程内不可调 stringResource）
        val pushedBase = stringResource(R.string.files_pushed)
        val branchDisplay = repoSummary?.branchName?.takeIf { it.isNotBlank() }
        val remoteDisplay = repoSummary?.remoteName?.takeIf { it.isNotBlank() } ?: "origin"
        val aheadCount = repoSummary?.ahead
        val pushTitle = if (branchDisplay != null) {
            stringResource(R.string.files_push_branch_title_fmt, branchDisplay)
        } else {
            stringResource(R.string.files_push_current_title)
        }
        val pushDetail = if (aheadCount != null) {
            stringResource(R.string.files_push_detail_with_ahead_fmt, remoteDisplay, aheadCount)
        } else {
            stringResource(R.string.files_push_detail_remote_fmt, remoteDisplay)
        }
        AlertDialog(
            onDismissRequest = { pushConfirmOpen = false },
            title = { Text(pushTitle) },
            text = { Text(pushDetail) },
            confirmButton = {
                TextButton(onClick = {
                    pushConfirmOpen = false
                    scope.launch {
                        pushing = true
                        val outcome = fileStore.gitPush()
                        pushing = false
                        pushMessage = if (!outcome.errorMessage.isNullOrEmpty()) {
                            context.getString(R.string.files_push_fail_fmt, outcome.errorMessage.orEmpty())
                        } else {
                            pushedBase + ((outcome.target ?: remoteDisplay).takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "")
                        }
                        if (outcome.errorMessage.isNullOrEmpty() && source == DiffSource.Branch) {
                            applyFetch(fileStore, source, replacesExisting = false)
                        }
                    }
                }) { Text(stringResource(R.string.files_push_confirm), color = ZhupiSeal) }
            },
            dismissButton = {
                TextButton(onClick = { pushConfirmOpen = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

// MARK: - 文件卡（展开态：头 + unified diff + 批准/拒绝行；iOS DiffFileCardView :438-582 直译）

@Composable
private fun DiffFileCard(
    file: DiffFile,
    decisionMode: DiffCardDecisionMode,
    expanded: Boolean,
    deciding: Boolean,
    anyDeciding: Boolean,
    onToggle: () -> Unit,
    onStage: () -> Unit,
    onUnstage: () -> Unit,
    onMention: (() -> Unit)? = null,
    onOpenSingleFile: (() -> Unit)? = null,
) {
    val stageInteraction = remember {
        androidx.compose.foundation.interaction.MutableInteractionSource()
    }
    val unstageInteraction = remember {
        androidx.compose.foundation.interaction.MutableInteractionSource()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(
                1.dp,
                when {
                    decisionMode == DiffCardDecisionMode.STAGE_ONLY && file.isApproved ->
                        ZhupiAccent.copy(alpha = ZhupiAlpha.half)
                    decisionMode == DiffCardDecisionMode.UNSTAGE_ONLY && file.isRejected ->
                        ZhupiBorderStrong
                    else -> ZhupiBorder
                },
                ZhupiRadius.medium,
            ),
    ) {
        // 文件头：图标 + mono 路径 + ±统计 + 折叠箭头
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(start = ZhupiSpacing.md, end = ZhupiSpacing.sm, top = ZhupiSpacing.sm, bottom = ZhupiSpacing.sm, ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            Icon(
                imageVector = Icons.Outlined.Description,
                contentDescription = null,
                tint = ZhupiBlue,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = cn.zhupi.android.app.ui.common.PathFormatter.middleTruncate(file.path, 3),
                style = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                color = ZhupiText,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "+${file.added}",
                style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                color = ZhupiAdd,
            )
            Text(
                text = "-${file.removed}",
                style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                color = ZhupiDel,
            )
            if (onOpenSingleFile != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable(onClick = onOpenSingleFile)
                        .testTag("08-act-fullscreen-${file.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.OpenInFull,
                        contentDescription = stringResource(R.string.files_single_review),
                        tint = ZhupiText2,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
            if (onMention != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable(onClick = onMention)
                        .testTag("08-act-mention-${file.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AlternateEmail,
                        contentDescription = stringResource(R.string.files_mention_to_chat),
                        tint = ZhupiAccent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier
                    .clickable(onClick = onToggle)
                    .padding(ZhupiSpacing.tiny)
                    .size(16.dp)
                    .testTag("08-filecard-toggle-${file.id}"),
            )
        }
        if (expanded) {
            DiffLineList(lines = file.lines)
            when (decisionMode) {
                DiffCardDecisionMode.STAGE_ONLY -> {
                    if (file.isApproved) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        ) {
                            Text(text = "✓", fontSize = 13.sp, color = ZhupiAccent)
                            Text(
                                text = stringResource(R.string.files_card_approved),
                                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                                color = ZhupiAccent,
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(ZhupiSpacing.md),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .pressableScale(stageInteraction)
                                    .clip(ZhupiRadius.small)
                                    .background(if (anyDeciding) ZhupiBgInput else ZhupiAccent)
                                    .clickable(
                                        interactionSource = stageInteraction,
                                        indication = null,
                                        enabled = !anyDeciding,
                                        onClick = onStage,
                                    )
                                    .padding(vertical = ZhupiSpacing.sm)
                                    .testTag("08-filecard-approve"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(
                                        if (deciding) R.string.files_card_processing else R.string.files_card_approve,
                                    ),
                                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                                    color = if (anyDeciding) ZhupiText3 else ZhupiOnAccent,
                                )
                            }
                        }
                    }
                }

                DiffCardDecisionMode.UNSTAGE_ONLY -> {
                    if (file.isRejected) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        ) {
                            Text(text = "↩", fontSize = 13.sp, color = ZhupiText2)
                            Text(
                                text = stringResource(R.string.files_card_rejected),
                                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                                color = ZhupiText2,
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(ZhupiSpacing.md),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .pressableScale(unstageInteraction)
                                    .clip(ZhupiRadius.small)
                                    .border(1.dp, ZhupiBorderStrong, ZhupiRadius.small)
                                    .clickable(
                                        interactionSource = unstageInteraction,
                                        indication = null,
                                        enabled = !anyDeciding,
                                        onClick = onUnstage,
                                    )
                                    .padding(vertical = ZhupiSpacing.sm)
                                    .testTag("08-filecard-reject"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(
                                        if (deciding) R.string.files_card_processing else R.string.files_card_reject,
                                    ),
                                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                                    color = if (anyDeciding) ZhupiText3 else ZhupiText,
                                )
                            }
                        }
                    }
                }

                DiffCardDecisionMode.NONE -> Unit
            }
        }
    }
}

// MARK: - diff 行列表（spec 5.4：正文 12px mono、双行号、横滚禁折行）

@Composable
fun DiffLineList(lines: List<DiffLine>, modifier: Modifier = Modifier) {
    // F9：统一消费 CodePreviewScale（默认 12px、不叠乘 UiFontScale、容器级横向滚动）
    val preview = cn.zhupi.android.app.ui.theme.CodePreviewScale.current
    val codeSp = cn.zhupi.android.app.ui.theme.CodePreviewScale.fixedSp(preview.fontSizePx)
    val lineNumSp = cn.zhupi.android.app.ui.theme.CodePreviewScale.fixedSp((preview.fontSizePx - 1).coerceAtLeast(10))
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(ZhupiBgCode)
            .then(
                if (preview.wrapLongLines) {
                    Modifier
                } else {
                    // U-09：横滚容器左右预留 16dp（ZhupiSpacing.lg）安全内距，避开 Android 左右双边侧滑返回手势
                    Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = ZhupiSpacing.lg)
                },
            ),
    ) {
        // 同类行内序号（iOS IndexedDiffLine :596-603 同构：kind 分组计数器）
        val counters = HashMap<DiffLineKind, Int>()
        lines.forEach { line ->
            val next = (counters[line.kind] ?: 0) + 1
            counters[line.kind] = next
            val (fg, bg) = when (line.kind) {
                DiffLineKind.hunk -> ZhupiBlue to ZhupiBlue.copy(alpha = ZhupiAlpha.faint)
                DiffLineKind.add -> ZhupiAdd to ZhupiAdd.copy(alpha = ZhupiAlpha.faint)
                DiffLineKind.del -> ZhupiDel to ZhupiDel.copy(alpha = ZhupiAlpha.faint)
                DiffLineKind.ctx -> ZhupiText2 to androidx.compose.ui.graphics.Color.Transparent
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bg)
                    .padding(horizontal = ZhupiSpacing.sm)
                    .heightIn(min = if (line.kind == DiffLineKind.hunk) 24.dp else 21.dp)
                    .testTag("08-diffrow-${line.kind.name}-$next"),
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                if (preview.showLineNumbers) {
                    Text(
                        text = line.oldNumber?.toString() ?: "",
                        style = TextStyle(fontSize = lineNumSp, fontFamily = FontFamily.Monospace),
                        color = ZhupiText3,
                        modifier = Modifier.width(32.dp),
                    )
                    Text(
                        text = line.newNumber?.toString() ?: "",
                        style = TextStyle(fontSize = lineNumSp, fontFamily = FontFamily.Monospace),
                        color = ZhupiText3,
                        modifier = Modifier.width(32.dp),
                    )
                }
                Text(
                    text = line.text,
                    style = TextStyle(fontSize = codeSp, fontFamily = FontFamily.Monospace),
                    color = fg,
                    maxLines = if (preview.wrapLongLines) Int.MAX_VALUE else 1,
                    softWrap = preview.wrapLongLines,
                )
            }
        }
    }
}

// MARK: - 目录树（文件夹展开/收起、文件行 mono、点击进预览；搜索服务端有界候选）

/**
 * 工作区文件树。演示态（!isRemote）保持本地过滤；连接态搜索走 file.searchWorkspaceFiles
 * 防抖 250ms。读面三态：last-good 树 + 失败横幅共存；首载失败错误空态。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileTreeScreen(
    session: AppSession,
    onBack: () -> Unit,
    onOpenPreview: (FileNode) -> Unit,
    modifier: Modifier = Modifier,
    /** P-08：从活跃对话进入时点「引用到对话 (@)」直接回填聊天输入框并弹回会话 */
    onMentionToChat: ((String) -> Unit)? = null,
) {
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val fileStore = surface.file
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var tree by remember(surface.epoch) { mutableStateOf<List<FileNode>>(emptyList()) }
    var expanded by remember { mutableStateOf(setOf<String>()) }
    var query by remember { mutableStateOf("") }
    // G32 仅显示变更（web WorkspaceFileTree showChangedOnly → model.ts:341-360
    // changedOnly 过滤——file 行 path ∈ git unstaged 变更集才显示；iOS FileTreeView 同构）
    var showChangedOnly by remember { mutableStateOf(false) }
    var changedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isLoading by remember(surface.epoch) { mutableStateOf(true) }
    var searchResults by remember { mutableStateOf<List<FileNode>?>(null) }
    var loadError by remember(surface.epoch) { mutableStateOf<String?>(null) }
    var copyHint by remember { mutableStateOf<String?>(null) }
    var commitSheetOpen by remember { mutableStateOf(false) }
    var commitGraphOpen by remember { mutableStateOf(false) }

    // 拉取文件树并对账失败信号。Store 端 last-good 兜底：重拉失败返回旧树（不清空），
    // 视图旧行保留，失败横幅如实声明「暂显示上次结果」（iOS loadTree :31-39 直译）。
    suspend fun loadTree() {
        val fresh = fileStore.fileTree()
        tree = fresh
        loadError = (fileStore as? cn.zhupi.android.store.RemoteFileStore)?.treeLoadFailure()
    }

    LaunchedEffect(surface.epoch) {
        if (tree.isEmpty()) isLoading = true
        loadTree()
        isLoading = false
        // 文件树活性（file-watcher.onDynamicChange）：变更即重拉；演示态流立即结束
        launch {
            fileStore.observeFileTreeChanges().collect { loadTree() }
        }
    }
    // 连接态防抖走服务端搜索；演示态 searchResults 恒 nil 保持本地过滤（iOS :197-220 直译）
    LaunchedEffect(query, fileStore.isRemote) {
        if (!fileStore.isRemote) {
            searchResults = null
            return@LaunchedEffect
        }
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            searchResults = null
            return@LaunchedEffect
        }
        delay(250)
        val results = fileStore.searchFiles(trimmed, limit = 50)
        searchResults = results
        // 搜索命中文件自动展开其父目录，保证返回树视图时上下文完整
        expanded = expanded + results.filter { !it.isDirectory }.map { it.path.substringBeforeLast('/') }
    }

    val headerPath = surface.workspace?.path
    fun normalizeRelativePath(raw: String): String {
        var p = raw.replace('\\', '/')
        val wsRoot = headerPath?.takeIf { it.isNotEmpty() }
        if (wsRoot != null) {
            val prefix = if (wsRoot.endsWith("/")) wsRoot else "$wsRoot/"
            if (p.startsWith(prefix)) p = p.removePrefix(prefix)
        }
        while (p.startsWith("./")) p = p.removePrefix("./")
        while (p.startsWith("/")) p = p.removePrefix("/")
        return p
    }
    suspend fun refreshChangedPaths() {
        val unstaged = runCatching { fileStore.diffFiles("unstaged") }.getOrDefault(emptyList())
        val staged = runCatching { fileStore.diffFiles("staged") }.getOrDefault(emptyList())
        changedPaths = (unstaged + staged)
            .map { normalizeRelativePath(it.stagePath ?: it.path) }
            .toSet()
    }
    LaunchedEffect(surface.epoch, tree) {
        changedPaths = emptySet()
        if (showChangedOnly) {
            refreshChangedPaths()
        }
    }

    // 命中行：搜索回执优先（连接态），否则树内过滤；F1 仅变更开 → 相对路径匹配 unstaged+staged 并保留含变更后代的祖先目录
    val visibleRows = remember(tree, expanded, query, searchResults, showChangedOnly, changedPaths, headerPath) {
        searchResults ?: run {
            val rows = ArrayList<FileNode>()
            fun hasChangedDescendant(node: FileNode): Boolean {
                if (!node.isDirectory) return normalizeRelativePath(node.path) in changedPaths
                return (node.children ?: emptyList()).any { hasChangedDescendant(it) }
            }
            fun walk(nodes: List<FileNode>) {
                for (node in nodes) {
                    val queryHit = query.isEmpty() || node.name.contains(query, ignoreCase = true)
                    val changedHit = !showChangedOnly || hasChangedDescendant(node)
                    if (queryHit && changedHit) rows.add(node)
                    if (node.isDirectory && changedHit && (node.id in expanded || showChangedOnly)) {
                        walk(node.children ?: emptyList())
                    }
                }
            }
            walk(tree)
            rows
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ZhupiBg)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(ZhupiRadius.small)
                    .clickable(onClick = onBack),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = ZhupiText,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = stringResource(R.string.tree_title),
                style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                color = ZhupiText,
            )
            Spacer(Modifier.weight(1f))
            if (fileStore.isRemote) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable { commitGraphOpen = true }
                        .testTag("09-act-commit-graph"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AccountTree,
                        contentDescription = stringResource(R.string.files_cd_graph),
                        tint = ZhupiText2,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable { commitSheetOpen = true }
                        .testTag("09-act-commit"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Commit,
                        contentDescription = stringResource(R.string.files_cd_commit),
                        tint = ZhupiAccent,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            // G32 仅显示变更过滤钮
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(ZhupiRadius.small)
                    .background(if (showChangedOnly) ZhupiAccent.copy(alpha = ZhupiAlpha.faint) else ZhupiBg)
                    .clickable {
                        showChangedOnly = !showChangedOnly
                        if (showChangedOnly) {
                            scope.launch { refreshChangedPaths() }
                        }
                    }
                    .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                    .testTag("09-chip-changed-only"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.FilterList,
                    contentDescription = stringResource(R.string.files_cd_changes_only),
                    tint = if (showChangedOnly) ZhupiAccent else ZhupiText2,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (isLoading) {
            Text(
                text = stringResource(R.string.tree_loading),
                style = TextStyle(fontSize = 13.sp),
                color = ZhupiText3,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ZhupiSpacing.offsetLg)
                    .testTag("09-loading-center"),
                textAlign = TextAlign.Center,
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = ZhupiSpacing.lg,
                    vertical = ZhupiSpacing.sm,
                ),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
            ) {
                item {
                    ZhupiSearchField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = stringResource(R.string.tree_search_hint),
                        inputTag = "09-search",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                // 读面失败横幅（旧树仍展示时声明数据可能过期；可重试）
                loadError?.let { failure ->
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgCard)
                                .border(1.dp, ZhupiOrange.copy(alpha = ZhupiAlpha.half), ZhupiRadius.small)
                                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                                .testTag("09-load-error-banner"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        ) {
                            Text(text = "⚠", fontSize = 12.sp, color = ZhupiOrange)
                            // 读面失败原文（:store 的中文常量）经人话翻译层——与全屏文件页同口径，
                            // 英文态不再直出中文（2026-12-20 模拟器走查实证）
                            val failureText = remember(failure) {
                                HumanErrorTranslator.translate(
                                    failure,
                                    isEnglish = java.util.Locale.getDefault().language.startsWith("en", ignoreCase = true),
                                    domainHint = "file",
                                ).humanMessage
                            }
                            Text(
                                text = failureText,
                                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                                color = ZhupiOrange,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = stringResource(R.string.files_action_retry),
                                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                                color = ZhupiAccent,
                                modifier = Modifier
                                    .clickable { scope.launch { loadTree() } }
                                    .padding(ZhupiSpacing.xs)
                                    .testTag("09-act-retry-tree"),
                            )
                        }
                    }
                }
                if (tree.isEmpty() && loadError == null) {
                    // 真空态（工作区无文件/目录为空）：与加载态、失败态三者可区分
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = ZhupiSpacing.xl)
                                .testTag("09-empty-tree"),
                            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                tint = ZhupiText3,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = stringResource(R.string.tree_empty),
                                style = TextStyle(fontSize = 13.sp),
                                color = ZhupiText3,
                            )
                        }
                    }
                }
                item {
                    // 诚实工作区路径：连接态显示真实 workspace 路径，未连接态不再虚构假路径（§5-13）
                    Text(
                        text = stringResource(
                            R.string.tree_workspace,
                            headerPath ?: stringResource(R.string.tree_workspace_unconnected),
                        ),
                        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                        color = ZhupiText3,
                        modifier = Modifier.padding(top = ZhupiSpacing.xs),
                    )
                }
                copyHint?.let { msg ->
                    item(key = "copy-hint") {
                        Text(
                            text = msg,
                            fontSize = 12.sp,
                            color = ZhupiSeal,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgCard)
                                .clickable { copyHint = null }
                                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
                        )
                    }
                }
                items(visibleRows, key = { it.id }) { node ->
                    // 复制提示文案在行组合期解析成局部 val（onClick 回调内不可调 stringResource）
                    val copiedMentionHint = stringResource(R.string.files_copied_mention_paste_fmt, node.name)
                    val copiedPathHint = stringResource(R.string.files_copied_path_fmt, node.path)
                    TreeRow(
                        node = node,
                        expanded = node.id in expanded,
                        showRelativePath = searchResults != null,
                        onClick = {
                            if (node.isDirectory) {
                                expanded = if (node.id in expanded) expanded - node.id else expanded + node.id
                            } else {
                                onOpenPreview(node)
                            }
                        },
                        onCopyReference = if (!node.isDirectory) {
                            {
                                val mention = ChatViewModel.buildFileMentionMarkdown(
                                    path = node.path,
                                    label = node.name,
                                    isDirectory = node.isDirectory,
                                    workspaceRoot = surface.workspace?.path,
                                )
                                if (onMentionToChat != null) {
                                    onMentionToChat(mention)
                                } else {
                                    clipboard.setText(AnnotatedString("$mention "))
                                    copyHint = copiedMentionHint
                                }
                            }
                        } else null,
                        showQuickMention = !node.isDirectory && onMentionToChat != null,
                        onCopyPath = {
                            clipboard.setText(AnnotatedString(node.path))
                            copyHint = copiedPathHint
                        },
                    )
                }
            }
        }
    }

    if (commitSheetOpen) {
        GitCommitModalSheet(
            fileStore = fileStore,
            onDismiss = { commitSheetOpen = false },
            onCommitted = {
                commitSheetOpen = false
                scope.launch { loadTree() }
            },
        )
    }
    if (commitGraphOpen) {
        GitCommitGraphModalSheet(
            fileStore = fileStore,
            onDismiss = { commitGraphOpen = false },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TreeRow(
    node: FileNode,
    expanded: Boolean,
    showRelativePath: Boolean,
    onClick: () -> Unit,
    onCopyReference: (() -> Unit)? = null,
    onCopyPath: (() -> Unit)? = null,
    showQuickMention: Boolean = false,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .combinedClickable(
                onClick = onClick,
                onLongClick = { if (onCopyReference != null || onCopyPath != null) menuOpen = true },
            )
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
            .testTag("09-row-${if (node.isDirectory) "dir" else "file"}-${node.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Icon(
            imageVector = if (node.isDirectory) Icons.Outlined.Folder else Icons.AutoMirrored.Outlined.InsertDriveFile,
            contentDescription = null,
            tint = if (node.isDirectory) ZhupiBlue else ZhupiText3,
            modifier = Modifier.size(16.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = node.name,
                style = if (node.isDirectory) {
                    TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium)
                } else {
                    TextStyle(fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                },
                color = ZhupiText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // G-039：搜索命中态显示相对路径，补回层级上下文
            if (showRelativePath && !node.isDirectory && node.path.length > node.name.length) {
                Text(
                    text = node.path,
                    style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                    color = ZhupiText3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (node.isDirectory) {
            Icon(
                imageVector = if (expanded) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(16.dp),
            )
        } else {
            node.size?.let {
                Text(
                    text = byteText(it.toInt()),
                    style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    color = ZhupiText3,
                )
            }
            if (showQuickMention && onCopyReference != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable(onClick = onCopyReference)
                        .testTag("09-act-mention-${node.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AlternateEmail,
                        contentDescription = stringResource(R.string.files_mention_to_chat),
                        tint = ZhupiAccent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
        onCopyReference?.let { act ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.files_mention_to_chat)) },
                onClick = { menuOpen = false; act() },
                modifier = Modifier.sizeIn(minHeight = 44.dp),
            )
        }
        onCopyPath?.let { act ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.files_copy_path)) },
                onClick = { menuOpen = false; act() },
                modifier = Modifier.sizeIn(minHeight = 44.dp),
            )
        }
    }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GitCommitModalSheet(
    fileStore: FileStore,
    onDismiss: () -> Unit,
    onCommitted: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var identity by remember { mutableStateOf<GitIdentityInfo?>(null) }
    var identityLoading by remember { mutableStateOf(true) }
    var stagedPaths by remember { mutableStateOf<List<String>>(emptyList()) }
    var message by remember { mutableStateOf("") }
    var generating by remember { mutableStateOf(false) }
    var committing by remember { mutableStateOf(false) }
    var confirmCommitOpen by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    // 回调协程内不可调 stringResource——结果文案模板在组合期先解析
    val context = LocalContext.current
    val genFailText = stringResource(R.string.files_commit_gen_fail)

    LaunchedEffect(fileStore) {
        identityLoading = true
        identity = runCatching { fileStore.gitIdentity() }.getOrNull()
        val staged = runCatching { fileStore.diffFiles("staged") }.getOrDefault(emptyList())
        stagedPaths = staged.map { it.stagePath ?: it.path }.distinct()
        identityLoading = false
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = cn.zhupi.android.app.ui.theme.ZhupiBgElevated) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(ZhupiSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.md),
        ) {
            Text(stringResource(R.string.files_git_commit_title), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = ZhupiText)
            val idMissing = !identityLoading && identity?.isComplete != true
            Text(
                text = when {
                    identityLoading -> stringResource(R.string.files_git_identity_checking)
                    identity?.displayText?.isNotEmpty() == true -> identity?.displayText.orEmpty()
                    else -> stringResource(R.string.files_git_identity_missing)
                },
                fontSize = 12.sp,
                color = if (idMissing) ZhupiOrange else ZhupiText3,
            )
            BasicTextField(
                value = message,
                onValueChange = { message = it },
                textStyle = TextStyle(fontSize = 14.sp, color = ZhupiText),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 84.dp)
                    .clip(ZhupiRadius.medium)
                    .background(ZhupiBgInput)
                    .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                    .padding(ZhupiSpacing.md),
                decorationBox = { inner ->
                    if (message.isEmpty()) Text(stringResource(R.string.files_commit_msg_hint), fontSize = 14.sp, color = ZhupiText3)
                    inner()
                },
            )
            Text(
                text = if (generating) stringResource(R.string.files_commit_gen_busy) else stringResource(R.string.files_commit_gen),
                fontSize = 13.sp,
                color = if (stagedPaths.isNotEmpty() && !generating) ZhupiAccent else ZhupiText3,
                modifier = Modifier
                    .clip(ZhupiRadius.small)
                    .background(ZhupiBgInput)
                    .clickable(enabled = !generating && stagedPaths.isNotEmpty()) {
                        scope.launch {
                            generating = true
                            val generated = runCatching {
                                fileStore.generateCommitMessage(stagedPaths)
                            }.getOrNull()
                            generating = false
                            if (!generated.isNullOrBlank()) {
                                message = generated
                            } else {
                                statusText = genFailText
                            }
                        }
                    }
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
            )
            if (!identityLoading && stagedPaths.isEmpty()) {
                Text(
                    text = stringResource(R.string.files_commit_stage_empty),
                    fontSize = 12.sp,
                    color = ZhupiOrange,
                )
            }
            statusText?.let { Text(text = it, fontSize = 12.sp, color = ZhupiOrange) }
            val canSubmit = !committing && !idMissing && stagedPaths.isNotEmpty() && message.isNotBlank()
            Text(
                text = if (committing) stringResource(R.string.files_committing)
                else stringResource(R.string.files_commit_act_fmt, stagedPaths.size),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (canSubmit) ZhupiOnAccent else ZhupiText3,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ZhupiRadius.medium)
                    .background(if (canSubmit) ZhupiAccent else ZhupiBgInput)
                    .clickable(enabled = canSubmit) {
                        confirmCommitOpen = true
                    }
                    .padding(vertical = ZhupiSpacing.md),
            )
            Spacer(Modifier.height(ZhupiSpacing.lg))
        }
    }
    if (confirmCommitOpen) {
        AlertDialog(
            onDismissRequest = { confirmCommitOpen = false },
            title = { Text(stringResource(R.string.files_commit_confirm_title)) },
            text = { Text(pluralStringResource(R.plurals.files_commit_confirm_msg_fmt_pl, stagedPaths.size, stagedPaths.size, message.trim())) },
            confirmButton = {
                TextButton(onClick = {
                    confirmCommitOpen = false
                    scope.launch {
                        committing = true
                        val outcome = fileStore.commit(message.trim())
                        committing = false
                        if (!outcome.errorMessage.isNullOrEmpty()) {
                            statusText = context.getString(R.string.files_commit_fail_fmt, outcome.errorMessage.orEmpty())
                        } else {
                            onCommitted()
                        }
                    }
                }) { Text(stringResource(R.string.files_commit_confirm), color = ZhupiAccent) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCommitOpen = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GitCommitGraphModalSheet(
    fileStore: FileStore,
    onDismiss: () -> Unit,
) {
    var snapshot by remember { mutableStateOf<CommitGraphSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(fileStore) {
        snapshot = runCatching { fileStore.commitGraph() }.getOrNull()
        loading = false
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = cn.zhupi.android.app.ui.theme.ZhupiBgElevated) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .navigationBarsPadding()
                .padding(ZhupiSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            Text(stringResource(R.string.files_graph_title), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = ZhupiText)
            snapshot?.comparisonText?.takeIf { it.isNotEmpty() }?.let { cmp ->
                Text(text = cmp, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = ZhupiText3)
            }
            when {
                loading -> Text(stringResource(R.string.preview_loading_more), fontSize = 13.sp, color = ZhupiText3)
                snapshot == null || snapshot?.commits.isNullOrEmpty() ->
                    Text(stringResource(R.string.files_graph_empty), fontSize = 13.sp, color = ZhupiText3)
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
                    items(snapshot?.commits.orEmpty(), key = { it.id }) { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgInput)
                                .padding(ZhupiSpacing.sm),
                        ) {
                            Text(text = item.subject, fontSize = 13.sp, color = ZhupiText)
                            Text(
                                text = listOf(item.id.take(7), item.author, item.whenLabel)
                                    .filter { it.isNotEmpty() }
                                    .joinToString(" · "),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = ZhupiText3,
                            )
                        }
                    }
                }
            }
        }
    }
}

// MARK: - 产物预览（Push L3）：文件名 + 大小、分段 预览/源码 + 有界分页读

/**
 * 文件预览。文本走 contentPage 有界读（首屏 + 截断「加载更多」按 offset 追加）；
 * 图片按扩展名分发 binaryPreview 只读预览；失败/演示态降级为说明文案（不虚构预览）。
 * 【平台偏差】iOS PDFKit/PDF 只读预览未移植（Android v1 如实提示桌面端查看）；
 * iOS TinyMarkdown 富渲染未移植（markdown 正文原样呈现）。
 */
@Composable
fun FilePreviewScreen(
    session: AppSession,
    path: String,
    name: String,
    size: Long?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** P-08：一键将当前预览文件作为 @"path" 引用回活跃对话输入框并返回 */
    onMentionToChat: ((String) -> Unit)? = null,
) {
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val fileStore = surface.file
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var segment by remember(path) { mutableStateOf(0) } // 0=预览 1=源码
    // G42 / F9：代码预览偏好统一走全局 CodePreviewScale（默认 12px，与外观页/Diff/Markdown 实时同步）
    val previewSettings = cn.zhupi.android.app.ui.theme.CodePreviewScale.current
    fun updatePreviewSettings(next: CodePreviewSettings) {
        cn.zhupi.android.app.ui.theme.CodePreviewScale.current = next
    }
    var content by remember(path) { mutableStateOf("") }
    var isLoading by remember(path) { mutableStateOf(true) }
    var loadedBytes by remember(path) { mutableStateOf(0) }
    var totalBytes by remember(path) { mutableStateOf(0) }
    var isTruncated by remember(path) { mutableStateOf(false) }
    var isLoadingMore by remember(path) { mutableStateOf(false) }
    var readFailed by remember(path) { mutableStateOf(false) }
    var readFailureMessage by remember(path) { mutableStateOf<String?>(null) }
    var binaryData by remember(path) { mutableStateOf<ByteArray?>(null) }
    var binaryFailed by remember(path) { mutableStateOf(false) }

    val ext = name.substringAfterLast('.', "").lowercase()
    val isImage = ext in setOf("png", "jpg", "jpeg", "gif", "webp", "heic", "bmp")
    val isPdfOrBinary = ext in setOf(
        "pdf", "zip", "tar", "gz", "tgz", "7z", "rar", "dmg", "apk", "ipa", "jar",
        "so", "dylib", "dll", "exe", "bin", "wasm", "mp4", "mov", "avi", "mkv",
        "mp3", "wav", "m4a", "flac", "ttf", "otf", "woff", "woff2", "doc", "docx",
        "xls", "xlsx", "ppt", "pptx",
    )
    val isMarkdown = ext in setOf("md", "markdown")

    // 首屏装载（文本/二进制分派）；F3 PDF/二进制不再走文本读导致白屏
    suspend fun loadContent() {
        if (isImage) {
            binaryData = fileStore.binaryPreview(path, maxBytes = 2_000_000)
            binaryFailed = binaryData == null
            isLoading = false
            return
        }
        if (isPdfOrBinary) {
            isLoading = false
            return
        }
        val page = fileStore.contentPage(path, offset = 0, length = Int.MAX_VALUE)
        content = page.content
        totalBytes = page.totalBytes
        loadedBytes = page.content.toByteArray(Charsets.UTF_8).size
        isTruncated = page.isTruncated
        readFailed = false
        readFailureMessage = null
        if (page.content.isEmpty()) {
            val failure = (fileStore as? cn.zhupi.android.store.RemoteFileStore)?.textReadFailureMessage()
            if (failure != null) {
                readFailed = true
                readFailureMessage = failure
            }
        }
        isLoading = false
    }

    LaunchedEffect(path) { loadContent() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ZhupiBg)
            .statusBarsPadding(),
    ) {
        // 顶栏：返回 + 文件名 + 大小
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(ZhupiRadius.small)
                    .clickable(onClick = onBack),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = ZhupiText,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                    color = ZhupiText,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                Text(
                    text = size?.let { byteText(it.toInt()) }
                        ?: (totalBytes.takeIf { it > 0 }?.let { byteText(it) } ?: "—"),
                    style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    color = ZhupiText3,
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(ZhupiRadius.small)
                    .clickable {
                        val mention = ChatViewModel.buildFileMentionMarkdown(
                            path = path,
                            label = name,
                            isDirectory = false,
                            workspaceRoot = surface.workspace?.path,
                        )
                        if (onMentionToChat != null) {
                            onMentionToChat(mention)
                        } else {
                            clipboard.setText(AnnotatedString("$mention "))
                            android.widget.Toast.makeText(
                                context,
                                context.getString(R.string.files_copied_mention_fmt, name),
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                    .padding(ZhupiSpacing.sm)
                    .testTag("09-act-mention"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AlternateEmail,
                    contentDescription = stringResource(R.string.files_mention_to_chat),
                    tint = ZhupiAccent,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (!isImage && content.isNotEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable {
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, name)
                                putExtra(Intent.EXTRA_TEXT, content)
                            }
                            context.startActivity(Intent.createChooser(sendIntent, name))
                        }
                        .padding(ZhupiSpacing.sm)
                        .testTag("09-act-share"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = stringResource(R.string.files_cd_share),
                        tint = ZhupiAccent,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        // 文本文件两段切换（预览/源码）；图片与 PDF/二进制不分段（iOS ZSegmentedPicker 对位）
        if (!isImage && !isPdfOrBinary) {
            ZhupiSegmentedPicker(
                options = listOf(
                    0 to stringResource(R.string.preview_seg_preview),
                    1 to stringResource(R.string.preview_seg_source),
                ),
                selected = segment,
                onSelect = { segment = it },
                tagPrefix = "09-seg",
                modifier = Modifier.padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xs),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(ZhupiSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.md),
        ) {
            when {
                isLoading -> Text(
                    text = stringResource(R.string.preview_loading_file),
                    style = TextStyle(fontSize = 13.sp),
                    color = ZhupiText3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = ZhupiSpacing.offsetLg)
                        .testTag("09-loading-file"),
                    textAlign = TextAlign.Center,
                )

                isImage -> {
                    val data = binaryData
                    if (data != null) {
                        val bitmap = remember(data) {
                            android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size)
                        }
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = name,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ZhupiRadius.medium)
                                    .testTag("09-binary-image"),
                            )
                        } else {
                            BinaryFallbackText(failed = true)
                        }
                        Text(
                            text = stringResource(R.string.preview_image_note, byteText(data.size)),
                            style = TextStyle(fontSize = 11.sp),
                            color = ZhupiText3,
                        )
                    } else {
                        BinaryFallbackText(failed = binaryFailed)
                    }
                }

                isPdfOrBinary -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ZhupiRadius.medium)
                            .background(ZhupiBgCard)
                            .padding(ZhupiSpacing.lg)
                            .testTag("09-binary-unsupported"),
                        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    ) {
                        Text(
                            text = if (ext == "pdf") stringResource(R.string.files_preview_pdf)
                            else stringResource(R.string.files_preview_binary),
                            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                            color = ZhupiText,
                        )
                        Text(
                            text = stringResource(R.string.files_preview_desktop_fmt, name),
                            style = TextStyle(fontSize = 12.sp),
                            color = ZhupiText3,
                        )
                    }
                }

                readFailed -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.medium)
                        .background(ZhupiBgCard)
                        .padding(ZhupiSpacing.md)
                        .testTag("09-read-failed"),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    Text(
                        text = stringResource(R.string.preview_read_failed),
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                        color = ZhupiText,
                    )
                    Text(
                        text = readFailureMessage
                            ?: stringResource(R.string.preview_read_failed_detail),
                        style = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
                        color = ZhupiText3,
                    )
                    Text(
                        text = stringResource(R.string.files_action_retry),
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                        color = ZhupiAccent,
                        modifier = Modifier
                            .clickable {
                                scope.launch {
                                    isLoading = true
                                    loadContent()
                                }
                            }
                            .padding(ZhupiSpacing.xs)
                            .testTag("09-act-retry-content"),
                    )
                }

                segment == 0 -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.medium)
                        .background(ZhupiBgCard)
                        .padding(ZhupiSpacing.md),
                ) {
                    if (isMarkdown) {
                        MarkdownText(text = content, modifier = Modifier.fillMaxWidth())
                    } else {
                        val previewSp = cn.zhupi.android.app.ui.theme.CodePreviewScale.fixedSp(previewSettings.fontSizePx)
                        val previewLineHeight = cn.zhupi.android.app.ui.theme.CodePreviewScale.fixedSp(previewSettings.fontSizePx + 6)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (previewSettings.wrapLongLines) Modifier
                                    else Modifier.horizontalScroll(rememberScrollState()),
                                ),
                        ) {
                            Text(
                                text = content,
                                style = TextStyle(
                                    fontSize = previewSp,
                                    lineHeight = previewLineHeight,
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = ZhupiText,
                                softWrap = previewSettings.wrapLongLines,
                            )
                        }
                    }
                }

                else -> {
                    // G42 残面：源码段顶三键行内控制（字号循环 12→20→12 / 行号 / 换行）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = ZhupiSpacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${previewSettings.fontSizePx}px",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = ZhupiText2,
                            modifier = Modifier
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgInput)
                                .clickable {
                                    updatePreviewSettings(
                                        previewSettings.copy(
                                            fontSizePx = if (previewSettings.fontSizePx >= 20) 12 else previewSettings.fontSizePx + 1,
                                        ),
                                    )
                                }
                                .padding(horizontal = ZhupiSpacing.xs, vertical = ZhupiSpacing.xxs)
                                .testTag("09-font-size-cycle"),
                        )
                        Text(
                            text = if (previewSettings.showLineNumbers) stringResource(R.string.files_linenums_on)
                            else stringResource(R.string.files_linenums_off),
                            fontSize = 11.sp,
                            color = if (previewSettings.showLineNumbers) ZhupiAccent else ZhupiText3,
                            modifier = Modifier
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgInput)
                                .clickable {
                                    updatePreviewSettings(
                                        previewSettings.copy(
                                            showLineNumbers = !previewSettings.showLineNumbers,
                                        ),
                                    )
                                }
                                .padding(horizontal = ZhupiSpacing.xs, vertical = ZhupiSpacing.xxs)
                                .testTag("09-line-numbers-toggle"),
                        )
                        Text(
                            text = if (previewSettings.wrapLongLines) stringResource(R.string.files_wrap_on)
                            else stringResource(R.string.files_wrap_off),
                            fontSize = 11.sp,
                            color = if (previewSettings.wrapLongLines) ZhupiAccent else ZhupiText3,
                            modifier = Modifier
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgInput)
                                .clickable {
                                    updatePreviewSettings(
                                        previewSettings.copy(
                                            wrapLongLines = !previewSettings.wrapLongLines,
                                        ),
                                    )
                                }
                                .padding(horizontal = ZhupiSpacing.xs, vertical = ZhupiSpacing.xxs)
                                .testTag("09-wrap-toggle"),
                        )
                    }
                    // 源码视图：等宽 + 行号（F9：横滚提升到容器层，禁止逐行各自独立横滚）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ZhupiRadius.medium)
                            .background(ZhupiBgCode)
                            .then(
                                if (previewSettings.wrapLongLines) {
                                    Modifier.padding(ZhupiSpacing.md)
                                } else {
                                    Modifier
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.md)
                                },
                            )
                            .testTag("09-source"),
                    ) {
                        val sourceSp = cn.zhupi.android.app.ui.theme.CodePreviewScale.fixedSp(previewSettings.fontSizePx)
                        val lineNumSp = cn.zhupi.android.app.ui.theme.CodePreviewScale.fixedSp((previewSettings.fontSizePx - 1).coerceAtLeast(10))
                        content.split("\n").forEachIndexed { index, line ->
                            Row(horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.md)) {
                                if (previewSettings.showLineNumbers) {
                                    Text(
                                        text = "${index + 1}",
                                        style = TextStyle(fontSize = lineNumSp, fontFamily = FontFamily.Monospace),
                                        color = ZhupiText3,
                                        modifier = Modifier.width(32.dp),
                                    )
                                }
                                Text(
                                    text = line.ifEmpty { " " },
                                    style = TextStyle(
                                        fontSize = sourceSp,
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = ZhupiText2,
                                    maxLines = if (previewSettings.wrapLongLines) Int.MAX_VALUE else 1,
                                    softWrap = previewSettings.wrapLongLines,
                                )
                            }
                        }
                    }
                }
            }
            // 「已截断 · 加载更多」：追加调用 offset=已读字节数（iOS loadMoreButton :663-693 直译）
            if (!isLoading && !isImage && !isPdfOrBinary && !readFailed && isTruncated) {
                Text(
                    text = if (isLoadingMore) {
                        stringResource(R.string.preview_loading_more)
                    } else {
                        stringResource(R.string.preview_load_more, loadedBytes, totalBytes)
                    },
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    color = ZhupiAccent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.small)
                        .background(ZhupiBgInput)
                        .clickable(enabled = !isLoadingMore) {
                            scope.launch {
                                isLoadingMore = true
                                val page = fileStore.contentPage(path, offset = loadedBytes, length = Int.MAX_VALUE)
                                content += page.content
                                loadedBytes += page.content.toByteArray(Charsets.UTF_8).size
                                totalBytes = maxOf(totalBytes, page.totalBytes)
                                isTruncated = loadedBytes < totalBytes
                                isLoadingMore = false
                            }
                        }
                        .padding(vertical = ZhupiSpacing.md)
                        .testTag("09-act-load-more"),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun BinaryFallbackText(failed: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .padding(ZhupiSpacing.md)
            .testTag("09-binary-fallback"),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Text(text = "🖼", fontSize = 20.sp, color = ZhupiText3)
        Text(
            text = stringResource(
                if (failed) R.string.preview_binary_unsupported else R.string.preview_loading_file,
            ),
            style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
            color = ZhupiText2,
        )
    }
}
