package cn.biuz.android.app.ui.screen

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Anchor
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.ColorLens
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.biuz.android.app.R
import cn.biuz.android.app.notifications.LocalNotificationNotifier
import cn.biuz.android.app.settings.AppSettingsStore
import cn.biuz.android.app.settings.AppAppearance
import cn.biuz.android.app.settings.AppLanguagePreference
import cn.biuz.android.app.settings.BrandTapGate
import cn.biuz.android.app.ui.theme.BiuZAlpha
import cn.biuz.android.app.ui.theme.BiuZRadius
import cn.biuz.android.app.ui.theme.BiuZSpacing
import cn.biuz.android.app.ui.theme.BiuZRed
import cn.biuz.android.app.ui.theme.BiuZText3
import cn.biuz.android.connection.AppSession
import cn.biuz.android.connection.CodingPlanUsageInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 设置（iOS SettingsView 同位）：用户卡 + 电脑与账户分组 + 数据与统计 + 基础设置 +
 * Agent 能力 + 关于 + 开发者隐藏开关 + 品牌页脚。
 *
 * D16/D18（2026-11-25 Android↔iOS 一致性收敛轮 R2，iOS SettingsView.swift 取证）：
 * - 用户卡（iOS userCard :309-368 同构）：头像 56dp 首字母圆（iOS AgentAvatar 对位）
 *   + 账号名 17 bold + 「@username · 已登录」mono（iOS :316-324；未登录兜底「未登录」
 *   查表）+ Coding Plan 徽章 + 额度区（percentRemaining 真实数据才渲染进度条与百分比
 *   ——iOS H10 同纪律，无数据不造假）；进入设置页连接态后台补拉一次
 *   refreshDesktopReadonlyInfoInBackground（iOS .task(id: isConnected) 同口径）。
 * - 基础设置分组对齐 iOS :433-469 行序：模型设置 / 外观 / 诊断与日志 / 语言 /
 *   显示思考过程 / 消息流显示待办卡（Android 增行：G41 行为设置移入 Agent 能力组——
 *   iOS :529-531 同位）；通知行不落（Android 无本地通知面——iOS NotificationService
 *   授权驱动的开关，Android 侧数据源缺如实登记，不做死开关，AGENTS §5-13）。
 * - 数据与统计分组对齐 iOS :470-483 行序：用量统计 / 记忆 / 项目（记忆自能力组移入
 *   ——iOS 12-row-memory 同位）；归档行为 Android 既有功能行保留组尾（iOS 无此行，
 *   APP-DIFF 登记）。
 *
 * 开发者模式（§5-17 裁决 Android 落位）：
 * - 品牌页脚行「BiuZ · works with ZCode」**连点 7 次**翻转（隐藏开关，[BrandTapGate]；
 *   无超时窗、触发即清零），翻转落持久化（[AppSettingsStore.setDeveloperMode]）；
 * - 「开发者」分组仅开启态出现（总开关自持）；分组内 toggle 与连点同一写入点；
 * - 有效口径 = 持久化 || -ZCodeDevMode 启动参数（[AppSettingsStore.effectiveDeveloperMode]），
 *   连接页手动连接族（手动输入/桌面端指引/令牌说明）与扫码页失败态手动族入口
 *   统一由它 gating（连接页/扫码页消费同一 StateFlow）。
 *
 * HIDDEN 入口预留（隐藏入口待恢复清单，恢复条件见各注记；§6 裁决原文固化）：
 * - H1 反馈工单（iOS SettingsView.swift:434-438）——feedback.list 双重未取证
 *   （web feedbackService 仅 create/comment/upload 族无 list）；恢复条件 =
 *   feedback.list 真机探针回执成形后还原 navRow + 路由。
 * - H2 startSavedWorkflow 启动入口（iOS P2ExtrasViews.swift:1091/:1125）——不在
 *   web 枚举；恢复条件 = 真机 accepted 回执。工作流库/错峰任务行随 :store 对应
 *   读面移植时接线，不属本里程碑。
 * - D17 扩展组 IM Bot 行（iOS SettingsView.swift:428-432 group("扩展")）——Android 无
 *   botsService 读面（iOS G-001 BotManagementView 数据源：桌面 bots 清单/运行态），
 *   不造假登记：恢复条件 = :store bots 频道读面移植后补「扩展」组与导航行。
 */
