package cn.zhupi.android.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import cn.zhupi.android.app.ui.screen.friendlyLineRes
import cn.zhupi.android.app.ui.screen.displayTitle
import cn.zhupi.android.app.ui.common.AppStrings
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.components.ZhupiEmptyState
import cn.zhupi.android.app.ui.components.ZhupiInlineNotice
import cn.zhupi.android.app.ui.components.ZhupiLoadingState
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgElevated
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiFont
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.connection.RelayDeviceCatalog
import cn.zhupi.android.connection.RelayDeviceGroup
import cn.zhupi.android.connection.RelayDeviceSummary
import cn.zhupi.android.connection.ServerConfig
import kotlinx.coroutines.launch

/**
 * 003-设备列表（对齐 web `webRemoteControlDeviceListPage.tsx:19-347`）。
 *
 * **两个数据源合并呈现**（2026-11-27 根修「扫码添加另一台设备没有添加到设备列表」）：
 * ① **本机已配对**（`AppSession.savedServers` = ServerRegistry 持久化项）——扫码/手动
 *    录入/云端目录连接过的设备都在这里。局域网直连二维码只可能落在这个源，
 *    此前页面只渲染云端目录，扫码设备因此永远不出现在列表（用户报障根因）；
 * ② **云端设备目录**（`AppSession.loadRelayDevices()`，Relay V2 `GET /api/v1/remote/device`，
 *    Bearer JWT）——同一账号下在线的电脑，未登录时为空。
 *
 * 未登录/接口失败如实呈现错误行（不造设备、不折叠失败）；点行 → 连接。
 * 长按本机已配对行 → 删除记录（Android 无服务器详情页，删除入口收在此处；
 * iOS 同类动作在 ServerAccountConfigView 详情页）。
 */
@OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)
@Composable
fun DevicesScreen(
    session: AppSession,
    onBack: () -> Unit,
    onConnected: () -> Unit,
    onOpenScan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var devices by remember { mutableStateOf<List<RelayDeviceSummary>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var connectingSid by remember { mutableStateOf<String?>(null) }
    // 本机已配对行（按 server.id 记连接中态；与云端目录的 connectingSid 分开）
    var connectingServerId by remember { mutableStateOf<String?>(null) }
    var confirmDeleteFor by remember { mutableStateOf<ServerConfig?>(null) }
    // 006 多实例：同 MID ≥2 在线实例的组点击弹选择 sheet（web
    // webRemoteControlConnectionSheet 同构——「这台电脑上有 N 个 ZCode 在线」）
    var instanceSheetGroup by remember { mutableStateOf<RelayDeviceGroup?>(null) }
    var showSwitchAccount by remember { mutableStateOf(false) }

    // 注册表变更代数：servers 是持久化直读计算属性（无状态流），扫码新增后必须靠
    // 代数变化触发重组，否则页面停留期间列表不刷新（根因之二）
    val registryRevision by session.serverRegistryRevision.collectAsStateWithLifecycle()
    val mode by session.mode.collectAsStateWithLifecycle()
    val pairedServers: List<ServerConfig> =
        remember(registryRevision) { session.savedServers }
    // 「当前这台」= 连接中/已连接/断线（可恢复态）；**不含 ConnectFailed**——失败行
    // 必须保持可点（点按 = 重试）。与 deleteServer 的 activeServerId 四态判定刻意不同：
    // 那处是为「删掉 mode 所指的那台要落回 Demo」，语义是「mode 是否还指向它」。
    val connectedServerId: String? = when (val m = mode) {
        is AppSession.Mode.Connected -> m.server.id
        is AppSession.Mode.Connecting -> m.server.id
        is AppSession.Mode.Disconnected -> m.server.id
        else -> null
    }

    fun refresh() {
        loading = true
        errorText = null
        scope.launch {
            try {
                val result = session.loadRelayDevices()
                devices = result
                if (result == null) {
                    // 失败原因资源化（2026-11-27：原为裸中文字面量，en 态直出中文）
                    errorText = if (!session.isLoggedIn) {
                        context.getString(R.string.devices_error_not_logged_in)
                    } else {
                        context.getString(R.string.devices_error_load_failed)
                    }
                }
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(session.oauthSessionVersion.value) { refresh() }

    val online = (devices ?: emptyList()).filter { it.online }
    val offline = (devices ?: emptyList()).filterNot { it.online }

    // 删除记录二次确认（iOS L5 同文案；session.deleteServer 清注册表 + 断连）
    confirmDeleteFor?.let { target ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmDeleteFor = null },
            title = { Text(stringResource(R.string.connect_delete_title)) },
            text = { Text(stringResource(R.string.connect_delete_msg_fmt, target.displayTitle())) },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        confirmDeleteFor = null
                        session.deleteServer(target)
                    },
                    modifier = Modifier.testTag("03-delete-confirm"),
                ) {
                    Text(
                        stringResource(R.string.connect_delete_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirmDeleteFor = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 标题行：返回 + 「选择电脑」+ 刷新
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(ZhupiRadius.small)
                    .clickable(onClick = onBack)
                    .testTag("03-back"),
            ) {
                Text(
                    text = "‹",
                    fontSize = 22.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(R.string.devices_title),
                fontSize = 17.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(ZhupiRadius.small)
                    .clickable(enabled = !loading) { refresh() }
                    .testTag("03-refresh"),
            ) {
                Text(
                    text = "↻",
                    fontSize = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 账号行
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            val account = session.oauthUserInfo
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .background(ZhupiBgInput, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (account != null) {
                    Text(
                        text = account.displayName.take(1),
                        fontSize = 11.sp,
                        color = ZhupiText,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Person,
                        contentDescription = null,
                        tint = ZhupiText3,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
            Text(
                text = account?.let { "${it.displayName} · Z.ai" }
                    ?: stringResource(R.string.devices_not_logged_in),
                fontSize = 12.sp,
                color = ZhupiText3,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (account != null) {
                Text(
                    text = stringResource(R.string.switch_account_action),
                    fontSize = 12.sp,
                    color = ZhupiText3,
                    modifier = Modifier
                        .clip(ZhupiRadius.small)
                        .clickable { showSwitchAccount = true }
                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xxs)
                        .testTag("07-switch-account"),
                )
            }
        }

        errorText?.let { message ->
            Box(modifier = Modifier.padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.md)) {
                ZhupiInlineNotice(
                    message = message,
                    tag = "03-error",
                    onRetry = { refresh() },
                )
            }
        }

        val hasAnyRow = pairedServers.isNotEmpty() || !(devices ?: emptyList()).isEmpty()
        when {
            loading && devices == null && pairedServers.isEmpty() -> ZhupiLoadingState(
                text = stringResource(R.string.devices_loading),
                tag = "03-loading",
                modifier = Modifier.padding(top = ZhupiSpacing.offsetXl),
            )

            devices != null && !hasAnyRow -> Column(
                modifier = Modifier.fillMaxWidth().padding(top = ZhupiSpacing.offsetXl),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ZhupiEmptyState(
                    title = stringResource(R.string.devices_empty_title),
                    hint = stringResource(R.string.devices_empty_desc),
                    tag = "03-empty",
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(ZhupiSpacing.lg))
                // 空态唯一动作：扫码配对（iOS DevicesPage 12-devices-empty 同位，
                // 2026-11-27 补——此前空态只有说明文字、无下一步入口）
                androidx.compose.material3.Button(
                    onClick = onOpenScan,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .testTag("03-empty-scan"),
                    shape = ZhupiRadius.medium,
                ) {
                    Text(stringResource(R.string.devices_empty_scan))
                }
            }

            else -> LazyColumn(
                modifier = Modifier.weight(1f).padding(horizontal = ZhupiSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                // ① 本机已配对（注册表持久化项；扫码/手动录入恒在此）
                if (pairedServers.isNotEmpty()) {
                    item(key = "header-paired") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = ZhupiSpacing.lg, bottom = ZhupiSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.devices_section_paired),
                                fontSize = ZhupiFont.caption.sp,
                                color = ZhupiText3,
                            )
                            Spacer(Modifier.size(ZhupiSpacing.sm))
                            Text(
                                text = "${pairedServers.size}",
                                fontSize = ZhupiFont.caption.sp,
                                color = ZhupiText3,
                            )
                        }
                    }
                    items(pairedServers.size, key = { "paired-${pairedServers[it].id}" }) { index ->
                        val server = pairedServers[index]
                        val isConnected = server.id == connectedServerId
                        PairedServerRow(
                            server = server,
                            isConnected = isConnected,
                            connecting = connectingServerId == server.id,
                            onClick = {
                                val isCurrentlyConnected = isConnected &&
                                    mode is AppSession.Mode.Connected
                                when {
                                    // 自动连接成功后设备页仍展示当前已配对行；旧逻辑因
                                    // isConnected=true 直接 no-op，表现为点设备不跳转。
                                    isCurrentlyConnected -> onConnected()

                                    !isConnected && connectingServerId == null -> {
                                        connectingServerId = server.id
                                        scope.launch {
                                            session.connect(server)
                                            connectingServerId = null
                                            if (session.mode.value is AppSession.Mode.Connected) {
                                                onConnected()
                                            } else {
                                                // 失败原因已在门页/失败态呈现；此处只回列表
                                                errorText = (session.mode.value
                                                    as? AppSession.Mode.ConnectFailed)
                                                    ?.error
                                                    ?.let { err ->
                                                        AppStrings { id, args ->
                                                            context.getString(id, *args)
                                                        }.get(err.friendlyLineRes())
                                                    }
                                            }
                                        }
                                    }

                                    else -> Unit
                                }
                            },
                            onLongPress = { if (!isConnected) confirmDeleteFor = server },
                        )
                    }
                }
                // ② 云端目录（在线/离线两段）——与本机已配对可能重复（同一台电脑），
                // 按 deviceSid 去重：本机已配对里已有同 sid 的中继项则不重复列出
                val pairedSids = pairedServers.mapNotNull { it.relay?.deviceSid }.toSet()
                section("online", online.filterNot { it.deviceSid in pairedSids }) { device ->
                    // 006：同 MID ≥2 在线实例 → 点击弹实例选择 sheet（不直连）；
                    // 单实例保持直连。组按 deviceMid 聚合（web 分组同参）。
                    val group = RelayDeviceCatalog.groupDevicesByMid(online)
                        .firstOrNull { it.deviceMid == device.deviceMid }
                    val multiInstance = group != null &&
                        RelayDeviceCatalog.needsInstanceSheet(group)
                    DeviceRow(
                        device = device,
                        connecting = connectingSid == device.deviceSid,
                        onClick = {
                            // multiInstance 已隐含 group != null（Kotlin 智能转换外部 val 不可用，
                            // 故用局部快照判空；此前多写的 `&& group != null` 是恒真条件）
                            val sheetGroup = group
                            if (multiInstance && sheetGroup != null) {
                                instanceSheetGroup = sheetGroup
                            } else {
                                connectingSid = device.deviceSid
                                scope.launch {
                                    val outcome = session.connectRelayDevice(device)
                                    connectingSid = null
                                    if (outcome is AppSession.AutoConnectOutcome.Connected) onConnected()
                                    else errorText = context.getString(
                                        R.string.devices_connect_failed_fmt, device.displayName,
                                    )
                                }
                            }
                        },
                    )
                }
                section("offline", offline.filterNot { it.deviceSid in pairedSids }) { device ->
                    DeviceRow(device = device, connecting = false, onClick = null)
                }
                item { Spacer(Modifier.height(ZhupiSpacing.xl)) }
            }
        }
        // 006 多实例选择 sheet（web webRemoteControlConnectionSheet 同构：
        // 「这台电脑上有 N 个 ZCode 在线，选择要连接的一个」）
        instanceSheetGroup?.let { group ->
            androidx.compose.material3.ModalBottomSheet(
                onDismissRequest = { instanceSheetGroup = null },
                containerColor = ZhupiBgElevated,
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(ZhupiSpacing.lg)) {
                    Text(
                        text = stringResource(R.string.devices_sheet_title),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ZhupiText,
                        modifier = Modifier.testTag("006-sheet-title"),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string.devices_sheet_desc, group.onlineConnections.size,
                        ),
                        fontSize = 13.sp,
                        color = ZhupiText3,
                        modifier = Modifier.testTag("006-sheet-desc"),
                    )
                    Spacer(Modifier.height(ZhupiSpacing.md))
                    group.onlineConnections.forEach { instance ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ZhupiRadius.medium)
                                .clickable {
                                    instanceSheetGroup = null
                                    connectingSid = instance.deviceSid
                                    scope.launch {
                                        val outcome = session.connectRelayDevice(instance)
                                        connectingSid = null
                                        if (outcome is AppSession.AutoConnectOutcome.Connected) onConnected()
                                        else errorText = context.getString(
                                            R.string.devices_connect_failed_fmt, instance.displayName,
                                        )
                                    }
                                }
                                .padding(vertical = ZhupiSpacing.md)
                                .testTag("006-sheet-row-${instance.deviceSid}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.LaptopMac,
                                contentDescription = null,
                                tint = ZhupiText,
                                modifier = Modifier
                                    .padding(end = ZhupiSpacing.md)
                                    .size(20.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.devices_sheet_instance),
                                    fontSize = 14.sp,
                                    color = ZhupiText,
                                )
                                Text(
                                    text = "SID …" + instance.deviceSid.takeLast(6),
                                    fontSize = 12.sp,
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
                    TextButton(
                        onClick = { instanceSheetGroup = null },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.devices_sheet_cancel))
                    }
                }
            }
        }

        if (showSwitchAccount) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showSwitchAccount = false },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            showSwitchAccount = false
                            session.logout()
                            onBack()
                        },
                        modifier = Modifier.testTag("07-switch-confirm"),
                    ) {
                        androidx.compose.material3.Text(stringResource(R.string.switch_account_confirm))
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { showSwitchAccount = false }) {
                        androidx.compose.material3.Text(stringResource(R.string.switch_account_cancel))
                    }
                },
                title = { androidx.compose.material3.Text(stringResource(R.string.switch_account_title)) },
                text = { androidx.compose.material3.Text(stringResource(R.string.switch_account_desc)) },
            )
        }
    }
}

