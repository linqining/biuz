package cn.zhupi.android.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import cn.zhupi.android.app.ui.components.ZhupiSearchField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBlue
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.protocol.FileNode
import cn.zhupi.android.store.PluginCatalogEntry
import kotlinx.coroutines.delay

/**
 * G15 @ 提及候选面板（web promptInputTriggers @ 触发的触屏对位，2026-11-25 与
 * iOS ReferenceFilePickerSheet 同构）：符号自动触发需键盘游标监听——触屏以显式入口
 * + 候选面板承载同一语义，点选把 `@"path" ` 插回 composer 草稿（宿主 updateDraft）。
 * 检索 = 连接态 file.searchWorkspaceFiles 服务端（400ms 防抖，CommandCenter 同窗）；
 * 空结果态如实。
 * 2026-11-26 插件面（web @ 面板 plugins 分组对位【实证·上游仓 mentionPanelRouting.ts:6-11
 * CONTEXT_GROUP_ORDER 首组 plugins】）：scope 两 tab 文件/插件；插件 = zcode-agent
 * getPluginReferenceCatalog（enabled 且无同名冲突——冲突项上游禁选 fail closed 同规），
 * 点选插 `[@名称](plugin://pluginId) `（身份只在 destination【mentionMarkdown.ts
 * buildPluginMentionMarkdown】）。whiteboards/extensions 无移动数据源，如实不做。
 */
