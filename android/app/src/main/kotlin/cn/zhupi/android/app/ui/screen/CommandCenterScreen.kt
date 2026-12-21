package cn.zhupi.android.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import cn.zhupi.android.app.ui.components.ZhupiSearchField
import androidx.compose.runtime.rememberCoroutineScope
import cn.zhupi.android.connection.AppSession
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import android.content.Context
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * G38 命令中心统一搜索（web CommandCenterDialog.tsx:754-1084 移动端同构，
 * 2026-11-25 与 iOS CommandCenterSheet 同构）：上游四 scope（all/commands">"/
 * conversations":" / files"@" 前缀 + tabs，:167-182）移动端三 scope（全部/会话/文件
 * ——命令 scope 由 composer 斜杠菜单承载）。检索面：会话/任务 = zcode-task
 * listTaskList `search`（store.searchSessions/searchTasks【实证·wire 已固化协议文档
 * §9.3】），文件 = store.searchFiles；历史 = SharedPreferences
 * `zcode-command-center-search-history:<wsKey>` limit 20（web
 * commandCenterSearchHistory.ts:9-10 同词面同上限）。400ms 防抖。
 */
private const val CMD_HISTORY_PREFIX = "zcode-command-center-search-history:"
private const val CMD_HISTORY_LIMIT = 20

private fun cmdHistoryKey(workspacePath: String?): String =
    CMD_HISTORY_PREFIX + (workspacePath ?: "none")

private fun cmdHistoryRead(context: Context, workspacePath: String?): List<Pair<String, String>> {
    val prefs = context.getSharedPreferences("zcode.command.center.v1", Context.MODE_PRIVATE)
    val raw = prefs.getString(cmdHistoryKey(workspacePath), null) ?: return emptyList()
    return raw.split("\n").mapNotNull { line ->
        val parts = line.split("|", limit = 2)
        if (parts.size == 2 && parts[1].isNotBlank()) parts[0] to parts[1] else null
    }
}

private fun cmdHistoryRecord(context: Context, workspacePath: String?, scope: String, query: String) {
    val prefs = context.getSharedPreferences("zcode.command.center.v1", Context.MODE_PRIVATE)
    val key = cmdHistoryKey(workspacePath)
    val existing = cmdHistoryRead(context, workspacePath).filter { it.first != scope || it.second != query }
    val updated = (listOf(scope to query) + existing).take(CMD_HISTORY_LIMIT)
    prefs.edit().putString(key, updated.joinToString("\n") { "${it.first}|${it.second}" }).apply()
}

private fun cmdHistoryClear(context: Context, workspacePath: String?) {
    context.getSharedPreferences("zcode.command.center.v1", Context.MODE_PRIVATE)
        .edit()
        .remove(cmdHistoryKey(workspacePath))
        .apply()
}

/** F6：解析 `@`（仅文件）/ `#`（仅会话）搜索前缀（无前缀回退当前 scope tab）。 */
internal fun parseCommandCenterQuery(raw: String, fallbackScope: String): Pair<String, String> {
    val trimmed = raw.trim()
    return when {
        trimmed.startsWith("@") -> "files" to trimmed.drop(1).trim()
        trimmed.startsWith("#") -> "conversations" to trimmed.drop(1).trim()
        else -> fallbackScope to trimmed
    }
}

