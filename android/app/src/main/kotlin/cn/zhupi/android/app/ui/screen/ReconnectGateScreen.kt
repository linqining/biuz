package cn.zhupi.android.app.ui.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.connection.AppSession
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WifiOff
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBorderStrong
import cn.zhupi.android.app.ui.theme.ZhupiFont
import cn.zhupi.android.app.ui.theme.ZhupiOnSeal
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSeal
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.app.ui.theme.ctaPress
import kotlinx.coroutines.launch

/**
 * 连不上时的整屏页（2026-11-25 与 iOS `ReconnectLoadingPage` 同裁决）：
 * 用户报「断网应该自动重连，像 web 那样有个 loading 页」+「连不上什么功能都没意义」。
 *
 * 此前 Android 断线只出橙横幅，三 tab 照常可点、点进去是空列表。现由本页整屏接管：
 * 品牌位 → 状态 → 明细（电脑名 + 失败原因原文）→ 主 CTA（正在重连=取消；失败/断线=
 * 立即重连）。唯一越权出口是「查看离线缓存」（连上后由宿主复位）。
 */
@Composable
fun ReconnectGateScreen(
    session: AppSession,
    mode: AppSession.Mode,
    onBrowseOffline: () -> Unit,
    onOpenLogin: () -> Unit = {},
    onScanPair: () -> Unit = {},
    onSwitchComputer: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    var cachedConversationCount by remember(surface.epoch, mode) { mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(surface, mode) {
        cachedConversationCount = runCatching {
            surface.sessionsIndex?.currentConversations()?.size ?: 0
        }.getOrDefault(0)
    }
    val showOfflineCache = shouldShowOfflineCacheButton(cachedConversationCount)
    val server = when (mode) {
        is AppSession.Mode.Connected -> mode.server
        is AppSession.Mode.Disconnected -> mode.server
        is AppSession.Mode.ConnectFailed -> mode.server
        is AppSession.Mode.Connecting -> mode.server
        else -> null
    }
    val connecting = mode is AppSession.Mode.Connecting
    // F-1：掉线自动重连进度（iOS 门页「连接已断开 · 正在重连… n/6」同构）与耗尽后的末次原因
    val autoReconnecting by session.isAutoReconnecting.collectAsStateWithLifecycle()
    val autoReconnectAttempt by session.autoReconnectAttempt.collectAsStateWithLifecycle()
    val lastAutoReconnectError by session.lastAutoReconnectError.collectAsStateWithLifecycle()
    val error = (mode as? AppSession.Mode.ConnectFailed)?.error
    val primaryAction = resolveGatePrimaryAction(server, error)
    // P-03 / P-04：按云中继 vs 局域网 401 精确给出人话引导，消除局域网 401 误导跳登录死循环
    val failureLine = when {
        connecting -> ""
        mode is AppSession.Mode.ConnectFailed -> when (primaryAction) {
            GatePrimaryAction.RESCAN_PAIR -> stringResource(R.string.gate_lan_401_detail)
            GatePrimaryAction.LOGIN_ZAI -> stringResource(R.string.connect_fail_s_auth_body)
            GatePrimaryAction.RECONNECT -> (mode.error as? cn.zhupi.android.connection.ConnectError)
                    ?.let { stringResource(it.friendlyLineRes()) }.orEmpty()
        }
        mode is AppSession.Mode.Disconnected && lastAutoReconnectError != null -> lastAutoReconnectError?.let {
            stringResource(R.string.gate_auto_reconnect_failed_fmt, stringResource(it.friendlyLineRes()))
        }.orEmpty()
        mode is AppSession.Mode.Disconnected -> stringResource(R.string.gate_drop_generic)
        else -> ""
    }
    // 裁决 C：断开页显示「上次连接：今天 21:04」帮助判断电脑是否在身边
    val lastConnectedLine = server?.lastConnectedAt?.takeIf { it > 0 }?.let { ts ->
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = ts }
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            .format(cal.time)
        val now = java.util.Calendar.getInstance()
        val yesterday = java.util.Calendar.getInstance().apply {
            timeInMillis = System.currentTimeMillis()
            add(java.util.Calendar.DAY_OF_YEAR, -1)
        }
        fun sameDay(a: java.util.Calendar, b: java.util.Calendar) =
            a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) &&
                a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR)
        val day = when {
            sameDay(cal, now) -> stringResource(R.string.gate_day_today)
            sameDay(cal, yesterday) -> stringResource(R.string.gate_day_yesterday)
            else -> java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault())
                .format(cal.time)
        }
        stringResource(R.string.gate_last_connected_fmt, day + " " + time)
    }
    // 裁决 A：连败 2 次自动弹「换一种方式」sheet（每轮失败只弹一次）
    var showSwitchSheet by remember { mutableStateOf(false) }
    var sheetShownFor by remember { mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(mode, session.consecutiveConnectFailures) {
        if (!connecting &&
            session.consecutiveConnectFailures >= 2 &&
            sheetShownFor != session.consecutiveConnectFailures
        ) {
            showSwitchSheet = true
            sheetShownFor = session.consecutiveConnectFailures
        }
    }
    val title = when {
        connecting && autoReconnecting -> stringResource(R.string.gate_auto_reconnecting)
        connecting -> stringResource(R.string.gate_connecting)
        mode is AppSession.Mode.ConnectFailed -> stringResource(R.string.gate_failed)
        else -> stringResource(R.string.gate_disconnected)
    }
    val serverName = server?.displayTitle()?.takeIf { it.isNotBlank() } ?: ""
    val detail = when {
        // F-1：自动重连进度「n/6 · 电脑名」（iOS detail "\(attempt)/\(max) · \(name)" 同构）
        connecting && autoReconnecting -> stringResource(
            R.string.gate_auto_reconnecting_progress_fmt,
            autoReconnectAttempt,
            session.autoReconnectMax,
            serverName,
        )
        else -> serverName
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ZhupiBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = ZhupiSpacing.xl)
            .testTag("13-connection-gate"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.brand_seal),
            contentDescription = null,
            modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.height(ZhupiSpacing.sm))
        Text(
            text = stringResource(R.string.app_wordmark),
            style = ZhupiFont.serifTitle(22.sp, FontWeight.Bold),
            color = ZhupiText,
        )
        Spacer(Modifier.height(ZhupiSpacing.lg))
        if (connecting) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = ZhupiText3,
            )
        } else {
            // 失败/断开图标位（iOS wifi.exclamationmark 同位——26pt light text3）
            androidx.compose.material3.Icon(
                imageVector = Icons.Outlined.WifiOff,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(26.dp),
            )
        }
        Spacer(Modifier.height(ZhupiSpacing.md))
        Text(title, fontSize = ZhupiFont.subtitle.sp, fontWeight = FontWeight.SemiBold, color = ZhupiText)
        if (failureLine.isNotEmpty()) {
            Spacer(Modifier.height(ZhupiSpacing.xs))
            Text(
                text = failureLine,
                fontSize = ZhupiFont.micro.sp,
                color = ZhupiText2,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = ZhupiSpacing.md)
                    .testTag("13-gate-detail"),
            )
        }
        if (detail.isNotEmpty()) {
            Spacer(Modifier.height(ZhupiSpacing.xxs))
            Text(
                text = detail,
                fontSize = ZhupiFont.micro.sp,
                color = ZhupiText3,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("13-gate-server"),
            )
        }
        Spacer(Modifier.height(ZhupiSpacing.xl))
        val interaction = remember {
            androidx.compose.foundation.interaction.MutableInteractionSource()
        }
        if (connecting) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                    .ctaPress(interaction)
                    .androidxClickable(interaction) { session.cancelConnecting() }
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                    .testTag("13-gate-cancel"),
            ) {
                Text(
                    text = stringResource(R.string.action_cancel),
                    fontSize = ZhupiFont.subtitle.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ZhupiText2,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            // P-04 主 CTA 严格区分云中继登录 vs 局域网直连重新扫码 vs 普通立即重连
            when (primaryAction) {
                GatePrimaryAction.LOGIN_ZAI -> {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .background(ZhupiSeal, ZhupiRadius.medium)
                            .ctaPress(interaction)
                            .androidxClickable(interaction) { onOpenLogin() }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                            .testTag("13-gate-login"),
                    ) {
                        Text(
                            text = stringResource(R.string.gate_login),
                            fontSize = ZhupiFont.subtitle.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiOnSeal,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                            .androidxClickable(remember {
                                androidx.compose.foundation.interaction.MutableInteractionSource()
                            }) { onScanPair() }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                            .testTag("13-gate-rescan"),
                    ) {
                        Text(
                            text = stringResource(R.string.gate_rescan),
                            fontSize = ZhupiFont.subtitle.sp,
                            fontWeight = FontWeight.Medium,
                            color = ZhupiText,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                GatePrimaryAction.RESCAN_PAIR -> {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .background(ZhupiSeal, ZhupiRadius.medium)
                            .ctaPress(interaction)
                            .androidxClickable(interaction) { onScanPair() }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                            .testTag("13-gate-rescan"),
                    ) {
                        Text(
                            text = stringResource(R.string.gate_rescan),
                            fontSize = ZhupiFont.subtitle.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiOnSeal,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                            .androidxClickable(remember {
                                androidx.compose.foundation.interaction.MutableInteractionSource()
                            }) { onSwitchComputer() }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                            .testTag("13-gate-switch-computer"),
                    ) {
                        Text(
                            text = stringResource(R.string.gate_switch_computer),
                            fontSize = ZhupiFont.subtitle.sp,
                            fontWeight = FontWeight.Medium,
                            color = ZhupiText,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                GatePrimaryAction.RECONNECT -> {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .background(ZhupiSeal, ZhupiRadius.medium)
                            .ctaPress(interaction)
                            .androidxClickable(interaction) {
                                val target = server
                                if (target != null) {
                                    busy = true
                                    scope.launch {
                                        session.connect(target)
                                        busy = false
                                    }
                                }
                            }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                            .testTag("13-gate-reconnect"),
                    ) {
                        Text(
                            text = stringResource(R.string.gate_reconnect),
                            fontSize = ZhupiFont.subtitle.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ZhupiOnSeal,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                            .androidxClickable(remember {
                                androidx.compose.foundation.interaction.MutableInteractionSource()
                            }) { onScanPair() }
                            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                            .testTag("13-gate-rescan"),
                    ) {
                        Text(
                            text = stringResource(R.string.gate_rescan),
                            fontSize = ZhupiFont.subtitle.sp,
                            fontWeight = FontWeight.Medium,
                            color = ZhupiText,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(ZhupiSpacing.sm))
        if (showOfflineCache) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .androidxClickable(remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    }) { onBrowseOffline() }
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                    .testTag("13-gate-offline"),
            ) {
                Text(
                    text = stringResource(R.string.gate_offline),
                    fontSize = ZhupiFont.bodyCompact.sp,
                    color = ZhupiText3,
                    textAlign = TextAlign.Center,
                )
            }
        } else if (!connecting && primaryAction != GatePrimaryAction.RESCAN_PAIR) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .androidxClickable(remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    }) { onSwitchComputer() }
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                    .testTag("13-gate-switch-computer"),
            ) {
                Text(
                    text = stringResource(R.string.gate_switch_computer),
                    fontSize = ZhupiFont.bodyCompact.sp,
                    color = ZhupiText3,
                    textAlign = TextAlign.Center,
                )
            }
        }
        // 裁决 C：上次连接时间（断开/失败态呈现；连接中无意义）
        if (!connecting && lastConnectedLine != null) {
            Spacer(Modifier.height(ZhupiSpacing.sm))
            Text(
                text = lastConnectedLine,
                fontSize = ZhupiFont.micro.sp,
                color = ZhupiText3,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("13-gate-last-connected"),
            )
        }
    }
    // 裁决 A：连败 2 次自动弹「换一种方式」sheet
    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    if (showSwitchSheet) {
        androidx.compose.material3.ModalBottomSheet(
            onDismissRequest = { showSwitchSheet = false },
            containerColor = cn.zhupi.android.app.ui.theme.ZhupiBgElevated,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ZhupiSpacing.lg)
                    .padding(bottom = ZhupiSpacing.lg),
            ) {
                Text(
                    text = stringResource(R.string.gate_switch_title),
                    fontSize = ZhupiFont.bodyCompact.sp,
                    color = ZhupiText3,
                    modifier = Modifier.padding(horizontal = ZhupiSpacing.sm),
                )
                Spacer(Modifier.height(ZhupiSpacing.sm))
                GateSwitchRow(stringResource(R.string.gate_reconnect)) {
                    showSwitchSheet = false
                    val target = server
                    if (target != null) {
                        busy = true
                        scope.launch {
                            session.connect(target)
                            busy = false
                        }
                    }
                }
                GateSwitchRow(stringResource(R.string.gate_rescan)) {
                    showSwitchSheet = false
                    onScanPair()
                }
                GateSwitchRow(stringResource(R.string.gate_login)) {
                    showSwitchSheet = false
                    onOpenLogin()
                }
                GateSwitchRow(stringResource(R.string.gate_switch_computer)) {
                    showSwitchSheet = false
                    onSwitchComputer()
                }
                if (showOfflineCache) {
                    GateSwitchRow(stringResource(R.string.gate_offline)) {
                        showSwitchSheet = false
                        onBrowseOffline()
                    }
                }
            }
        }
    }
}

/** 统一走 indication=null 的 clickable（与按压实配套；ripple 在纸底上像污渍）。 */
private fun Modifier.androidxClickable(
    interaction: androidx.compose.foundation.interaction.MutableInteractionSource,
    onClick: () -> Unit,
): Modifier = this.clickable(
    interactionSource = interaction,
    indication = null,
    onClick = onClick,
)

/** 「换一种方式」sheet 动作行（44dp 热区；14sp 单色文字行，无触觉）。 */
@Composable
private fun GateSwitchRow(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        fontSize = 14.sp,
        color = ZhupiText,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .androidxClickable(
                remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
            ) { onClick() }
            .padding(vertical = ZhupiSpacing.md, horizontal = ZhupiSpacing.sm)
            .testTag("13-gate-switch-row"),
    )
}
