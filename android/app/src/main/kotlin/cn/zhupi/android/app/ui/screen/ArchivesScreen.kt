package cn.zhupi.android.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import cn.zhupi.android.app.ui.components.ZhupiSearchField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.components.ZhupiEmptyState
import cn.zhupi.android.app.ui.components.ZhupiInlineNotice
import cn.zhupi.android.app.ui.components.ZhupiLoadingState
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.protocol.Conversation
import kotlinx.coroutines.launch

/**
 * 019 · 归档管理（`/remote/v4#settings/archives`）—— 文案对齐 web
 * `packages/ui/src/i18n/locales/zh-CN.ts:10-40`（`archives.*`）。
 *
 * 数据面：`archivedConversations()`（连接态 listArchivedTasks 只读拉取）；
 * 写面：`setArchived(false)` 取消归档、`deleteTask` 删除——失败原文上屏，不做本地假成功。
 * web 的「全部删除/全部取消归档」在移动端降为逐条 + 顶部两个批量项（确认弹层同款措辞）。
 */
@Composable
fun ArchivesScreen(
    session: AppSession,
    onBack: () -> Unit,
    onOpenConversation: (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val mode by session.mode.collectAsStateWithLifecycle()
    val store = surface.conversation
    // 未连接态不得显示「暂无归档会话」（会读成「桌面没有归档」——如实区分，§5-12）
    val connected = mode is AppSession.Mode.Connected || mode is AppSession.Mode.Connecting
    // 已连接但会话索引一行都没有 = v4 握手未完成（与 P-023 看门狗同判据）：
    // 此时「暂无归档会话」是误导，改走「暂未返回会话列表 · 点按重试」
    var indexEmpty by remember { mutableStateOf(false) }
    LaunchedEffect(connected, surface.epoch) {
        indexEmpty = connected && runCatching {
            surface.sessionsIndex?.currentConversations()?.isEmpty() ?: true
        }.getOrDefault(false)
    }

    var loading by remember { mutableStateOf(true) }
    var items by remember { mutableStateOf<List<Conversation>>(emptyList()) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<Conversation?>(null) }
    var deleteAllConfirm by remember { mutableStateOf(false) }
    suspend fun reload() {
        loading = true
        val result = runCatching { store.archivedConversations() }
        loading = false
        result.onSuccess {
            items = it
            loadError = null
        }.onFailure {
            loadError = it.message ?: it::class.simpleName ?: ""
        }
    }

    LaunchedEffect(store) { reload() }

    // 协程内不可调 stringResource（@Composable）——带参结果文案经 appContext.getString
    //（同一词表 sessions_archived_delete_done_fmt；SessionsScreen 同法）
    val appContext = androidx.compose.ui.platform.LocalContext.current

    val filtered = remember(items, query) {
        val key = query.trim()
        if (key.isEmpty()) items
        else items.filter { it.title.contains(key, ignoreCase = true) }
    }

    SettingsPageScaffold(
        title = stringResource(R.string.archives_title),
        onBack = onBack,
        trailing = if (items.isNotEmpty()) {
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.archives_unarchive_all),
                        fontSize = 12.sp,
                        color = ZhupiText3,
                        modifier = Modifier
                            .clip(ZhupiRadius.small)
                            .clickable {
                                scope.launch {
                                    actionError = null
                                    var failed = 0
                                    var lastFailure = ""
                                    items.forEach { item ->
                                        runCatching { store.setArchived(false, item.id) }
                                        val failure = store.lastArchiveFailureText()
                                        if (failure.isNotEmpty()) {
                                            failed += 1
                                            lastFailure = failure
                                        }
                                    }
                                    if (failed > 0) {
                                        actionError = appContext.resources.getQuantityString(
                                            R.plurals.archives_unarchive_fail_fmt_pl,
                                            failed,
                                            failed,
                                            lastFailure,
                                        )
                                    }
                                    reload()
                                }
                            }
                            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                            .testTag("19-unarchive-all"),
                    )
                    Text(
                        text = stringResource(R.string.archives_delete_all),
                        fontSize = 12.sp,
                        color = ZhupiRed,
                        modifier = Modifier
                            .clip(ZhupiRadius.small)
                            .clickable { deleteAllConfirm = true }
                            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                            .testTag("19-delete-all"),
                    )
                }
            }
        } else {
            null
        },
    ) {
        androidx.compose.material3.HorizontalDivider(color = ZhupiBorder)

        ZhupiSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = stringResource(R.string.archives_search),
            inputTag = "19-search",
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
        )

        actionError?.let {
            ZhupiInlineNotice(message = it, modifier = Modifier.padding(horizontal = ZhupiSpacing.md))
        }

        when {
            loading && items.isEmpty() -> ZhupiLoadingState(text = stringResource(R.string.archives_loading))

            loadError != null && items.isEmpty() -> Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = ZhupiSpacing.md),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                ZhupiInlineNotice(
                    message = stringResource(R.string.archives_load_failed) + " · " + loadError,
                    onRetry = { scope.launch { reload() } },
                    tag = "19-load-error",
                )
            }

            filtered.isEmpty() -> ZhupiEmptyState(
                title = when {
                    !connected -> stringResource(R.string.archives_not_connected)
                    indexEmpty && query.isBlank() -> stringResource(R.string.archives_index_pending)
                    query.isNotBlank() -> stringResource(R.string.archives_no_results)
                    else -> stringResource(R.string.archives_empty)
                },
                hint = when {
                    !connected -> stringResource(R.string.archives_not_connected_hint)
                    indexEmpty && query.isBlank() -> stringResource(R.string.archives_index_pending_hint)
                    else -> stringResource(R.string.archives_empty_hint)
                },
                action = if (indexEmpty) {
                    {
                        TextButton(onClick = { scope.launch { reload() } }) {
                            Text(stringResource(R.string.archives_retry))
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.testTag("19-empty"),
            )

            else -> LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = ZhupiSpacing.md,
                    end = ZhupiSpacing.md,
                    bottom = ZhupiSpacing.xl,
                ),
            ) {
                items(filtered, key = { it.id }) { item ->
                    ArchivedRow(
                        item = item,
                        busy = busyId == item.id,
                        onOpen = { onOpenConversation(item.id) },
                        onUnarchive = {
                            scope.launch {
                                busyId = item.id
                                actionError = null
                                runCatching { store.setArchived(false, item.id) }
                                val failure = store.lastArchiveFailureText()
                                busyId = null
                                if (failure.isNotEmpty()) actionError = failure else reload()
                            }
                        },
                        onDelete = { deleteTarget = item },
                    )
                }
            }
        }
    }

    val deleteFailedText = stringResource(R.string.archives_delete_failed)
    fun deleteAllResultText(deleted: Int, failed: Int, skipped: Int): String =
        appContext.getString(R.string.sessions_archived_delete_done_fmt, deleted, failed, skipped)
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.archives_delete_title, 1)) },
            text = { Text(stringResource(R.string.archives_delete_description)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        busyId = target.id
                        actionError = null
                        // F5：归档项必须走 zcode-task.deleteArchivedTasks（deleteTask 对已归档任务必报 sessionNotFound）
                        val result = runCatching {
                            store.deleteArchivedTasks(listOf(target.id))
                        }.getOrNull()
                        val ok = result != null && target.id in result.deletedTaskIds
                        busyId = null
                        if (!ok) {
                            actionError = store.lastTaskWriteFailureText().ifEmpty { deleteFailedText }
                        } else {
                            reload()
                        }
                    }
                }) { Text(stringResource(R.string.archives_delete), color = ZhupiRed) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (deleteAllConfirm) {
        // F5：「全部删除」以全量 items 为对象，避免因搜索过滤导致只删子集
        val allArchivedSnapshot = items
        AlertDialog(
            onDismissRequest = { deleteAllConfirm = false },
            title = { Text(stringResource(R.string.archives_delete_title, allArchivedSnapshot.size)) },
            text = { Text(stringResource(R.string.archives_delete_description)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteAllConfirm = false
                    scope.launch {
                        actionError = null
                        // G43 / F5：deleteArchivedTasks 批量 RPC（按各任务归属工作区分块）
                        val result = runCatching {
                            store.deleteArchivedTasks(allArchivedSnapshot.map { it.id })
                        }.getOrNull()
                        if (result == null) {
                            // 结果行与 SessionsScreen「全部删除」同词表（stringResource；
                            // 裸中文直出在 en locale 破损——R5 复检修正）
                            actionError = deleteFailedText
                        } else {
                            val failed = result.failedTaskIds.size
                            if (failed > 0 || result.skippedTaskIds.isNotEmpty()) {
                                actionError = deleteAllResultText(
                                    result.deletedTaskIds.size, failed, result.skippedTaskIds.size,
                                )
                            }
                        }
                        reload()
                    }
                }) { Text(stringResource(R.string.archives_delete), color = ZhupiRed) }
            },
            dismissButton = {
                TextButton(onClick = { deleteAllConfirm = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun ArchivedRow(
    item: Conversation,
    busy: Boolean,
    onOpen: () -> Unit,
    onUnarchive: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .clickable(enabled = !busy, onClick = onOpen)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = item.title,
            fontSize = 14.sp,
            color = ZhupiText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        item.summary?.takeIf { it.isNotBlank() }?.let {
            Text(
                text = it,
                fontSize = 12.sp,
                color = ZhupiText2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.md)) {
            Text(
                text = stringResource(R.string.archives_unarchive),
                fontSize = 12.sp,
                color = if (busy) ZhupiText3 else ZhupiText2,
                modifier = Modifier
                    .clip(ZhupiRadius.small)
                    .clickable(enabled = !busy, onClick = onUnarchive)
                    .padding(horizontal = ZhupiSpacing.xs, vertical = ZhupiSpacing.xxs)
                    .testTag("19-unarchive-${item.id}"),
            )
            Text(
                text = stringResource(R.string.archives_delete),
                fontSize = 12.sp,
                color = if (busy) ZhupiText3 else ZhupiRed,
                modifier = Modifier
                    .clip(ZhupiRadius.small)
                    .clickable(enabled = !busy, onClick = onDelete)
                    .padding(horizontal = ZhupiSpacing.xs, vertical = ZhupiSpacing.xxs)
                    .testTag("19-delete-${item.id}"),
            )
            if (busy) {
                Text(text = stringResource(R.string.archives_working), fontSize = 12.sp, color = ZhupiText3)
            }
        }
    }
}