@Composable
fun SettingsScreen(
    session: AppSession,
    settings: AppSettingsStore,
    onBack: () -> Unit,
    onOpenLanguage: () -> Unit,
    onOpenUsage: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenArchives: () -> Unit = {},
    onOpenCapability: (String) -> Unit = {},
    onOpenAppearance: () -> Unit = {},
    onOpenBehavior: () -> Unit = {},
    onOpenAutoArchive: () -> Unit = {},
    onOpenDesktopSettings: () -> Unit = {},
    onOpenAutomations: () -> Unit = {},
    onOpenPersonalization: () -> Unit = {},
    onOpenSubagents: () -> Unit = {},
    onOpenHooks: () -> Unit = {},
    onOpenProjects: () -> Unit = {},
    onOpenLogin: () -> Unit = {},
    onOpenDevices: () -> Unit = {},
    onOpenConnect: () -> Unit = {},
    onOpenModel: () -> Unit = {},
    onOpenDiagnostics: () -> Unit = {},
    showBack: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val developerMode by settings.developerMode.collectAsStateWithLifecycle()
    val language by settings.language.collectAsStateWithLifecycle()
    val appearance by settings.appearance.collectAsStateWithLifecycle()
    val notificationsEnabled by settings.notificationsEnabled.collectAsStateWithLifecycle()
    val effectiveDeveloperMode = developerMode || settings.developerModeStartupArgument
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var systemNotifGranted by remember {
        mutableStateOf(LocalNotificationNotifier.hasSystemPermission(context))
    }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                systemNotifGranted = LocalNotificationNotifier.hasSystemPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        settings.markNotificationPermissionPrompted()
        systemNotifGranted = granted && LocalNotificationNotifier.hasSystemPermission(context)
        if (!systemNotifGranted) {
            LocalNotificationNotifier.openSystemNotificationSettings(context)
        }
    }

    // 品牌行连点闸门（7 次翻转；无超时窗——iOS handleBrandTap 同契约）
    val brandTapGate = remember { BrandTapGate() }
    // 切换公告（2.5s 自动退场；具名可空变量 + LaunchedEffect 计时）
    var developerModeAnnouncement by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(developerModeAnnouncement) {
        if (developerModeAnnouncement != null) {
            delay(2_500)
            developerModeAnnouncement = null
        }
    }

    SettingsPageScaffold(
        title = stringResource(R.string.settings_title),
        onBack = onBack,
        modifier = modifier,
        // tab 根页默认 false；从连接页齿轮进入时由宿主传 true
        showBack = showBack,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = BiuZSpacing.lg),
        ) {
            Spacer(Modifier.height(BiuZSpacing.lg))

            // D16 用户卡（iOS userCard :309-368 同构；置于第一组之前）
            SettingsUserCard(session = session)
            Spacer(Modifier.height(BiuZSpacing.md))

            // 「电脑与账户」组（2026-11-25 Android↔iOS 一致性轮；iOS SettingsView.swift
            // :112-213 H1 合并同构）：设备与配对 = 用户视角的电脑入口；账户 = 登录态行
            // （未登录点行进登录页、已登录点行弹退出确认——原整块 CTA 的语义收进行）；
            // 添加服务器 = 扫码/剪贴板再配对。一台电脑只经一行进入。
            SettingsGroup(title = stringResource(R.string.settings_group_computer_account)) {
                SettingsNavRow(
                    title = stringResource(R.string.settings_row_pairing),
                    icon = Icons.Outlined.Devices,
                    subtitle = stringResource(R.string.settings_row_pairing_sub),
                    testTagId = "12-row-pairing",
                    onClick = onOpenDevices,
                )
                SettingsRowDivider()
                val oauthVersion by session.oauthSessionVersion.collectAsStateWithLifecycle()
                androidx.compose.runtime.key(oauthVersion) {
                    val account = session.oauthUserInfo
                    if (account != null) {
                        var showLogoutConfirm by remember { mutableStateOf(false) }
                        SettingsNavRow(
                            title = stringResource(R.string.settings_row_account),
                            icon = Icons.Outlined.Person,
                            subtitle = stringResource(R.string.settings_row_account_sub_fmt, account.displayName),
                            value = stringResource(
                                if (session.isOAuthExpired) {
                                    R.string.settings_account_value_expired
                                } else {
                                    R.string.settings_account_value_in
                                },
                            ),
                            testTagId = "13-btn-logout",
                            onClick = { showLogoutConfirm = true },
                        )
                        if (showLogoutConfirm) {
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { showLogoutConfirm = false },
                                confirmButton = {
                                    androidx.compose.material3.TextButton(
                                        onClick = {
                                            showLogoutConfirm = false
                                            session.logout()
                                        },
                                        modifier = Modifier.testTag("13-logout-confirm"),
                                    ) {
                                        androidx.compose.material3.Text(
                                            stringResource(R.string.switch_account_confirm),
                                        )
                                    }
                                },
                                dismissButton = {
                                    androidx.compose.material3.TextButton(
                                        onClick = { showLogoutConfirm = false },
                                    ) {
                                        androidx.compose.material3.Text(
                                            stringResource(R.string.switch_account_cancel),
                                        )
                                    }
                                },
                                title = { androidx.compose.material3.Text(stringResource(R.string.switch_account_title)) },
                                text = { androidx.compose.material3.Text(stringResource(R.string.switch_account_desc)) },
                            )
                        }
                    } else {
                        SettingsNavRow(
                            title = stringResource(R.string.settings_row_account),
                            icon = Icons.Outlined.Person,
                            subtitle = stringResource(R.string.settings_account_sub_anonymous),
                            value = stringResource(R.string.settings_account_value_out),
                            testTagId = "13-btn-login",
                            onClick = onOpenLogin,
                        )
                    }
                }
                SettingsRowDivider()
                SettingsNavRow(
                    title = stringResource(R.string.settings_row_add_server),
                    icon = Icons.Outlined.AddCircleOutline,
                    subtitle = stringResource(R.string.settings_row_add_server_sub),
                    testTagId = "l4-row-add",
                    onClick = onOpenConnect,
                )
            }
            Spacer(Modifier.height(BiuZSpacing.md))

            // 基础设置分组（iOS SettingsTabView 同序：在「数据与统计」之前）
            SettingsGroup(title = stringResource(R.string.settings_group_basic)) {
                SettingsNavRow(
                    title = stringResource(R.string.settings_row_model),
                    icon = Icons.Outlined.Tune,
                    subtitle = null,
                    value = null,
                    testTagId = "12-row-model",
                    onClick = onOpenModel,
                )
                SettingsRowDivider()
                SettingsNavRow(
                    title = stringResource(R.string.settings_row_appearance),
                    icon = Icons.Outlined.DarkMode,
                    subtitle = null,
                    value = when (appearance) {
                        AppAppearance.SYSTEM -> stringResource(R.string.appearance_system)
                        AppAppearance.LIGHT -> "朱批 · 浅色"
                        AppAppearance.DARK -> "朱批 · 深色"
                    },
                    testTagId = "13-row-appearance",
                    onClick = onOpenAppearance,
                )
                SettingsRowDivider()
                SettingsToggleRow(
                    title = stringResource(R.string.settings_row_notifications),
                    subtitle = stringResource(
                        if (notificationsEnabled && !systemNotifGranted) {
                            R.string.settings_row_notifications_denied_sub
                        } else {
                            R.string.settings_row_notifications_sub
                        },
                    ),
                    isOn = notificationsEnabled && systemNotifGranted,
                    onToggle = { enabled ->
                        if (enabled) {
                            settings.setNotificationsEnabled(true)
                            val nowGranted = LocalNotificationNotifier.hasSystemPermission(context)
                            systemNotifGranted = nowGranted
                            if (!nowGranted) {
                                if (Build.VERSION.SDK_INT >= 33 && !LocalNotificationNotifier.hasRuntimePostPermission(context)) {
                                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    LocalNotificationNotifier.openSystemNotificationSettings(context)
                                }
                            } else {
                                LocalNotificationNotifier.ensureChannels(context)
                            }
                        } else {
                            settings.setNotificationsEnabled(false)
                        }
                    },
                    testTagId = "12-row-notifications",
                )
                SettingsRowDivider()
                SettingsNavRow(
                    title = stringResource(R.string.language_title),
                    icon = Icons.Outlined.Language,
                    subtitle = null,
                    value = when (language) {
                        AppLanguagePreference.SYSTEM -> stringResource(R.string.language_opt_system)
                        AppLanguagePreference.CHINESE -> stringResource(R.string.language_opt_chinese)
                        AppLanguagePreference.ENGLISH -> stringResource(R.string.language_opt_english)
                    },
                    testTagId = "12-language-row",
                    onClick = onOpenLanguage,
                )
                SettingsRowDivider()
                // P-09：统一「显示思考过程」与「显示待办」，连接态与桌面端 setting 双向同步不脑裂
                val surfaceForPrefs by session.storeSurface.collectAsStateWithLifecycle()
                val modeForPrefs by session.mode.collectAsStateWithLifecycle()
                val isConnectedForPrefs = modeForPrefs is AppSession.Mode.Connected
                LaunchedEffect(isConnectedForPrefs, surfaceForPrefs.epoch) {
                    if (!isConnectedForPrefs) return@LaunchedEffect
                    val remote = runCatching {
                        surfaceForPrefs.conversation.behaviorSettings()
                    }.getOrNull() ?: return@LaunchedEffect
                    remote["messageStreamShowReasoning"]?.boolValue?.let { remoteReasoning ->
                        settings.setShowThinkingProcess(remoteReasoning)
                        (surfaceForPrefs.conversation as? cn.biuz.android.store.RemoteConversationStore)
                            ?.setShowThinkingProcessInPlace(remoteReasoning)
                    }
                    remote["messageStreamShowTodos"]?.boolValue?.let { remoteTodos ->
                        settings.setShowTodosInStream(remoteTodos)
                    }
                }
                val showThinkingProcess by settings.showThinkingProcess.collectAsStateWithLifecycle()
                SettingsToggleRow(
                    title = stringResource(R.string.settings_row_thinking),
                    subtitle = stringResource(R.string.settings_row_thinking_sub),
                    isOn = showThinkingProcess,
                    onToggle = { enabled ->
                        settings.setShowThinkingProcess(enabled)
                        (session.storeSurface.value.conversation as?
                            cn.biuz.android.store.RemoteConversationStore)
                            ?.setShowThinkingProcessInPlace(enabled)
                        if (session.mode.value is AppSession.Mode.Connected) {
                            scope.launch {
                                runCatching {
                                    session.storeSurface.value.conversation.setBehaviorSetting(
                                        "messageStreamShowReasoning",
                                        cn.biuz.android.protocol.JSONValue.Bool(enabled),
                                    )
                                }
                            }
                        }
                    },
                    testTagId = "12-row-thinking",
                )
                SettingsRowDivider()
                val showTodosInStream by settings.showTodosInStream.collectAsStateWithLifecycle()
                SettingsToggleRow(
                    title = stringResource(R.string.settings_row_stream_todos),
                    subtitle = stringResource(R.string.settings_row_stream_todos_sub),
                    isOn = showTodosInStream,
                    onToggle = { enabled ->
                        settings.setShowTodosInStream(enabled)
                        if (session.mode.value is AppSession.Mode.Connected) {
                            scope.launch {
                                runCatching {
                                    session.storeSurface.value.conversation.setBehaviorSetting(
                                        "messageStreamShowTodos",
                                        cn.biuz.android.protocol.JSONValue.Bool(enabled),
                                    )
                                }
                            }
                        }
                    },
                    testTagId = "12-row-stream-todos",
                )
            }
            Spacer(Modifier.height(BiuZSpacing.md))

            // 数据与统计分组（iOS :470-483 行序同构）
            SettingsGroup(title = stringResource(R.string.settings_group_data)) {
                SettingsNavRow(
                    title = stringResource(R.string.settings_row_usage),
                    icon = Icons.Outlined.BarChart,
                    subtitle = stringResource(R.string.settings_row_usage_sub),
                    testTagId = "12-row-usage",
                    onClick = onOpenUsage,
                )
                SettingsRowDivider()
                SettingsNavRow(
                    title = stringResource(R.string.cap_memory_title),
                    icon = Icons.Outlined.Psychology,
                    subtitle = stringResource(R.string.settings_row_memory_sub),
                    testTagId = "13-row-memory",
                    onClick = { onOpenCapability("memory") },
                )
                SettingsRowDivider()
                SettingsNavRow(
                    title = stringResource(R.string.projects_title),
                    icon = Icons.Outlined.Folder,
                    subtitle = stringResource(R.string.settings_row_projects_sub),
                    testTagId = "13-row-projects",
                    onClick = onOpenProjects,
                )
                SettingsRowDivider()
                SettingsNavRow(
                    title = stringResource(R.string.settings_row_archives),
                    icon = Icons.Outlined.Archive,
                    subtitle = stringResource(R.string.settings_row_archives_sub),
                    testTagId = "13-row-archives",
                    onClick = onOpenArchives,
                )
            }
            Spacer(Modifier.height(BiuZSpacing.md))

            // Agent 能力组（iOS Agent 能力组同位；G41 行为设置自基础设置移入——iOS :529-531）
            SettingsGroup(title = stringResource(R.string.settings_group_capabilities)) {
                // 027 个性化：行内说明（Batch 3 收拢零交互指引页，消除无效次级跳转）
                SettingsNavRow(
                    title = stringResource(R.string.personalization_title),
                    icon = Icons.Outlined.ColorLens,
                    subtitle = stringResource(R.string.personalization_local_only),
                    testTagId = "13-row-personalization",
                    onClick = null,
                )
                SettingsRowDivider()
                // 026 子智能体（web Agent 能力组同位；subagents.list 只读清单）
                SettingsNavRow(
                    title = stringResource(R.string.subagents_title),
                    icon = Icons.Outlined.SmartToy,
                    subtitle = stringResource(R.string.settings_row_subagents_sub),
                    testTagId = "13-row-subagents",
                    onClick = onOpenSubagents,
                )
                SettingsRowDivider()
                SettingsNavRow(
                    title = stringResource(R.string.cap_skills_title),
                    icon = Icons.Outlined.StarOutline,
                    subtitle = stringResource(R.string.settings_row_skills_sub),
                    testTagId = "13-row-skills",
                    onClick = { onOpenCapability("skills") },
                )
                SettingsRowDivider()
                SettingsNavRow(
                    title = stringResource(R.string.cap_mcp_title),
                    icon = Icons.Outlined.Storage,
                    subtitle = stringResource(R.string.settings_row_mcp_sub),
                    testTagId = "13-row-mcp",
                    onClick = { onOpenCapability("mcp") },
                )
                SettingsRowDivider()
                SettingsNavRow(
                    title = stringResource(R.string.cap_plugins_title),
                    icon = Icons.Outlined.Extension,
                    subtitle = stringResource(R.string.settings_row_plugins_sub),
                    testTagId = "13-row-plugins",
                    onClick = { onOpenCapability("plugins") },
                )
                SettingsRowDivider()
                // 023 自动化（iOS 12-row-automation 同位；只读清单 + 运行历史）
                SettingsNavRow(
                    title = stringResource(R.string.automation_title),
                    icon = Icons.Outlined.Schedule,
                    subtitle = stringResource(R.string.settings_row_automation_sub),
                    testTagId = "12-row-automation",
                    onClick = onOpenAutomations,
                )
                SettingsRowDivider()
                // G-024 错峰任务（iOS 12-row-offpeak 同位；off-peak-task 频道 list 只读）
                SettingsNavRow(
                    title = "错峰任务",
                    icon = Icons.Outlined.Bedtime,
                    subtitle = "低峰期排队的后台任务",
                    value = null,
                    testTagId = "12-row-offpeak",
                    onClick = { onOpenCapability("offPeak") },
                )
                SettingsRowDivider()
                // G43 自动归档（iOS 12-row-auto-archive 同位；two keys 写入桌面侧）
                SettingsNavRow(
                    title = "自动归档",
                    icon = Icons.Outlined.Archive,
                    subtitle = "旧任务按保留时长自动归档（桌面侧设置）",
                    value = null,
                    testTagId = "12-row-auto-archive",
                    onClick = onOpenAutoArchive,
                )
                SettingsRowDivider()
                // G41（2026-11-25 与 iOS 同步）：行为设置（桌面行为五键策展面；
                // iOS Agent 能力组末位同位 :529-531）
                SettingsNavRow(
                    title = stringResource(R.string.settings_row_behavior),
                    icon = Icons.Outlined.Settings,
                    subtitle = stringResource(R.string.settings_row_behavior_sub),
                    value = null,
                    testTagId = "12-row-behavior",
                    onClick = onOpenBehavior,
                )
                SettingsRowDivider()
                // 028 桌面设置同步（iOS 12-row-desktop-settings 同位；连接态二分副标题）
                val connectedForDesktopSettings =
                    session.mode.collectAsStateWithLifecycle().value is AppSession.Mode.Connected
                SettingsNavRow(
                    title = stringResource(R.string.desktop_settings_title),
                    icon = Icons.Outlined.Computer,
                    subtitle = stringResource(
                        if (connectedForDesktopSettings) {
                            R.string.desktop_settings_sub_connected
                        } else {
                            R.string.desktop_settings_sub_disconnected
                        },
                    ),
                    testTagId = "12-row-desktop-settings",
                    onClick = onOpenDesktopSettings,
                )
            }

            SettingsGroup(title = stringResource(R.string.settings_group_about)) {
                SettingsNavRow(
                    title = stringResource(R.string.settings_row_about),
                    subtitle = stringResource(R.string.settings_row_about_sub),
                    testTagId = "12-row-about",
                    onClick = onOpenAbout,
                )
            }
            // HIDDEN(H1 反馈工单)：入口行隐藏（feedback.list 双重未取证——web
            // feedbackService 仅 create/comment/upload 族无 list，app 侧形状亦未探针）。
            // 恢复条件：feedback.list 真机探针回执成形后还原 navRow
            // （title=反馈工单，testTag=12-row-feedback）+ 路由与只读页。
            // HIDDEN(D17 扩展组 IM Bot)：Android 无 botsService 读面，不造假登记
            // （iOS SettingsView.swift:428-432「扩展」组 12-row-bot；恢复条件 =
            // :store bots 频道清单/运行态读面移植）。
            Spacer(Modifier.height(BiuZSpacing.md))

            // 开发者分组（P-09：Hooks、诊断与日志、存储清理/代理等运维向入口统一收纳于开发者模式，保留原 testTag）
            if (effectiveDeveloperMode) {
                SettingsGroup(title = stringResource(R.string.settings_dev_group_title)) {
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_row_dev_mode),
                        subtitle = stringResource(R.string.settings_row_dev_mode_sub),
                        isOn = developerMode,
                        onToggle = { enabled ->
                            settings.setDeveloperMode(enabled)
                            developerModeAnnouncement = enabled
                        },
                        testTagId = "12-row-dev-mode",
                    )
                    SettingsRowDivider()
                    SettingsNavRow(
                        title = stringResource(R.string.hooks_title),
                        icon = Icons.Outlined.Anchor,
                        subtitle = stringResource(R.string.settings_row_hooks_sub),
                        testTagId = "13-row-hooks",
                        onClick = onOpenHooks,
                    )
                    SettingsRowDivider()
                    SettingsNavRow(
                        title = stringResource(R.string.settings_row_diagnostics),
                        icon = Icons.Outlined.Healing,
                        subtitle = stringResource(R.string.settings_row_diagnostics_sub),
                        testTagId = "12-row-diagnostics",
                        onClick = onOpenDiagnostics,
                    )
                }
                Spacer(Modifier.height(BiuZSpacing.md))
            }

            // 桌面宿主信息行（P3-11B system.info）未接线——随 connection 只读信息面
            // 扩列时补（iOS 12-desktop-host；恢复时置于页脚上方）

            // 数据边界页脚（12-foot-data-source）
            Text(
                text = stringResource(R.string.app_foot_data_source),
                style = MaterialTheme.typography.labelSmall,
                color = BiuZText3,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = BiuZSpacing.lg)
                    .testTag("12-foot-data-source"),
            )
            Spacer(Modifier.height(BiuZSpacing.sm))

            // 开发者模式切换公告（12-dev-announce；2.5s 自动退场）
            developerModeAnnouncement?.let { turnedOn ->
                Text(
                    text = stringResource(
                        if (turnedOn) R.string.settings_dev_announce_on else R.string.settings_dev_announce_off,
                    ),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("12-dev-announce"),
                )
                Spacer(Modifier.height(BiuZSpacing.sm))
            }

            // 品牌页脚行（12-brand-name）：连点 7 次翻转开发者模式的隐藏开关锚点。
            // 商标红线（branding/naming.md）：仅以描述性 works with ZCode 表达社区版
            // 身份——iOS 原行含独立「ZCode」字样，Android 按红线改 works-with 表述。
            Text(
                text = stringResource(R.string.settings_foot_brand),
                style = MaterialTheme.typography.labelSmall,
                color = BiuZText3,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        if (brandTapGate.tap()) {
                            val turnedOn = !settings.developerMode.value
                            settings.setDeveloperMode(turnedOn)
                            developerModeAnnouncement = turnedOn
                        }
                    }
                    .padding(vertical = BiuZSpacing.sm)
                    .testTag("12-brand-name"),
            )
            // 底部缓冲（iOS padding(.bottom, 72) 同口径：页脚不被遮挡）
            Spacer(Modifier.height(BiuZSpacing.xxl))
        }
    }
}

