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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.components.ZhupiEmptyState
import cn.zhupi.android.app.ui.components.ZhupiInlineNotice
import cn.zhupi.android.app.ui.components.ZhupiLoadingState
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiOrange
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.connection.HookGroup
import cn.zhupi.android.connection.HookRow
import cn.zhupi.android.connection.HooksError
import cn.zhupi.android.connection.HooksSnapshot
import cn.zhupi.android.connection.loadHooks
import cn.zhupi.android.connection.saveHooks
import cn.zhupi.android.protocol.JSONValue
import kotlinx.coroutines.launch

/**
 * 屏 024 · 钩子——iOS/Android 双端新增的只读清单（web HooksSection 的移动对位）。
 *
 * 数据面：`hooks.loadHooks` {workspacePath, workspaceIdentity?, scope:"all"}
 * 【实证·上游仓 hooks.ts:10-21】。分组 = web HooksList 三组口径：已安装（zcode
 * 可编辑）/ 插件 / 旧版；行展示 event · matcher · 运行方式 · 命令摘要；
 * trust 徽标按 requiresWorkspaceHookTrust（workspaceHook 在场且非 trusted_persistent）。
 * 只读：saveHooks/grantWorkspaceHookTrust 写面 gate 拦截（第一波不接，登记 backlog）。
 */
@Composable
fun HooksScreen(
    session: AppSession,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var snapshot by remember { mutableStateOf<HooksSnapshot?>(null) }
    var notConnected by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    // 写面波次②：启停/删除（saveHooks 整表覆盖，gate 已放行；失败 reload 回弹 + 原文上屏）
    var actionNotice by remember { mutableStateOf<String?>(null) }
    var actionNoticeIsError by remember { mutableStateOf(false) }
    var busyHookId by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<HookRow?>(null) }

    suspend fun reload() {
        loading = true
        failure = null
        notConnected = false
        try {
            val workspace = session.storeSurface.value.workspace
            snapshot = session.loadHooks(workspace?.path, workspace?.workspaceIdentity)
        } catch (e: HooksError.NotConnected) {
            notConnected = true
            snapshot = null
        } catch (e: HooksError.Failed) {
            failure = e.message
        } catch (e: Throwable) {
            failure = e.message ?: e::class.simpleName ?: ""
        } finally {
            loading = false
        }
    }

    val mode by session.mode.collectAsStateWithLifecycle()
    val connected = mode is AppSession.Mode.Connected
    LaunchedEffect(connected) { if (connected) reload() }

    val workspace = session.storeSurface.value.workspace
    // 操作提示文案在回调内拼装（回调不可调 stringResource）——经 appContext.getString
    val appContext = androidx.compose.ui.platform.LocalContext.current
    fun persist(mutated: List<HookRow>, successText: String) {
        if (busyHookId != null) return
        scope.launch {
            val snapshot = snapshot
            if (snapshot == null) {
                busyHookId = null
                return@launch
            }
            busyHookId = successText
            val error = session.saveHooks(workspace?.path, workspace?.workspaceIdentity, mutated)
            busyHookId = null
            actionNotice = error ?: successText
            actionNoticeIsError = error != null
            if (error != null) reload()
        }
    }

    SettingsPageScaffold(
        title = stringResource(R.string.hooks_title),
        onBack = onBack,
    ) {
        HorizontalDivider(color = ZhupiBorder)

        when {
            notConnected -> ZhupiEmptyState(
                title = stringResource(R.string.desktop_not_connected),
                hint = stringResource(R.string.hooks_not_connected_hint),
                modifier = Modifier.testTag("24-not-connected"),
            )

            loading && snapshot == null -> ZhupiLoadingState(
                text = stringResource(R.string.hooks_loading),
                tag = "24-loading",
            )

            failure != null && snapshot == null -> Column(
                modifier = Modifier.fillMaxWidth().padding(ZhupiSpacing.md),
            ) {
                ZhupiInlineNotice(
                    message = stringResource(R.string.desktop_load_failed) + " · " + failure,
                    onRetry = { scope.launch { reload() } },
                    tag = "24-load-error",
                )
            }

            (snapshot?.hooks?.isEmpty() ?: true) -> ZhupiEmptyState(
                title = stringResource(R.string.hooks_none),
                hint = stringResource(R.string.hooks_none_hint),
                modifier = Modifier.testTag("24-empty"),
            )

            else -> {
                val hooks = snapshot?.hooks.orEmpty()
                if (actionNotice != null) {
                    ZhupiInlineNotice(
                        message = actionNotice.orEmpty(),
                        kind = if (actionNoticeIsError) cn.zhupi.android.app.ui.components.ZhupiNoticeKind.Error
                        else cn.zhupi.android.app.ui.components.ZhupiNoticeKind.Info,
                        modifier = Modifier.padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
                        tag = "24-action-notice",
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = ZhupiSpacing.md, end = ZhupiSpacing.md,
                        top = ZhupiSpacing.sm, bottom = ZhupiSpacing.xl,
                    ),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    item {
                        Text(
                            text = pluralStringResource(
                                if (snapshot?.hooksEnabled == true) {
                                    R.plurals.hooks_summary_enabled_pl
                                } else {
                                    R.plurals.hooks_summary_disabled_pl
                                },
                                hooks.size,
                                hooks.size,
                            ),
                            fontSize = 11.sp,
                            color = ZhupiText3,
                            modifier = Modifier.padding(horizontal = ZhupiSpacing.xxs).testTag("24-summary"),
                        )
                    }
                    listOf(
                        HookGroup.installed to R.string.hooks_group_installed,
                        HookGroup.plugin to R.string.hooks_group_plugin,
                        HookGroup.legacy to R.string.hooks_group_legacy,
                    ).forEach { (group, labelRes) ->
                        val groupHooks = hooks.filter { it.group == group }
                        if (groupHooks.isEmpty()) return@forEach
                        item(key = "group-$group") {
                            Text(
                                text = stringResource(labelRes, groupHooks.size),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ZhupiText3,
                                modifier = Modifier.padding(top = ZhupiSpacing.xs),
                            )
                        }
                        items(groupHooks, key = { "${group.name}-${it.id}" }) { hook ->
                            HookRowView(
                                hook = hook,
                                busy = busyHookId == hook.id,
                                onToggle = { newValue ->
                                    val mutated = hooks.map {
                                        if (it.id == hook.id) {
                                            HookRow(
                                                id = it.id, event = it.event, matcher = it.matcher,
                                                type = it.type, command = it.command, args = it.args,
                                                enabled = newValue, editable = it.editable,
                                                source = it.source, scope = it.scope,
                                                trustState = it.trustState,
                                                raw = it.raw?.let { r -> toggleRawEnabled(r, newValue) },
                                            )
                                        } else {
                                            it
                                        }
                                    }
                                    persist(
                                        mutated,
                                        appContext.getString(
                                            if (newValue) R.string.hooks_enabled_fmt else R.string.hooks_disabled_fmt,
                                            hook.event,
                                        ),
                                    )
                                },
                                onDelete = { pendingDelete = hook },
                            )
                        }
                    }
                }
            }
        }
    }

    // 删除确认（saveHooks 整表覆盖 = 数组过滤后保存，web handleDelete 同语义）
    pendingDelete?.let { hook ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.hooks_delete_title)) },
            text = { Text(stringResource(R.string.hooks_delete_message, hook.event)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val target = hook
                    pendingDelete = null
                    val snapshotHooks = snapshot?.hooks.orEmpty()
                    persist(
                        snapshotHooks.filter { it.id != target.id },
                        appContext.getString(R.string.hooks_deleted_fmt, target.event),
                    )
                }) { Text(stringResource(R.string.projects_remove_confirm)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.desktop_act_cancel))
                }
            },
        )
    }
}

