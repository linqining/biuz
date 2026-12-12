package cn.biuz.android.app.ui
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.ui.Modifier
import androidx.compose.material3.BadgedBox
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.compose.material3.NavigationBar
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.NavigationBarItem
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.res.stringResource
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import cn.biuz.android.app.settings.AppSettingsStore
import cn.biuz.android.app.ui.screen.AboutScreen
import cn.biuz.android.app.ui.screen.ArchivesScreen
import cn.biuz.android.app.ui.screen.AutomationsScreen
import cn.biuz.android.app.ui.screen.AppearanceScreen
import cn.biuz.android.app.ui.screen.CapabilityListScreen
import cn.biuz.android.app.ui.screen.ChatScreen
import cn.biuz.android.app.ui.screen.ConnectScreen
import cn.biuz.android.app.ui.screen.DevicesScreen
import cn.biuz.android.app.ui.screen.DesktopSettingsScreen
import cn.biuz.android.app.ui.screen.HooksScreen
import cn.biuz.android.app.ui.screen.PersonalizationScreen
import cn.biuz.android.app.ui.screen.ProjectsScreen
import cn.biuz.android.app.ui.screen.SubagentsScreen
import cn.biuz.android.app.ui.screen.SharePreviewScreen
import cn.biuz.android.app.ui.screen.FilePreviewScreen
import cn.biuz.android.app.ui.screen.FileTreeScreen
import cn.biuz.android.app.ui.screen.FilesScreen
import cn.biuz.android.app.ui.screen.LanguageSettingsScreen
import cn.biuz.android.app.ui.screen.LoginScreen
import cn.biuz.android.app.ui.screen.ScanScreen
import cn.biuz.android.app.ui.screen.SessionsScreen
import cn.biuz.android.app.ui.screen.TaskOutputScreen
import cn.biuz.android.app.ui.screen.SettingsScreen
import cn.biuz.android.app.ui.screen.UsageStatsScreen
import cn.biuz.android.connection.AppSession
import kotlinx.coroutines.launch

/** AppSession 装配面（深层占位屏后续经此取 Store 面而不必逐层传参）。 */
val LocalAppSession = staticCompositionLocalOf<AppSession> {
    error("AppSession 未装配（BiuzApplication/MainActivity 接线缺失）")
}

/** 应用设置装配面（开发者模式/语言偏好；BiuzApplication 构造，全导航树可达）。 */
val LocalAppSettings = staticCompositionLocalOf<AppSettingsStore> {
    error("AppSettingsStore 未装配（BiuzApplication/MainActivity 接线缺失）")
}

/**
 * 导航宿主（Routes：connect（连接页，未连接拦截入口）→ scan（扫码）/ sessions（会话列表）
 * → chat/{sessionId}（会话流）/ settings（设置）→ settings/{language,about,usage}（设置族）。
 *
 * 连接生命周期接线（iOS RootView 数据源切换同语义）：
 * - 冷启动一次 bootstrap（已存服务器自动重连；未配置连接页为根）；
 * - mode=Connected → 会话列表为根（先装配 Store 再切 mode，装配面经 [AppSession.storeSurface]
 *   以 epoch 为 key 重绑——视图按 store 实例重建，防永久抱空 store）；
 * - mode=Demo（删除服务器等）→ 连接页为根；断线/连接失败不导航（快照/错误横幅原地呈现）。
 *
 * 开发者模式（§5-17）：设置页品牌行连点 7 次翻转持久化开关（[AppSettingsStore]），
 * 有效口径 = 持久化 || -ZCodeDevMode 启动参数；连接页/扫码页手动连接族统一消费同一
 * StateFlow（M2 壳期的 BuildConfig.DEBUG 等效与连接页品牌行临时手势已撤——见
 * AppSettingsStore KDoc）。
 */