private inline fun androidx.compose.foundation.lazy.LazyListScope.section(
    key: String,
    devices: List<RelayDeviceSummary>,
    crossinline row: @Composable (RelayDeviceSummary) -> Unit,
) {
    if (devices.isEmpty()) return
    item(key = "header-$key") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = ZhupiSpacing.lg, bottom = ZhupiSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (key == "online") stringResource(R.string.dev_online) else stringResource(R.string.dev_offline),
                fontSize = 12.sp,
                color = ZhupiText3,
            )
            Spacer(Modifier.size(ZhupiSpacing.sm))
            Text(text = "${devices.size}", fontSize = 12.sp, color = ZhupiText3)
        }
    }
    items(devices.size, key = { "${key}-${devices[it].deviceSid}" }) { index ->
        row(devices[index])
    }
}

@Composable
private fun PairedServerRow(
    server: ServerConfig,
    isConnected: Boolean,
    connecting: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(
                1.dp,
                if (isConnected) ZhupiAccent.copy(alpha = ZhupiAlpha.half) else ZhupiBorder,
                ZhupiRadius.medium,
            )
            .combinedClickable(
                enabled = !connecting,
                onClick = onClick,
                onLongClick = onLongPress,
            )
            .padding(ZhupiSpacing.md)
            .testTag("03-paired-${server.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.md),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(ZhupiBgInput, ZhupiRadius.small),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (server.relay != null) Icons.Outlined.LaptopMac
                else Icons.Outlined.Dns,
                contentDescription = null,
                tint = ZhupiText,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.tiny),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (isConnected) ZhupiAccent else ZhupiText3),
                )
                Text(
                    text = server.displayTitle(),
                    fontSize = 15.sp,
                    color = ZhupiText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = server.displayAddress + if (server.relay != null) stringResource(R.string.dev_relay_suffix) else "",
                fontSize = 12.sp,
                color = ZhupiText3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        when {
            connecting -> Text(text = "…", fontSize = 14.sp, color = ZhupiText3)
            isConnected -> Text(
                text = stringResource(R.string.devices_state_online),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiAccent,
            )
            else -> Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun DeviceRow(
    device: RelayDeviceSummary,
    connecting: Boolean,
    onClick: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
            .clickable(enabled = onClick != null) { onClick?.invoke() }
            .padding(ZhupiSpacing.md)
            .testTag("03-device-${device.deviceSid}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.md),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(ZhupiBgInput, ZhupiRadius.small),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.LaptopMac,
                contentDescription = null,
                tint = if (device.online) ZhupiText else ZhupiText3,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.tiny),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (device.online) ZhupiAccent else ZhupiText3),
                )
                Text(
                    text = device.displayName,
                    fontSize = 15.sp,
                    color = ZhupiText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // buildString 回调不可调 stringResource——后缀在组合期先解析
            val offlineSuffix = stringResource(R.string.dev_suffix_offline)
            Text(
                text = buildString {
                    append(device.platform ?: "")
                    val version = device.version?.trim()
                    when {
                        device.online && !version.isNullOrEmpty() -> append(" · ZCode $version")
                        !device.online -> append(offlineSuffix)
                    }
                }.trim(' ', '·'),
                fontSize = 12.sp,
                color = ZhupiText3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (connecting) {
            Text(text = "…", fontSize = 14.sp, color = ZhupiText3)
        } else if (onClick != null) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