/**
 * D16 用户卡（iOS userCard SettingsView.swift:309-368 同构）：头像 + 账号名 +
 * 「@username · 已登录」+ Coding Plan 徽章 + 额度区。
 *
 * 额度纪律（iOS H10 同源）：无真实 percentRemaining 数据时进度条与百分比整块不渲染
 * （仅明细行走诚实文案「额度未获取 · 连接后自动刷新」）；连接态进入设置页后台补拉
 * 一次桌面只读链（iOS .task(id: isConnected) refreshDesktopReadonlyInfo 同口径——
 * Android 用 in-flight 去重的 Background 变体，冷启 bootstrap 已拉过则不重发）。
 */
@Composable
private fun SettingsUserCard(session: AppSession) {
    val mode by session.mode.collectAsStateWithLifecycle()
    val connected = mode is AppSession.Mode.Connected
    // OAuth 登录态（oauthSessionVersion 变更即重组；iOS oauthUserInfo 直读同构）
    val oauthVersion by session.oauthSessionVersion.collectAsStateWithLifecycle()
    androidx.compose.runtime.key(oauthVersion) {
        val account = session.oauthUserInfo
        val usage by session.codingPlanUsage.collectAsStateWithLifecycle()

        // 连接态进入设置页补拉一次（iOS userCard .task(id: isConnected) 同口径）
        LaunchedEffect(connected) {
            if (connected) session.refreshDesktopReadonlyInfoInBackground()
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer, BiuZRadius.large)
                .border(BorderStroke(1.dp, cn.biuz.android.app.ui.theme.BiuZBorder), BiuZRadius.large)
                .padding(BiuZSpacing.lg)
                .testTag("12-usercard"),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(BiuZSpacing.md),
            ) {
                // 头像位：首字母圆（iOS AgentAvatar(56) 对位；无远程图加载面，
                // 取 displayName 首字符——未登录兜底「未」）
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(cn.biuz.android.app.ui.theme.BiuZBgInput),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        // 动态字符直出（首字母非本地化键面）
                        text = (account?.displayName ?: stringResource(R.string.settings_usercard_signed_out))
                            .trim()
                            .firstOrNull()
                            ?.toString()
                            ?: "未",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = cn.biuz.android.app.ui.theme.BiuZAccent,
                    )
                }
                Column {
                    // G-020 + H10 同口径：连接态绑 OAuth displayName（真实数据），
                    // 兜底「未登录」查表（原 iOS 兜底演示假名已移除）
                    Text(
                        text = account?.displayName
                            ?: stringResource(R.string.settings_usercard_signed_out),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = cn.biuz.android.app.ui.theme.BiuZText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // 「@username · 已登录」mono（若 username 与 displayName 同串则精简为 Z.ai · 已登录）
                    account?.username?.takeIf { it.isNotEmpty() }?.let { username ->
                        Spacer(Modifier.height(BiuZSpacing.xxs))
                        val subtitleText = if (username.equals(account.displayName, ignoreCase = true)) {
                            "Z.ai · ${stringResource(R.string.settings_account_value_in)}"
                        } else {
                            stringResource(
                                R.string.settings_usercard_handle_fmt,
                                username,
                                stringResource(R.string.settings_account_value_in),
                            )
                        }
                        Text(
                            text = subtitleText,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = BiuZText3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (account != null) {
                        Spacer(Modifier.height(BiuZSpacing.xs))
                        // Coding Plan 徽章（仅已登录态呈现；iOS :325-333 同构）
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .height(18.dp)
                                .background(cn.biuz.android.app.ui.theme.BiuZAccent, RoundedCornerShape(999.dp))
                                .padding(horizontal = BiuZSpacing.sm),
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(BiuZSpacing.xxs),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Bolt,
                                contentDescription = null,
                                tint = cn.biuz.android.app.ui.theme.BiuZOnAccent,
                                modifier = Modifier.size(10.dp),
                            )
                            Text(
                                text = "Coding Plan",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = cn.biuz.android.app.ui.theme.BiuZOnAccent,
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(BiuZSpacing.sm))
            UsageSection(usage = usage)
        }
    }
}

/** 额度区（iOS :337-354 同构）：进度条与百分比只在真实数据在场时渲染（H10）。 */
@Composable
private fun UsageSection(usage: CodingPlanUsageInfo?) {
    val percentRemaining = usage?.percentRemaining
    if (percentRemaining != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.settings_usage_remaining),
                fontSize = 11.sp,
                color = BiuZText3,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(
                    R.string.settings_usage_percent_fmt,
                    (percentRemaining * 100).roundToInt(),
                ),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                color = cn.biuz.android.app.ui.theme.BiuZAccent,
            )
        }
        Spacer(Modifier.height(BiuZSpacing.xs))
        // 细进度条（iOS ThinProgressBar(5) 同构：track faint + fill accent）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .background(cn.biuz.android.app.ui.theme.BiuZAccent.copy(alpha = BiuZAlpha.faint), RoundedCornerShape(999.dp)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(percentRemaining.toFloat().coerceIn(0f, 1f))
                    .height(5.dp)
                    .background(cn.biuz.android.app.ui.theme.BiuZAccent, RoundedCornerShape(999.dp)),
            )
        }
        Spacer(Modifier.height(BiuZSpacing.xs))
    }
    Text(
        text = usageDetailText(usage),
        fontSize = 10.sp,
        color = BiuZText3,
    )
}

