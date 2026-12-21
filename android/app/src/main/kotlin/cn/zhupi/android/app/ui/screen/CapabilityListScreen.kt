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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.components.ZhupiEmptyState
import cn.zhupi.android.app.ui.components.ZhupiInlineNotice
import cn.zhupi.android.app.ui.components.ZhupiCenteredState
import cn.zhupi.android.app.ui.components.ZhupiLoadingState
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiOnSeal
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiSeal
import cn.zhupi.android.connection.setWorkspaceMcpTrust
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.connection.CapabilityError
import cn.zhupi.android.connection.CapabilityKind
import cn.zhupi.android.connection.CapabilityRow
import cn.zhupi.android.connection.loadCapability
import kotlinx.coroutines.launch

/**
 * 设置页能力清单（记忆 / 技能 / MCP / 插件）—— iOS `RemoteCapabilityListPage` 的 Android 对位。
 *
 * 四态：未连接（引导，不是失败 U-7）/ 加载中 / 列表 / 读取失败 + 重试。
 * 只读：启停、卸载、安装等写面一律不接（移动端越界即失守）。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun CapabilityListScreen(
    session: AppSession,
    kind: CapabilityKind,
    onBack: () -> Unit,
    onOpenChat: ((String) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var loading by remember(kind) { mutableStateOf(true) }
    var rows by remember(kind) { mutableStateOf<List<CapabilityRow>>(emptyList()) }
    var notConnected by remember(kind) { mutableStateOf(false) }
    var failure by remember(kind) { mutableStateOf<String?>(null) }
    var mcpTrustTarget by remember(kind) { mutableStateOf<CapabilityRow?>(null) }
    var trustFailure by remember(kind) { mutableStateOf<String?>(null) }
    var detailTarget by remember(kind) { mutableStateOf<CapabilityRow?>(null) }
    // 回调内（协程 lambda）用到的文案在组合期解析
    val createFailText = stringResource(R.string.cap_skill_create_fail)
    val actionFailedText = stringResource(R.string.row_action_failed)
    var launchingSkillId by remember(kind) { mutableStateOf<String?>(null) }

    fun launchChatWithSkill(skillName: String) {
        if (onOpenChat == null || launchingSkillId != null) return
        launchingSkillId = skillName
        scope.launch {
            val surface = session.storeSurface.value
            val created = runCatching {
                surface.conversation.createConversation(
                    title = "",
                    directory = surface.workspace?.path.orEmpty(),
                    executor = cn.zhupi.android.protocol.ExecutorKind.pairedMac,
                    modelSelection = null,
                )
            }.getOrNull()
            launchingSkillId = null
            if (created != null && created.id.isNotBlank()) {
                cn.zhupi.android.app.ui.chat.ChatMentionHandoffBox.deposit(created.id, "$$skillName")
                detailTarget = null
                onOpenChat(created.id)
            } else {
                trustFailure = createFailText
            }
        }
    }

    suspend fun reload() {
        loading = true
        failure = null
        notConnected = false
        try {
            rows = session.loadCapability(kind)
        } catch (e: CapabilityError.NotConnected) {
            notConnected = true
            rows = emptyList()
        } catch (e: CapabilityError.Failed) {
            failure = e.message
        } catch (e: Throwable) {
            failure = e.message ?: e::class.simpleName ?: ""
        } finally {
            loading = false
        }
    }

    LaunchedEffect(kind, session.storeSurface.value.epoch) { reload() }

    val title = when (kind) {
        CapabilityKind.memory -> stringResource(R.string.cap_memory_title)
        CapabilityKind.skills -> stringResource(R.string.cap_skills_title)
        CapabilityKind.mcp -> stringResource(R.string.cap_mcp_title)
        CapabilityKind.plugins -> stringResource(R.string.cap_plugins_title)
        CapabilityKind.offPeak -> stringResource(R.string.settings_row_offpeak)
    }
    val tagPrefix = when (kind) {
        CapabilityKind.memory -> "20"
        CapabilityKind.skills -> "21"
        CapabilityKind.mcp -> "22"
        CapabilityKind.plugins -> "23"
        CapabilityKind.offPeak -> "24"
    }

    SettingsPageScaffold(
        title = title,
        onBack = onBack,
    ) {
        androidx.compose.material3.HorizontalDivider(color = ZhupiBorder)

        when {
            notConnected -> ZhupiCenteredState {
                ZhupiEmptyState(
                    title = stringResource(R.string.cap_not_connected),
                    hint = stringResource(R.string.cap_not_connected_hint),
                    modifier = Modifier.testTag("$tagPrefix-not-connected"),
                )
            }

            loading && rows.isEmpty() -> ZhupiCenteredState {
                ZhupiLoadingState(text = stringResource(R.string.cap_loading))
            }

            failure != null -> ZhupiCenteredState {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(ZhupiSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                ) {
                    ZhupiInlineNotice(
                        message = stringResource(R.string.cap_load_failed) + " · " + failure,
                        onRetry = { scope.launch { reload() } },
                        tag = "$tagPrefix-load-error",
                    )
                }
            }

            rows.isEmpty() -> ZhupiCenteredState {
                ZhupiEmptyState(
                    title = when (kind) {
                        CapabilityKind.memory -> stringResource(R.string.cap_memory_empty)
                        CapabilityKind.skills -> stringResource(R.string.cap_skills_empty)
                        CapabilityKind.mcp -> stringResource(R.string.cap_mcp_empty)
                        CapabilityKind.plugins -> stringResource(R.string.cap_plugins_empty)
                        CapabilityKind.offPeak -> stringResource(R.string.cap_offpeak_empty)
                    },
                    hint = when (kind) {
                        CapabilityKind.memory -> stringResource(R.string.cap_memory_empty_hint)
                        CapabilityKind.skills -> stringResource(R.string.cap_empty_hint)
                        CapabilityKind.mcp -> stringResource(R.string.cap_mcp_empty_hint)
                        CapabilityKind.plugins -> stringResource(R.string.cap_plugins_empty_hint)
                        CapabilityKind.offPeak -> stringResource(R.string.cap_offpeak_empty_hint)
                    },
                    modifier = Modifier.testTag("$tagPrefix-empty"),
                )
            }

            else -> LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = ZhupiSpacing.md,
                    end = ZhupiSpacing.md,
                    top = ZhupiSpacing.sm,
                    bottom = ZhupiSpacing.xl,
                ),
            ) {
                items(rows, key = { it.id }) { row ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ZhupiRadius.medium)
                            .background(ZhupiBgCard)
                            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                            .clickable { detailTarget = row }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md)
                            .testTag("$tagPrefix-row-${row.id}"),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = row.title,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = ZhupiText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (kind == CapabilityKind.skills && onOpenChat != null) {
                                Text(
                                    text = stringResource(R.string.cap_start_chat_cta),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cn.zhupi.android.app.ui.theme.ZhupiAccent,
                                    modifier = Modifier
                                        .padding(start = ZhupiSpacing.sm)
                                        .clip(ZhupiRadius.small)
                                        .background(ZhupiBgInput)
                                        .border(1.dp, ZhupiBorder, ZhupiRadius.small)
                                        .clickable(enabled = launchingSkillId == null) {
                                            launchChatWithSkill(row.title)
                                        }
                                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs)
                                        .testTag("$tagPrefix-act-chat-${row.id}"),
                                )
                            }
                            row.badge?.let { badge ->
                                Text(
                                    text = badge,
                                    fontSize = 11.sp,
                                    color = ZhupiText3,
                                    modifier = Modifier.padding(start = ZhupiSpacing.sm),
                                )
                            }
                            if (kind == CapabilityKind.mcp && row.mcpTrustDigest != null) {
                                Text(
                                    text = if (row.mcpTrusted == true) stringResource(R.string.cap_mcp_trusted) else stringResource(R.string.cap_mcp_trust),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (row.mcpTrusted == true) ZhupiText3 else ZhupiOnSeal,
                                    modifier = Modifier
                                        .padding(start = ZhupiSpacing.sm)
                                        .clip(ZhupiRadius.small)
                                        .background(if (row.mcpTrusted == true) ZhupiBgInput else ZhupiSeal)
                                        .clickable { mcpTrustTarget = row }
                                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xxs),
                                )
                            }
                        }
                        Text(
                            text = row.subtitle,
                            fontSize = 12.sp,
                            color = ZhupiText2,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        trustFailure?.let { msg ->
            ZhupiInlineNotice(message = msg, tag = "$tagPrefix-trust-error")
        }

        // P-14：点击展开底部抽屉阅读完整多行详情 + 技能一键发起对话
        detailTarget?.let { target ->
            androidx.compose.material3.ModalBottomSheet(
                onDismissRequest = { detailTarget = null },
                containerColor = cn.zhupi.android.app.ui.theme.ZhupiBgElevated,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ZhupiSpacing.lg)
                        .padding(bottom = ZhupiSpacing.xl),
                    verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.md),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = target.title,
                            style = cn.zhupi.android.app.ui.theme.ZhupiFont.serifTitle(17.sp, FontWeight.SemiBold),
                            color = ZhupiText,
                            modifier = Modifier.weight(1f),
                        )
                        target.badge?.let { badge ->
                            Text(
                                text = badge,
                                fontSize = 11.sp,
                                color = ZhupiText3,
                            )
                        }
                    }
                    Text(
                        text = target.detailBody ?: target.subtitle,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        color = ZhupiText2,
                    )
                    if (kind == CapabilityKind.skills && onOpenChat != null) {
                        androidx.compose.foundation.layout.Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(ZhupiRadius.medium)
                                .background(ZhupiSeal)
                                .clickable(enabled = launchingSkillId == null) {
                                    launchChatWithSkill(target.title)
                                }
                                .padding(vertical = ZhupiSpacing.sm),
                        ) {
                            Text(
                                text = stringResource(R.string.cap_start_chat_cta),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ZhupiOnSeal,
                            )
                        }
                    }
                }
            }
        }

        mcpTrustTarget?.let { target ->
            val digest = target.mcpTrustDigest
            val serverName = target.mcpServerName
            if (digest != null && serverName != null) {
                val nextTrusted = target.mcpTrusted != true
                AlertDialog(
                    onDismissRequest = { mcpTrustTarget = null },
                    title = {
                        Text(
                            stringResource(
                                if (nextTrusted) R.string.cap_mcp_trust_confirm_fmt else R.string.cap_mcp_untrust_confirm_fmt,
                                target.title,
                            ),
                        )
                    },
                    text = {
                        Text(stringResource(R.string.cap_mcp_digest_fmt, digest.take(16)))
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            mcpTrustTarget = null
                            trustFailure = null
                            scope.launch {
                                val res = runCatching {
                                    session.setWorkspaceMcpTrust(
                                        serverName = serverName,
                                        declarationDigest = digest,
                                        trusted = nextTrusted,
                                    )
                                }
                                if (res.isFailure) {
                                    trustFailure = res.exceptionOrNull()?.message ?: actionFailedText
                                } else {
                                    reload()
                                }
                            }
                        }) {
                            Text(
                                text = if (nextTrusted) {
                                    stringResource(R.string.cap_mcp_trust_allow)
                                } else {
                                    stringResource(R.string.cap_mcp_untrust)
                                },
                                color = if (nextTrusted) ZhupiSeal else ZhupiRed,
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { mcpTrustTarget = null }) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    },
                )
            }
        }
    }
}