/** raw 条目的 enabled 原位翻转（saveHooks 整表回传用，其余字段不动）。 */
private fun toggleRawEnabled(raw: JSONValue, enabled: Boolean): JSONValue {
    val fields = LinkedHashMap(raw.objectValue ?: emptyMap())
    fields["enabled"] = JSONValue.Bool(enabled)
    return JSONValue.Obj(fields)
}

@Composable
private fun HookRowView(
    hook: HookRow,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md)
            .testTag("24-row-${hook.id}"),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = hook.event,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            hook.matcher?.takeIf { it.isNotEmpty() }?.let { matcher ->
                Text(
                    text = " · $matcher",
                    fontSize = 11.sp,
                    color = ZhupiText3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (hook.group == HookGroup.installed) {
                // 已安装钩子：启停开关 + 长按删除（写面波次②；legacy/plugin 只读——
                // 桌面侧 saveHooks 过滤不落非 zcode 条目，UI 不给入口）
                if (busy) {
                    androidx.compose.material3.CircularProgressIndicator(
                        modifier = Modifier.padding(start = ZhupiSpacing.sm).size(16.dp),
                        strokeWidth = 2.dp,
                        color = ZhupiAccent,
                    )
                } else {
                    androidx.compose.material3.Switch(
                        checked = hook.enabled,
                        onCheckedChange = { onToggle(it) },
                        colors = androidx.compose.material3.SwitchDefaults.colors(
                            checkedThumbColor = cn.zhupi.android.app.ui.theme.ZhupiOnAccent,
                            checkedTrackColor = ZhupiAccent,
                        ),
                        modifier = Modifier.padding(start = ZhupiSpacing.sm).testTag("24-toggle-${hook.id}"),
                    )
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        tint = cn.zhupi.android.app.ui.theme.ZhupiRed,
                        modifier = Modifier
                            .clip(ZhupiRadius.small)
                            .clickable { onDelete() }
                            .padding(horizontal = ZhupiSpacing.tiny, vertical = ZhupiSpacing.xs)
                            .size(18.dp)
                            .testTag("24-delete-${hook.id}"),
                    )
                }
            } else {
                Text(
                    text = stringResource(
                        if (hook.enabled) R.string.automation_enabled else R.string.automation_disabled,
                    ),
                    fontSize = 10.sp,
                    color = if (hook.enabled) ZhupiAccent else ZhupiText3,
                    modifier = Modifier.padding(start = ZhupiSpacing.sm),
                )
            }
        }
        Text(
            text = hook.command.ifEmpty { stringResource(R.string.hooks_no_command) },
            fontSize = 11.sp,
            color = ZhupiText3,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(
                    if (hook.type == "process") R.string.hooks_type_process else R.string.hooks_type_command,
                ),
                fontSize = 10.sp,
                color = ZhupiText3,
            )
            if (hook.needsTrust) {
                Text(
                    text = stringResource(R.string.hooks_needs_trust),
                    fontSize = 10.sp,
                    color = ZhupiOrange,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}