@Composable
fun BiuZApp(
    session: AppSession,
    settings: AppSettingsStore,
    /** 009：冷启/热链带进来的分享 code（null = 非分享进入）。 */
    initialShareCode: String? = null,
) {
    val navController = rememberNavController()
    val uiScope = androidx.compose.runtime.rememberCoroutineScope()
    CompositionLocalProvider(
        LocalAppSession provides session,
        LocalAppSettings provides settings,
    ) {
        // 冷启动装配（iOS RootView .task { await session.bootstrap() } 同位；幂等由
        // AppSession 生命周期保证——本组合即宿主根，仅执行一次）
        LaunchedEffect(session) {
            session.bootstrap()
        }
        // 前台恢复（2026-11-28 根修「后台回来卡正在同步会话」；iOS
        // ZCodeMobileApp.swift .onChange(of: scenePhase) 同构）：Android 此前 App 层
        // **零生命周期处理**。进程被系统挂起后 LAN WebSocket 半开，OkHttp onFailure
        // 不回调 → mode 停在 Connected、isActive 恒 true → UI 全程「以为已连接」，
        // 此后任何 RPC 都排在死 socket 后面。切回前台做一次短超时探活，失败即重连。
        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_START) {
                    uiScope.launch { session.probeAndRecoverIfNeeded() }
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        val mode by session.mode.collectAsStateWithLifecycle()
        // 连接闸门（2026-11-25 与 iOS RootView 同裁决）：已配对但没连上时整屏接管，
        // 不再给「三 tab 空列表」；唯一出口是「查看离线缓存」，连上即复位。
        var allowOfflineBrowsing by androidx.compose.runtime.remember {
            androidx.compose.runtime.mutableStateOf(false)
        }
        androidx.compose.runtime.LaunchedEffect(mode) {
            if (mode is AppSession.Mode.Connected) allowOfflineBrowsing = false
        }
        // 连接引导页（Routes.CONNECT）自带上手流程，闸门不接管它
        // 2026-11-26 裁决：令牌失效主 CTA 跳登录页——LOGIN 也视为连接引导族路由
        // （闸门不接管，否则登录页永远到不了）
        val onConnectRoute = navController.currentDestination?.route == Routes.CONNECT ||
            navController.currentDestination?.route == Routes.LOGIN
        val gateActive = !allowOfflineBrowsing && !onConnectRoute && when (mode) {
            is AppSession.Mode.Disconnected, is AppSession.Mode.ConnectFailed -> true
            is AppSession.Mode.Connecting -> true
            else -> false
        }
        LaunchedEffect(mode) {
            val current = navController.currentDestination?.route
            when (mode) {
                is AppSession.Mode.Connected -> {
                    if (current == Routes.CONNECT) {
                        navController.navigate(Routes.SESSIONS) {
                            popUpTo(navController.graph.findStartDestination().id) { inclusive = true }
                        }
                    }
                }
                is AppSession.Mode.Demo -> {
                    if (current != null && current != Routes.CONNECT) {
                        navController.navigate(Routes.CONNECT) {
                            popUpTo(navController.graph.findStartDestination().id) { inclusive = true }
                        }
                    }
                }
                else -> Unit
            }
        }
        // 008-版本提示：桌面版本与链接声明不一致 → 阻断式提示（web 同口径，确认后重连）
        val versionMismatch by session.versionMismatch.collectAsStateWithLifecycle()
        versionMismatch?.let { desktopVersion ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { /* 阻断式：只能重新加载 */ },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            session.confirmVersionReload()
                            uiScope.launch { session.reconnect() }
                        },
                        modifier = androidx.compose.ui.Modifier.testTag("08-version-reload"),
                    ) {
                        androidx.compose.material3.Text(
                            androidx.compose.ui.res.stringResource(cn.biuz.android.app.R.string.version_notice_reload),
                        )
                    }
                },
                title = {
                    androidx.compose.material3.Text(
                        androidx.compose.ui.res.stringResource(cn.biuz.android.app.R.string.version_notice_title),
                    )
                },
                text = {
                    androidx.compose.material3.Text(
                        androidx.compose.ui.res.stringResource(
                            cn.biuz.android.app.R.string.version_notice_body,
                            desktopVersion,
                        ),
                    )
                },
            )
        }
        // tab 角标（2026-11-25 Android↔iOS 一致性轮；iOS RootView.swift:218-219/:501-509
        // 同构）：会话 tab = 未读合计（橙）、待批 tab = 待批合计（朱磦——印色只给
        // 「要你落笔」的位置）。数据 = sessions-index 装配面只读快照 3s 轻轮询
        // （PendingApprovalsScreen 同口径，不在此挂订阅防 revision 焐热）。
        var unreadBadge by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
        var pendingBadge by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
        androidx.compose.runtime.LaunchedEffect(mode, session) {
            if (mode !is AppSession.Mode.Connected) {
                unreadBadge = 0
                pendingBadge = 0
                return@LaunchedEffect
            }
            while (true) {
                val snapshot = runCatching {
                    session.storeSurface.value.sessionsIndex?.currentConversations().orEmpty()
                }.getOrDefault(emptyList())
                unreadBadge = snapshot.sumOf { it.unreadCount }
                pendingBadge = snapshot.sumOf { it.pendingApprovalCount }
                kotlinx.coroutines.delay(3000)
            }
        }
        // 009 分享深链：有 code 即导航到只读预览（不要求先连接桌面）
        androidx.compose.runtime.LaunchedEffect(initialShareCode) {
            if (initialShareCode != null) navController.navigate(Routes.share(initialShareCode))
        }
        // D18 显示思考过程（iOS ChatView.swift:141 随装配写入 remote.showThinkingProcess
        // 同口径）：装配面（epoch 换源）落持久化偏好初值——新 Store 默认 true，不回写
        // 会让「关闭思考过程」在重连后失守；开关变更即时写入由设置页 toggle 承担
        val surfaceForThinking by session.storeSurface.collectAsStateWithLifecycle()
        androidx.compose.runtime.LaunchedEffect(surfaceForThinking.epoch) {
            (surfaceForThinking.conversation as? cn.biuz.android.store.RemoteConversationStore)
                ?.setShowThinkingProcessInPlace(settings.showThinkingProcess.value)
        }
        // APP-DIFF[D002] platform: 系统返回由 NavController 默认 pop 承接（web 为
        // history.pushState + popstate，浏览器历史无原生对应，映射为系统返回语义）
        // R1 底部导航壳（2026-11-25 与 iOS 三 tab 对位——会话/待批/设置；web ⌘K
        // CommandCenter + sidebar 三主面的移动对位）。tab 路由集合内才显示底栏，
        // CONNECT/LOGIN/CHAT 等内容页隐藏（单页沉浸 + 返回栈不叠底栏）。
        val tabRoutes = setOf(Routes.SESSIONS, Routes.PENDING_APPROVALS, Routes.SETTINGS)
        val currentRoute by navController.currentBackStackEntryAsState()
        val currentRouteName = currentRoute?.destination?.route
        if (gateActive) {
            // 闸门优先于整个 tab 壳（含底栏）——连不上时功能面一律不可达
            cn.biuz.android.app.ui.screen.ReconnectGateScreen(
                session = session,
                mode = mode,
                onBrowseOffline = { allowOfflineBrowsing = true },
                onOpenLogin = {
                    navController.navigate(Routes.LOGIN) { launchSingleTop = true }
                },
                onScanPair = {
                    navController.navigate(Routes.SCAN) { launchSingleTop = true }
                },
            )
            return@CompositionLocalProvider
        }
        androidx.compose.material3.Scaffold(
            bottomBar = {
                if (currentRouteName in tabRoutes) {
                    androidx.compose.material3.NavigationBar {
                        NavigationBarItem(
                            selected = currentRouteName == Routes.SESSIONS,
                            onClick = {
                                navController.navigate(Routes.SESSIONS) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (unreadBadge > 0) {
                                            Badge(containerColor = cn.biuz.android.app.ui.theme.BiuZOrange) {
                                                androidx.compose.material3.Text(
                                                    unreadBadge.toString(),
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = cn.biuz.android.app.ui.theme.BiuZOnOrange,
                                                )
                                            }
                                        }
                                    },
                                ) {
                                    androidx.compose.material3.Icon(
                                        imageVector = Icons.Outlined.ChatBubbleOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            },
                            label = { androidx.compose.material3.Text("会话") },
                            modifier = androidx.compose.ui.Modifier.testTag("14-tab-sessions"),
                        )
                        NavigationBarItem(
                            selected = currentRouteName == Routes.PENDING_APPROVALS,
                            onClick = {
                                navController.navigate(Routes.PENDING_APPROVALS) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (pendingBadge > 0) {
                                            Badge(containerColor = cn.biuz.android.app.ui.theme.BiuZSeal) {
                                                androidx.compose.material3.Text(
                                                    pendingBadge.toString(),
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = cn.biuz.android.app.ui.theme.BiuZOnSeal,
                                                )
                                            }
                                        }
                                    },
                                ) {
                                    // 待批 tab 用品牌印形（iOS tab seal-check 同语义；
                                    // emoji 🖊 与单色描边系风格不符——真机反馈 2026-11-26）
                                    androidx.compose.foundation.Image(
                                        painter = androidx.compose.ui.res.painterResource(
                                            cn.biuz.android.app.R.drawable.brand_seal,
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            },
                            label = { androidx.compose.material3.Text("待批") },
                            modifier = androidx.compose.ui.Modifier.testTag("14-tab-pending"),
                        )
                        NavigationBarItem(
                            selected = currentRouteName == Routes.SETTINGS,
                            onClick = {
                                navController.navigate(Routes.SETTINGS) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = {
                                androidx.compose.material3.Icon(
                                    imageVector = Icons.Outlined.Settings,
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp),
                                )
                            },
                            label = { androidx.compose.material3.Text("设置") },
                            modifier = androidx.compose.ui.Modifier.testTag("14-tab-settings"),
                        )
                    }
                }
            },
        ) {
            androidx.compose.foundation.layout.PaddingValues(
                bottom = if (currentRouteName in tabRoutes) {
                    80f.dp
                } else {
                    0f.dp
                },
            )
            NavHost(navController = navController, startDestination = Routes.CONNECT) {
            composable(Routes.CONNECT) {
                ConnectScreen(
                    session = session,
                    settings = settings,
                    onOpenScan = { navController.navigate(Routes.SCAN) },
                    onOpenSessions = { navController.navigate(Routes.SESSIONS) },
                    onOpenLogin = { navController.navigate(Routes.LOGIN) },
                    onOpenDevices = { navController.navigate(Routes.DEVICES) },
                )
            }
            // 001-登录（Relay V2 账户层：拿 JWT → 设备目录自动落点）
            composable(Routes.LOGIN) {
                LoginScreen(
                    session = session,
                    onClose = { navController.popBackStack() },
                    onLoggedIn = { navController.navigate(Routes.DEVICES) },
                    onScanPair = {
                        navController.navigate(Routes.SCAN) { launchSingleTop = true }
                    },
                )
            }
            // 003-设备列表（登录后自动发现已配对电脑；点选即连 V2）
            // 009-分享落地（只读预览；公开分享未登录也可看）
            composable(Routes.SHARE) { entry ->
                SharePreviewScreen(
                    session = session,
                    shareCode = entry.arguments?.getString("code").orEmpty(),
                    onClose = { navController.popBackStack() },
                )
            }
            composable(Routes.DEVICES) {
                DevicesScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                    // 空态扫码入口（2026-11-27）：一台都没配对时直达取景器
                    onOpenScan = {
                        navController.navigate(Routes.SCAN) { launchSingleTop = true }
                    },
                    onConnected = {
                        navController.navigate(Routes.SESSIONS) {
                            popUpTo(navController.graph.findStartDestination().id) { inclusive = true }
                        }
                    },
                )
            }
            composable(Routes.SCAN) {
                ScanScreen(
                    session = session,
                    settings = settings,
                    onClose = { navController.popBackStack() },
                )
            }
            // 设置能力清单（记忆/技能/MCP/插件；iOS RemoteCapabilityListPage 对位，只读）
            composable(
                route = Routes.CAPABILITY,
                arguments = listOf(androidx.navigation.navArgument("kind") { type = androidx.navigation.NavType.StringType }),
            ) { entry ->
                val kind = when (entry.arguments?.getString("kind").orEmpty()) {
                    "skills" -> cn.biuz.android.connection.CapabilityKind.skills
                    "mcp" -> cn.biuz.android.connection.CapabilityKind.mcp
                    "plugins" -> cn.biuz.android.connection.CapabilityKind.plugins
                    "offPeak" -> cn.biuz.android.connection.CapabilityKind.offPeak
                    else -> cn.biuz.android.connection.CapabilityKind.memory
                }
                CapabilityListScreen(
                    session = session,
                    kind = kind,
                    onBack = { navController.popBackStack() },
                )
            }
            // 015 外观（跟随系统 / 浅色 / 深色；即时生效 + 持久化）
            composable(Routes.APPEARANCE) {
                AppearanceScreen(settings = settings, onBack = { navController.popBackStack() })
            }
            // D18 模型设置（连接态 model-selection.getView 只读清单；H12 绑定由桌面端决定）
            composable(Routes.MODEL) {
                cn.biuz.android.app.ui.screen.ModelSettingsScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                )
            }
            // D18 诊断与日志（connect.log 导出 + 系统分享；凭据防御脱敏同口径）
            composable(Routes.DIAGNOSTICS) {
                cn.biuz.android.app.ui.screen.DiagnosticsScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                )
            }
            // 019 归档管理（web settings/archives；文案对齐 archives.* 键）
            composable(Routes.ARCHIVES) {
                ArchivesScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                    onOpenConversation = { sessionId -> navController.navigate(Routes.chat(sessionId)) },
                )
            }
            // 执行输出（模型轨迹；iOS TaskOutputView 对位）
            composable(
                route = Routes.TASK_OUTPUT,
                arguments = listOf(androidx.navigation.navArgument("sessionId") { type = androidx.navigation.NavType.StringType }),
            ) { entry ->
                TaskOutputScreen(
                    session = session,
                    sessionId = entry.arguments?.getString("sessionId").orEmpty(),
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.SESSIONS) {
                SessionsScreen(
                    session = session,
                    onOpenChat = { sessionId -> navController.navigate(Routes.chat(sessionId)) },
                    onBackToConnect = {
                        navController.navigate(Routes.CONNECT) {
                            popUpTo(0) { inclusive = true }
                        }
                    },
                    onOpenDevices = { navController.navigate(Routes.DEVICES) },
                    onOpenPendingApprovals = { navController.navigate(Routes.PENDING_APPROVALS) },
                    // R4 D6：列表尾「工具」组撤除——统一搜索/文件改由 chat ⋯ 菜单承载
                    // （ChatScreen onOpenCommandCenter/onOpenFiles），设置由底栏设置 tab 承载
                )
            }
            // 文件页（Diff 审查根 → 目录树 → 文件预览；iOS FileTreeView/
            // DiffReviewView 直译对位。D22：source/sessionId 查询参数可选——
            // 会话页 ⋯「更改」直达会话变更源并显式锚定 sessionId）
            composable(Routes.FILES) { backStackEntry ->
                val sourceArg = backStackEntry.arguments?.getString("source")
                val sessionIdArg = backStackEntry.arguments?.getString("sessionId")
                FilesScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                    onOpenTree = { navController.navigate(Routes.FILES_TREE) },
                    initialSource =
                        cn.biuz.android.app.ui.screen.DiffSource.entries
                            .firstOrNull { it.id == sourceArg },
                    initialSessionId = sessionIdArg,
                )
            }
            composable(Routes.FILES_TREE) {
                FileTreeScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                    onOpenPreview = { node ->
                        navController.navigate(
                            Routes.filesPreview(
                                path = node.path,
                                name = node.name,
                                size = node.size?.toLong(),
                            ),
                        )
                    },
                )
            }
            composable(Routes.FILES_PREVIEW) { backStackEntry ->
                val path = backStackEntry.arguments?.getString("path").orEmpty()
                val name = backStackEntry.arguments?.getString("name").orEmpty()
                val size = backStackEntry.arguments?.getString("size")?.toLongOrNull()?.takeIf { it >= 0 }
                FilePreviewScreen(
                    session = session,
                    path = path,
                    name = name,
                    size = size,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.CHAT) { backStackEntry ->
                val sessionId = backStackEntry.arguments?.getString("sessionId").orEmpty()
                ChatScreen(
                    sessionId = sessionId,
                    onBack = { navController.popBackStack() },
                    onOpenConversation = { targetId -> navController.navigate(Routes.chat(targetId)) },
                    onOpenTaskOutput = { navController.navigate(Routes.taskOutput(sessionId)) },
                    // D22 ⋯「更改」：会话变更集页（显式 sessionId 预设——iOS
                    // SessionChangesSheet「本次会话」默认档同位）
                    onOpenSessionChanges = { navController.navigate(Routes.filesWithSession(sessionId)) },
                    // R4 B8/B7 ⋯「文件」「统一搜索」：iOS ChatView :577-589 同位——
                    // 文件 = 会话内嵌 sheet 的等效承载（全页文件树，显式带 sessionId）；
                    // 统一搜索 = CommandCenter（当前能力无会话上下文入参，按现状承载）
                    onOpenFiles = {
                        navController.navigate("files?sessionId=${android.net.Uri.encode(sessionId)}")
                    },
                    onOpenCommandCenter = { navController.navigate(Routes.COMMAND_CENTER) },
                    // G24 MCP 待审核「去审核」（iOS 同口径：切设置 tab 纯导航不发 RPC
                    // ——MCP 信任审核面在桌面/设置能力清单，导航即达意）。tab 同款
                    // 导航语义（saveState/restoreState）落设置 tab；R5 复检补线——
                    // 此前漏接，横幅「去审核」点按无响应（假 affordance）
                    onOpenMcpReview = {
                        navController.navigate(Routes.SETTINGS) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                )
            }
            composable(Routes.COMMAND_CENTER) {
                cn.biuz.android.app.ui.screen.CommandCenterScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                    onOpenChat = { sessionId -> navController.navigate(Routes.chat(sessionId)) },
                    onOpenFile = { node ->
                        navController.navigate(
                            Routes.filesPreview(path = node.path, name = node.name, size = node.size?.toLong()),
                        )
                    },
                )
            }
            composable(Routes.BEHAVIOR_SETTINGS) {
                cn.biuz.android.app.ui.screen.BehaviorSettingsScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                )
            }
            // G43 自动归档（setting 频道两键；从归档列表内联块迁出的独立设置子页）
            composable(Routes.AUTO_ARCHIVE) {
                cn.biuz.android.app.ui.screen.AutoArchiveSettingsScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.PENDING_APPROVALS) {
                cn.biuz.android.app.ui.screen.PendingApprovalsScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                    onOpenChat = { sessionId -> navController.navigate(Routes.chat(sessionId)) },
                )
            }
            composable(Routes.SETTINGS) {
                SettingsScreen(
                    session = session,
                    settings = settings,
                    onBack = { navController.popBackStack() },
                    onOpenLanguage = { navController.navigate(Routes.LANGUAGE) },
                    onOpenUsage = { navController.navigate(Routes.USAGE) },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                    onOpenArchives = { navController.navigate(Routes.ARCHIVES) },
                    onOpenCapability = { kind -> navController.navigate(Routes.capability(kind)) },
                    onOpenAppearance = { navController.navigate(Routes.APPEARANCE) },
                    onOpenModel = { navController.navigate(Routes.MODEL) },
                    onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) },
                    onOpenDesktopSettings = { navController.navigate(Routes.DESKTOP_SETTINGS) },
                    onOpenBehavior = { navController.navigate(Routes.BEHAVIOR_SETTINGS) },
                    onOpenAutoArchive = { navController.navigate(Routes.AUTO_ARCHIVE) },
                    onOpenAutomations = { navController.navigate(Routes.AUTOMATIONS) },
                    onOpenPersonalization = { navController.navigate(Routes.PERSONALIZATION) },
                    onOpenSubagents = { navController.navigate(Routes.SUBAGENTS) },
                    onOpenHooks = { navController.navigate(Routes.HOOKS) },
                    onOpenProjects = { navController.navigate(Routes.PROJECTS) },
                    onOpenLogin = { navController.navigate(Routes.LOGIN) },
                    onOpenDevices = { navController.navigate(Routes.DEVICES) },
                    onOpenConnect = {
                        navController.navigate(Routes.CONNECT) {
                            popUpTo(0) { inclusive = true }
                        }
                    },
                )
            }
            // 027 个性化（web 同口径「仅本地桌面端」指引页，零服务调用）
            composable(Routes.PERSONALIZATION) {
                PersonalizationScreen(onBack = { navController.popBackStack() })
            }
            // 024 钩子（hooks.loadHooks 只读清单）
            composable(Routes.HOOKS) {
                HooksScreen(session = session, onBack = { navController.popBackStack() })
            }
            // 026 子智能体（subagents.list 只读清单）
            composable(Routes.SUBAGENTS) {
                SubagentsScreen(session = session, onBack = { navController.popBackStack() })
            }
            // 018 项目管理（project.readTree 只读清单第一波）
            composable(Routes.PROJECTS) {
                ProjectsScreen(session = session, onBack = { navController.popBackStack() })
            }
            // 028 桌面设置同步（setting.get/update；iOS DesktopSettingsPage 对位）
            composable(Routes.DESKTOP_SETTINGS) {
                DesktopSettingsScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                )
            }
            // 023 自动化（定时任务清单 + 运行历史；iOS AutomationsView 对位，只读）
            composable(Routes.AUTOMATIONS) {
                AutomationsScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.LANGUAGE) {
                LanguageSettingsScreen(
                    settings = settings,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.ABOUT) {
                AboutScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.USAGE) {
                UsageStatsScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                    onGoConnect = {
                        navController.navigate(Routes.CONNECT) {
                            popUpTo(0) { inclusive = true }
                        }
                    },
                )
            }
        }
        } // R1 Scaffold 闭合
    }
}