@Composable
fun MentionPickerScreen(
    session: AppSession,
    onBack: () -> Unit,
    onPick: (FileNode) -> Unit,
    onPickPlugin: (PluginCatalogEntry) -> Unit = {},
) {
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val fileStore = surface.file

    var scope by remember { mutableStateOf("files") } // files | plugins
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<FileNode>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var plugins by remember { mutableStateOf<List<PluginCatalogEntry>>(emptyList()) }
    var pluginsLoading by remember { mutableStateOf(false) }

    LaunchedEffect(query, surface.epoch) {
        if (scope != "files") return@LaunchedEffect
        val trimmed = query.trim()
        searching = true
        if (trimmed.isEmpty()) {
            val hits = runCatching { fileStore.searchFiles("", limit = 25) }.getOrDefault(emptyList())
            if (hits.isNotEmpty()) {
                results = hits
            } else {
                val tree = runCatching { fileStore.fileTree() }.getOrDefault(emptyList())
                val flat = ArrayList<FileNode>()
                fun collect(items: List<FileNode>) {
                    for (node in items) {
                        if (!node.isDirectory) flat.add(node)
                        node.children?.let(::collect)
                        if (flat.size >= 25) return
                    }
                }
                collect(tree)
                results = flat
            }
            searching = false
            return@LaunchedEffect
        }
        delay(400)
        results = runCatching { fileStore.searchFiles(trimmed, limit = 50) }
            .getOrDefault(emptyList())
        searching = false
    }

    // 插件候选：进入插件 tab 拉一次 catalog（草稿语境=workspace 当前 catalog），query 本地过滤
    LaunchedEffect(scope, surface.epoch) {
        if (scope != "plugins") return@LaunchedEffect
        pluginsLoading = true
        plugins = runCatching { surface.conversation.pluginCatalog() }.getOrDefault(emptyList())
        pluginsLoading = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ZhupiBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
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
                    .testTag("15-act-back"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = ZhupiText,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = if (scope == "plugins") {
                    stringResource(R.string.mention_scope_plugins)
                } else {
                    stringResource(R.string.mention_reference_file)
                },
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiText,
                modifier = Modifier.weight(1f),
            )
        }

        // scope 两 tab（文件/插件——web @ 面板 plugins 分组的触屏对位；小程序 mention
        // 浮层 scope tabs 同构交互）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            MentionScopeTab(
                label = stringResource(R.string.mention_scope_files),
                selected = scope == "files",
                tag = "15-tab-files",
                onClick = { scope = "files" },
            )
            MentionScopeTab(
                label = stringResource(R.string.mention_scope_plugins),
                selected = scope == "plugins",
                tag = "15-tab-plugins",
                onClick = { scope = "plugins" },
            )
        }

        ZhupiSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = if (scope == "plugins") {
                stringResource(R.string.mention_scope_plugins)
            } else {
                stringResource(R.string.mention_search_files_hint)
            },
            inputTag = "15-search",
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
        )

        val filteredPlugins = if (query.isBlank()) {
            plugins
        } else {
            val q = query.trim().lowercase()
            plugins.filter {
                it.name.lowercase().contains(q) || it.pluginId.lowercase().contains(q)
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.md),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
        ) {
            if (scope == "plugins") {
                if (pluginsLoading) {
                    item(key = "15-plugins-loading") {
                        Text(
                            text = stringResource(R.string.trigger_loading),
                            fontSize = 12.sp,
                            color = ZhupiText3,
                            modifier = Modifier
                                .padding(vertical = ZhupiSpacing.offsetLg)
                                .testTag("15-plugins-loading"),
                        )
                    }
                } else if (filteredPlugins.isEmpty()) {
                    item(key = "15-plugins-empty") {
                        Text(
                            text = stringResource(R.string.mention_plugins_empty),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiText,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = ZhupiSpacing.offsetLg)
                                .testTag("15-plugins-empty"),
                        )
                    }
                } else {
                    items(filteredPlugins.size, key = { "15-plugin-${filteredPlugins[it].pluginId}" }) { index ->
                        val entry = filteredPlugins[index]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ZhupiRadius.small)
                                .background(ZhupiBgCard)
                                .clickable { onPickPlugin(entry) }
                                .padding(ZhupiSpacing.sm)
                                .testTag("15-plugin-row-$index"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                        ) {
                            Text(
                                text = "🧩",
                                fontSize = 13.sp,
                            )
                            Column {
                                Text(
                                    text = entry.name,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = ZhupiText,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = entry.description.ifBlank { entry.pluginId },
                                    fontSize = 10.sp,
                                    color = ZhupiText3,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            } else if (searching) {
                item(key = "15-searching") {
                    Text(
                        text = stringResource(R.string.trigger_loading),
                        fontSize = 12.sp,
                        color = ZhupiText3,
                        modifier = Modifier
                            .padding(vertical = ZhupiSpacing.offsetLg)
                            .testTag("15-searching"),
                    )
                }
            } else if (results.isEmpty()) {
                item(key = "15-empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = ZhupiSpacing.offsetLg),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(R.string.mention_no_match),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiText,
                        )
                        Spacer(Modifier.height(ZhupiSpacing.xs))
                        Text(
                            text = stringResource(R.string.mention_no_match_hint),
                            fontSize = 11.sp,
                            color = ZhupiText3,
                        )
                    }
                }
            } else {
                items(results.size, key = { "15-row-${results[it].id}" }) { index ->
                    val node = results[index]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ZhupiRadius.small)
                            .background(ZhupiBgCard)
                            .clickable { onPick(node) }
                            .padding(ZhupiSpacing.sm)
                            .testTag("15-row-$index"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                    ) {
                        Icon(
                            imageVector = if (node.isDirectory) Icons.Outlined.Folder else Icons.AutoMirrored.Outlined.InsertDriveFile,
                            contentDescription = null,
                            tint = if (node.isDirectory) ZhupiBlue else ZhupiText3,
                            modifier = Modifier.size(16.dp),
                        )
                        Column {
                            Text(
                                text = node.name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = ZhupiText,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Text(
                                text = node.path,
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

/** 提及面板 scope tab（胶囊选中态；选中 = 朱磦描边 + 淡底，未选 = 卡面）。 */
@Composable
private fun MentionScopeTab(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        color = if (selected) ZhupiOnAccent else ZhupiText,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) ZhupiAccent else ZhupiBgInput)
            .clickable { onClick() }
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs)
            .testTag(tag),
    )
}