/** 明细行（iOS usageDetailText :284-307 直译：used/limit → 百分比 → 窗口摘要 → 重置）。 */
@Composable
private fun SettingsRowDivider() {
    HorizontalDivider(
        color = cn.biuz.android.app.ui.theme.BiuZBorder,
        modifier = Modifier.padding(start = BiuZSpacing.md),
    )
}

@Composable
private fun usageDetailText(usage: CodingPlanUsageInfo?): String {
    if (usage == null) {
        return stringResource(R.string.settings_usage_not_available)
    }
    val parts = mutableListOf<String>()
    val used = usage.used
    val limit = usage.limit
    val percentRemaining = usage.percentRemaining
    if (used != null && limit != null) {
        parts += stringResource(R.string.settings_usage_used_fmt, used, limit)
    } else if (percentRemaining != null) {
        parts += stringResource(
            R.string.settings_usage_used_percent_fmt,
            ((1 - percentRemaining) * 100).roundToInt(),
        )
    }
    val primaryLabel = (usage.windows.firstOrNull { it.label == "5 小时" }
        ?: usage.windows.firstOrNull())?.label
    for (window in usage.windows) {
        // 跳过已在首段呈现的 5 小时主窗，保留每周 / 工具调用 TIME_LIMIT / MCP 等次窗
        if (window.label == primaryLabel) continue
        val percentUsed = window.percentUsed?.roundToInt() ?: continue
        parts += "${window.label} ${percentUsed}%"
    }
    usage.resetsAtText?.takeIf { it.isNotEmpty() }?.let { resetsAt ->
        parts += stringResource(R.string.settings_usage_reset_fmt, resetsAt)
    }
    if (parts.isEmpty()) {
        parts += stringResource(R.string.settings_usage_detail_empty)
    }
    return parts.joinToString(" · ")
}