@Composable
fun CommandCenterScreen(
    session: AppSession,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenFile: (cn.zhupi.android.protocol.FileNode) -> Unit = {},
) {
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wsPath = surface.workspace?.path

    var query by remember { mutableStateOf("") }
    var activeScope by remember { mutableStateOf("all") } // all | conversations | files
    var searching by remember { mutableStateOf(false) }
    var sessions by remember { mutableStateOf(listOf<cn.zhupi.android.protocol.Conversation>()) }
    var files by remember { mutableStateOf(listOf<cn.zhupi.android.protocol.FileNode>()) }
    var history by remember { mutableStateOf(cmdHistoryRead(context, wsPath)) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(query, activeScope, surface.epoch) {
        val (effectiveScope, term) = parseCommandCenterQuery(query, activeScope)
        val conversationStore = surface.conversation
        val fileStore = surface.file
        val wantSessions = effectiveScope == "all" || effectiveScope == "conversations"
        val wantFiles = effectiveScope == "all" || effectiveScope == "files"
        if (term.isEmpty()) {
            searching = true
            sessions = if (wantSessions) {
                runCatching { conversationStore.conversations().take(12) }.getOrDefault(emptyList())
            } else emptyList()
            files = if (wantFiles) {
                // F6：不调无意义的 searchFiles("")；直接展平深度有界的 fileTree() 取默认推荐文件
                val tree = runCatching { fileStore.fileTree() }.getOrDefault(emptyList())
                val flat = ArrayList<cn.zhupi.android.protocol.FileNode>()
                fun walk(list: List<cn.zhupi.android.protocol.FileNode>, depth: Int) {
                    if (depth >= 4 || flat.size >= 15) return
                    for (n in list) {
                        if (flat.size >= 15) return
                        if (!n.isDirectory) flat.add(n)
                        n.children?.let { walk(it, depth + 1) }
                    }
                }
                walk(tree, 0)
                flat
            } else emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(400) // web 防抖同款窗
        val s = if (wantSessions) {
            runCatching { conversationStore.searchSessions(term) }.getOrDefault(emptyList())
        } else emptyList()
        val f = if (wantFiles) {
            runCatching { fileStore.searchFiles(term, limit = 20) }.getOrDefault(emptyList())
        } else emptyList()
        sessions = s
        files = f
        searching = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ZhupiBg)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = ZhupiSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(ZhupiRadius.small)
                    .clickable { onBack() }
                    .testTag("38-act-back"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = ZhupiText,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = stringResource(R.string.chat_menu_command_center),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiText,
                modifier = Modifier.weight(1f),
            )
        }

        ZhupiSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = stringResource(R.string.chat_menu_command_center),
            inputTag = "38-search",
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.md),
        )

        // scope chips（全部/会话/文件）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            listOf(
                "all" to stringResource(R.string.sessions_source_all),
                "conversations" to stringResource(R.string.trigger_section_sessions),
                "files" to stringResource(R.string.files_title),
            ).forEach { (id, label) ->
                val selected = activeScope == id
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) ZhupiOnAccent else ZhupiText2,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (selected) ZhupiAccent else ZhupiBgInput)
                        .clickable { activeScope = id }
                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs)
                        .testTag("38-scope-$id"),
                )
            }
        }

        // 历史 chips（空 query 时呈现；web :368 scope 前缀同位）
        if (query.isEmpty() && history.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = ZhupiSpacing.md),
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                history.take(6).forEach { (scopeId, historyQuery) ->
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 36.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(ZhupiBgInput)
                            .clickable {
                                query = historyQuery
                                if (scopeId != "all") activeScope = scopeId
                            }
                            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                            .testTag("38-history"),
                    ) {
                        Text(
                            text = when (scopeId) {
                                "files" -> "@$historyQuery"
                                "conversations" -> "#$historyQuery"
                                else -> historyQuery
                            },
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = ZhupiText2,
                        )
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 36.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable {
                            cmdHistoryClear(context, wsPath)
                            history = emptyList()
                        }
                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                        .testTag("38-history-clear"),
                ) {
                    Text(
                        text = stringResource(R.string.whiteboard_clear),
                        fontSize = 11.sp,
                        color = ZhupiText3,
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.md),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
        ) {
            val trimmed = query.trim()
            if (searching) {
                item(key = "38-searching") {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp).testTag("38-searching"),
                        strokeWidth = 2.dp,
                    )
                }
            } else {
                if (activeScope == "all" || activeScope == "conversations") {
                    item(key = "hdr-sessions") {
                        Text(
                            text = if (trimmed.isEmpty()) stringResource(R.string.cmd_recent_sessions)
                            else stringResource(R.string.trigger_section_sessions),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiText3,
                        )
                    }
                    if (sessions.isEmpty()) {
                        item(key = "no-sessions") {
                            Text(stringResource(R.string.cmd_no_sessions), fontSize = 12.sp, color = ZhupiText3)
                        }
                    } else {
                        items(sessions.size, key = { "s-${sessions[it].id}" }) { index ->
                            val hit = sessions[index]
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ZhupiRadius.medium)
                                    .background(ZhupiBgCard)
                                    .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                                    .clickable {
                                        if (trimmed.isNotEmpty()) {
                                            cmdHistoryRecord(context, wsPath, activeScope, trimmed)
                                            history = cmdHistoryRead(context, wsPath)
                                        }
                                        onOpenChat(hit.id)
                                    }
                                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                                    .testTag("38-hit-session-${hit.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ChatBubbleOutline,
                                    contentDescription = null,
                                    tint = ZhupiText3,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = hit.title,
                                    fontSize = 13.sp,
                                    color = ZhupiText,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                hit.projectName?.let {
                                    Text(
                                        text = it,
                                        fontSize = 11.sp,
                                        color = ZhupiText3,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                if (activeScope == "all" || activeScope == "files") {
                    item(key = "hdr-files") {
                        Text(
                            text = if (trimmed.isEmpty()) stringResource(R.string.tree_title)
                            else stringResource(R.string.files_title),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiText3,
                        )
                    }
                    if (files.isEmpty()) {
                        item(key = "no-files") {
                            Text(stringResource(R.string.cmd_no_files), fontSize = 12.sp, color = ZhupiText3)
                        }
                    } else {
                        items(files.size, key = { "f-${files[it].id}" }) { index ->
                            val hit = files[index]
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ZhupiRadius.medium)
                                    .background(ZhupiBgCard)
                                    .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                                    .clickable {
                                        if (trimmed.isNotEmpty()) {
                                            cmdHistoryRecord(context, wsPath, activeScope, trimmed)
                                            history = cmdHistoryRead(context, wsPath)
                                        }
                                        onOpenFile(hit)
                                    }
                                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                                    .testTag("38-hit-file-${hit.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.InsertDriveFile,
                                    contentDescription = null,
                                    tint = ZhupiText3,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = hit.name,
                                    fontSize = 13.sp,
                                    color = ZhupiText,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = hit.path,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = ZhupiText3,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
